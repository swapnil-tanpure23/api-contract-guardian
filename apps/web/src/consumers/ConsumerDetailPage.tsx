import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useState, type FormEvent } from 'react';
import { Link, useNavigate, useParams } from 'react-router-dom';
import { api } from '../api/client';
import type { Dependency, DependencyScope } from '../api/types';
import { hasRole, useAccess } from '../auth/AuthContext';
import { ErrorState, Loading } from '../components/States';
import { useSpecifications, type SpecificationOption } from './useSpecifications';

export function ConsumerDetailPage() {
  const { consumerId = '' } = useParams();
  const { role } = useAccess();
  const canEdit = hasRole(role, 'MEMBER');
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const consumer = useQuery({
    queryKey: ['consumer', consumerId],
    queryFn: ({ signal }) => api.getConsumer(consumerId, signal),
  });
  const deps = useQuery({
    queryKey: ['consumer-dependencies', consumerId],
    queryFn: ({ signal }) => api.listConsumerDependencies(consumerId, signal),
  });
  const specs = useSpecifications();
  const refresh = () => {
    void queryClient.invalidateQueries({ queryKey: ['consumer-dependencies', consumerId] });
    void queryClient.invalidateQueries({ queryKey: ['consumers'] });
    void queryClient.invalidateQueries({ queryKey: ['dependents'] });
    void queryClient.invalidateQueries({ queryKey: ['impact'] });
  };
  const remove = useMutation({ mutationFn: (id: string) => api.removeDependency(consumerId, id), onSettled: refresh });
  const del = useMutation({
    mutationFn: () => api.deleteConsumer(consumerId),
    onSuccess: () => {
      refresh();
      navigate('/consumers');
    },
  });

  if (consumer.isPending) return <main><Loading label="Loading consumer" /></main>;
  if (consumer.isError) return <main><ErrorState error={consumer.error} onRetry={() => void consumer.refetch()} /></main>;
  const c = consumer.data;
  const specLabel = (id: string) => specs.data?.find((s) => s.id === id)?.label ?? 'API';

  return (
    <main>
      <p>
        <Link to="/consumers">← All consumers</Link>
      </p>
      <div className="page-head">
        <h1>{c.name}</h1>
        {canEdit && (
          <button
            type="button"
            disabled={del.isPending}
            onClick={() => {
              if (window.confirm(`Delete ${c.name} and all of its dependencies? This cannot be undone.`)) del.mutate();
            }}
          >
            Delete consumer
          </button>
        )}
      </div>
      <p className="muted">
        <code>{c.serviceIdentifier}</code>
        {c.description ? ` · ${c.description}` : ''}
      </p>
      {(remove.error ?? del.error) && (
        <p className="banner banner-error" role="alert">
          {(remove.error ?? del.error)!.message}
        </p>
      )}

      <h2>Dependencies</h2>
      {deps.isPending && <Loading label="Loading dependencies" />}
      {deps.isError && <ErrorState error={deps.error} onRetry={() => void deps.refetch()} />}
      {deps.isSuccess && deps.data.length === 0 && (
        <p className="muted">No dependencies recorded: changes cannot be traced to this consumer yet.</p>
      )}
      {deps.isSuccess &&
        (['CONFIRMED', 'INFERRED'] as const).map((status) => {
          const rows = deps.data.filter((d) => d.verificationStatus === status);
          if (rows.length === 0) return null;
          return (
            <div key={status}>
              <h3 className="group-title">
                <span className={`badge confidence-${status.toLowerCase()}`}>
                  {status === 'CONFIRMED' ? 'Confirmed' : 'Inferred'}
                </span>
                <span className="count">{rows.length}</span>
                <span className="muted small">
                  {status === 'CONFIRMED' ? 'Registered by a person, with evidence' : 'From an imported consumer spec'}
                </span>
              </h3>
              <div className="table-wrap">
                <table>
                  <thead>
                    <tr>
                      <th scope="col">API</th>
                      <th scope="col">Uses</th>
                      <th scope="col">Evidence</th>
                      <th scope="col">Last observed</th>
                      {canEdit && status === 'CONFIRMED' && (
                        <th scope="col">
                          <span className="visually-hidden">Actions</span>
                        </th>
                      )}
                    </tr>
                  </thead>
                  <tbody>
                    {rows.map((d) => (
                      <DependencyRow
                        key={d.id}
                        d={d}
                        api={specLabel(d.providerSpecificationId)}
                        onRemove={canEdit && status === 'CONFIRMED' ? () => remove.mutate(d.id) : undefined}
                        removing={remove.isPending}
                      />
                    ))}
                  </tbody>
                </table>
              </div>
            </div>
          );
        })}

      {canEdit && specs.isSuccess && specs.data.length > 0 && (
        <>
          <AddDependency consumerId={consumerId} specs={specs.data} onAdded={refresh} />
          <ImportSpec consumerId={consumerId} specs={specs.data} onImported={refresh} />
        </>
      )}
      {canEdit && specs.isSuccess && specs.data.length === 0 && (
        <p className="muted">Register an API specification first; dependencies point at one.</p>
      )}
    </main>
  );
}

