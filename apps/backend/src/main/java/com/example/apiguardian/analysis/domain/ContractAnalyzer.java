package com.example.apiguardian.analysis.domain;

import com.example.apiguardian.analysis.domain.rules.RuleCatalog;
import com.example.apiguardian.specification.domain.NormalizedContract;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Facade over diff + classification. Pure and deterministic: same contracts, rules and context
 * always yield the same findings in the same order.
 */
public class ContractAnalyzer {

    private final ContractDiffEngine diffEngine;
    private final List<CompatibilityRule> rules;
    private final CompatibilityRule fallback;
    private final String ruleSetVersion;

    public ContractAnalyzer(ContractDiffEngine diffEngine, List<CompatibilityRule> rules,
                            CompatibilityRule fallback, String ruleSetVersion) {
        this.diffEngine = Objects.requireNonNull(diffEngine);
        this.rules = List.copyOf(rules);
        this.fallback = Objects.requireNonNull(fallback);
        this.ruleSetVersion = Objects.requireNonNull(ruleSetVersion);
    }

    public static ContractAnalyzer withBuiltInRules() {
        return new ContractAnalyzer(new SemanticContractDiffEngine(), RuleCatalog.builtIn(),
                RuleCatalog.fallback(), RuleCatalog.VERSION);
    }

    public Result analyze(NormalizedContract base, NormalizedContract head, CompatibilityContext context) {
        List<ContractChange> changes = diffEngine.compare(base, head);
        List<ContractFinding> findings = new ArrayList<>(changes.size());
        for (ContractChange change : changes) {
            CompatibilityRule rule = rules.stream().filter(r -> r.matches(change)).findFirst().orElse(fallback);
            rule.evaluate(change, context).ifPresent(findings::add);
        }
        return new Result(ruleSetVersion, context.policyVersion(), List.copyOf(findings));
    }

    public String ruleSetVersion() {
        return ruleSetVersion;
    }

    public record Result(String ruleSetVersion, String policyVersion, List<ContractFinding> findings) {

        public Map<Compatibility, Long> summary() {
            EnumMap<Compatibility, Long> counts = new EnumMap<>(Compatibility.class);
            for (Compatibility c : Compatibility.values()) {
                counts.put(c, 0L);
            }
            findings.forEach(f -> counts.merge(f.compatibility(), 1L, Long::sum));
            return counts;
        }
    }
}
