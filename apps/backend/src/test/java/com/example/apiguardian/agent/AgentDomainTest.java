package com.example.apiguardian.agent;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.apiguardian.agent.application.Redactor;
import com.example.apiguardian.agent.domain.CanonicalJson;
import com.example.apiguardian.agent.domain.Capability;
import com.example.apiguardian.agent.domain.TestPlan;
import com.example.apiguardian.agent.domain.TestPlanGenerator;
import com.example.apiguardian.agent.domain.TestPlanGenerator.FindingInput;
import com.example.apiguardian.agent.domain.ToolName;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import org.junit.jupiter.api.Test;

class AgentDomainTest {

    private final ObjectMapper json = new ObjectMapper();

    @Test
    void equalArgumentsHashTheSameRegardlessOfKeyOrder() throws Exception {
        assertThat(CanonicalJson.sha256(json.readTree("{\"b\":[1,{\"y\":2,\"x\":\"é\\\"\"}],\"a\":null}")))
                .isEqualTo(CanonicalJson.sha256(json.readTree("{ \"a\": null, \"b\": [1, {\"x\":\"é\\\"\",\"y\":2}] }")));
        assertThat(CanonicalJson.sha256(json.readTree("{\"a\":1}")))
                .isNotEqualTo(CanonicalJson.sha256(json.readTree("{\"a\":\"1\"}")));
    }

    @Test
    void capabilitiesAreUniqueAndWellFormed() {
        String a = Capability.generate();
        assertThat(Capability.wellFormed(a)).isTrue();
        assertThat(a).isNotEqualTo(Capability.generate());
        assertThat(Capability.wellFormed("wfc_short")).isFalse();
        assertThat(Capability.wellFormed(null)).isFalse();
    }

    @Test
    void redactsCredentialsButKeepsOrdinaryContractText() {
        assertThat(Redactor.redact("use ghp_" + "a".repeat(36) + " now")).isEqualTo("use [REDACTED] now");
        assertThat(Redactor.redact("password: hunter2hunter2")).isEqualTo("password: [REDACTED]");
        assertThat(Redactor.redact("Authorization: Bearer abcdefghijklmnopqrstuvwxyz")).doesNotContain("abcdef");
        String schema = "token:\n  description: opaque value\n  type: string";
        assertThat(Redactor.redact(schema)).isEqualTo(schema);
    }

    @Test
    void onlyPostingIsAWriteTool() {
        assertThat(List.of(ToolName.values()).stream().filter(ToolName::write).toList())
                .containsExactly(ToolName.POST_PR_COMMENT);
    }

    @Test
    void baselineHasOneScenarioPerRiskyRootCauseWorstFirst() {
        TestPlan plan = new TestPlanGenerator().generate("a1", List.of(
                finding("f1", "r1", "POTENTIALLY_BREAKING", "REQUEST"),
                finding("f2", "r2", "NON_BREAKING", "RESPONSE"),
                finding("f3", "r3", "BREAKING", "RESPONSE"),
                finding("f4", "r3", "BREAKING", "RESPONSE")));
        assertThat(plan.scenarios()).hasSize(2);
        assertThat(plan.scenarios().get(0).findings()).containsExactly("f3", "f4");
        assertThat(plan.scenarios().get(0).priority()).isEqualTo("HIGH");
        assertThat(plan.scenarios().get(1).kind()).isEqualTo("BACKWARD_COMPATIBLE_REQUEST");
        assertThat(plan.scenarios()).allMatch(s -> s.status().equals("PLANNED"));
    }

    private static FindingInput finding(String fingerprint, String root, String compatibility, String direction) {
        return new FindingInput(fingerprint, root, "CG-REQ-001", compatibility, direction, "X", "Title", "GET /x",
                "body", null, null, "Fix it");
    }
}
