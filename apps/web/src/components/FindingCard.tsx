import type { Explanation, Finding } from '../api/types';
import { ExplanationBlock } from './Explanation';
import { CompatibilityBadge } from './StatusBadge';

/**
 * One evidence-backed change: rule, exact location, before/after, impact, remediation.
 * {@code related} are findings with the same root cause (one edit affecting several operations).
 */
export function FindingCard({
  finding,
  related = [finding],
  explanation,
}: {
  finding: Finding;
  related?: Finding[];
  explanation?: Explanation;
}) {
  const { evidence } = finding;
  const operations = [...new Set(related.map((f) => f.operation).filter((o): o is string => !!o))];
  const lines = [
    finding.headLine !== undefined ? `head line ${finding.headLine}` : undefined,
    finding.baseLine !== undefined ? `base line ${finding.baseLine}` : undefined,
  ].filter(Boolean);
  return (
    <article className="finding" aria-labelledby={`f-${finding.id}`}>
      <header className="finding-head">
        <CompatibilityBadge value={finding.compatibility} />
        <span className="badge severity">Severity: {finding.severity}</span>
        <h3 id={`f-${finding.id}`}>{finding.title}</h3>
        <code className="rule">{finding.ruleId}</code>
      </header>

      <dl className="facts">
        {operations.length > 0 && (
          <>
            <dt>{operations.length > 1 ? `Operations (${operations.length})` : 'Operation'}</dt>
            <dd>
              {operations.map((o, i) => (
                <span key={o}>
                  {i > 0 && ', '}
                  <code>{o}</code>
                </span>
              ))}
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
              {lines.length > 0 && <span className="muted"> ({lines.join(', ')})</span>}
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
      {explanation && <ExplanationBlock explanation={explanation} />}
      <footer className="muted small">
        {evidence.classificationSource === 'POLICY_OVERRIDE' ? 'Classified by policy override' : 'Classified by rule default'}
        {' · '}
        {explanation?.generatedBy === 'MODEL'
          ? 'Deterministic classification · AI-generated explanation'
          : 'Deterministic evidence only'}
      </footer>
    </article>
  );
}
