import { useMutation, useQueryClient } from '@tanstack/react-query';
import { useState, type FormEvent } from 'react';
import { api } from '../api/client';
import type { TestSuite, TestTarget } from '../api/types';

/** Where the tests of a repository may be sent. Admins only; credentials are set on the runner. */
export function TestTargetForm({
  repositoryId,
  targets,
  suite,
}: {
  repositoryId: string;
  targets: TestTarget[];
  suite: TestSuite;
}) {
  const queryClient = useQueryClient();
  const [name, setName] = useState('');
  const [baseUrl, setBaseUrl] = useState('');
  const [allowMutations, setAllowMutations] = useState(false);
  const [values, setValues] = useState<Record<string, string>>({});
  const refresh = () => queryClient.invalidateQueries({ queryKey: ['test-targets', repositoryId] });
  const create = useMutation({
    mutationFn: () =>
      api.createTestTarget(repositoryId, {
        name,
        baseUrl,
        allowMutations,
        parameterValues: Object.fromEntries(Object.entries(values).filter(([, v]) => v.trim() !== '')),
      }),
    onSuccess: () => {
      setName('');
      setBaseUrl('');
      setAllowMutations(false);
      setValues({});
      return refresh();
    },
  });
  const remove = useMutation({ mutationFn: (id: string) => api.deleteTestTarget(id), onSuccess: refresh });
  // Placeholder values mean nothing to a real service, so ask for real ones.
  const parameters = [
    ...new Set(
      suite.content.tests.flatMap((t) => t.request.parameters.filter((p) => p.synthetic).map((p) => p.name)),
    ),
  ];
  const submit = (e: FormEvent) => {
    e.preventDefault();
    create.mutate();
  };
  return (
    <details open={targets.length === 0 ? true : undefined}>
      <summary>{targets.length === 0 ? 'Add a target to run the tests' : 'Manage targets'}</summary>
      {targets.length > 0 && (
        <ul className="plain-list">
          {targets.map((t) => (
            <li key={t.id}>
              {t.name}: <code>{t.baseUrl}</code>{' '}
              <button
                type="button"
                disabled={remove.isPending}
                onClick={() => {
                  if (window.confirm(`Delete the target ${t.name}?`)) remove.mutate(t.id);
                }}
              >
                Delete {t.name}
              </button>
            </li>
          ))}
        </ul>
      )}
      {remove.isError && <p role="alert">Could not delete the target: {remove.error.message}</p>}
      <form className="panel-form" onSubmit={submit}>
        <label>
          Name
          <input value={name} onChange={(e) => setName(e.target.value)} required maxLength={100} />
        </label>
        <label>
          Base URL of a deployment of the head version
          <input type="url" value={baseUrl} onChange={(e) => setBaseUrl(e.target.value)} required maxLength={500} />
        </label>
        {parameters.map((p) => (
          <label key={p}>
            Existing value for {p} (optional)
            <input
              value={values[p] ?? ''}
              onChange={(e) => setValues({ ...values, [p]: e.target.value })}
              maxLength={200}
            />
          </label>
        ))}
        <label className="check-label">
          <input type="checkbox" checked={allowMutations} onChange={(e) => setAllowMutations(e.target.checked)} />
          Allow tests that create, change or delete data
        </label>
        <p className="muted small">
          Never use production. The runner’s operator must also allow this host, and keeps any credentials it needs.
        </p>
        <button type="submit" className="primary" disabled={create.isPending}>
          {create.isPending ? 'Adding…' : 'Add target'}
        </button>
        {create.isError && <p role="alert">Could not add the target: {create.error.message}</p>}
      </form>
    </details>
  );
}
