import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useEffect, useState } from 'react';
import { api } from '../api/client';
import type { TestCaseResult, TestDefinition, TestRun, TestRunStatus, TestSuite, TestTarget } from '../api/types';
import { TestTargetForm } from './TestTargetForm';

const RUN_LABEL: Record<TestRunStatus, string> = {
  QUEUED: 'Waiting for a test runner',
  RUNNING: 'Running',
  PASSED: 'Passed',
  FAILED: 'Failed',
  ERROR: 'Could not finish',
  INCONCLUSIVE: 'Nothing was tested',
  CANCELLED: 'Cancelled',
};
const RESULT_LABEL = { PASSED: 'Passed', FAILED: 'Failed', ERROR: 'Error', SKIPPED: 'Skipped' };
const isActive = (r?: TestRun) => r?.status === 'QUEUED' || r?.status === 'RUNNING';

/** Generated contract tests: review them, run them against a target, read the results (ADR 0011). */
export function ContractTests({
  analysisId,
  repositoryId,
  canRun,
  canManageTargets,
}: {
  analysisId: string;
  repositoryId: string;
  canRun: boolean;
  canManageTargets: boolean;
}) {
  const queryClient = useQueryClient();
  const suites = useQuery({
    queryKey: ['test-suites', analysisId],
    queryFn: ({ signal }) => api.listTestSuites(analysisId, signal),
  });
  const runs = useQuery({
    queryKey: ['test-runs', analysisId],
    queryFn: ({ signal }) => api.listTestRuns(analysisId, signal),
    refetchInterval: (q) => (isActive(q.state.data?.runs[0]) ? 2000 : false),
  });
  const generate = useMutation({
    mutationFn: () => api.generateTests(analysisId),
    onSuccess: () => queryClient.invalidateQueries({ queryKey: ['test-suites', analysisId] }),
  });

  // The page header shows the status of the latest run.
  const latestStatus = runs.data?.runs[0]?.status;
  useEffect(() => {
    if (latestStatus) void queryClient.invalidateQueries({ queryKey: ['analysis', analysisId] });
  }, [latestStatus, analysisId, queryClient]);

  if (suites.isPending || runs.isPending) return null;
  const error = suites.error ?? runs.error;
  if (error) {
    return (
      <p role="alert" className="small">
        Contract tests could not be loaded: {error.message}{' '}
        <button type="button" onClick={() => void Promise.all([suites.refetch(), runs.refetch()])}>
          Try again
        </button>
      </p>
    );
  }
  const suite = suites.data?.[0];
  const latest = runs.data?.runs[0];

  return (
    <section className="workflow" aria-labelledby="tests-title">
      <h2 id="tests-title">Contract tests</h2>
      <p className="muted small">
        Requests an existing client would send, generated from the base contract. They run outside this application, and
        results never change the findings.
      </p>
      {!suite && canRun && (
        <div className="actions">
          <button type="button" className="primary" onClick={() => generate.mutate()} disabled={generate.isPending}>
            {generate.isPending ? 'Generating…' : 'Generate tests'}
          </button>
        </div>
      )}
      {!suite && !canRun && <p>No tests have been generated yet.</p>}
      {generate.isError && <p role="alert">Could not generate tests: {generate.error.message}</p>}
      {latest && <LatestRun run={latest} suites={suites.data ?? []} canRun={canRun} />}
      {suite && <SuiteReview suite={suite} />}
      {suite && suite.testCount > 0 && runs.data?.enabled && !isActive(latest) && (
        <StartRun suite={suite} repositoryId={repositoryId} canRun={canRun} canManageTargets={canManageTargets} />
      )}
      {suite && !runs.data?.enabled && (
        <p className="muted small">Running tests is not enabled on this deployment. You can export them instead.</p>
      )}
    </section>
  );
}

// ---------------------------------------------------------------- review

function SuiteReview({ suite }: { suite: TestSuite }) {
  const download = useMutation({
    mutationFn: () => api.exportPostman(suite.id),
    onSuccess: (collection) => save(collection, 'contract-tests.postman_collection.json'),
  });
  const { tests, notCovered } = suite.content;
  return (
    <>
      {tests.length === 0 && <p>No finding of this analysis can be turned into a test.</p>}
      {tests.length > 0 && (
        <details>
          <summary>
            Review {tests.length} generated {tests.length === 1 ? 'test' : 'tests'}
          </summary>
          {tests.map((t) => (
            <Definition key={t.id} test={t} />
          ))}
        </details>
      )}
      {notCovered.length > 0 && (
        <details>
          <summary>Not covered: {notCovered.length}</summary>
          <ul>
            {notCovered.map((g) => (
              <li key={`${g.operation} ${g.reason}`}>
                <code>{g.operation}</code>: {g.reason}
              </li>
            ))}
          </ul>
        </details>
      )}
      {tests.length > 0 && (
        <div className="actions">
          <button type="button" onClick={() => download.mutate()} disabled={download.isPending}>
            {download.isPending ? 'Exporting…' : 'Export for Postman'}
          </button>
        </div>
      )}
      {download.isError && <p role="alert">Could not export the tests: {download.error.message}</p>}
    </>
  );
}

