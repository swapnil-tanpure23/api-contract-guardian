import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import type { ReactNode } from 'react';
import { MemoryRouter } from 'react-router-dom';
import { afterEach, describe, expect, it, vi } from 'vitest';
import type { Approval, Role, WorkflowRun } from '../api/types';
import { AuthContext, type Access } from '../auth/AuthContext';
import { WorkflowPanel } from '../components/WorkflowPanel';
import { ApprovalsPage } from '../pages/ApprovalsPage';

const run = (over: Partial<WorkflowRun>): WorkflowRun => ({
  id: 'w1',
  analysisId: 'a1',
  workflowType: 'CONTRACT_REVIEW',
  status: 'COMPLETED',
  publishComment: true,
  requestedBy: 'octo',
  attempts: 1,
  createdAt: '2026-12-24T10:00:00Z',
  ...over,
});

const approval: Approval = {
  id: 'p1',
  workflowRunId: 'w1',
  analysisId: 'a1',
  action: 'POST_PR_COMMENT',
  scope: { repository: 'acme/payments', pullRequestNumber: 42, headSha: 'abcdef1234567890' },
  payload: '**Breaking:** <img src=x onerror=alert(1)>',
  payloadSha256: 'f'.repeat(64),
  status: 'PENDING',
  requestedAt: '2026-12-24T10:00:00Z',
};

function mockFetch(get: unknown, post: () => Response = () => json({})) {
  const fetchMock = vi.fn(async (_url: string, init?: RequestInit) => (init?.method === 'POST' ? post() : json(get)));
  vi.stubGlobal('fetch', fetchMock);
  return () => fetchMock.mock.calls.filter(([, init]) => init?.method === 'POST');
}

const json = (body: unknown, status = 200) =>
  new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json' } });

function show(node: ReactNode, role: Role = 'ADMIN') {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  const access = { role, devMode: false, session: {}, selectOrganization: () => {} } as unknown as Access;
  return render(
    <QueryClientProvider client={client}>
      <AuthContext.Provider value={access}>
        <MemoryRouter>{node}</MemoryRouter>
      </AuthContext.Provider>
    </QueryClientProvider>,
  );
}

afterEach(() => vi.unstubAllGlobals());

describe('WorkflowPanel', () => {
  it('starts a review and asks to draft a comment only when ticked', async () => {
    const posts = mockFetch({ enabled: true, runs: [] }, () => json(run({ status: 'QUEUED' }), 202));
    show(<WorkflowPanel analysisId="a1" hasPullRequest canRun />);
    fireEvent.click(await screen.findByRole('checkbox', { name: /Draft a pull request comment/ }));
    fireEvent.click(screen.getByRole('button', { name: 'Start review' }));
    await waitFor(() => expect(posts()).toHaveLength(1));
    expect(JSON.parse(posts()[0]![1]!.body as string)).toEqual({ workflowType: 'CONTRACT_REVIEW', publishComment: true });
  });

  it('links to the approval while waiting and says no test was run', async () => {
    const scenario = {
      id: 'S1', title: 'Old requests still succeed', kind: 'REGRESSION', priority: 'HIGH' as const, findings: ['f'],
      steps: ['Send it'], expected: 'Accepted', status: 'PLANNED' as const, source: 'BASELINE' as const,
    };
    mockFetch({
      enabled: true,
      runs: [run({ status: 'AWAITING_APPROVAL', result: { testPlan: { scenarios: [scenario] } } })],
    });
    show(<WorkflowPanel analysisId="a1" hasPullRequest canRun />);
    expect(await screen.findByRole('link', { name: 'Review the comment' })).toHaveAttribute('href', '/approvals');
    expect(screen.getByText('Test plan: 1 planned, none run')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Cancel review' })).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /Start|again/ })).not.toBeInTheDocument();
  });

  it('is hidden when workflows are disabled and never ran', async () => {
    mockFetch({ enabled: false, runs: [] });
    const { container } = show(<WorkflowPanel analysisId="a1" hasPullRequest canRun />);
    await waitFor(() => expect(fetch).toHaveBeenCalled());
    expect(container).toBeEmptyDOMElement();
  });
});

describe('ApprovalsPage', () => {
  it('shows the exact text inert and binds the decision to its hash', async () => {
    const posts = mockFetch([approval], () => json({ ...approval, status: 'APPROVED' }));
    const { container } = show(<ApprovalsPage />);
    expect(await screen.findByText(approval.payload)).toBeInTheDocument();
    expect(container.querySelector('img')).toBeNull();
    fireEvent.click(screen.getByRole('button', { name: 'Approve and post' }));
    await waitFor(() => expect(posts()).toHaveLength(1));
    expect(posts()[0]![0]).toBe('/api/v1/approvals/p1/approve');
    expect(JSON.parse(posts()[0]![1]!.body as string)).toEqual({ payloadSha256: approval.payloadSha256 });
  });

  it('gives non-admins no decision buttons', async () => {
    mockFetch([approval]);
    show(<ApprovalsPage />, 'MEMBER');
    expect(await screen.findByText('An organization admin has to decide this.')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Approve and post' })).not.toBeInTheDocument();
  });

  it('reports a decision that was not saved', async () => {
    mockFetch([approval], () => json({ status: 409, detail: 'This request has already been decided' }, 409));
    show(<ApprovalsPage />);
    fireEvent.click(await screen.findByRole('button', { name: 'Reject comment' }));
    expect(await screen.findByRole('alert')).toHaveTextContent('already been decided');
  });
});
