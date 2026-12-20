import type { AnalysisStatus, Compatibility } from '../api/types';

const STATUS_LABEL: Record<AnalysisStatus, string> = {
  QUEUED: 'Queued',
  RUNNING: 'Running',
  COMPLETED: 'Completed',
  PARTIALLY_COMPLETED: 'Partial',
  FAILED: 'Failed',
};

/** Only COMPLETED is shown as success; partial results are never green. */
export function StatusBadge({ status }: { status: AnalysisStatus }) {
  return <span className={`badge status-${status.toLowerCase()}`}>{STATUS_LABEL[status]}</span>;
}

const COMPAT_LABEL: Record<Compatibility, string> = {
  BREAKING: 'Breaking',
  POTENTIALLY_BREAKING: 'Potentially breaking',
  NON_BREAKING: 'Non-breaking',
  INFORMATIONAL: 'Informational',
  UNKNOWN: 'Unknown',
};

export function compatibilityLabel(c: Compatibility): string {
  return COMPAT_LABEL[c];
}

export function CompatibilityBadge({ value }: { value: Compatibility }) {
  return <span className={`badge compat-${value.toLowerCase()}`}>{COMPAT_LABEL[value]}</span>;
}
