package com.example.apiguardian.analysis.domain.rules;

import com.example.apiguardian.analysis.domain.ChangeType;
import com.example.apiguardian.analysis.domain.Compatibility;
import com.example.apiguardian.analysis.domain.CompatibilityContext;
import com.example.apiguardian.analysis.domain.CompatibilityRule;
import com.example.apiguardian.analysis.domain.ContractChange;
import com.example.apiguardian.analysis.domain.ContractFinding;
import com.example.apiguardian.analysis.domain.Direction;
import java.util.List;
import java.util.Optional;
import java.util.function.Predicate;

/**
 * A rule described as data: which change it matches, its default classification and its
 * documented rationale. Rationale and assumptions are part of the output, not just comments.
 */
public record DeclarativeRule(
        String ruleId,
        ChangeType changeType,
        Direction direction,
        Predicate<ContractChange> condition,
        Compatibility compatibility,
        String title,
        String clientImpact,
        List<String> assumptions,
        String remediation) implements CompatibilityRule {

    @Override
    public boolean matches(ContractChange change) {
        return change.type() == changeType
                && (direction == null || change.direction() == direction)
                && (condition == null || condition.test(change));
    }

    @Override
    public Optional<ContractFinding> evaluate(ContractChange change, CompatibilityContext context) {
        if (!matches(change)) {
            return Optional.empty();
        }
        Compatibility override = context.overrides().get(ruleId);
        Compatibility effective = override != null ? override : compatibility;
        return Optional.of(new ContractFinding(
                ContractFinding.fingerprint(ruleId, change),
                ruleId,
                change.type(),
                change.direction(),
                effective,
                effective.defaultSeverity(),
                title,
                describe(change),
                change.operation(),
                change.location(),
                change.basePointer(),
                change.headPointer(),
                change.baseValue(),
                change.headValue(),
                clientImpact,
                assumptions,
                remediation,
                override != null ? "POLICY_OVERRIDE" : "RULE_DEFAULT",
                false));
    }

    private String describe(ContractChange change) {
        StringBuilder sb = new StringBuilder(title);
        if (change.operation() != null && !change.operation().isBlank()) {
            sb.append(" in ").append(change.operation());
        }
        if (change.location() != null && !change.location().isBlank()) {
            sb.append(" at ").append(change.location());
        }
        if (change.baseValue() != null || change.headValue() != null) {
            sb.append(" (").append(change.baseValue() == null ? "—" : change.baseValue())
                    .append(" → ").append(change.headValue() == null ? "—" : change.headValue()).append(')');
        }
        return sb.toString();
    }
}
