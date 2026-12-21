import { useQuery } from '@tanstack/react-query';
import { useState } from 'react';
import { Link } from 'react-router-dom';
import { api } from '../api/client';
import type { Analysis } from '../api/types';
import { EmptyState, ErrorState, Loading } from '../components/States';
import { CommitRef } from '../components/CommitRef';
import { StatusBadge } from '../components/StatusBadge';

const isPending = (a: Analysis) => a.status === 'QUEUED' || a.status === 'RUNNING';

export function AnalysesPage() {
  const [page, setPage] = useState(0);
  const query = useQuery({
    queryKey: ['analyses', page],
    queryFn: ({ signal }) => api.listAnalyses(page, signal),
    // Refresh only while something is still running (SSE replaces this in a later phase).
    refetchInterval: (q) => (q.state.data?.items.some(isPending) ? 3000 : false),
  });

  return (
    <main>
      <div className="page-head">
        <h1>Analyses</h1>
        <p className="muted">Contract compatibility checks, newest first.</p>
      </div>

      {query.isPending && <Loading label="Loading analyses" />}
      {query.isError && <ErrorState error={query.error} onRetry={() => query.refetch()} />}
      {query.isSuccess && query.data.items.length === 0 && (
        <EmptyState title="No analyses yet">
          <p>
            Run <code>python scripts/demo_analysis.py</code> to register a sample repository and analyze a breaking change.
          </p>
        </EmptyState>
      )}
      {query.isSuccess && query.data.items.length > 0 && (
        <>
          <div className="table-wrap">
            <table>
              <thead>
                <tr>
                  <th scope="col">Status</th>
                  <th scope="col">Change</th>
                  <th scope="col" className="num">Breaking</th>
                  <th scope="col" className="num">Potentially</th>
                  <th scope="col" className="num">Non-breaking</th>
                  <th scope="col">Created</th>
                </tr>
              </thead>
              <tbody>
                {query.data.items.map((a) => (
                  <tr key={a.analysisId}>
                    <td>
                      <StatusBadge status={a.status} />
                    </td>
                    <td>
                      <Link to={`/analyses/${a.analysisId}`}>
                        {a.pullRequestNumber ? `PR #${a.pullRequestNumber} · ` : ''}
                        <CommitRef sha={a.baseCommit} fallback="base" /> → <CommitRef sha={a.headCommit} fallback="head" />
                      </Link>
                    </td>
                    <td className="num">{a.summary?.breaking ?? '—'}</td>
                    <td className="num">{a.summary?.potentiallyBreaking ?? '—'}</td>
                    <td className="num">{a.summary?.nonBreaking ?? '—'}</td>
                    <td>
                      <time dateTime={a.createdAt}>{new Date(a.createdAt).toLocaleString()}</time>
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
          {query.data.totalPages > 1 && (
            <nav className="pager" aria-label="Pagination">
              <button type="button" disabled={page === 0} onClick={() => setPage((p) => p - 1)}>
                Previous page
              </button>
              <span>
                Page {page + 1} of {query.data.totalPages}
              </span>
              <button type="button" disabled={page + 1 >= query.data.totalPages} onClick={() => setPage((p) => p + 1)}>
                Next page
              </button>
            </nav>
          )}
        </>
      )}
    </main>
  );
}
