import { useMutation, useQueryClient } from '@tanstack/react-query';
import { useState, type FormEvent } from 'react';
import { api } from '../api/client';
import type { Session } from '../api/types';

/** Shown to a signed-in user who belongs to no organization yet. */
export function CreateOrganization({ session }: { session: Session }) {
  const queryClient = useQueryClient();
  const [name, setName] = useState('');
  const create = useMutation({
    mutationFn: () => api.createOrganization(name.trim()),
    onSuccess: () => queryClient.invalidateQueries({ queryKey: ['session'] }),
  });
  const login = session.user?.login ?? '';

  function submit(e: FormEvent) {
    e.preventDefault();
    if (name.trim()) create.mutate();
  }

  return (
    <main className="narrow">
      <h1>Welcome, {session.user?.displayName ?? login}</h1>
      <p>
        You are not a member of any organization yet. Ask an administrator to add you by your GitHub login{' '}
        <code>{login}</code>
        {session.allowOrganizationCreation ? ', or create a new organization.' : '.'}
      </p>
      {session.allowOrganizationCreation && (
        <form onSubmit={submit} className="stack">
          <label htmlFor="org-name">Organization name</label>
          <input
            id="org-name"
            value={name}
            maxLength={200}
            onChange={(e) => setName(e.target.value)}
            autoComplete="organization"
          />
          {create.isError && (
            <p className="banner banner-error" role="alert">
              {create.error.message}
            </p>
          )}
          <button type="submit" className="primary" disabled={!name.trim() || create.isPending}>
            {create.isPending ? 'Creating…' : 'Create organization'}
          </button>
        </form>
      )}
    </main>
  );
}