function DependencyRow({
  d,
  api: apiLabel,
  onRemove,
  removing,
}: {
  d: Dependency;
  api: string;
  onRemove?: () => void;
  removing: boolean;
}) {
  const fieldCount = d.fields.length + d.openFields.length;
  return (
    <tr>
      <td>{apiLabel}</td>
      <td>
        <code>{d.scope === 'OPERATION' ? d.operation : d.uses}</code>
        {fieldCount > 0 && (
          <details className="small">
            <summary>{fieldCount} response fields</summary>
            <ul className="plain-list">
              {[...d.fields, ...d.openFields.map((f) => `${f} (any content)`)].slice(0, 200).map((f) => (
                <li key={f}>
                  <code>{f}</code>
                </li>
              ))}
            </ul>
          </details>
        )}
      </td>
      <td className="small">{d.evidenceReference}</td>
      <td className="small">
        {new Date(d.lastObservedAt).toLocaleDateString()}
        {d.lastObservedRevision ? ` @ ${d.lastObservedRevision}` : ''}
      </td>
      {onRemove && (
        <td>
          <button
            type="button"
            disabled={removing}
            onClick={() => {
              if (window.confirm(`Remove the dependency on ${d.uses}?`)) onRemove();
            }}
          >
            Remove
          </button>
        </td>
      )}
    </tr>
  );
}

const SCOPE_HELP: Record<DependencyScope, string> = {
  OPERATION: 'One operation, e.g. GET /payments/{id}',
  SCHEMA: 'A component schema or one of its properties, e.g. Payment.status',
  API: 'The whole API, when you do not know which parts are used',
};

function AddDependency({
  consumerId,
  specs,
  onAdded,
}: {
  consumerId: string;
  specs: SpecificationOption[];
  onAdded: () => void;
}) {
  const [spec, setSpec] = useState(specs[0]?.id ?? '');
  const [scope, setScope] = useState<DependencyScope>('OPERATION');
  const [target, setTarget] = useState('');
  const [evidence, setEvidence] = useState('');
  const add = useMutation({
    mutationFn: () =>
      api.registerDependency(consumerId, {
        providerSpecificationId: spec,
        scope,
        operation: scope === 'OPERATION' ? target.trim() : undefined,
        schema: scope === 'SCHEMA' ? target.trim() : undefined,
        evidenceReference: evidence.trim(),
      }),
    onSuccess: () => {
      setTarget('');
      setEvidence('');
      onAdded();
    },
  });
  const ready = evidence.trim() && (scope === 'API' || target.trim());
  function submit(e: FormEvent) {
    e.preventDefault();
    if (ready) add.mutate();
  }
  return (
    <form onSubmit={submit} className="panel-form" aria-label="Register a confirmed dependency">
      <h2>Register a confirmed dependency</h2>
      <label>
        API
        <select value={spec} onChange={(e) => setSpec(e.target.value)}>
          {specs.map((s) => (
            <option key={s.id} value={s.id}>
              {s.label}
            </option>
          ))}
        </select>
      </label>
      <label>
        Uses
        <select value={scope} onChange={(e) => setScope(e.target.value as DependencyScope)}>
          <option value="OPERATION">An operation</option>
          <option value="SCHEMA">A schema</option>
          <option value="API">The whole API</option>
        </select>
      </label>
      <p className="muted small">{SCOPE_HELP[scope]}</p>
      {scope !== 'API' && (
        <label>
          {scope === 'OPERATION' ? 'Operation' : 'Schema'}
          <input
            value={target}
            onChange={(e) => setTarget(e.target.value)}
            placeholder={scope === 'OPERATION' ? 'GET /payments/{id}' : 'Payment.status'}
            autoComplete="off"
            spellCheck={false}
          />
        </label>
      )}
      <label>
        Evidence
        <input
          value={evidence}
          onChange={(e) => setEvidence(e.target.value)}
          placeholder="Where this use is visible: a code path, client test or ticket"
          autoComplete="off"
        />
      </label>
      <button type="submit" className="primary" disabled={!ready || add.isPending}>
        Register dependency
      </button>
      {add.isSuccess && add.data.knownInLatestSnapshot === false && (
        <p className="banner banner-warn" role="status">
          Registered, but <code>{add.data.operation}</code> is not in the latest uploaded version of this API. Check the
          method and path.
        </p>
      )}
      {add.isError && (
        <p className="banner banner-error" role="alert">
          {add.error.message}
        </p>
      )}
    </form>
  );
}