function Definition({ test: t }: { test: TestDefinition }) {
  const present = Object.values(t.expect.bodies).flatMap((b) => b.present);
  return (
    <details className="scenario">
      <summary>
        <code>{t.operation}</code> {t.name}{' '}
        <span className="muted small">
          {t.kind.toLowerCase()}
          {t.mutating ? ', changes data' : ''}
        </span>
      </summary>
      <dl className="facts">
        <dt>Expects</dt>
        <dd>
          Status {t.expect.statuses.join(' or ')}
          {Object.keys(t.expect.bodies).length > 0 && ', with a body that matches the base contract'}
          {present.length > 0 && (
            <>
              {' '}
              and still contains <code>{present.map((p) => p.join('.')).join(', ')}</code>
            </>
          )}
        </dd>
        {t.request.parameters.length > 0 && (
          <>
            <dt>Parameters</dt>
            <dd>
              {t.request.parameters.map((p) => (
                <div key={`${p.in} ${p.name}`}>
                  <code>
                    {p.name}={p.values.join(',')}
                  </code>
                  {p.synthetic && <span className="muted small"> placeholder, a value set on the target replaces it</span>}
                </div>
              ))}
            </dd>
          </>
        )}
        <dt>Credentials</dt>
        <dd>{t.request.sendCredentials ? 'Sent, if the runner has them' : 'Not sent'}</dd>
      </dl>
      {t.request.body !== undefined && (
        <pre className="payload" tabIndex={0} aria-label={`Request body of ${t.id}`}>
          {JSON.stringify(t.request.body, null, 2)}
        </pre>
      )}
    </details>
  );
}

// ---------------------------------------------------------------- run

function StartRun({
  suite,
  repositoryId,
  canRun,
  canManageTargets,
}: {
  suite: TestSuite;
  repositoryId: string;
  canRun: boolean;
  canManageTargets: boolean;
}) {
  const queryClient = useQueryClient();
  const [choice, setChoice] = useState('');
  const targets = useQuery({
    queryKey: ['test-targets', repositoryId],
    queryFn: ({ signal }) => api.listTestTargets(repositoryId, signal),
  });
  const list = targets.data ?? [];
  const target: TestTarget | undefined = list.find((t) => t.id === choice) ?? list[0];
  const start = useMutation({
    mutationFn: (id: string) => api.startTestRun(suite, id),
    onSuccess: () => queryClient.invalidateQueries({ queryKey: ['test-runs', suite.analysisId] }),
  });
  if (targets.isPending) return null;
  if (targets.isError) return <p role="alert">Test targets could not be loaded: {targets.error.message}</p>;
  return (
    <>
      {canRun && target && (
        <>
          <div className="inline-form">
            <label>
              Run against
              <select value={target.id} onChange={(e) => setChoice(e.target.value)}>
                {list.map((t) => (
                  <option key={t.id} value={t.id}>
                    {t.name}
                  </option>
                ))}
              </select>
            </label>
            <button type="button" className="primary" onClick={() => start.mutate(target.id)} disabled={start.isPending}>
              {start.isPending ? 'Starting…' : 'Run tests'}
            </button>
          </div>
          <p className="muted small">
            Sends requests to <code>{target.baseUrl}</code>.{' '}
            {target.allowMutations
              ? 'This target allows tests that create, change or delete data.'
              : 'Tests that change data are skipped on this target.'}
          </p>
        </>
      )}
      {!target && !canManageTargets && <p>To run these tests, ask an admin to add a target.</p>}
      {start.isError && <p role="alert">Could not start the run: {start.error.message}</p>}
      {canManageTargets && <TestTargetForm repositoryId={repositoryId} targets={list} suite={suite} />}
    </>
  );
}

