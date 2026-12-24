package com.example.apiguardian.agent.domain;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Deterministic baseline test plan: one scenario per breaking, potentially breaking or unknown
 * root cause, shaped by the change's direction. The agent may add to it but cannot drop these.
 */
public final class TestPlanGenerator {

    public static final String GENERATOR = "baseline-v1";
    private static final List<String> ORDER = List.of("BREAKING", "POTENTIALLY_BREAKING", "UNKNOWN");

    /** The finding fields the generator needs. */
    public record FindingInput(String fingerprint, String rootCauseKey, String ruleId, String compatibility,
                               String direction, String changeType, String title, String operation,
                               String location, String baseValue, String headValue, String remediation) {
    }

    public TestPlan generate(String analysisId, List<FindingInput> findings) {
        Map<String, List<FindingInput>> byRoot = new LinkedHashMap<>();
        findings.stream()
                .filter(f -> ORDER.contains(f.compatibility()))
                .sorted(Comparator.comparingInt((FindingInput f) -> ORDER.indexOf(f.compatibility())))
                .forEach(f -> byRoot.computeIfAbsent(f.rootCauseKey(), k -> new ArrayList<>()).add(f));
        List<TestPlan.Scenario> scenarios = new ArrayList<>();
        int n = 1;
        for (List<FindingInput> group : byRoot.values()) {
            FindingInput f = group.getFirst();
            List<String> operations = group.stream().map(FindingInput::operation).distinct().toList();
            List<String> fingerprints = group.stream().map(FindingInput::fingerprint).toList();
            scenarios.add(new TestPlan.Scenario("S" + n++, title(f), String.join(", ", operations), kind(f),
                    "BREAKING".equals(f.compatibility()) ? "HIGH" : "MEDIUM", fingerprints, steps(f, operations),
                    expected(f), "PLANNED", "BASELINE"));
        }
        return new TestPlan(analysisId, GENERATOR, scenarios);
    }

    private static String kind(FindingInput f) {
        return switch (String.valueOf(f.direction())) {
            case "REQUEST" -> "BACKWARD_COMPATIBLE_REQUEST";
            case "RESPONSE" -> "CONSUMER_DESERIALIZATION";
            default -> "OPERATION_AVAILABILITY";
        };
    }

    private static String title(FindingInput f) {
        return switch (String.valueOf(f.direction())) {
            case "REQUEST" -> "Existing clients' requests still succeed: " + f.title();
            case "RESPONSE" -> "Existing consumers still read the response: " + f.title();
            default -> "Existing callers of the operation: " + f.title();
        };
    }

    private static List<String> steps(FindingInput f, List<String> operations) {
        String op = operations.getFirst();
        String at = f.location() == null || f.location().isBlank() ? "" : " (" + f.location() + ")";
        return switch (String.valueOf(f.direction())) {
            case "REQUEST" -> List.of(
                    "Build a request to " + op + " exactly as a client of the base contract would" + at
                            + (f.baseValue() != null ? ", using " + f.baseValue() : "") + ".",
                    "Send it to the head version of the service.",
                    "Record the status code and validation errors.");
            case "RESPONSE" -> List.of(
                    "Call " + op + " on the head version of the service.",
                    "Deserialize the response with a client generated from the base contract" + at + ".",
                    "Check every field the base contract documents is still present and parsable.");
            default -> List.of(
                    "Call " + op + " as an existing client of the base contract would.",
                    "Record the status code.");
        };
    }

    private static String expected(FindingInput f) {
        String compatible = switch (String.valueOf(f.direction())) {
            case "REQUEST" -> "The request is accepted as before";
            case "RESPONSE" -> "The base-contract client parses the response without error";
            default -> "The operation is still available";
        };
        return compatible + ". If it is not, the change is breaking for existing clients"
                + (f.remediation() != null ? "; recommended action: " + f.remediation() : ".");
    }
}