function ImportSpec({
  consumerId,
  specs,
  onImported,
}: {
  consumerId: string;
  specs: SpecificationOption[];
  onImported: () => void;
}) {
  const [spec, setSpec] = useState(specs[0]?.id ?? '');
  const [content, setContent] = useState('');
  const [revision, setRevision] = useState('');
  const run = useMutation({
    mutationFn: () =>
      api.importConsumerSpec(consumerId, {
        providerSpecificationId: spec,
        content,
        revision: revision.trim() || undefined,
      }),
    onSuccess: () => {
      setContent('');
      onImported();
    },
  });
  function submit(e: FormEvent) {
    e.preventDefault();
    if (content.trim()) run.mutate();
  }
  async function readFile(file: File | undefined) {
    if (file) setContent(await file.text());
  }
  return (
    <form onSubmit={submit} className="panel-form" aria-label="Import consumer specification">
      <h2>Import the consumer’s copy of an API</h2>
      <p className="muted small">
        The OpenAPI document this consumer generated its client from, or the subset it declares it uses. Each
        operation and response field in it becomes an <strong>inferred</strong> dependency. Importing again replaces
        the previous import for this API; confirmed dependencies are kept. The document itself is not stored.
      </p>
      <label>
        API
        <select value={spec} onChange={(e) => setSpec(e.target.value)}>
          {specs.map((s) => (
            <option key={s.id} value={s.id}>
              {s.label}
            </option>
          ))}
        </select>
      </label>
      <label>
        OpenAPI document
        <input type="file" accept=".yaml,.yml,.json" onChange={(e) => void readFile(e.target.files?.[0])} />
      </label>
      <label>
        …or paste it
        <textarea value={content} onChange={(e) => setContent(e.target.value)} rows={6} spellCheck={false} />
      </label>
      <label>
        Revision <span className="muted small">(optional: commit or version of the consumer)</span>
        <input value={revision} onChange={(e) => setRevision(e.target.value)} autoComplete="off" />
      </label>
      <button type="submit" className="primary" disabled={!content.trim() || run.isPending}>
        Import consumer spec
      </button>
      {run.isSuccess && (
        <div className={`banner ${run.data.unmatchedOperations.length ? 'banner-warn' : ''}`} role="status">
          Imported {run.data.dependencies} operation dependencies
          {run.data.replacedDependencies > 0 ? `, replacing ${run.data.replacedDependencies}` : ''}.
          {!run.data.checkedAgainstProvider && ' The API has no readable snapshot, so operations were not checked.'}
          {run.data.unmatchedOperations.length > 0 && (
            <>
              {' '}
              {run.data.unmatchedOperations.length} operation(s) are not in the latest version of the API and were
              skipped: {run.data.unmatchedOperations.slice(0, 10).join(', ')}
              {run.data.unmatchedOperations.length > 10 ? '…' : ''}
            </>
          )}
        </div>
      )}
      {run.isError && (
        <p className="banner banner-error" role="alert">
          {run.error.message}
        </p>
      )}
    </form>
  );
}
