import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { render, screen } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { afterEach, describe, expect, it, vi } from 'vitest';
import type { Analysis, Finding, Page } from '../api/types';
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
  ruleSetVersion: '2026.12.0',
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
  evidence: { clientImpact: 'Existing requests that omit this property will fail.', remediation: 'Keep it optional.' },
  aiContributed: false,
  ...over,
});

function mockApi(analysis: Analysis, findings: Finding[]) {
  vi.stubGlobal(
    'fetch',
    vi.fn(async (url: string) => {
      const body: unknown = url.includes('/findings')
        ? ({ items: findings, page: 0, size: 100, totalItems: findings.length, totalPages: 1 } satisfies Page<Finding>)
        : analysis;
      return new Response(JSON.stringify(body), { status: 200, headers: { 'Content-Type': 'application/json' } });
    }),
  );
}

function renderPage() {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  render(
    <QueryClientProvider client={client}>
      <MemoryRouter initialEntries={['/analyses/a1']}>
        <Routes>
          <Route path="/analyses/:analysisId" element={<AnalysisDetailPage />} />
        </Routes>
      </MemoryRouter>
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
  });

  it('never presents a failed analysis as "no issues"', async () => {
    mockApi({ ...baseAnalysis, status: 'FAILED', summary: undefined, errorCode: 'ARTIFACT_INTEGRITY' }, []);
    renderPage();

    expect(await screen.findByRole('alert')).toHaveTextContent('Analysis failed');
    expect(screen.getByText('Failed')).toHaveClass('status-failed');
    expect(screen.queryByText('No contract changes detected')).not.toBeInTheDocument();
  });
});
