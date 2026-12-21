package com.example.apiguardian.analysis.domain;

import static com.example.apiguardian.support.Fixtures.contract;
import static org.assertj.core.api.Assertions.assertThat;

import com.example.apiguardian.specification.domain.NormalizedContract;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Guards against accidental quadratic behaviour on realistic large specs: 400 operations sharing
 * 100 component schemas. The bound is deliberately generous so it does not flake on slow CI.
 */
class EnginePerformanceTest {

    static String largeSpec(boolean changed) {
        StringBuilder paths = new StringBuilder();
        StringBuilder schemas = new StringBuilder();
        for (int s = 0; s < 100; s++) {
            if (s > 0) {
                schemas.append(',');
            }
            schemas.append("\"S").append(s).append("\":{\"type\":\"object\",\"required\":[\"id\"],\"properties\":{")
                    .append("\"id\":{\"type\":\"string\",\"maxLength\":").append(changed && s % 10 == 0 ? 32 : 64).append('}')
                    .append(",\"n\":{\"type\":\"integer\"},\"child\":{\"$ref\":\"#/components/schemas/S").append(s ^ 1)
                    .append("\"}}}");
        }
        for (int p = 0; p < 100; p++) {
            if (p > 0) {
                paths.append(',');
            }
            String ref = "{\"$ref\":\"#/components/schemas/S" + p + "\"}";
            String body = "{\"content\":{\"application/json\":{\"schema\":" + ref + "}}}";
            String ok = "{\"200\":{\"description\":\"ok\",\"content\":{\"application/json\":{\"schema\":" + ref + "}}}}";
            paths.append("\"/r").append(p).append("/{id}\":{")
                    .append("\"parameters\":[{\"name\":\"id\",\"in\":\"path\",\"required\":true,\"schema\":{\"type\":\"string\"}}],")
                    .append("\"get\":{\"responses\":").append(ok).append("},")
                    .append("\"put\":{\"requestBody\":").append(body).append(",\"responses\":").append(ok).append("},")
                    .append("\"patch\":{\"requestBody\":").append(body).append(",\"responses\":").append(ok).append("},")
                    .append("\"delete\":{\"responses\":{\"204\":{\"description\":\"gone\"}}}}");
        }
        return "{\"openapi\":\"3.0.3\",\"info\":{\"title\":\"big\",\"version\":\"1\"},\"paths\":{" + paths
                + "},\"components\":{\"schemas\":{" + schemas + "}}}";
    }

    @Test
    void analyzesLargeRecursiveSpecQuickly() {
        NormalizedContract base = contract(largeSpec(false));
        NormalizedContract head = contract(largeSpec(true));
        assertThat(base.operations()).hasSize(400);

        ContractAnalyzer analyzer = ContractAnalyzer.withBuiltInRules();
        long start = System.nanoTime();
        List<ContractFinding> findings = analyzer.analyze(base, head, CompatibilityContext.defaults()).findings();
        Duration elapsed = Duration.ofNanos(System.nanoTime() - start);

        assertThat(findings).isNotEmpty();
        assertThat(findings).extracting(ContractFinding::ruleId).containsOnly("CG-REQ-025", "CG-RES-023");
        assertThat(findings.stream().map(ContractFinding::rootCauseKey).distinct().count())
                .as("one root cause per changed component schema, per direction").isEqualTo(20);
        assertThat(elapsed).as("diff + classify time").isLessThan(Duration.ofSeconds(5));
    }
}
