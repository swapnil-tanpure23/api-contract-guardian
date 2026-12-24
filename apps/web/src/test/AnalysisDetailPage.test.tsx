import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { render, screen } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { afterEach, describe, expect, it, vi } from 'vitest';
import type { Analysis, Explanations, Finding, Page, PullRequestCheck } from '../api/types';
import { AuthContext, type Access } from '../auth/AuthContext';
import { AnalysisDetailPage } from '../pages/AnalysisDetailPage';

const baseAnalysis: Analysis = {
  analysisId: 'a1',
  status: 'COMPLETED',
  repositoryId: 'r1',
  specificationId: 's1',
  pullRequestNumber: 42,
  baseCommit: 'abc1234',
  headCommit: 'def5678',
  summary: { breaking: 1, potentiallyBreaking: 0, nonBreaking: 1, informational: 0, unknown: 0 },
  aiStatus: 'NOT_REQUESTED',
  testStatus: 'NOT_RUN',
  ruleSetVersion: '2026.12.1',
  policyVersion: 'builtin-default',
  attempts: 1,
  createdAt: '2026-12-20T10:00:00Z',
};

const finding = (over: Partial<Finding>): Finding => ({
  id: 'f1',
  fingerprint: 'fp1',
  ruleId: 'CG-REQ-013',
  changeType: 'PROPERTY_REQUIRED_CHANGED',
  direction: 'REQUEST',
  compatibility: 'BREAKING',
  severity: 'HIGH',
  title: 'Request property became required',
  description: '',
  operation: 'POST /payments',
  location: 'request.body[application/json].reference',
  headPointer: '/components/schemas/PaymentRequest/properties/reference',
  baseValue: 'false',
  headValue: 'true',
  headLine: 82,
  baseLine: 79,
  rootCauseKey: over.id ?? 'f1',
  evidence: { clientImpact: 'Existing requests that omit this property will fail.', remediation: 'Keep it optional.' },
  aiContributed: false,
  ...over,
});

const page = <T,>(items: T[]): Page<T> => ({ items, page: 0, size: 100, totalItems: items.length, totalPages: 1 });

const noExplanations: Explanations = { aiStatus: 'NOT_REQUESTED', aiEnabled: false, attempts: 0, explanations: [] };

function mockApi(
  analysis: Analysis,
  findings: Finding[],
  checks: PullRequestCheck[] = [],
  explanations: Explanations = noExplanations,
) {
  vi.stubGlobal(
    'fetch',
    vi.fn(async (url: string) => {
      const body: unknown = url.includes('/impact')
        ? { status: 'NO_CONSUMERS_REGISTERED', relevantFindings: 1, registeredConsumers: 0, consumers: [], transitive: [], findingsWithoutKnownConsumers: [] }
        : url.includes('/workflows') || url.includes('/test-runs')
        ? { enabled: false, runs: [] }
        : url.includes('/test-plans')
        ? []
        : url.includes('/explanations')
        ? explanations
        : url.includes('/findings')
        ? page(findings)
        : url.includes('/integrations/github/checks')
          ? page(checks)
          : analysis;
      return new Response(JSON.stringify(body), { status: 200, headers: { 'Content-Type': 'application/json' } });
    }),
  );
}

function renderPage() {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  const access = { role: 'MEMBER', devMode: false, session: {}, selectOrganization: () => {} } as unknown as Access;
  render(
    <QueryClientProvider client={client}>
      <AuthContext.Provider value={access}>
        <MemoryRouter initialEntries={['/analyses/a1']}>
          <Routes>
            <Route path="/analyses/:analysisId" element={<AnalysisDetailPage />} />
          </Routes>
        </MemoryRouter>
      </AuthContext.Provider>
    </QueryClientProvider>,
  );
}

