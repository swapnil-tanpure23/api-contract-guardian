package com.example.apiguardian.analysis.domain;

import java.util.Optional;

/**
 * Strategy: classify a single semantic change. Rules are evaluated in catalog order and the first
 * rule that {@link #matches matches} wins, so more specific rules must come first.
 */
public interface CompatibilityRule {

    /** Stable identifier, e.g. {@code CG-REQ-013}. Never reuse an ID for a different meaning. */
    String ruleId();

    boolean matches(ContractChange change);

    /** Produces the finding, applying any policy override from the context. */
    Optional<ContractFinding> evaluate(ContractChange change, CompatibilityContext context);
}
