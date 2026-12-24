import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { Link } from 'react-router-dom';
import { api } from '../api/client';
import type { Approval, ApprovalStatus } from '../api/types';
import { hasRole, useAccess } from '../auth/AuthContext';
import { EmptyState, ErrorState, Loading } from '../components/States';

const STATUS_LABEL: Record<ApprovalStatus, string> = {
  PENDING: 'Waiting for a decision',
  APPROVED: 'Approved, not posted yet',
  REJECTED: 'Rejected',
  EXECUTING: 'Outcome unknown',
  EXECUTED: 'Posted',
  EXPIRED: 'Expired',
};

/** Actions an agent has asked for. Admins see the exact content and decide (ADR 0010). */
export function ApprovalsPage() {
  const { role, devMode } = useAccess();
  const approvals = useQuery({
    queryKey: ['approvals'],
    queryFn: ({ signal }) => api.listApprovals(signal),
    refetchInterval: (q) => (q.state.data?.some((a) => a.status === 'APPROVED') ? 3000 : 15_000),
  });
  const pending = approvals.data?.filter((a) => a.status === 'PENDING') ?? [];
  const decided = approvals.data?.filter((a) => a.status !== 'PENDING') ?? [];
  const canDecide = devMode || hasRole(role, 'ADMIN');
  return (
    <main>
      <h1>Approvals</h1>
      <p className="muted">
        Comments an agent wants to post on a pull request. The text below is posted exactly as shown, once, and only if
        you approve it.
      </p>
      {approvals.isPending && <Loading label="Loading approvals" />}
      {approvals.isError && <ErrorState error={approvals.error} onRetry={() => void approvals.refetch()} />}
      {approvals.isSuccess && pending.length === 0 && (
        <EmptyState title="Nothing is waiting for approval">
          <p>To draft a comment, open an analysis of a pull request and start an agent review.</p>
        </EmptyState>
      )}
      {pending.map((a) => (
        <ApprovalCard key={a.id} approval={a} canDecide={canDecide} />
      ))}
      {decided.length > 0 && <h2>Decided</h2>}
      {decided.map((a) => (
        <ApprovalCard key={a.id} approval={a} canDecide={false} />
      ))}
    </main>
  );
}

function ApprovalCard({ approval: a, canDecide }: { approval: Approval; canDecide: boolean }) {
  const queryClient = useQueryClient();
  const [note, setNote] = useState('');
  const decide = useMutation({
    mutationFn: (decision: 'approve' | 'reject') => api.decideApproval(a, decision, note),
    onSettled: () => queryClient.invalidateQueries({ queryKey: ['approvals'] }),
  });
  const target = `${a.scope.repository} PR #${a.scope.pullRequestNumber}`;
  const payload = (
    <pre className="payload" tabIndex={0} aria-label={`Comment for ${target}`}>
      {a.payload}
    </pre>
  );
  return (
    <article className="finding approval">
      <header className="finding-head">
        <h3>Comment on {target}</h3>
        <span className={`badge status-${a.status.toLowerCase()}`}>{STATUS_LABEL[a.status]}</span>
      </header>
      <p className="small muted">
        Requested {new Date(a.requestedAt).toLocaleString()} for commit <code>{a.scope.headSha.slice(0, 7)}</code>.{' '}
        <Link to={`/analyses/${a.analysisId}`}>Open the analysis</Link>
      </p>
      {a.status === 'PENDING' ? payload : (
        <details>
          <summary>Show the comment</summary>
          {payload}
        </details>
      )}
      {a.status === 'EXECUTING' && (
        <p role="alert">
          GitHub did not confirm the comment. Check the pull request: it will not be posted again automatically.
        </p>
      )}
      {a.decidedBy && a.decidedAt && (
        <p className="small">
          {a.status === 'REJECTED' ? 'Rejected' : 'Approved'} by {a.decidedBy} on{' '}
          {new Date(a.decidedAt).toLocaleString()}
          {a.decisionNote ? `: ${a.decisionNote}` : '.'}
        </p>
      )}
      {canDecide && (
        <>
          <label className="field">
            Note (optional)
            <input value={note} onChange={(e) => setNote(e.target.value)} maxLength={500} />
          </label>
          <div className="actions">
            <button type="button" className="primary" onClick={() => decide.mutate('approve')} disabled={decide.isPending}>
              Approve and post
            </button>
            <button type="button" onClick={() => decide.mutate('reject')} disabled={decide.isPending}>
              Reject comment
            </button>
          </div>
        </>
      )}
      {!canDecide && a.status === 'PENDING' && <p className="small muted">An organization admin has to decide this.</p>}
      {decide.isError && <p role="alert">The decision was not saved: {decide.error.message}</p>}
    </article>
  );
}
