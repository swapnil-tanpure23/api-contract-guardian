import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import type { TestRun, TestRunDetail, TestSuite, TestTarget } from '../api/types';
import { ContractTests } from '../components/ContractTests';

const suite: TestSuite = {
  id: 's1',
  analysisId: 'a1',
  contentSha256: 'c'.repeat(64),
  testCount: 1,
  createdBy: 'octo',
  createdAt: '2026-12-24T10:00:00Z',
  content: {
    tests: [
      {
        id: 'T1',
        name: "An existing client's request still works",
        kind: 'POSITIVE',
        operation: 'GET /payments/{paymentId}',
        findings: ['f1'],
        mutating: false,
        request: {
          method: 'GET',
          path: '/payments/{paymentId}',
          parameters: [{ in: 'path', name: 'paymentId', values: ['contract-test'], synthetic: true }],
          sendCredentials: true,
        },
        expect: { statuses: ['200'], bodies: {} },
      },
    ],
    notCovered: [{ operation: 'PUT /x', reason: 'The request body is not JSON' }],
  },
};
const target: TestTarget = {
  id: 't1',
  repositoryId: 'r1',
  name: 'staging',
  baseUrl: 'https://staging.example.com',
  allowMutations: false,
  parameterValues: {},
};
const run: TestRun = {
  id: 'run1',
  analysisId: 'a1',
  testSuiteId: 's1',
  targetName: 'staging',
  baseUrl: target.baseUrl,
  status: 'FAILED',
  requestedBy: 'octo',
  isolation: 'none',
  totalTests: 1,
  passedTests: 0,
  failedTests: 1,
  erroredTests: 0,
  skippedTests: 0,
  createdAt: '2026-12-24T10:00:00Z',
};
const detail: TestRunDetail = {
  run,
  results: [
    {
      testId: 'T1',
      requestLine: 'GET /payments/p1',
      status: 'FAILED',
      httpStatus: 404,
      bodyExcerpt: '<img src=x onerror=alert(1)>',
      assertions: [{ name: 'status', outcome: 'FAILED', detail: 'expected 200, received 404' }],
    },
  ],
  failureGroups: [
    { category: 'OPERATION_MISSING', title: 'Not found', likelyCause: 'Removed.', predicted: false, tests: ['T1'], findings: [] },
  ],
};

function show(over: { suites?: TestSuite[]; targets?: TestTarget[]; runs?: TestRun[]; admin?: boolean; canRun?: boolean } = {}) {
  const fetchMock = vi.fn(async (url: string, init?: RequestInit) => {
    const body: unknown =
      init?.method === 'POST'
        ? {}
        : url.includes('/test-plans')
          ? (over.suites ?? [suite])
          : url.includes('/test-targets')
            ? (over.targets ?? [target])
            : url.includes('/test-runs/')
              ? detail
              : { enabled: true, runs: over.runs ?? [] };
    return new Response(JSON.stringify(body), { status: 200, headers: { 'Content-Type': 'application/json' } });
  });
  vi.stubGlobal('fetch', fetchMock);
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  render(
    <QueryClientProvider client={client}>
      <ContractTests analysisId="a1" repositoryId="r1" canRun={over.canRun ?? true} canManageTargets={over.admin ?? false} />
    </QueryClientProvider>,
  );
  return () =>
    fetchMock.mock.calls
      .filter(([, init]) => init?.method === 'POST')
      .map(([url, init]) => ({ url, body: init?.body ? (JSON.parse(init.body as string) as unknown) : undefined }));
}

describe('ContractTests', () => {
  afterEach(() => vi.unstubAllGlobals());

  it('runs exactly the tests on screen and says what it will not send', async () => {
    const posts = show();
    const button = await screen.findByRole('button', { name: 'Run tests' });
    expect(screen.getByText(/Tests that change data are skipped/)).toBeInTheDocument();
    expect(screen.getByText(/The request body is not JSON/)).toBeInTheDocument();
    fireEvent.click(button);
    await waitFor(() => expect(posts()).toHaveLength(1));
    expect(posts()[0]).toEqual({
      url: '/api/v1/test-runs',
      body: { testPlanId: 's1', targetId: 't1', contentSha256: suite.contentSha256 },
    });
  });

  it('shows failures as text, their likely cause and a missing isolation', async () => {
    show({ runs: [run] });
    expect(await screen.findByText('No matching finding')).toBeInTheDocument();
    expect(screen.getByText(/1 failed/)).toBeInTheDocument();
    expect(screen.getByText(/without container isolation/)).toBeInTheDocument();
    expect(screen.getByText('<img src=x onerror=alert(1)>')).toBeInTheDocument();
    expect(document.querySelector('img')).toBeNull();
  });

  it('never presents a run without a verdict as passed', async () => {
    show({ runs: [{ ...run, status: 'INCONCLUSIVE', failedTests: 0, skippedTests: 1 }] });
    expect(await screen.findByText('Nothing was tested')).toBeInTheDocument();
    expect(screen.queryByText('Passed')).not.toBeInTheDocument();
  });

  it('lets an admin add a target with values for the path parameters', async () => {
    const posts = show({ targets: [], admin: true });
    fireEvent.change(await screen.findByLabelText('Name'), { target: { value: 'staging' } });
    fireEvent.change(screen.getByLabelText(/Base URL/), { target: { value: 'https://staging.example.com' } });
    fireEvent.change(screen.getByLabelText(/Existing value for paymentId/), { target: { value: 'p1' } });
    fireEvent.click(screen.getByRole('button', { name: 'Add target' }));
    await waitFor(() => expect(posts()).toHaveLength(1));
    expect(posts()[0]!.body).toEqual({
      name: 'staging',
      baseUrl: 'https://staging.example.com',
      allowMutations: false,
      parameterValues: { paymentId: 'p1' },
    });
  });

  it('offers viewers no actions', async () => {
    show({ suites: [], canRun: false });
    expect(await screen.findByText('No tests have been generated yet.')).toBeInTheDocument();
    expect(screen.queryByRole('button')).not.toBeInTheDocument();
  });
});
