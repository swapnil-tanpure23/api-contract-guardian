import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { api } from '../api/client';
import type { Session } from '../api/types';
import { useAccess } from '../auth/AuthContext';
import { AuthGate } from '../auth/AuthGate';

const signedOut: Session = {
  authenticated: false,
  memberships: [],
  githubSignIn: true,
  signInUrl: '/oauth2/authorization/github',
  devTenantHeader: false,
  allowOrganizationCreation: true,
};

const signedIn: Session = {
  ...signedOut,
  authenticated: true,
  user: { id: 'u1', login: 'alice', displayName: 'Alice' },
  memberships: [
    { organizationId: 'org-a', name: 'Acme', role: 'VIEWER' },
    { organizationId: 'org-b', name: 'Beta', role: 'ADMIN' },
  ],
};

type Call = { url: string; init: RequestInit };

function mockFetch(session: Session, calls: Call[] = []) {
  vi.stubGlobal(
    'fetch',
    vi.fn(async (url: string, init: RequestInit) => {
      calls.push({ url, init });
      const body = url.includes('/auth/session') ? session : { id: 'org-new', name: 'New', role: 'ADMIN' };
      return new Response(JSON.stringify(body), { status: 200, headers: { 'Content-Type': 'application/json' } });
    }),
  );
  return calls;
}

function Probe() {
  const { organization, role } = useAccess();
  return (
    <p>
      app for {organization?.name ?? 'dev'} as {role}
    </p>
  );
}

function renderGate() {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  render(
    <QueryClientProvider client={client}>
      <AuthGate>
        <Probe />
      </AuthGate>
    </QueryClientProvider>,
  );
}

describe('AuthGate', () => {
  afterEach(() => {
    vi.unstubAllGlobals();
    localStorage.clear();
    document.cookie = 'XSRF-TOKEN=; expires=Thu, 01 Jan 1970 00:00:00 GMT';
  });

  it('asks signed-out users to sign in with GitHub', async () => {
    mockFetch(signedOut);
    renderGate();
    expect(await screen.findByRole('link', { name: 'Sign in with GitHub' })).toHaveAttribute(
      'href',
      '/oauth2/authorization/github',
    );
    expect(screen.queryByText(/app for/)).not.toBeInTheDocument();
  });

  it('remembers the selected organization and sends it on requests', async () => {
    localStorage.setItem('guardian.organizationId', 'org-b');
    const calls = mockFetch(signedIn);
    renderGate();
    expect(await screen.findByText('app for Beta as ADMIN')).toBeInTheDocument();

    await api.listRepositories();
    const headers = calls.at(-1)!.init.headers as Record<string, string>;
    expect(headers['X-Organization-Id']).toBe('org-b');
  });

  it('lets a user without an organization create one, sending the CSRF token', async () => {
    document.cookie = 'XSRF-TOKEN=csrf-123';
    const calls = mockFetch({ ...signedIn, memberships: [] });
    renderGate();
    fireEvent.change(await screen.findByLabelText('Organization name'), { target: { value: 'Acme' } });
    fireEvent.click(screen.getByRole('button', { name: 'Create organization' }));

    await waitFor(() => expect(calls.some((c) => c.url === '/api/v1/organizations')).toBe(true));
    const create = calls.find((c) => c.url === '/api/v1/organizations')!;
    expect(create.init.method).toBe('POST');
    expect((create.init.headers as Record<string, string>)['X-XSRF-TOKEN']).toBe('csrf-123');
    expect(create.init.body).toBe(JSON.stringify({ name: 'Acme' }));
  });
});
