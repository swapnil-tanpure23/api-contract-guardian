package com.example.apiguardian.analysis.domain.rules;

import com.example.apiguardian.analysis.domain.Compatibility;
import com.example.apiguardian.analysis.domain.CompatibilityContext;
import com.example.apiguardian.analysis.domain.CompatibilityRule;
import com.example.apiguardian.analysis.domain.ContractChange;
import com.example.apiguardian.analysis.domain.ContractFinding;
import java.util.List;
import java.util.Optional;

/** Matches any change no other rule matched and classifies it UNKNOWN (never as safe). */
final class FallbackRule implements CompatibilityRule {

    @Override
    public String ruleId() {
        return RuleCatalog.FALLBACK_RULE_ID;
    }

    @Override
    public boolean matches(ContractChange change) {
        return true;
    }

    @Override
    public Optional<ContractFinding> evaluate(ContractChange change, CompatibilityContext context) {
        DeclarativeRule delegate = new DeclarativeRule(ruleId(), change.type(), change.direction(), null,
                Compatibility.UNKNOWN, "Unclassified contract change",
                "No rule in rule set " + RuleCatalog.VERSION + " classifies this change.",
                List.of("Treated as UNKNOWN rather than safe."), "Review manually.");
        return delegate.evaluate(change, context);
    }
}
