import type {
  Analysis,
  AuditEvent,
  Compatibility,
  Consumer,
  Dependency,
  DependencyScope,
  Impact,
  SpecImport,
  Specification,
  Finding,
  Member,
  Membership,
  Page,
  Problem,
  PullRequestCheck,
  Repository,
  Role,
  Session,
  AiStatus,
  Explanations,
  KnowledgeDocument,
  KnowledgeDocumentKind,
  Approval,
  ToolCall,
  TestRun,
  TestRunDetail,
  TestSuite,
  TestTarget,
  WorkflowRun,
} from './types';

/**
 * LOCAL DEVELOPMENT STUB: without sign-in, the backend's `local` profile trusts this header as
 * the tenant. Ignored by the backend for signed-in users, whose organization header is checked
 * against their memberships. No secret is stored in the browser: the session is an httpOnly cookie.
 */
export const DEV_ORGANIZATION_ID = import.meta.env.VITE_DEV_ORGANIZATION_ID as string | undefined;

let organizationId: string | undefined = DEV_ORGANIZATION_ID;

/** The organization every request acts for (sent as X-Organization-Id). */
export function setOrganization(id: string | undefined) {
  organizationId = id ?? DEV_ORGANIZATION_ID;
}

export class ApiError extends Error {
  readonly problem: Problem;

  constructor(problem: Problem) {
    super(problem.detail ?? problem.title ?? `Request failed with status ${problem.status}`);
    this.problem = problem;
  }
}

/** The CSRF token the backend sets as a readable cookie; echoed on changes (double submit). */
function csrfToken(): string | undefined {
  const match = document.cookie.split('; ').find((c) => c.startsWith('XSRF-TOKEN='));
  return match ? decodeURIComponent(match.slice('XSRF-TOKEN='.length)) : undefined;
}

type Method = 'GET' | 'POST' | 'PATCH' | 'DELETE';

async function call<T>(method: Method, path: string, body?: unknown, signal?: AbortSignal): Promise<T> {
  const headers: Record<string, string> = { Accept: 'application/json' };
  if (organizationId) {
    headers['X-Organization-Id'] = organizationId;
  }
  if (body !== undefined) {
    headers['Content-Type'] = 'application/json';
  }
  if (method !== 'GET') {
    const token = csrfToken();
    if (token) headers['X-XSRF-TOKEN'] = token;
  }
  let response: Response;
  try {
    response = await fetch(path, {
      method,
      headers,
      signal,
      credentials: 'same-origin',
      body: body === undefined ? undefined : JSON.stringify(body),
    });
  } catch (cause) {
    if (cause instanceof DOMException && cause.name === 'AbortError') throw cause;
    throw new ApiError({ status: 0, title: 'Network error', detail: 'The API server could not be reached.' });
  }
  if (!response.ok) {
    let problem: Problem = { status: response.status };
    try {
      problem = { ...problem, ...((await response.json()) as Problem) };
    } catch {
      // non-JSON error body; keep the status only
    }
    throw new ApiError(problem);
  }
  if (response.status === 204) return undefined as T;
  const text = await response.text();
  return (text ? JSON.parse(text) : undefined) as T;
}

const request = <T,>(path: string, signal?: AbortSignal) => call<T>('GET', path, undefined, signal);

