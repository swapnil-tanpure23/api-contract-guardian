import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useState, type FormEvent } from 'react';
import { api } from '../api/client';
import type { Role } from '../api/types';
import { hasRole, useAccess } from '../auth/AuthContext';
import { EmptyState, ErrorState, Loading } from '../components/States';

const ROLES: Role[] = ['VIEWER', 'MEMBER', 'ADMIN'];
const ROLE_HELP: Record<Role, string> = {
  VIEWER: 'Read analyses and findings',
  MEMBER: 'Also upload specs and request analyses',
  ADMIN: 'Also manage repositories, members and the audit log',
};

/** Organization members. Everyone can see them; only admins can change them. */
export function MembersPage() {
  const { role, session, devMode } = useAccess();
  const admin = hasRole(role, 'ADMIN') && !devMode;
  const queryClient = useQueryClient();
  const members = useQuery({ queryKey: ['members'], queryFn: ({ signal }) => api.listMembers(signal) });
  const refresh = () => queryClient.invalidateQueries({ queryKey: ['members'] });
  const changeRole = useMutation({ mutationFn: (v: { userId: string; role: Role }) => api.changeRole(v.userId, v.role), onSettled: refresh });
  const remove = useMutation({ mutationFn: (userId: string) => api.removeMember(userId), onSettled: refresh });
  const failure = changeRole.error ?? remove.error;

  return (
    <main>
      <h1>Members</h1>
      <p className="muted">
        {Object.entries(ROLE_HELP)
          .map(([r, help]) => `${r.toLowerCase()}: ${help.toLowerCase()}`)
          .join(' · ')}
      </p>
      {admin && <AddMember onAdded={refresh} />}
      {failure && (
        <p className="banner banner-error" role="alert">
          {failure.message}
        </p>
      )}
      {members.isPending && <Loading label="Loading members" />}
      {members.isError && <ErrorState error={members.error} onRetry={() => void members.refetch()} />}
      {members.isSuccess && members.data.length === 0 && (
        <EmptyState title="No members">
          <p>In local dev mode there are no signed-in users.</p>
        </EmptyState>
      )}
      {members.isSuccess && members.data.length > 0 && (
        <div className="table-wrap">
          <table>
            <thead>
              <tr>
                <th scope="col">GitHub login</th>
                <th scope="col">Name</th>
                <th scope="col">Role</th>
                {admin && <th scope="col"><span className="visually-hidden">Actions</span></th>}
              </tr>
            </thead>
            <tbody>
              {members.data.map((m) => (
                <tr key={m.userId}>
                  <td>
                    <code>{m.login}</code>
                    {m.userId === session.user?.id && <span className="muted small"> (you)</span>}
                  </td>
                  <td>{m.displayName ?? '—'}</td>
                  <td>
                    {admin ? (
                      <select
                        aria-label={`Role of ${m.login}`}
                        value={m.role}
                        disabled={changeRole.isPending}
                        onChange={(e) => changeRole.mutate({ userId: m.userId, role: e.target.value as Role })}
                      >
                        {ROLES.map((r) => (
                          <option key={r} value={r}>
                            {r.toLowerCase()}
                          </option>
                        ))}
                      </select>
                    ) : (
                      m.role.toLowerCase()
                    )}
                  </td>
                  {admin && (
                    <td>
                      <button
                        type="button"
                        disabled={remove.isPending}
                        onClick={() => {
                          if (window.confirm(`Remove ${m.login} from this organization?`)) remove.mutate(m.userId);
                        }}
                      >
                        Remove {m.login}
                      </button>
                    </td>
                  )}
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
    </main>
  );
}

function AddMember({ onAdded }: { onAdded: () => void }) {
  const [login, setLogin] = useState('');
  const [role, setRole] = useState<Role>('MEMBER');
  const add = useMutation({
    mutationFn: () => api.addMember(login.trim(), role),
    onSuccess: () => {
      setLogin('');
      onAdded();
    },
  });
  function submit(e: FormEvent) {
    e.preventDefault();
    if (login.trim()) add.mutate();
  }
  return (
    <form onSubmit={submit} className="inline-form" aria-label="Add member">
      <label>
        GitHub login
        <input value={login} onChange={(e) => setLogin(e.target.value)} autoComplete="off" spellCheck={false} />
      </label>
      <label>
        Role
        <select value={role} onChange={(e) => setRole(e.target.value as Role)}>
          {ROLES.map((r) => (
            <option key={r} value={r}>
              {r.toLowerCase()}
            </option>
          ))}
        </select>
      </label>
      <button type="submit" className="primary" disabled={!login.trim() || add.isPending}>
        Add member
      </button>
      <p className="muted small">They must have signed in once, so their GitHub identity is known.</p>
      {add.isError && (
        <p className="banner banner-error" role="alert">
          {add.error.message}
        </p>
      )}
    </form>
  );
}
