import { COMPATIBILITY_ORDER, type Compatibility, type Finding } from '../api/types';
import { FindingCard } from './FindingCard';
import { compatibilityLabel } from './StatusBadge';

/** Findings grouped by compatibility, most severe group first. */
export function FindingsList({ findings }: { findings: Finding[] }) {
  const groups = new Map<Compatibility, Finding[]>();
  for (const f of findings) {
    const list = groups.get(f.compatibility) ?? [];
    list.push(f);
    groups.set(f.compatibility, list);
  }
  return (
    <div className="findings">
      {COMPATIBILITY_ORDER.filter((c) => groups.has(c)).map((c) => (
        <section key={c} aria-label={compatibilityLabel(c)}>
          <h2 className="group-title">
            {compatibilityLabel(c)} <span className="count">{groups.get(c)!.length}</span>
          </h2>
          {groups.get(c)!.map((f) => (
            <FindingCard key={f.id} finding={f} />
          ))}
        </section>
      ))}
    </div>
  );
}
