package com.example.apiguardian.analysis.domain;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;

/**
 * A classified, evidence-backed finding (spec §11.3). Immutable domain value; persistence maps it.
 *
 * @param fingerprint       stable identity: same rule + same change ⇒ same fingerprint
 * @param classificationSource {@code RULE_DEFAULT} or {@code POLICY_OVERRIDE}
 * @param aiContributed     always false for deterministic findings; AI text is stored separately
 */
public record ContractFinding(
        String fingerprint,
        String ruleId,
        ChangeType changeType,
        Direction direction,
        Compatibility compatibility,
        Severity severity,
        String title,
        String description,
        String operation,
        String location,
        String basePointer,
        String headPointer,
        String baseValue,
        String headValue,
        String clientImpact,
        List<String> assumptions,
        String remediation,
        String classificationSource,
        boolean aiContributed) {

    public ContractFinding {
        assumptions = assumptions == null ? List.of() : List.copyOf(assumptions);
    }

    public static String fingerprint(String ruleId, ContractChange change) {
        return hash(ruleId + "|" + change.identity());
    }

    /**
     * Groups findings caused by one underlying edit. A change inside a shared component schema is
     * reported once per operation that uses it; those findings share rule, pointers and values but
     * differ in operation, so they get the same key. Inline schemas have operation-specific
     * pointers and therefore stay separate.
     */
    public String rootCauseKey() {
        return hash(String.join("|", ruleId, String.valueOf(basePointer), String.valueOf(headPointer),
                String.valueOf(baseValue), String.valueOf(headValue)));
    }

    private static String hash(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash, 0, 16);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }
}
