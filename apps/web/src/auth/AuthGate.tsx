import { useQuery, useQueryClient } from '@tanstack/react-query';
import { useEffect, useMemo, useState, type ReactNode } from 'react';
import { api, DEV_ORGANIZATION_ID, setOrganization } from '../api/client';
import { ErrorState, Loading } from '../components/States';
import { AuthContext, type Access } from './AuthContext';
import { SignOutButton } from './AccountMenu';
import { CreateOrganization } from './CreateOrganization';

const STORAGE_KEY = 'guardian.organizationId';

/**
 * Decides what the user may see: the sign-in page, onboarding (no organization yet), or the
 * app for one selected organization. Authorization is enforced by the backend; this only
 * avoids showing screens that would fail.
 */
export function AuthGate({ children }: { children: ReactNode }) {
  const queryClient = useQueryClient();
  const session = useQuery({ queryKey: ['session'], queryFn: ({ signal }) => api.session(signal), staleTime: 60_000 });
  const [selected, setSelected] = useState<string | undefined>(() => localStorage.getItem(STORAGE_KEY) ?? undefined);

  const access = useMemo<Access | undefined>(() => {
    const s = session.data;
    if (!s) return undefined;
    if (s.authenticated && s.memberships.length > 0) {
      const organization = s.memberships.find((m) => m.organizationId === selected) ?? s.memberships[0]!;
      return {
        session: s,
        organization,
        role: organization.role,
        devMode: false,
        selectOrganization: (id) => {
          // Data of the previous organization must never be shown under the new one.
          queryClient.removeQueries({ predicate: (q) => q.queryKey[0] !== 'session' });
          setOrganization(id);
          setSelected(id);
        },
      };
    }
    if (!s.authenticated && s.devTenantHeader && DEV_ORGANIZATION_ID) {
      return { session: s, role: 'ADMIN', devMode: true, selectOrganization: () => undefined };
    }
    return undefined;
  }, [session.data, selected, queryClient]);

  const organizationId = access?.organization?.organizationId;
  // Set before children render, so their first requests already carry the right organization.
  if (access && !access.devMode) setOrganization(organizationId);
  useEffect(() => {
    if (organizationId) localStorage.setItem(STORAGE_KEY, organizationId);
  }, [organizationId]);

  if (session.isPending) return <Loading label="Checking sign-in" />;
  if (session.isError) {
    return (
      <main>
        <ErrorState error={session.error} onRetry={() => void session.refetch()} />
      </main>
    );
  }
  const s = session.data;
  if (access) {
    return (
      <AuthContext.Provider value={access}>
        <div key={organizationId ?? 'dev'}>{children}</div>
      </AuthContext.Provider>
    );
  }
  return (
    <>
      <header className="topbar">
        <span className="brand">API Contract Guardian</span>
        {s.authenticated && <SignOutButton />}
      </header>
      <div id="content">{s.authenticated ? <CreateOrganization session={s} /> : <SignIn signInUrl={s.signInUrl} />}</div>
    </>
  );
}

function SignIn({ signInUrl }: { signInUrl?: string }) {
  const failed = new URLSearchParams(window.location.search).has('signInError');
  return (
    <main className="narrow">
      <h1>Sign in</h1>
      <p>API Contract Guardian checks pull requests for breaking API changes. Sign in to see your organization’s analyses.</p>
      {failed && (
        <p className="banner banner-error" role="alert">
          Sign-in did not complete. Try again; if it keeps failing, ask an administrator to check the GitHub App settings.
        </p>
      )}
      {signInUrl ? (
        <a className="button primary" href={signInUrl}>
          Sign in with GitHub
        </a>
      ) : (
        <p className="banner banner-warn">
          Sign-in is not configured on this server. An administrator must set <code>GITHUB_OAUTH_CLIENT_ID</code> and{' '}
          <code>GITHUB_OAUTH_CLIENT_SECRET</code> (see docs/integrations/github-app.md).
        </p>
      )}
    </main>
  );
}
