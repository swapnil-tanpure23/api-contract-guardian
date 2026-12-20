package com.example.apiguardian.analysis.domain;

import static com.example.apiguardian.support.Fixtures.sample;
import static com.example.apiguardian.support.Fixtures.sampleContract;
import static org.assertj.core.api.Assertions.assertThat;

import com.example.apiguardian.specification.domain.NormalizedContract;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/** Fixture-pair tests (spec Phase 2 exit criteria). */
class ContractAnalyzerFixtureTest {

    private final ContractAnalyzer analyzer = ContractAnalyzer.withBuiltInRules();

    @Test
    void paymentsV1ToV2MatchesExpectedFindingsFile() throws Exception {
        JsonNode expected = new ObjectMapper().readTree(sample("expected-findings/payments-v1-to-v2.json"));

        ContractAnalyzer.Result result = analyzer.analyze(
                sampleContract("openapi/payments-v1.yaml"),
                sampleContract("openapi/payments-v2.yaml"),
                CompatibilityContext.defaults());

        assertThat(result.ruleSetVersion()).isEqualTo(expected.get("ruleSetVersion").asText());
        assertThat(result.findings()).hasSize(expected.get("totalFindings").asInt());

        Map<String, List<ContractFinding>> byRule = result.findings().stream()
                .collect(Collectors.groupingBy(ContractFinding::ruleId));
        assertThat(byRule.keySet()).containsExactlyInAnyOrderElementsOf(
                () -> expected.get("expectedFindingsByRule").fieldNames());
        expected.get("expectedFindingsByRule").fields().forEachRemaining(entry -> {
            List<ContractFinding> findings = byRule.get(entry.getKey());
            assertThat(findings).as(entry.getKey()).hasSize(entry.getValue().get("count").asInt());
            assertThat(findings).allSatisfy(f -> assertThat(f.compatibility().name())
                    .isEqualTo(entry.getValue().get("compatibility").asText()));
        });
    }

    /** Spec §25 end-to-end acceptance scenario, deterministic part. */
    @Test
    void optionalReferenceBecomingRequiredIsBreakingAndPointsToExactProperty() {
        ContractAnalyzer.Result result = analyzer.analyze(
                sampleContract("openapi/payments-v1.yaml"),
                sampleContract("openapi/payments-v2.yaml"),
                CompatibilityContext.defaults());

        ContractFinding finding = result.findings().stream()
                .filter(f -> f.ruleId().equals("CG-REQ-013"))
                .findFirst().orElseThrow();
        assertThat(finding.compatibility()).isEqualTo(Compatibility.BREAKING);
        assertThat(finding.severity()).isEqualTo(Severity.HIGH);
        assertThat(finding.operation()).isEqualTo("POST /payments");
        assertThat(finding.location()).isEqualTo("request.body[application/json].reference");
        assertThat(finding.headPointer()).isEqualTo("/components/schemas/PaymentRequest/properties/reference");
        assertThat(finding.baseValue()).isEqualTo("false");
        assertThat(finding.headValue()).isEqualTo("true");
        assertThat(finding.aiContributed()).isFalse();
        assertThat(finding.remediation()).isNotBlank();
    }

    @Test
    void formattingOnlyChangesProduceNoFindings() {
        ContractAnalyzer.Result result = analyzer.analyze(
                sampleContract("openapi/payments-v1.yaml"),
                sampleContract("openapi/payments-v1-reformatted.json"),
                CompatibilityContext.defaults());
        assertThat(result.findings()).isEmpty();
    }

    @Test
    void analysisIsReproducible() {
        NormalizedContract base = sampleContract("openapi/payments-v1.yaml");
        NormalizedContract head = sampleContract("openapi/payments-v2.yaml");
        ContractAnalyzer.Result first = analyzer.analyze(base, head, CompatibilityContext.defaults());
        ContractAnalyzer.Result second = analyzer.analyze(
                sampleContract("openapi/payments-v1.yaml"), sampleContract("openapi/payments-v2.yaml"),
                CompatibilityContext.defaults());
        assertThat(second.findings()).isEqualTo(first.findings());
        assertThat(first.findings()).extracting(ContractFinding::fingerprint).doesNotHaveDuplicates();
    }

    @Test
    void policyOverrideChangesClassificationAndIsRecorded() {
        CompatibilityContext strict = new CompatibilityContext("strict-v1",
                Map.of("CG-RES-011", Compatibility.POTENTIALLY_BREAKING));
        ContractAnalyzer.Result result = analyzer.analyze(
                sampleContract("openapi/payments-v1.yaml"), sampleContract("openapi/payments-v2.yaml"), strict);

        assertThat(result.policyVersion()).isEqualTo("strict-v1");
        assertThat(result.findings()).filteredOn(f -> f.ruleId().equals("CG-RES-011"))
                .hasSize(3)
                .allSatisfy(f -> {
                    assertThat(f.compatibility()).isEqualTo(Compatibility.POTENTIALLY_BREAKING);
                    assertThat(f.classificationSource()).isEqualTo("POLICY_OVERRIDE");
                });
    }
}
