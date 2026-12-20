package com.example.apiguardian.analysis.domain;

import java.util.Map;

/**
 * Inputs that can change classification without changing the diff: organizational policy
 * overrides keyed by rule ID. The policy version is recorded on every analysis.
 */
public record CompatibilityContext(String policyVersion, Map<String, Compatibility> overrides) {

    public CompatibilityContext {
        overrides = overrides == null ? Map.of() : Map.copyOf(overrides);
    }

    public static CompatibilityContext defaults() {
        return new CompatibilityContext("builtin-default", Map.of());
    }
}