function LatestRun({ run, suites, canRun }: { run: TestRun; suites: TestSuite[]; canRun: boolean }) {
  const queryClient = useQueryClient();
  const detail = useQuery({
    // The status is part of the key, so a finished run is fetched again.
    queryKey: ['test-run', run.id, run.status],
    queryFn: ({ signal }) => api.getTestRun(run.id, signal),
    enabled: !isActive(run),
  });
  const cancel = useMutation({
    mutationFn: () => api.cancelTestRun(run.id),
    onSuccess: () => queryClient.invalidateQueries({ queryKey: ['test-runs', run.analysisId] }),
  });
  const tests = new Map(
    suites.find((s) => s.id === run.testSuiteId)?.content.tests.map((t): [string, TestDefinition] => [t.id, t]),
  );
  const counts = [
    [run.passedTests, 'passed'],
    [run.failedTests, 'failed'],
    [run.erroredTests, 'with errors'],
    [run.skippedTests, 'skipped'],
  ] as const;
  return (
    <>
      <p role="status" aria-live="polite">
        <span className={`badge run-${run.status.toLowerCase()}`}>{RUN_LABEL[run.status]}</span>{' '}
        {!isActive(run) &&
          run.status !== 'CANCELLED' &&
          counts
            .filter(([n]) => n > 0)
            .map(([n, label]) => `${n} ${label}`)
            .join(', ')}{' '}
        <span className="muted small">
          on {run.targetName}, started {new Date(run.createdAt).toLocaleString()} by {run.requestedBy}
        </span>
      </p>
      {run.isolation === 'none' && (
        <p className="banner banner-warn">This run used a runner without container isolation. Use it for local work only.</p>
      )}
      {isActive(run) && canRun && (
        <div className="actions">
          <button type="button" onClick={() => cancel.mutate()} disabled={cancel.isPending}>
            {cancel.isPending ? 'Cancelling…' : 'Cancel run'}
          </button>
        </div>
      )}
      {cancel.isError && <p role="alert">Could not cancel the run: {cancel.error.message}</p>}
      {detail.isError && <p role="alert">Results could not be loaded: {detail.error.message}</p>}
      {detail.isSuccess && detail.data.failureGroups.length > 0 && (
        <>
          <h3>What went wrong</h3>
          <ul className="plain-list">
            {detail.data.failureGroups.map((g) => (
              <li key={`${g.category} ${g.predicted}`} className="check">
                <strong>{g.title}</strong>{' '}
                <span className={`badge ${g.predicted ? 'compat-breaking' : ''}`}>
                  {g.predicted ? 'Matches a finding' : 'No matching finding'}
                </span>
                <p>{g.likelyCause}</p>
                <p className="muted small">Tests: {g.tests.join(', ')}</p>
              </li>
            ))}
          </ul>
        </>
      )}
      {detail.isSuccess && detail.data.results.length > 0 && (
        <details>
          <summary>All results: {detail.data.results.length}</summary>
          {detail.data.results.map((r) => (
            <Result key={r.testId} result={r} test={tests.get(r.testId)} />
          ))}
        </details>
      )}
    </>
  );
}

function Result({ result: r, test }: { result: TestCaseResult; test?: TestDefinition }) {
  return (
    <details className="scenario">
      <summary>
        <span className={`badge run-${r.status.toLowerCase()}`}>{RESULT_LABEL[r.status]}</span> {r.testId}{' '}
        {test && (
          <>
            <code>{test.operation}</code> {test.name}
          </>
        )}
      </summary>
      {r.message && <p>{r.message}.</p>}
      {r.requestLine && (
        <p>
          Sent <code>{r.requestLine}</code>
          {r.httpStatus !== undefined && `, received ${r.httpStatus}`}
          {r.durationMs !== undefined && ` in ${r.durationMs} ms`}
        </p>
      )}
      {r.assertions.length > 0 && (
        <ul>
          {r.assertions.map((a) => (
            <li key={a.name}>
              {a.name}: {a.outcome.toLowerCase().replace('_', ' ')}
              {a.detail && <span className="muted small"> ({a.detail})</span>}
            </li>
          ))}
        </ul>
      )}
      {r.bodyExcerpt && (
        <pre className="payload" tabIndex={0} aria-label={`Response to ${r.testId}`}>
          {r.bodyExcerpt}
        </pre>
      )}
    </details>
  );
}

function save(content: unknown, name: string) {
  const url = URL.createObjectURL(new Blob([JSON.stringify(content, null, 2)], { type: 'application/json' }));
  const link = document.createElement('a');
  link.href = url;
  link.download = name;
  link.click();
  URL.revokeObjectURL(url);
}
