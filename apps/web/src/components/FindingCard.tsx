import type { Finding } from '../api/types';
import { CompatibilityBadge } from './StatusBadge';

/** One evidence-backed finding: rule, exact location, before/after, impact, remediation. */
export function FindingCard({ finding }: { finding: Finding }) {
  const { evidence } = finding;
  return (
    <article className="finding" aria-labelledby={`f-${finding.id}`}>
      <header className="finding-head">
        <CompatibilityBadge value={finding.compatibility} />
        <span className="badge severity">Severity: {finding.severity}</span>
        <h3 id={`f-${finding.id}`}>{finding.title}</h3>
        <code className="rule">{finding.ruleId}</code>
      </header>

      <dl className="facts">
        {finding.operation && (
          <>
            <dt>Operation</dt>
            <dd>
              <code>{finding.operation}</code>
            </dd>
          </>
        )}
        {finding.location && (
          <>
            <dt>Location</dt>
            <dd>
              <code>{finding.location}</code> <span className="muted">({finding.direction.toLowerCase()})</span>
            </dd>
          </>
        )}
        {(finding.baseValue !== undefined || finding.headValue !== undefined) && (
          <>
            <dt>Change</dt>
            <dd>
              <code>{finding.baseValue ?? '—'}</code> → <code>{finding.headValue ?? '—'}</code>
            </dd>
          </>
        )}
        {(finding.headPointer || finding.basePointer) && (
          <>
            <dt>Source</dt>
            <dd>
              <code className="pointer">{finding.headPointer ?? finding.basePointer}</code>
            </dd>
          </>
        )}
      </dl>

      {evidence.clientImpact && (
        <p>
          <strong>Client impact.</strong> {evidence.clientImpact}
        </p>
      )}
      {evidence.remediation && (
        <p>
          <strong>Recommended action.</strong> {evidence.remediation}
        </p>
      )}
      {evidence.assumptions && evidence.assumptions.length > 0 && (
        <p className="muted">Assumes: {evidence.assumptions.join(' ')}</p>
      )}
      <footer className="muted small">
        {evidence.classificationSource === 'POLICY_OVERRIDE' ? 'Classified by policy override' : 'Classified by rule default'}
        {' · '}
        {finding.aiContributed ? 'AI-assisted explanation' : 'Deterministic evidence only'}
      </footer>
    </article>
  );
}
