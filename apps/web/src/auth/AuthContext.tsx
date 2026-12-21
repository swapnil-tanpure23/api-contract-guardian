import { createContext, useContext } from 'react';
import type { Membership, Role, Session } from '../api/types';

export interface Access {
  session: Session;
  /** The organization requests act for; undefined only in local dev-header mode. */
  organization?: Membership;
  role: Role;
  /** True when running on the backend's local trusted-header stub (no sign-in). */
  devMode: boolean;
  selectOrganization: (id: string) => void;
}

export const AuthContext = createContext<Access | undefined>(undefined);

export function useAccess(): Access {
  const access = useContext(AuthContext);
  if (!access) throw new Error('useAccess must be used inside <AuthGate>');
  return access;
}

const RANK: Record<Role, number> = { VIEWER: 0, MEMBER: 1, ADMIN: 2 };

export function hasRole(role: Role, required: Role): boolean {
  return RANK[role] >= RANK[required];
}