describe('AnalysisDetailPage', () => {
  afterEach(() => vi.unstubAllGlobals());

  it('groups findings by compatibility and shows exact evidence', async () => {
    mockApi(baseAnalysis, [
      finding({}),
      finding({ id: 'f2', ruleId: 'CG-RES-011', compatibility: 'NON_BREAKING', title: 'Response property added' }),
    ]);
    renderPage();

    expect(await screen.findByText('Request property became required')).toBeInTheDocument();
    expect(screen.getByRole('region', { name: 'Breaking' })).toBeInTheDocument();
    expect(screen.getByRole('region', { name: 'Non-breaking' })).toBeInTheDocument();
    expect(screen.getAllByText('/components/schemas/PaymentRequest/properties/reference')[0]).toBeInTheDocument();
    expect(screen.getAllByText(/Deterministic evidence only/)).toHaveLength(2);
    expect(screen.getAllByText('(head line 82, base line 79)')[0]).toBeInTheDocument();
    expect(screen.queryByRole('region', { name: 'Pull request checks' })).not.toBeInTheDocument();
  });

  it('shows one card per root cause listing every affected operation', async () => {
    const removed = { ruleId: 'CG-RES-010', title: 'Response property removed', rootCauseKey: 'legacy' };
    mockApi({ ...baseAnalysis, summary: { ...baseAnalysis.summary!, breaking: 3, nonBreaking: 0 } }, [
      finding({ ...removed, id: 'r1', operation: 'GET /payments' }),
      finding({ ...removed, id: 'r2', operation: 'POST /payments' }),
      finding({ ...removed, id: 'r3', operation: 'GET /payments/{paymentId}' }),
    ]);
    renderPage();

    expect(await screen.findAllByText('Response property removed')).toHaveLength(1);
    expect(screen.getByText('Operations (3)')).toBeInTheDocument();
    expect(screen.getByText('GET /payments/{paymentId}')).toBeInTheDocument();
    expect(screen.getByText(/from 1 distinct changes/)).toBeInTheDocument();
  });

  it('shows the GitHub check and surfaces publication failures', async () => {
    const check: PullRequestCheck = {
      id: 'c1',
      analysisId: 'a1',
      pullRequestNumber: 42,
      headSha: 'def5678aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa',
      outcome: 'ANALYSIS',
      conclusion: 'failure',
      title: '1 breaking change (2 findings)',
      publication: 'DEAD_LETTERED',
      errorCode: 'GITHUB_FORBIDDEN',
      updatedAt: '2026-12-20T10:00:00Z',
    };
    mockApi(baseAnalysis, [finding({})], [check]);
    renderPage();

    const panel = await screen.findByRole('region', { name: 'Pull request checks' });
    expect(panel).toHaveTextContent('Failing');
    expect(panel).toHaveTextContent('1 breaking change (2 findings)');
    expect(panel).toHaveTextContent('def5678');
    expect(screen.getByRole('alert')).toHaveTextContent('GITHUB_FORBIDDEN');
  });

  it('shows grounded explanations with citations and labels missing evidence honestly', async () => {
    const explanations: Explanations = {
      aiStatus: 'COMPLETED',
      aiEnabled: true,
      attempts: 1,
      model: 'gpt-test',
      promptVersion: 'explain-findings/v2',
      explanations: [
        {
          findingId: 'f1',
          rootCauseKey: 'f1',
          summary: 'Clients must now send a payment reference.',
          consumerImpact: 'Requests without a reference are rejected.',
          suggestedTests: ['POST /payments without reference returns 400'],
          evidenceStatus: 'GROUNDED',
          generatedBy: 'MODEL',
          createdAt: '2026-12-20T10:00:00Z',
          citations: [
            { kind: 'FINDING', id: 'fp1', ruleId: 'CG-REQ-013', pointer: '/components/schemas/PaymentRequest/required' },
            {
              kind: 'CONTEXT',
              id: 'C1',
              source: { documentTitle: 'Payments migration guide', section: 'Payment references' },
            },
            {
              kind: 'CONTEXT',
              id: 'C2',
              source: { path: 'openapi.yaml', line: 70, pointer: '/components/schemas/PaymentRequest', commitSha: 'def5678aaaa' },
            },
          ],
        },
        {
          findingId: 'f2',
          rootCauseKey: 'f2',
          summary: '<img src=x onerror=alert(1)> settledAt was added.',
          consumerImpact: '',
          suggestedTests: [],
          evidenceStatus: 'INSUFFICIENT',
          generatedBy: 'MODEL',
          createdAt: '2026-12-20T10:00:00Z',
          citations: [{ kind: 'FINDING', id: 'fp2', ruleId: 'CG-RES-011' }],
        },
      ],
    };
    mockApi(
      baseAnalysis,
      [finding({}), finding({ id: 'f2', ruleId: 'CG-RES-011', compatibility: 'NON_BREAKING', title: 'Response property added' })],
      [],
      explanations,
    );
    renderPage();

    expect(await screen.findByText('Clients must now send a payment reference.')).toBeInTheDocument();
    expect(screen.getByText('Payments migration guide › Payment references')).toBeInTheDocument();
    expect(screen.getByText('openapi.yaml line 70 /components/schemas/PaymentRequest @ def5678')).toBeInTheDocument();
    expect(screen.getByText('Cites sources')).toBeInTheDocument();
    expect(screen.getByText('Insufficient evidence')).toBeInTheDocument();
    expect(screen.getByText(/No indexed specification or policy text describes this element/)).toBeInTheDocument();
    // Model text is rendered as text, never as markup.
    expect(screen.getByText(/<img src=x onerror=alert\(1\)> settledAt was added\./)).toBeInTheDocument();
    expect(document.querySelector('img')).toBeNull();
    expect(screen.getByText(/1 of 2 explanations cite indexed sources/)).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Regenerate explanations' })).toBeInTheDocument();
  });

  it('reports a failed AI stage without hiding deterministic findings', async () => {
    mockApi(baseAnalysis, [finding({})], [], { ...noExplanations, aiStatus: 'FAILED', aiEnabled: true, attempts: 3 });
    renderPage();

    expect(await screen.findByText(/AI explanations could not be generated/)).toBeInTheDocument();
    expect(screen.getByText('Request property became required')).toBeInTheDocument();
    expect(screen.getByText(/Deterministic evidence only/)).toBeInTheDocument();
  });

  it('never presents a failed analysis as "no issues"', async () => {
    mockApi({ ...baseAnalysis, status: 'FAILED', summary: undefined, errorCode: 'ARTIFACT_INTEGRITY' }, []);
    renderPage();

    expect(await screen.findByRole('alert')).toHaveTextContent('Analysis failed');
    expect(screen.getByText('Failed')).toHaveClass('status-failed');
    expect(screen.queryByText('No contract changes detected')).not.toBeInTheDocument();
  });
});
