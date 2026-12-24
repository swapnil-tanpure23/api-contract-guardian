import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { Link } from 'react-router-dom';
import { api } from '../api/client';
import type { TestScenario, WorkflowRun, WorkflowStatus } from '../api/types';

const STATUS_LABEL: Record<WorkflowStatus, string> = {
  QUEUED: 'Queued',
  RUNNING: 'Running',
  AWAITING_APPROVAL: 'Waiting for approval',
  COMPLETED: 'Completed',
  FAILED: 'Failed',
  CANCELLED: 'Cancelled',
};
const ACTIVE: WorkflowStatus[] = ['QUEUED', 'RUNNING', 'AWAITING_APPROVAL'];

/** Agent review of one analysis: start it, follow it, read its test plan and tool calls (ADR 0010). */
export function WorkflowPanel({
  analysisId,
  hasPullRequest,
  canRun,
}: {
  analysisId: string;
  hasPullRequest: boolean;
  canRun: boolean;
}) {
  const queryClient = useQueryClient();
  const [publish, setPublish] = useState(false);
  const key = ['workflows', analysisId];
  const workflows = useQuery({
    queryKey: key,
    queryFn: ({ signal }) => api.listWorkflows(analysisId, signal),
    refetchInterval: (q) => (q.state.data?.runs.some((r) => ACTIVE.includes(r.status)) ? 3000 : false),
  });
  const refresh = () => queryClient.invalidateQueries({ queryKey: key });
  const start = useMutation({
    mutationFn: () => api.startWorkflow(analysisId, publish && hasPullRequest),
    onSuccess: refresh,
  });
  const cancel = useMutation({ mutationFn: (id: string) => api.cancelWorkflow(id), onSuccess: refresh });

  if (workflows.isPending) return null;
  if (workflows.isError) {
    return (
      <p role="alert" className="small">
        Agent reviews could not be loaded: {workflows.error.message}{' '}
        <button type="button" onClick={() => void workflows.refetch()}>
          Try again
        </button>
      </p>
    );
  }
  const { enabled, runs } = workflows.data;
  if (!enabled && runs.length === 0) return null;
  const latest = runs[0] as WorkflowRun | undefined;
  const active = latest !== undefined && ACTIVE.includes(latest.status);

  return (
    <section className="workflow" aria-labelledby="workflow-title">
      <h2 id="workflow-title">Agent review</h2>
      <p className="muted small">
        Explains the findings and plans tests. It cannot change the result, and nothing is posted to GitHub without an
        admin’s approval.
      </p>
      {latest && <Run run={latest} />}
      <div className="actions">
        {canRun && enabled && !active && (
          <>
            <button type="button" className="primary" onClick={() => start.mutate()} disabled={start.isPending}>
              {start.isPending ? 'Starting…' : latest ? 'Run review again' : 'Start review'}
            </button>
            {hasPullRequest && (
              <label>
                <input type="checkbox" checked={publish} onChange={(e) => setPublish(e.target.checked)} />
                Draft a pull request comment for approval
              </label>
            )}
          </>
        )}
        {canRun && active && (
          <button type="button" onClick={() => cancel.mutate(latest.id)} disabled={cancel.isPending}>
            {cancel.isPending ? 'Cancelling…' : 'Cancel review'}
          </button>
        )}
      </div>
      {start.isError && <p role="alert">Could not start the review: {start.error.message}</p>}
      {cancel.isError && <p role="alert">Could not cancel the review: {cancel.error.message}</p>}
    </section>
  );
}

function Run({ run }: { run: WorkflowRun }) {
  const scenarios = run.result?.testPlan?.scenarios ?? [];
  return (
    <>
      <p role="status" aria-live="polite">
        <span className={`badge status-${run.status.toLowerCase()}`}>{STATUS_LABEL[run.status]}</span>{' '}
        <span className="muted small">
          started {new Date(run.createdAt).toLocaleString()} by {run.requestedBy}
          {run.attempts > 1 ? `, attempt ${run.attempts}` : ''}
          {run.model ? `, model ${run.model}` : ''}
        </span>
      </p>
      {run.status === 'AWAITING_APPROVAL' && (
        <p>
          A drafted comment is waiting for an admin. <Link to="/approvals">Review the comment</Link>
        </p>
      )}
      {run.status === 'FAILED' && (
        <p role="alert">
          The review stopped{run.errorCode ? <> with <code>{run.errorCode}</code></> : ''}. The findings below are not
          affected.
        </p>
      )}
      {run.result?.summary && run.status === 'COMPLETED' && <p>{run.result.summary}</p>}
      {scenarios.length > 0 && (
        <details>
          <summary>Test plan: {scenarios.length} planned, none run</summary>
          {scenarios.map((s) => (
            <Scenario key={s.id} scenario={s} />
          ))}
        </details>
      )}
      <ToolCalls runId={run.id} status={run.status} />
    </>
  );
}

function Scenario({ scenario: s }: { scenario: TestScenario }) {
  return (
    <details className="scenario">
      <summary>
        {s.title} <span className="muted small">{s.priority.toLowerCase()} priority</span>
      </summary>
      {s.operation && (
        <p>
          <code>{s.operation}</code>
        </p>
      )}
      <ol>
        {s.steps.map((step, i) => (
          <li key={i}>{step}</li>
        ))}
      </ol>
      <p>Expected: {s.expected}</p>
      <p className="muted small">
        {s.source === 'AGENT' ? 'Proposed by the AI model' : 'Derived from the compatibility rule'}; covers{' '}
        {s.findings.length} finding{s.findings.length === 1 ? '' : 's'}.
      </p>
    </details>
  );
}

function ToolCalls({ runId, status }: { runId: string; status: WorkflowStatus }) {
  const [open, setOpen] = useState(false);
  const calls = useQuery({
    queryKey: ['tool-calls', runId, status],
    queryFn: ({ signal }) => api.listToolCalls(runId, signal),
    enabled: open,
  });
  return (
    <details onToggle={(e) => setOpen(e.currentTarget.open)}>
      <summary>Tool calls</summary>
      {calls.isError && <p role="alert">Tool calls could not be loaded: {calls.error.message}</p>}
      {calls.isSuccess && calls.data.length === 0 && <p className="muted">No tool was called.</p>}
      {calls.isSuccess && calls.data.length > 0 && (
        <div className="table-wrap">
          <table>
            <thead>
              <tr>
                <th scope="col">Tool</th>
                <th scope="col">Result</th>
                <th scope="col">Approval</th>
                <th scope="col" className="num">
                  Duration
                </th>
              </tr>
            </thead>
            <tbody>
              {calls.data.map((c) => (
                <tr key={c.id}>
                  <td>
                    <code>{c.toolName}</code>
                  </td>
                  <td>
                    {c.status.toLowerCase().replace('_', ' ')}
                    {c.errorCode && (
                      <>
                        {' '}
                        <code>{c.errorCode}</code>
                      </>
                    )}
                  </td>
                  <td>{c.approvalStatus.toLowerCase().replace('_', ' ')}</td>
                  <td className="num">{c.durationMs} ms</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
    </details>
  );
}
