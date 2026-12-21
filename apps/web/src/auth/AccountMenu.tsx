import { useMutation, useQueryClient } from '@tanstack/react-query';
import { api } from '../api/client';
import { useAccess } from './AuthContext';

/** Organization switcher, signed-in user and sign-out, for the top bar. */
export function AccountMenu() {
  const { session, organization, devMode, selectOrganization } = useAccess();

  if (devMode) {
    return (
      <div className="account">
        <span className="badge compat-potentially_breaking">Local dev mode · no sign-in</span>
        {session.signInUrl && (
          <a className="button" href={session.signInUrl}>
            Sign in with GitHub
          </a>
        )}
      </div>
    );
  }
  return (
    <div className="account">
      {session.memberships.length > 1 ? (
        <label>
          <span className="visually-hidden">Organization</span>
          <select value={organization?.organizationId} onChange={(e) => selectOrganization(e.target.value)}>
            {session.memberships.map((m) => (
              <option key={m.organizationId} value={m.organizationId}>
                {m.name}
              </option>
            ))}
          </select>
        </label>
      ) : (
        <span>{organization?.name}</span>
      )}
      <span className="muted small">
        {session.user?.login} · {organization?.role.toLowerCase()}
      </span>
      <SignOutButton />
    </div>
  );
}

export function SignOutButton() {
  const queryClient = useQueryClient();
  const signOut = useMutation({
    mutationFn: api.signOut,
    onSettled: () => {
      queryClient.clear();
      window.location.assign('/');
    },
  });
  return (
    <button type="button" onClick={() => signOut.mutate()} disabled={signOut.isPending}>
      Sign out
    </button>
  );
}
