import type { Analysis, Compatibility, Finding, Page, Problem, PullRequestCheck, Repository } from './types';

/**
 * LOCAL DEVELOPMENT STUB: the backend's `local` profile trusts this header as the tenant.
 * Replace with real authentication (session cookie / OIDC) before any shared deployment.
 * No secret is stored in the browser.
 */
const DEV_ORGANIZATION_ID = import.meta.env.VITE_DEV_ORGANIZATION_ID as string | undefined;

export class ApiError extends Error {
  readonly problem: Problem;

  constructor(problem: Problem) {
    super(problem.detail ?? problem.title ?? `Request failed with status ${problem.status}`);
    this.problem = problem;
  }
}

async function request<T>(path: string, signal?: AbortSignal): Promise<T> {
  const headers: Record<string, string> = { Accept: 'application/json' };
  if (DEV_ORGANIZATION_ID) {
    headers['X-Organization-Id'] = DEV_ORGANIZATION_ID;
  }
  let response: Response;
  try {
    response = await fetch(path, { headers, signal });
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
  return (await response.json()) as T;
}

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
};
