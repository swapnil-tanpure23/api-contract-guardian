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
  evidence: FindingEvidence;
  aiContributed: boolean;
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