export const api = {
  listAnalyses: (page: number, signal?: AbortSignal) =>
    request<Page<Analysis>>(`/api/v1/analyses?page=${page}&size=20`, signal),

  getAnalysis: (id: string, signal?: AbortSignal) =>
    request<Analysis>(`/api/v1/analyses/${encodeURIComponent(id)}`, signal),

  listFindings: (id: string, compatibility: Compatibility[], page: number, signal?: AbortSignal) => {
    const params = new URLSearchParams({ page: String(page), size: '100' });
    compatibility.forEach((c) => params.append('compatibility', c));
    return request<Page<Finding>>(`/api/v1/analyses/${encodeURIComponent(id)}/findings?${params}`, signal);
  },

  listChecks: (analysisId: string, signal?: AbortSignal) =>
    request<Page<PullRequestCheck>>(
      `/api/v1/integrations/github/checks?analysisId=${encodeURIComponent(analysisId)}&size=20`,
      signal,
    ),

  listRepositories: (signal?: AbortSignal) => request<Page<Repository>>('/api/v1/repositories?size=200', signal),

  session: (signal?: AbortSignal) => request<Session>('/api/v1/auth/session', signal),
  signOut: () => call<void>('POST', '/api/v1/auth/logout'),
  createOrganization: (name: string) => call<Membership & { id: string }>('POST', '/api/v1/organizations', { name }),

  listMembers: (signal?: AbortSignal) => request<Member[]>('/api/v1/members', signal),
  addMember: (login: string, role: Role) => call<Member>('POST', '/api/v1/members', { login, role }),
  changeRole: (userId: string, role: Role) =>
    call<Member>('PATCH', `/api/v1/members/${encodeURIComponent(userId)}`, { role }),
  removeMember: (userId: string) => call<void>('DELETE', `/api/v1/members/${encodeURIComponent(userId)}`),

  getImpact: (analysisId: string, signal?: AbortSignal) =>
    request<Impact>(`/api/v1/analyses/${encodeURIComponent(analysisId)}/impact`, signal),

  listSpecifications: (repositoryId: string, signal?: AbortSignal) =>
    request<Specification[]>(`/api/v1/repositories/${encodeURIComponent(repositoryId)}/specifications`, signal),
  listDependents: (specificationId: string, signal?: AbortSignal) =>
    request<Dependency[]>(`/api/v1/specifications/${encodeURIComponent(specificationId)}/dependents`, signal),

  listConsumers: (signal?: AbortSignal) => request<Consumer[]>('/api/v1/consumers', signal),
  getConsumer: (id: string, signal?: AbortSignal) =>
    request<Consumer>(`/api/v1/consumers/${encodeURIComponent(id)}`, signal),
  createConsumer: (body: { name: string; serviceIdentifier: string; repositoryId?: string; description?: string }) =>
    call<Consumer>('POST', '/api/v1/consumers', body),
  deleteConsumer: (id: string) => call<void>('DELETE', `/api/v1/consumers/${encodeURIComponent(id)}`),
  listConsumerDependencies: (id: string, signal?: AbortSignal) =>
    request<Dependency[]>(`/api/v1/consumers/${encodeURIComponent(id)}/dependencies`, signal),
  registerDependency: (
    consumerId: string,
    body: {
      providerSpecificationId: string;
      scope: DependencyScope;
      operation?: string;
      schema?: string;
      evidenceReference: string;
      revision?: string;
    },
  ) => call<Dependency>('POST', `/api/v1/consumers/${encodeURIComponent(consumerId)}/dependencies`, body),
  removeDependency: (consumerId: string, dependencyId: string) =>
    call<void>(
      'DELETE',
      `/api/v1/consumers/${encodeURIComponent(consumerId)}/dependencies/${encodeURIComponent(dependencyId)}`,
    ),
  importConsumerSpec: (consumerId: string, body: { providerSpecificationId: string; content: string; revision?: string }) =>
    call<SpecImport>('POST', `/api/v1/consumers/${encodeURIComponent(consumerId)}/spec-imports`, body),
  listSpecImports: (consumerId: string, signal?: AbortSignal) =>
    request<SpecImport[]>(`/api/v1/consumers/${encodeURIComponent(consumerId)}/spec-imports`, signal),

  getExplanations: (analysisId: string, signal?: AbortSignal) =>
    request<Explanations>(`/api/v1/analyses/${encodeURIComponent(analysisId)}/explanations`, signal),
  requestExplanations: (analysisId: string) =>
    call<{ aiStatus: AiStatus }>('POST', `/api/v1/analyses/${encodeURIComponent(analysisId)}/explanations`),

  listKnowledgeDocuments: (signal?: AbortSignal) =>
    request<KnowledgeDocument[]>('/api/v1/knowledge/documents', signal),
  createKnowledgeDocument: (body: {
    kind: KnowledgeDocumentKind;
    title: string;
    content: string;
    repositoryId?: string;
  }) => call<KnowledgeDocument>('POST', '/api/v1/knowledge/documents', body),
  deleteKnowledgeDocument: (id: string) =>
    call<void>('DELETE', `/api/v1/knowledge/documents/${encodeURIComponent(id)}`),
  reindexKnowledge: () =>
    call<{ deletedChunks: number; documents: number; documentChunks: number }>('POST', '/api/v1/knowledge/reindex'),

  listWorkflows: (analysisId: string, signal?: AbortSignal) =>
    request<{ enabled: boolean; runs: WorkflowRun[] }>(
      `/api/v1/analyses/${encodeURIComponent(analysisId)}/workflows`,
      signal,
    ),
  startWorkflow: (analysisId: string, publishComment: boolean) =>
    call<WorkflowRun>('POST', `/api/v1/analyses/${encodeURIComponent(analysisId)}/workflows`, {
      workflowType: 'CONTRACT_REVIEW',
      publishComment,
    }),
  cancelWorkflow: (runId: string) =>
    call<WorkflowRun>('POST', `/api/v1/workflows/${encodeURIComponent(runId)}/cancel`),
  listToolCalls: (runId: string, signal?: AbortSignal) =>
    request<ToolCall[]>(`/api/v1/workflows/${encodeURIComponent(runId)}/tool-calls`, signal),
  listApprovals: (signal?: AbortSignal) => request<Approval[]>('/api/v1/approvals', signal),
  decideApproval: (approval: Approval, decision: 'approve' | 'reject', note: string) =>
    call<Approval>('POST', `/api/v1/approvals/${encodeURIComponent(approval.id)}/${decision}`, {
      // Binds the decision to the text that was on screen.
      payloadSha256: approval.payloadSha256,
      ...(note.trim() ? { note: note.trim() } : {}),
    }),

  listTestSuites: (analysisId: string, signal?: AbortSignal) =>
    request<TestSuite[]>(`/api/v1/analyses/${encodeURIComponent(analysisId)}/test-plans`, signal),
  generateTests: (analysisId: string) =>
    call<TestSuite>('POST', `/api/v1/analyses/${encodeURIComponent(analysisId)}/test-plans`),
  exportPostman: (suiteId: string) => request<unknown>(`/api/v1/test-plans/${encodeURIComponent(suiteId)}/postman`),
  listTestTargets: (repositoryId: string, signal?: AbortSignal) =>
    request<TestTarget[]>(`/api/v1/repositories/${encodeURIComponent(repositoryId)}/test-targets`, signal),
  createTestTarget: (
    repositoryId: string,
    body: { name: string; baseUrl: string; allowMutations: boolean; parameterValues: Record<string, string> },
  ) => call<TestTarget>('POST', `/api/v1/repositories/${encodeURIComponent(repositoryId)}/test-targets`, body),
  deleteTestTarget: (id: string) => call<void>('DELETE', `/api/v1/test-targets/${encodeURIComponent(id)}`),
  listTestRuns: (analysisId: string, signal?: AbortSignal) =>
    request<{ enabled: boolean; runs: TestRun[] }>(
      `/api/v1/analyses/${encodeURIComponent(analysisId)}/test-runs`,
      signal,
    ),
  startTestRun: (suite: TestSuite, targetId: string) =>
    call<TestRun>('POST', '/api/v1/test-runs', {
      testPlanId: suite.id,
      targetId,
      // Binds the run to the tests that were on screen.
      contentSha256: suite.contentSha256,
    }),
  getTestRun: (id: string, signal?: AbortSignal) =>
    request<TestRunDetail>(`/api/v1/test-runs/${encodeURIComponent(id)}`, signal),
  cancelTestRun: (id: string) => call<TestRun>('POST', `/api/v1/test-runs/${encodeURIComponent(id)}/cancel`),

  listAuditEvents: (page: number, signal?: AbortSignal) =>
    request<Page<AuditEvent>>(`/api/v1/audit-events?page=${page}&size=50`, signal),
};
