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

// ---------------------------------------------------------------- consumers and impact (ADR 0008)

export interface Specification {
  id: string;
  repositoryId: string;
  specPath: string;
  createdAt: string;
}

export interface Consumer {
  id: string;
  name: string;
  serviceIdentifier: string;
  repositoryId: string | null;
  description: string | null;
  dependencyCount: number;
  createdAt: string;
  updatedAt: string;
}

export type DependencyScope = 'API' | 'OPERATION' | 'SCHEMA';
export type VerificationStatus = 'CONFIRMED' | 'INFERRED';
export type ImpactConfidence = 'CONFIRMED' | 'INFERRED' | 'POSSIBLE' | 'TRANSITIVE';

export interface Dependency {
  id: string;
  consumerId: string;
  providerSpecificationId: string;
  scope: DependencyScope;
  operation: string | null;
  fields: string[];
  openFields: string[];
  schemaPointer: string | null;
  uses: string;
  verificationStatus: VerificationStatus;
  evidenceSource: 'MANUAL' | 'CONSUMER_SPEC';
  evidenceReference: string;
  lastObservedAt: string;
  lastObservedRevision: string | null;
  knownInLatestSnapshot: boolean | null;
}

export interface SpecImport {
  importId: string;
  consumerId: string;
  providerSpecificationId: string;
  contentSha256: string;
  revision: string | null;
  operationCount: number;
  dependencies: number;
  replacedDependencies: number;
  unmatchedOperations: string[];
  checkedAgainstProvider: boolean;
  importedAt: string;
}

export interface DependencyEvidence {
  id: string;
  scope: DependencyScope;
  uses: string;
  verification: VerificationStatus;
  source: 'MANUAL' | 'CONSUMER_SPEC';
  evidenceReference: string;
  lastObservedAt: string;
  lastObservedRevision: string | null;
}

export interface ImpactFinding {
  findingId: string;
  ruleId: string;
  compatibility: Compatibility;
  title: string;
  operation: string | null;
  location: string | null;
}

export interface ConsumerRef {
  consumerId: string;
  name: string;
  serviceIdentifier: string;
}

export interface AffectedConsumer {
  consumer: ConsumerRef;
  confidence: ImpactConfidence;
  matchedFindings: number;
  breakingFindings: number;
  findings: { finding: ImpactFinding; confidence: ImpactConfidence; reason: string; dependency: DependencyEvidence }[];
}

export interface TransitiveConsumer {
  consumer: ConsumerRef;
  path: ConsumerRef[];
  via: DependencyEvidence;
  confidence: 'TRANSITIVE';
}

export type ImpactStatus =
  | 'NOT_READY'
  | 'NO_CONSUMERS_REGISTERED'
  | 'NO_RELEVANT_FINDINGS'
  | 'NO_KNOWN_IMPACT'
  | 'IMPACT_FOUND';

export interface Impact {
  analysisId: string;
  specificationId: string;
  status: ImpactStatus;
  registeredConsumers: number;
  relevantFindings: number;
  findingsTruncated: boolean;
  consumers: AffectedConsumer[];
  transitive: TransitiveConsumer[];
  findingsWithoutKnownConsumers: ImpactFinding[];
}

// ---- AI explanations and knowledge (ADR 0009) ----

export type AiStatus = 'NOT_REQUESTED' | 'PENDING' | 'RUNNING' | 'COMPLETED' | 'FALLBACK' | 'FAILED';

export interface CitationSource {
  repository?: string;
  commitSha?: string;
  path?: string;
  pointer?: string;
  line?: number;
  documentTitle?: string;
  section?: string;
}

export interface Citation {
  kind: 'FINDING' | 'CONTEXT';
  id: string;
  ruleId?: string;
  pointer?: string;
  source?: CitationSource;
}

export interface Explanation {
  findingId: string;
  rootCauseKey: string;
  summary: string;
  consumerImpact: string;
  suggestedTests: string[];
  /** GROUNDED: cites indexed specification or policy text. INSUFFICIENT: only the finding supports it. */
  evidenceStatus: 'GROUNDED' | 'INSUFFICIENT';
  citations: Citation[];
  /** MODEL: written by the AI model. TEMPLATE: built deterministically from the finding. */
  generatedBy: 'MODEL' | 'TEMPLATE';
  createdAt: string;
}

export interface Explanations {
  aiStatus: AiStatus;
  aiEnabled: boolean;
  attempts: number;
  provider?: string;
  model?: string;
  promptVersion?: string;
  errorCode?: string;
  completedAt?: string;
  explanations: Explanation[];
}

export type KnowledgeDocumentKind = 'POLICY' | 'MIGRATION_GUIDE' | 'ARCHITECTURE';

