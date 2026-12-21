// Mirrors the backend REST DTOs (apps/backend .../api/*Controller.java).

export type Compatibility = 'BREAKING' | 'POTENTIALLY_BREAKING' | 'NON_BREAKING' | 'INFORMATIONAL' | 'UNKNOWN';
export type AnalysisStatus = 'QUEUED' | 'RUNNING' | 'COMPLETED' | 'PARTIALLY_COMPLETED' | 'FAILED';

export const COMPATIBILITY_ORDER: Compatibility[] = [
  'BREAKING',
  'POTENTIALLY_BREAKING',
  'UNKNOWN',
  'NON_BREAKING',
  'INFORMATIONAL',
];

export interface Page<T> {
  items: T[];
  page: number;
  size: number;
  totalItems: number;
  totalPages: number;
}

export interface AnalysisSummary {
  breaking: number;
  potentiallyBreaking: number;
  nonBreaking: number;
  informational: number;
  unknown: number;
}

export interface Analysis {
  analysisId: string;
  status: AnalysisStatus;
  repositoryId: string;
  specificationId: string;
  pullRequestNumber?: number;
  baseCommit?: string;
  headCommit?: string;
  /** Absent until the analysis finished: never render unfinished work as "0 issues". */
  summary?: AnalysisSummary;
  aiStatus: string;
  testStatus: string;
  ruleSetVersion: string;
  policyVersion: string;
  attempts: number;
  errorCode?: string;
  errorMessage?: string;
  createdAt: string;
  startedAt?: string;
  completedAt?: string;
}

export interface FindingEvidence {
  clientImpact?: string;
  assumptions?: string[];
  remediation?: string;
  classificationSource?: string;
}

export interface Finding {
  id: string;
  fingerprint: string;
  ruleId: string;
  changeType: string;
  direction: 'REQUEST' | 'RESPONSE' | 'OPERATION';
  compatibility: Compatibility;
  severity: string;
  title: string;
  description: string;
  operation?: string;
  location?: string;
  basePointer?: string;
  headPointer?: string;
  baseValue?: string;
  headValue?: string;
  /** 1-based line of the element in the base / head document, when it could be located. */
  baseLine?: number;
  headLine?: number;
  /** Findings sharing this key come from one underlying edit (e.g. a shared component schema). */
  rootCauseKey: string;
  evidence: FindingEvidence;
  aiContributed: boolean;
}

export type CheckConclusion = 'success' | 'neutral' | 'failure';

/** GitHub pull-request check produced for an analysis (GET /api/v1/integrations/github/checks). */
export interface PullRequestCheck {
  id: string;
  analysisId?: string;
  pullRequestNumber: number;
  headSha: string;
  outcome: string;
  conclusion?: CheckConclusion;
  title?: string;
  /** PENDING until published to GitHub; DEAD_LETTERED when publication gave up. */
  publication: 'PENDING' | 'PUBLISHED' | 'DEAD_LETTERED';
  errorCode?: string;
  errorMessage?: string;
  updatedAt: string;
}

export interface Repository {
  id: string;
  fullName: string;
  defaultBranch: string;
  status: string;
}

/** RFC 9457 problem returned by the backend. */
export interface Problem {
  status: number;
  title?: string;
  detail?: string;
  code?: string;
  correlationId?: string;
}

export type Role = 'VIEWER' | 'MEMBER' | 'ADMIN';

export interface Membership {
  organizationId: string;
  name: string;
  role: Role;
}

/** GET /api/v1/auth/session: who is signed in and how sign-in works on this server. */
export interface Session {
  authenticated: boolean;
  user?: { id: string; login: string; displayName?: string; avatarUrl?: string };
  memberships: Membership[];
  githubSignIn: boolean;
  signInUrl?: string;
  devTenantHeader: boolean;
  allowOrganizationCreation: boolean;
}

export interface Member {
  userId: string;
  login: string;
  displayName?: string;
  avatarUrl?: string;
  role: Role;
  memberSince: string;
}

export interface AuditEvent {
  id: string;
  actorType: 'USER' | 'DEV' | 'SYSTEM';
  actorLabel: string;
  action: string;
  targetType?: string;
  targetId?: string;
  outcome: 'SUCCESS' | 'DENIED' | 'FAILURE';
  details: Record<string, unknown>;
  correlationId?: string;
  createdAt: string;
}
