import { COMPATIBILITY_ORDER, type Compatibility, type Explanation, type Finding } from '../api/types';
import { FindingCard } from './FindingCard';
import { compatibilityLabel } from './StatusBadge';

/** Groups findings that share a root cause, keeping first-seen order. */
export function groupByRootCause(findings: Finding[]): Finding[][] {
  const groups = new Map<string, Finding[]>();
  for (const f of findings) {
    const key = f.rootCauseKey ?? f.fingerprint;
    const list = groups.get(key) ?? [];
    list.push(f);
    groups.set(key, list);
  }
  return [...groups.values()];
}

/**
 * Findings grouped by compatibility (most severe first); within a group, one card per root
 * cause, so a single edit to a shared schema is not repeated once per operation.
 */
export function FindingsList({
  findings,
  explanations,
}: {
  findings: Finding[];
  /** Explanations by finding ID; findings sharing a root cause share one. */
  explanations?: Map<string, Explanation>;
}) {
  const byCompatibility = new Map<Compatibility, Finding[]>();
  for (const f of findings) {
    const list = byCompatibility.get(f.compatibility) ?? [];
    list.push(f);
    byCompatibility.set(f.compatibility, list);
  }
  return (
    <div className="findings">
      {COMPATIBILITY_ORDER.filter((c) => byCompatibility.has(c)).map((c) => {
        const items = byCompatibility.get(c)!;
        const causes = groupByRootCause(items);
        return (
          <section key={c} aria-label={compatibilityLabel(c)}>
            <h2 className="group-title">
              {compatibilityLabel(c)} <span className="count">{items.length}</span>
              {causes.length < items.length && (
                <span className="muted small"> from {causes.length} distinct changes</span>
              )}
            </h2>
            {causes.map(([first, ...rest]) =>
              first ? (
                <FindingCard
                  key={first.id}
                  finding={first}
                  related={[first, ...rest]}
                  explanation={explanations?.get(first.id)}
                />
              ) : null,
            )}
          </section>
        );
      })}
    </div>
  );
}
