import { useQuery } from '@tanstack/react-query';
import { Link } from 'react-router-dom';
import { api } from '../api/client';
import type { AffectedConsumer, Impact, ImpactConfidence, ImpactFinding } from '../api/types';
import { ErrorState, Loading } from './States';
import { compatibilityLabel } from './StatusBadge';

const CONFIDENCE: Record<ImpactConfidence, { label: string; help: string }> = {
  CONFIRMED: { label: 'Confirmed', help: 'A person registered this dependency, with evidence.' },
  INFERRED: { label: 'Inferred', help: 'Derived from the consumer’s own copy of this API.' },
  POSSIBLE: { label: 'Possible', help: 'The consumer uses this API; which parts is not recorded.' },
  TRANSITIVE: { label: 'Transitive', help: 'Reached through another affected consumer’s API.' },
};

const GROUPS: ImpactConfidence[] = ['CONFIRMED', 'INFERRED', 'POSSIBLE'];

/** UC-03: which registered consumers this analysis affects, with the evidence for each. */
export function ConsumerImpact({ analysisId }: { analysisId: string }) {
  const impact = useQuery({
    queryKey: ['impact', analysisId],
    queryFn: ({ signal }) => api.getImpact(analysisId, signal),
  });

  return (
    <section aria-labelledby="impact-title" className="impact">
      <h2 id="impact-title">Consumer impact</h2>
      {impact.isPending && <Loading label="Loading consumer impact" />}
      {impact.isError && <ErrorState error={impact.error} onRetry={() => void impact.refetch()} />}
      {impact.isSuccess && <ImpactBody impact={impact.data} />}
    </section>
  );
}

function ImpactBody({ impact }: { impact: Impact }) {
  switch (impact.status) {
    case 'NOT_READY':
      return <p className="muted">Available once the analysis completes.</p>;
    case 'NO_RELEVANT_FINDINGS':
      return <p>No change in this analysis can break an existing consumer.</p>;
    case 'NO_CONSUMERS_REGISTERED':
      return (
        <div className="banner banner-warn" role="status">
          <strong>Affected consumers are unknown.</strong> No consumer has registered a dependency on this API.{' '}
          <Link to="/consumers">Register consumers</Link> to see who these {impact.relevantFindings} change(s) affect.
        </div>
      );
    default:
      break;
  }
  return (
    <>
      {impact.status === 'NO_KNOWN_IMPACT' && (
        <p>
          No registered consumer ({impact.registeredConsumers} in total) uses the changed operations or fields.
          Consumers that are not registered are <strong>unknown</strong>.
        </p>
      )}
      {GROUPS.map((group) => {
        const consumers = impact.consumers.filter((c) => c.confidence === group);
        if (consumers.length === 0) return null;
        return (
          <div key={group}>
            <h3 className="group-title">
              <span className={`badge confidence-${group.toLowerCase()}`}>{CONFIDENCE[group].label}</span>
              <span className="count">{consumers.length}</span>
              <span className="muted small">{CONFIDENCE[group].help}</span>
            </h3>
            {consumers.map((c) => (
              <AffectedConsumerCard key={c.consumer.consumerId} consumer={c} />
            ))}
          </div>
        );
      })}
      {impact.transitive.length > 0 && (
        <div>
          <h3 className="group-title">
            <span className="badge confidence-transitive">{CONFIDENCE.TRANSITIVE.label}</span>
            <span className="count">{impact.transitive.length}</span>
            <span className="muted small">{CONFIDENCE.TRANSITIVE.help} No evidence says the change propagates.</span>
          </h3>
          <ul className="plain-list">
            {impact.transitive.map((t) => (
              <li key={t.consumer.consumerId} className="check">
                <Link to={`/consumers/${t.consumer.consumerId}`}>{t.consumer.name}</Link>{' '}
                <code className="small">{t.consumer.serviceIdentifier}</code>
                <div className="muted small">
                  Path: {[...t.path.map((p) => p.name), t.consumer.name].join(' → ')} · via {t.via.uses} (
                  {t.via.verification.toLowerCase()}: {t.via.evidenceReference})
                </div>
              </li>
            ))}
          </ul>
        </div>
      )}
      {impact.findingsWithoutKnownConsumers.length > 0 && (
        <details className="unknown-impact">
          <summary>
            {impact.findingsWithoutKnownConsumers.length} change(s) matched no registered dependency: their consumers
            are unknown
          </summary>
          <FindingRefs findings={impact.findingsWithoutKnownConsumers} />
        </details>
      )}
      {impact.findingsTruncated && (
        <p className="muted small">Only the first findings were matched; open the API for the full list.</p>
      )}
    </>
  );
}

function AffectedConsumerCard({ consumer }: { consumer: AffectedConsumer }) {
  const c = consumer;
  return (
    <details className="finding">
      <summary>
        <Link to={`/consumers/${c.consumer.consumerId}`}>{c.consumer.name}</Link>{' '}
        <code className="small">{c.consumer.serviceIdentifier}</code> ·{' '}
        <span className="muted">
          {c.matchedFindings} matching change(s)
          {c.breakingFindings > 0 ? `, ${c.breakingFindings} breaking` : ''}
        </span>
      </summary>
      <ul className="plain-list">
        {c.findings.map((m) => (
          <li key={m.finding.findingId} className="impact-match">
            <span className={`badge compat-${m.finding.compatibility.toLowerCase()}`}>
              {compatibilityLabel(m.finding.compatibility)}
            </span>{' '}
            {m.finding.title} <span className="muted small">{m.finding.ruleId}</span>
            <dl className="facts small">
              <dt>Where</dt>
              <dd>
                <code>{[m.finding.operation, m.finding.location].filter(Boolean).join(' · ') || '—'}</code>
              </dd>
              <dt>Why affected</dt>
              <dd>{m.reason}</dd>
              <dt>Evidence</dt>
              <dd>
                {CONFIDENCE[m.confidence].label} · {m.dependency.source === 'MANUAL' ? 'registered' : 'consumer spec'}:{' '}
                {m.dependency.evidenceReference}
                {m.dependency.lastObservedRevision ? ` @ ${m.dependency.lastObservedRevision}` : ''} · last observed{' '}
                {new Date(m.dependency.lastObservedAt).toLocaleDateString()}
              </dd>
            </dl>
          </li>
        ))}
      </ul>
      {c.matchedFindings > c.findings.length && (
        <p className="muted small">
          Showing {c.findings.length} of {c.matchedFindings}.
        </p>
      )}
    </details>
  );
}

function FindingRefs({ findings }: { findings: ImpactFinding[] }) {
  return (
    <ul className="plain-list small">
      {findings.slice(0, 100).map((f) => (
        <li key={f.findingId}>
          <span className={`badge compat-${f.compatibility.toLowerCase()}`}>{compatibilityLabel(f.compatibility)}</span>{' '}
          {f.title} <code>{[f.operation, f.location].filter(Boolean).join(' · ')}</code>
        </li>
      ))}
      {findings.length > 100 && <li className="muted">…and {findings.length - 100} more</li>}
    </ul>
  );
}
