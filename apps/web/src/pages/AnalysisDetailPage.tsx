import { useQuery } from '@tanstack/react-query';
import { useState } from 'react';
import { Link, useParams } from 'react-router-dom';
import { api } from '../api/client';
import { COMPATIBILITY_ORDER, type Analysis, type Compatibility, type Explanation } from '../api/types';
import { FindingsList } from '../components/FindingsList';
import { CommitRef } from '../components/CommitRef';
import { ContractTests } from '../components/ContractTests';
import { ConsumerImpact } from '../components/ConsumerImpact';
import { ExplanationStatus } from '../components/Explanation';
import { hasRole, useAccess } from '../auth/AuthContext';
import { PullRequestChecks } from '../components/PullRequestChecks';
import { WorkflowPanel } from '../components/WorkflowPanel';
import { EmptyState, ErrorState, Loading } from '../components/States';
import { StatusBadge, compatibilityLabel } from '../components/StatusBadge';

const finished = (a?: Analysis) => a?.status === 'COMPLETED' || a?.status === 'PARTIALLY_COMPLETED';

export function AnalysisDetailPage() {
  const { analysisId = '' } = useParams();
  const [filter, setFilter] = useState<Compatibility[]>([]);

  const analysis = useQuery({
    queryKey: ['analysis', analysisId],
    queryFn: ({ signal }) => api.getAnalysis(analysisId, signal),
    refetchInterval: (q) => (q.state.data && !finished(q.state.data) && q.state.data.status !== 'FAILED' ? 2000 : false),
  });

  const findings = useQuery({
    queryKey: ['findings', analysisId, filter],
    queryFn: ({ signal }) => api.listFindings(analysisId, filter, 0, signal),
    enabled: finished(analysis.data),
  });

  const explanations = useQuery({
    queryKey: ['explanations', analysisId],
    queryFn: ({ signal }) => api.getExplanations(analysisId, signal),
    enabled: finished(analysis.data),
    refetchInterval: (q) => (q.state.data?.aiStatus === 'PENDING' || q.state.data?.aiStatus === 'RUNNING' ? 3000 : false),
  });
  const { role, devMode } = useAccess();
  const byFinding = new Map<string, Explanation>((explanations.data?.explanations ?? []).map((e) => [e.findingId, e]));

  const toggle = (c: Compatibility) =>
    setFilter((current) => (current.includes(c) ? current.filter((x) => x !== c) : [...current, c]));

  if (analysis.isPending) return <main><Loading label="Loading analysis" /></main>;
  if (analysis.isError) return <main><ErrorState error={analysis.error} onRetry={() => analysis.refetch()} /></main>;

  const a = analysis.data;
  return (
    <main>
      <p>
        <Link to="/">← All analyses</Link>
      </p>
      <div className="page-head">
        <h1>
          {a.pullRequestNumber ? `PR #${a.pullRequestNumber}: ` : ''}
          <CommitRef sha={a.baseCommit} fallback="base" /> → <CommitRef sha={a.headCommit} fallback="head" />
        </h1>
        <StatusBadge status={a.status} />
      </div>
      <p className="muted small">
        Rule set {a.ruleSetVersion} · Policy {a.policyVersion} · AI {a.aiStatus.toLowerCase().replace('_', ' ')} ·
        Tests {a.testStatus.toLowerCase().replace('_', ' ')}
      </p>

      {a.status === 'FAILED' && (
        <div className="banner banner-error" role="alert">
          <strong>Analysis failed — results are not available.</strong> This is not a “no issues” result.
          {a.errorCode && (
            <>
              {' '}
              Error <code>{a.errorCode}</code>
              {a.errorMessage ? `: ${a.errorMessage}` : ''}
            </>
          )}
        </div>
      )}
      {a.status === 'PARTIALLY_COMPLETED' && (
        <div className="banner banner-warn" role="status">
          Deterministic findings are complete, but an optional stage did not finish.
        </div>
      )}
      {(a.status === 'QUEUED' || a.status === 'RUNNING') && (
        <div className="banner" role="status" aria-live="polite">
          Analysis is {a.status.toLowerCase()}… this page updates automatically.
        </div>
      )}

      <PullRequestChecks analysisId={a.analysisId} />

      {a.summary && (
        <div className="summary" role="group" aria-label="Filter findings by compatibility">
          {COMPATIBILITY_ORDER.map((c) => {
            const count = countFor(a, c);
            return (
              <button
                key={c}
                type="button"
                className={`chip compat-${c.toLowerCase()}`}
                aria-pressed={filter.includes(c)}
                onClick={() => toggle(c)}
                disabled={count === 0}
              >
                <span className="chip-count">{count}</span> {compatibilityLabel(c)}
              </button>
            );
          })}
        </div>
      )}

      {finished(a) && <ConsumerImpact analysisId={a.analysisId} />}

      {finished(a) && explanations.isSuccess && (
        <ExplanationStatus analysisId={a.analysisId} data={explanations.data} canRequest={hasRole(role, 'MEMBER')} />
      )}

      {a.status === 'COMPLETED' && (
        <WorkflowPanel
          analysisId={a.analysisId}
          hasPullRequest={a.pullRequestNumber != null}
          canRun={hasRole(role, 'MEMBER')}
        />
      )}

      {a.status === 'COMPLETED' && (
        <ContractTests
          analysisId={a.analysisId}
          repositoryId={a.repositoryId}
          canRun={hasRole(role, 'MEMBER')}
          canManageTargets={devMode || hasRole(role, 'ADMIN')}
        />
      )}

      {finished(a) && <h2>Findings</h2>}
      {finished(a) && findings.isPending && <Loading label="Loading findings" />}
      {findings.isError && <ErrorState error={findings.error} onRetry={() => findings.refetch()} />}
      {findings.isSuccess && findings.data.items.length === 0 && (
        <EmptyState title={filter.length ? 'No findings match this filter' : 'No contract changes detected'}>
          {!filter.length && <p>The base and head contracts are semantically identical.</p>}
        </EmptyState>
      )}
      {findings.isSuccess && findings.data.items.length > 0 && <FindingsList findings={findings.data.items} explanations={byFinding} />}
      {findings.isSuccess && findings.data.totalItems > findings.data.items.length && (
        <p className="muted">
          Showing {findings.data.items.length} of {findings.data.totalItems} findings.
        </p>
      )}
    </main>
  );
}

function countFor(a: Analysis, c: Compatibility): number {
  const s = a.summary!;
  switch (c) {
    case 'BREAKING':
      return s.breaking;
    case 'POTENTIALLY_BREAKING':
      return s.potentiallyBreaking;
    case 'NON_BREAKING':
      return s.nonBreaking;
    case 'INFORMATIONAL':
      return s.informational;
    case 'UNKNOWN':
      return s.unknown;
  }
}
