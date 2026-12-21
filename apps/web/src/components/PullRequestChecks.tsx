import { useQuery } from '@tanstack/react-query';
import { api } from '../api/client';
import type { CheckConclusion, PullRequestCheck } from '../api/types';

const CONCLUSION: Record<CheckConclusion, { label: string; className: string }> = {
  failure: { label: 'Failing', className: 'compat-breaking' },
  neutral: { label: 'Needs review', className: 'compat-potentially_breaking' },
  success: { label: 'Passing', className: 'status-completed' },
};

/**
 * The GitHub check(s) this analysis produced. Renders nothing for analyses that did not come
 * from a pull request. Publication problems are shown, never hidden.
 */
export function PullRequestChecks({ analysisId }: { analysisId: string }) {
  const checks = useQuery({
    queryKey: ['checks', analysisId],
    queryFn: ({ signal }) => api.listChecks(analysisId, signal),
    refetchInterval: (q) => (q.state.data?.items.some((c) => c.publication === 'PENDING') ? 3000 : false),
  });
  if (!checks.isSuccess || checks.data.items.length === 0) return null;

  return (
    <section className="checks" aria-label="Pull request checks">
      <h2 className="group-title">GitHub check</h2>
      <ul>
        {checks.data.items.map((c) => (
          <CheckRow key={c.id} check={c} />
        ))}
      </ul>
    </section>
  );
}

function CheckRow({ check }: { check: PullRequestCheck }) {
  const conclusion = check.conclusion ? CONCLUSION[check.conclusion] : undefined;
  return (
    <li className="check">
      {conclusion ? (
        <span className={`badge ${conclusion.className}`}>{conclusion.label}</span>
      ) : (
        <span className="badge">In progress</span>
      )}{' '}
      <span>{check.title ?? 'Waiting for analysis'}</span>{' '}
      <span className="muted small">
        PR #{check.pullRequestNumber} · <code>{check.headSha.slice(0, 7)}</code>
        {check.publication === 'PENDING' && ' · publishing to GitHub…'}
      </span>
      {check.publication === 'DEAD_LETTERED' && (
        <p className="banner banner-error" role="alert">
          Could not publish this check to GitHub (<code>{check.errorCode}</code>
          {check.errorMessage ? `: ${check.errorMessage}` : ''}). Fix the cause, then republish it via{' '}
          <code>POST /api/v1/integrations/github/checks/{check.id}/republish</code>.
        </p>
      )}
    </li>
  );
}