export interface KnowledgeDocument {
  id: string;
  repositoryId?: string;
  kind: KnowledgeDocumentKind;
  title: string;
  contentSha256: string;
  length: number;
  chunkCount: number;
  createdBy: string;
  createdAt: string;
}

export type WorkflowStatus = 'QUEUED' | 'RUNNING' | 'AWAITING_APPROVAL' | 'COMPLETED' | 'FAILED' | 'CANCELLED';

export interface TestScenario {
  id: string;
  title: string;
  operation?: string;
  kind: string;
  priority: 'HIGH' | 'MEDIUM' | 'LOW';
  findings: string[];
  steps: string[];
  expected: string;
  /** Nothing is executed yet: every scenario is only planned. */
  status: 'PLANNED';
  /** BASELINE: derived from the rule. AGENT: proposed by the model and validated. */
  source: 'BASELINE' | 'AGENT';
}

export interface WorkflowRun {
  id: string;
  analysisId: string;
  workflowType: 'CONTRACT_REVIEW';
  status: WorkflowStatus;
  publishComment: boolean;
  requestedBy: string;
  attempts: number;
  result?: { summary?: string; testPlan?: { scenarios: TestScenario[] } };
  provider?: string;
  model?: string;
  errorCode?: string;
  createdAt: string;
  completedAt?: string;
}

export interface ToolCall {
  id: string;
  toolName: string;
  status: 'SUCCEEDED' | 'FAILED' | 'DENIED' | 'TIMED_OUT';
  approvalStatus: string;
  durationMs: number;
  errorCode?: string;
  createdAt: string;
}

export type ApprovalStatus = 'PENDING' | 'APPROVED' | 'REJECTED' | 'EXECUTING' | 'EXECUTED' | 'EXPIRED';

export interface Approval {
  id: string;
  workflowRunId: string;
  analysisId: string;
  action: 'POST_PR_COMMENT';
  scope: { repository: string; pullRequestNumber: number; headSha: string };
  payload: string;
  payloadSha256: string;
  status: ApprovalStatus;
  requestedAt: string;
  decidedBy?: string;
  decidedAt?: string;
  decisionNote?: string;
  executedAt?: string;
}

export type TestKind = 'POSITIVE' | 'BOUNDARY' | 'SERIALIZATION' | 'NEGATIVE' | 'AUTHENTICATION';

/** A generated contract test. Data only: the runner interprets it, nothing is executed as code. */
export interface TestDefinition {
  id: string;
  name: string;
  kind: TestKind;
  operation: string;
  findings: string[];
  mutating: boolean;
  request: {
    method: string;
    path: string;
    parameters: { in: string; name: string; values: string[]; synthetic: boolean }[];
    contentType?: string;
    body?: unknown;
    sendCredentials: boolean;
  };
  expect: { statuses: string[]; bodies: Record<string, { schema: unknown; present: string[][] }> };
}

export interface TestSuite {
  id: string;
  analysisId: string;
  contentSha256: string;
  testCount: number;
  createdBy: string;
  createdAt: string;
  content: { tests: TestDefinition[]; notCovered: { operation: string; reason: string }[] };
}

export interface TestTarget {
  id: string;
  repositoryId: string;
  name: string;
  baseUrl: string;
  allowMutations: boolean;
  parameterValues: Record<string, string>;
}

export type TestRunStatus = 'QUEUED' | 'RUNNING' | 'PASSED' | 'FAILED' | 'ERROR' | 'INCONCLUSIVE' | 'CANCELLED';

export interface TestRun {
  id: string;
  analysisId: string;
  testSuiteId: string;
  targetName: string;
  baseUrl: string;
  status: TestRunStatus;
  requestedBy: string;
  runnerId?: string;
  isolation?: 'container' | 'none';
  totalTests: number;
  passedTests: number;
  failedTests: number;
  erroredTests: number;
  skippedTests: number;
  durationMs?: number;
  errorCode?: string;
  createdAt: string;
  completedAt?: string;
}

export interface TestCaseResult {
  testId: string;
  requestLine?: string;
  status: 'PASSED' | 'FAILED' | 'ERROR' | 'SKIPPED';
  reason?: string;
  message?: string;
  httpStatus?: number;
  bodyExcerpt?: string;
  assertions: { name: string; outcome: 'PASSED' | 'FAILED' | 'NOT_CHECKED'; detail?: string }[];
  durationMs?: number;
}

export interface FailureGroup {
  category: string;
  title: string;
  likelyCause: string;
  /** True when a finding of the analysis explains the failure. */
  predicted: boolean;
  tests: string[];
  findings: string[];
}

export interface TestRunDetail {
  run: TestRun;
  results: TestCaseResult[];
  failureGroups: FailureGroup[];
}
