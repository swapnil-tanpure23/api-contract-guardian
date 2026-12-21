import { keepPreviousData, useQuery } from '@tanstack/react-query';
import { useState } from 'react';
import { api } from '../api/client';
import { EmptyState, ErrorState, Loading } from '../components/States';

/** The organization's append-only audit log (admins only; the API enforces it). */
export function AuditPage() {
  const [page, setPage] = useState(0);
  const events = useQuery({
    queryKey: ['audit', page],
    queryFn: ({ signal }) => api.listAuditEvents(page, signal),
    placeholderData: keepPreviousData,
  });
  return (
    <main>
      <h1>Audit log</h1>
      <p className="muted">Sensitive actions in this organization, newest first. Entries cannot be changed or deleted.</p>
      {events.isPending && <Loading label="Loading audit log" />}
      {events.isError && <ErrorState error={events.error} onRetry={() => void events.refetch()} />}
      {events.isSuccess && events.data.items.length === 0 && <EmptyState title="Nothing recorded yet" />}
      {events.isSuccess && events.data.items.length > 0 && (
        <>
          <div className="table-wrap">
            <table>
              <thead>
                <tr>
                  <th scope="col">When</th>
                  <th scope="col">Who</th>
                  <th scope="col">Action</th>
                  <th scope="col">Outcome</th>
                  <th scope="col">Target</th>
                </tr>
              </thead>
              <tbody>
                {events.data.items.map((e) => (
                  <tr key={e.id}>
                    <td>
                      <time dateTime={e.createdAt}>{new Date(e.createdAt).toLocaleString()}</time>
                    </td>
                    <td>{e.actorLabel}</td>
                    <td>
                      <code>{e.action}</code>
                    </td>
                    <td>
                      <span className={`badge ${e.outcome === 'SUCCESS' ? '' : 'compat-breaking'}`}>
                        {e.outcome.toLowerCase()}
                      </span>
                    </td>
                    <td className="muted small">
                      {e.targetType} {e.targetId}
                      {typeof e.details.repository === 'string' && <> · {e.details.repository}</>}
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
          <nav className="pager" aria-label="Audit log pages">
            <button type="button" disabled={page === 0} onClick={() => setPage((p) => p - 1)}>
              Newer
            </button>
            <span className="muted small">
              Page {page + 1} of {Math.max(1, events.data.totalPages)}
            </span>
            <button type="button" disabled={page + 1 >= events.data.totalPages} onClick={() => setPage((p) => p + 1)}>
              Older
            </button>
          </nav>
        </>
      )}
    </main>
  );
}
