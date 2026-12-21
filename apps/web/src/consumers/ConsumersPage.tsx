import { useMutation, useQueries, useQuery, useQueryClient } from '@tanstack/react-query';
import { useState, type FormEvent } from 'react';
import { Link, useNavigate } from 'react-router-dom';
import { api } from '../api/client';
import type { Consumer, Dependency } from '../api/types';
import { hasRole, useAccess } from '../auth/AuthContext';
import { EmptyState, ErrorState, Loading } from '../components/States';
import { useSpecifications, type SpecificationOption } from './useSpecifications';

/** Consumer registry and the provider-to-consumer dependency explorer. */
export function ConsumersPage() {
  const { role } = useAccess();
  const canEdit = hasRole(role, 'MEMBER');
  const consumers = useQuery({ queryKey: ['consumers'], queryFn: ({ signal }) => api.listConsumers(signal) });

  return (
    <main>
      <h1>Consumers</h1>
      <p className="muted">
        Services and apps that call your APIs. Their registered dependencies decide which consumers a contract change
        affects. A consumer that is not registered here is reported as <strong>unknown</strong>, never as unaffected.
      </p>
      {canEdit && <CreateConsumer />}
      {consumers.isPending && <Loading label="Loading consumers" />}
      {consumers.isError && <ErrorState error={consumers.error} onRetry={() => void consumers.refetch()} />}
      {consumers.isSuccess && consumers.data.length === 0 && (
        <EmptyState title="No consumers registered">
          <p>Register the services that call your APIs, then record what each one uses.</p>
        </EmptyState>
      )}
      {consumers.isSuccess && consumers.data.length > 0 && (
        <div className="table-wrap">
          <table>
            <thead>
              <tr>
                <th scope="col">Consumer</th>
                <th scope="col">Service identifier</th>
                <th scope="col" className="num">
                  Dependencies
                </th>
              </tr>
            </thead>
            <tbody>
              {consumers.data.map((c) => (
                <tr key={c.id}>
                  <td>
                    <Link to={`/consumers/${c.id}`}>{c.name}</Link>
                  </td>
                  <td>
                    <code>{c.serviceIdentifier}</code>
                  </td>
                  <td className="num">{c.dependencyCount}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
      {consumers.isSuccess && consumers.data.length > 0 && <DependencyExplorer consumers={consumers.data} />}
    </main>
  );
}

function CreateConsumer() {
  const [name, setName] = useState('');
  const [serviceIdentifier, setServiceIdentifier] = useState('');
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const create = useMutation({
    mutationFn: () => api.createConsumer({ name: name.trim(), serviceIdentifier: serviceIdentifier.trim() }),
    onSuccess: (c) => {
      void queryClient.invalidateQueries({ queryKey: ['consumers'] });
      navigate(`/consumers/${c.id}`);
    },
  });
  const ready = name.trim() && serviceIdentifier.trim();
  function submit(e: FormEvent) {
    e.preventDefault();
    if (ready) create.mutate();
  }
  return (
    <form onSubmit={submit} className="inline-form" aria-label="Register consumer">
      <label>
        Name
        <input value={name} onChange={(e) => setName(e.target.value)} autoComplete="off" />
      </label>
      <label>
        Service identifier
        <input
          value={serviceIdentifier}
          onChange={(e) => setServiceIdentifier(e.target.value)}
          placeholder="e.g. checkout-web"
          autoComplete="off"
          spellCheck={false}
        />
      </label>
      <button type="submit" className="primary" disabled={!ready || create.isPending}>
        Register consumer
      </button>
      {create.isError && (
        <p className="banner banner-error" role="alert">
          {create.error.message}
        </p>
      )}
    </form>
  );
}

/** Provider API → consumers, confirmed and inferred listed apart. */
function DependencyExplorer({ consumers }: { consumers: Consumer[] }) {
  const specs = useSpecifications();
  const names = new Map(consumers.map((c) => [c.id, c]));
  const dependents = useQueries({
    queries: (specs.data ?? []).map((s) => ({
      queryKey: ['dependents', s.id],
      queryFn: ({ signal }: { signal: AbortSignal }) => api.listDependents(s.id, signal),
    })),
  });

  return (
    <section aria-labelledby="explorer-title">
      <h2 id="explorer-title">Dependencies by API</h2>
      {specs.isPending && <Loading label="Loading APIs" />}
      {specs.isError && <ErrorState error={specs.error} onRetry={() => void specs.refetch()} />}
      {specs.isSuccess && specs.data.length === 0 && <p className="muted">No API specifications are registered.</p>}
      {specs.data?.map((spec, i) => (
        <ApiDependents key={spec.id} spec={spec} deps={dependents[i]?.data} names={names} />
      ))}
    </section>
  );
}

function ApiDependents({
  spec,
  deps,
  names,
}: {
  spec: SpecificationOption;
  deps: Dependency[] | undefined;
  names: Map<string, Consumer>;
}) {
  if (!deps) return <Loading label={`Loading consumers of ${spec.label}`} />;
  return (
    <div className="check">
      <strong>{spec.label}</strong>
      {deps.length === 0 ? (
        <p className="muted small">No registered consumers: impact of changes to this API is unknown.</p>
      ) : (
        (['CONFIRMED', 'INFERRED'] as const).map((status) => {
          const rows = deps.filter((d) => d.verificationStatus === status);
          if (rows.length === 0) return null;
          return (
            <div key={status}>
              <p className="small">
                <span className={`badge confidence-${status.toLowerCase()}`}>{status.toLowerCase()}</span>
              </p>
              <ul className="plain-list small">
                {rows.map((d) => (
                  <li key={d.id}>
                    <Link to={`/consumers/${d.consumerId}`}>{names.get(d.consumerId)?.name ?? d.consumerId}</Link>{' '}
                    uses <code>{d.uses}</code>
                  </li>
                ))}
              </ul>
            </div>
          );
        })
      )}
    </div>
  );
}
