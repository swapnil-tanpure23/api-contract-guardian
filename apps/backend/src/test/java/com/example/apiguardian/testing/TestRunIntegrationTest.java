package com.example.apiguardian.testing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.example.apiguardian.analysis.application.AnalysisWorker;
import com.example.apiguardian.support.Fixtures;
import com.example.apiguardian.support.IntegrationTest;
import com.example.apiguardian.testing.application.TestRunService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** Phase 7 exit criteria: reviewed tests only, status only from the runner, nothing invented. */
@TestPropertySource(properties = {
        "guardian.testing.enabled=true",
        "guardian.testing.runner-token=" + TestRunIntegrationTest.TOKEN,
        "guardian.testing.sweep-interval=1h",
        "guardian.agents.internal-token=agents-token"
})
class TestRunIntegrationTest extends IntegrationTest {

    static final String TOKEN = "runner-test-token";

    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper json;
    @Autowired
    AnalysisWorker analysisWorker;
    @Autowired
    TestRunService service;

    UUID org;
    String repo;
    String analysisId;
    JsonNode suite;

    @BeforeEach
    void setUp() throws Exception {
        jdbc.update("UPDATE test_run SET status = 'CANCELLED' WHERE status IN ('QUEUED', 'RUNNING')");
        analysisWorker.poll();
        org = createOrganization("Tests " + UUID.randomUUID());
        repo = body(perform(post("/api/v1/repositories"), Map.of("provider", "GITHUB", "owner",
                "acme-" + UUID.randomUUID().toString().substring(0, 8), "name", "payments", "defaultBranch", "main")))
                .get("id").asText();
        String spec = body(perform(post("/api/v1/repositories/" + repo + "/specifications"),
                Map.of("specPath", "openapi.yaml"))).get("id").asText();
        analysisId = body(perform(post("/api/v1/analyses"), Map.of("specificationId", spec,
                "baseSnapshotId", upload(spec, "openapi/payments-v1.yaml"),
                "headSnapshotId", upload(spec, "openapi/payments-v2.yaml")))).get("analysisId").asText();
        analysisWorker.poll();
        suite = body(perform(post("/api/v1/analyses/" + analysisId + "/test-plans"), null).andExpect(status().isOk()));
    }

    @Test
    void theStatusOfARunComesFromTheRunnersResults() throws Exception {
        String target = target(true, Map.of("paymentId", "p1"));
        String runId = start(target);
        assertThat(analysisStatus()).isEqualTo("QUEUED");
        JsonNode job = claim();
        assertThat(job.get("runId").asText()).isEqualTo(runId);
        assertThat(job.get("tests")).hasSize(6);
        assertThat(job.get("baseUrl").asText()).isEqualTo("https://staging.example.com/api");
        assertThat(claimRaw("container").andReturn().getResponse().getStatus()).as("handed out once").isEqualTo(204);
        assertThat(analysisStatus()).isEqualTo("RUNNING");

        List<Map<String, Object>> results = new ArrayList<>();
        for (JsonNode t : job.get("tests")) {
            boolean list = t.get("path").asText().equals("/payments") && t.get("method").asText().equals("GET");
            results.add(list ? failed(t, 400, "password=hunter2hunter2 region is required") : passed(t));
        }
        report(job, results).andExpect(status().isNoContent());
        report(job, results).andExpect(status().isConflict());

        JsonNode detail = body(perform(get("/api/v1/test-runs/" + runId), null));
        assertThat(detail.at("/run/status").asText()).isEqualTo("FAILED");
        assertThat(detail.at("/run/passedTests").asInt()).isEqualTo(5);
        assertThat(detail.at("/run/failedTests").asInt()).isEqualTo(1);
        assertThat(detail.at("/failureGroups/0/category").asText()).isEqualTo("REQUEST_REJECTED");
        assertThat(detail.at("/failureGroups/0/predicted").asBoolean()).isTrue();
        assertThat(detail.toString()).contains("region is required").doesNotContain("hunter2");
        assertThat(analysisStatus()).isEqualTo("FAILED");
        perform(get("/api/v1/test-runs/" + runId + "/report"), null).andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome.failed").value(1)).andExpect(jsonPath("$.isolation").value("container"));
        assertThat(jdbc.queryForList("SELECT action FROM audit_event WHERE organization_id = ?", String.class, org))
                .contains("test_suite.generated", "test_target.created", "test_run.requested", "test_run.finished");
    }

    @Test
    void aPassWithoutEvidenceIsNotRecordedAsAPass() throws Exception {
        start(target(true, Map.of("paymentId", "p1")));
        JsonNode job = claim();
        JsonNode tests = job.get("tests");
        Map<String, Object> wrongStatus = passed(tests.get(0));
        wrongStatus.put("httpStatus", 500);
        Map<String, Object> noAssertions = passed(tests.get(1));
        noAssertions.put("assertions", List.of());
        Map<String, Object> noResponse = passed(tests.get(2));
        noResponse.remove("httpStatus");
        report(job, List.of(wrongStatus, noAssertions, noResponse, passed(tests.get(3)))).andExpect(status().isNoContent());
        JsonNode detail = body(perform(get("/api/v1/test-runs/" + job.get("runId").asText()), null));
        assertThat(detail.at("/run/status").asText()).isEqualTo("ERROR");
        List<String> seen = new ArrayList<>();
        detail.get("results").forEach(r -> seen.add(r.get("status").asText() + ":" + r.path("reason").asText()));
        assertThat(seen).containsExactly("ERROR:INCONSISTENT_RESULT", "ERROR:INCONSISTENT_RESULT",
                "ERROR:INCONSISTENT_RESULT", "PASSED:", "ERROR:NOT_REPORTED", "ERROR:NOT_REPORTED");
        UUID run = UUID.fromString(job.get("runId").asText());
        assertThatThrownBy(() -> jdbc.update("UPDATE test_run SET status = 'PASSED' WHERE id = ?", run))
                .as("the database refuses it too").isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void onlyTheReviewedSuiteRunsAndOnlyWhereAllowed() throws Exception {
        String target = target(false, Map.of());
        runRequest(target, "0".repeat(64)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("SUITE_CHANGED"));
        assertThat(body(perform(post("/api/v1/analyses/" + analysisId + "/test-plans"), null)).get("id"))
                .as("the same input gives the same suite").isEqualTo(suite.get("id"));

        String runId = start(target);
        runRequest(target, suite.get("contentSha256").asText()).andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(runId));
        JsonNode job = claim();
        assertThat(job.get("tests")).as("no data changes, no made-up IDs").singleElement()
                .satisfies(t -> assertThat(t.get("method").asText()).isEqualTo("GET"));
        report(job, List.of(passed(job.get("tests").get(0)))).andExpect(status().isNoContent());
        JsonNode run = body(perform(get("/api/v1/test-runs/" + runId), null)).get("run");
        assertThat(run.get("status").asText()).isEqualTo("PASSED");
        assertThat(run.get("skippedTests").asInt()).isEqualTo(5);

        String other = body(perform(post("/api/v1/repositories"), Map.of("provider", "GITHUB", "owner",
                "other-" + UUID.randomUUID().toString().substring(0, 8), "name", "x", "defaultBranch", "main")))
                .get("id").asText();
        String foreign = body(perform(post("/api/v1/repositories/" + other + "/test-targets"),
                Map.of("name", "x", "baseUrl", "https://x.example.com"))).get("id").asText();
        runRequest(foreign, suite.get("contentSha256").asText()).andExpect(status().isNotFound());
        perform(post("/api/v1/repositories/" + repo + "/test-targets"), Map.of("name", "bad", "baseUrl",
                "http://10.0.0.1")).andExpect(status().isBadRequest());
    }

    @Test
    void aLostRunnerEndsTheRunAsAnErrorAndIsNotRepeated() throws Exception {
        String runId = start(target(true, Map.of()));
        JsonNode job = claim();
        jdbc.update("UPDATE test_run SET lease_expires_at = now() - interval '1 second' WHERE id = ?::uuid", runId);
        service.sweep();
        JsonNode detail = body(perform(get("/api/v1/test-runs/" + runId), null));
        assertThat(detail.at("/run/status").asText()).isEqualTo("ERROR");
        assertThat(detail.at("/run/errorCode").asText()).isEqualTo("RUNNER_LOST");
        assertThat(claimRaw("container").andReturn().getResponse().getStatus()).isEqualTo(204);
        report(job, List.of()).andExpect(status().isConflict());

        String waiting = start(body(perform(get("/api/v1/repositories/" + repo + "/test-targets"), null)).get(0)
                .get("id").asText());
        jdbc.update("UPDATE test_run SET created_at = now() - interval '1 day' WHERE id = ?::uuid", waiting);
        service.sweep();
        assertThat(body(perform(get("/api/v1/test-runs/" + waiting), null)).at("/run/errorCode").asText())
                .isEqualTo("NO_RUNNER");
    }

    @Test
    void aCancelledRunStopsTheRunnerAndTakesNoResults() throws Exception {
        String runId = start(target(false, Map.of()));
        JsonNode job = claim();
        assertThat(heartbeat(job, job.get("lease").asText())).isTrue();
        assertThat(heartbeat(job, "wrong")).isFalse();
        perform(post("/api/v1/test-runs/" + runId + "/cancel"), null).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELLED"));
        assertThat(heartbeat(job, job.get("lease").asText())).isFalse();
        report(job, List.of()).andExpect(status().isConflict());
        assertThat(analysisStatus()).isEqualTo("CANCELLED");
    }

    @Test
    void theRunnerApiNeedsItsOwnTokenAndAnIsolatedRunner() throws Exception {
        start(target(false, Map.of()));
        for (String token : List.of("wrong", "agents-token")) {
            mvc.perform(post("/internal/v1/test-runner/claim").header("X-Runner-Token", token)
                            .contentType(MediaType.APPLICATION_JSON).content(claimBody("container")))
                    .andExpect(status().isUnauthorized());
        }
        claimRaw("none").andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("RUNNER_NOT_ISOLATED"));
        mvc.perform(post("/internal/v1/tools/get_analysis").header("X-Internal-Token", TOKEN)
                .contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isUnauthorized());
        JsonNode job = claim();
        Map<String, Object> unknown = passed(job.get("tests").get(0));
        unknown.put("id", "T99");
        report(job, List.of(unknown)).andExpect(status().isBadRequest());
    }

    @Test
    void anotherOrganizationSeesNothing() throws Exception {
        String target = target(false, Map.of());
        String runId = start(target);
        UUID mine = org;
        org = createOrganization("Other " + UUID.randomUUID());
        for (String path : List.of("/api/v1/test-runs/" + runId, "/api/v1/test-runs/" + runId + "/report",
                "/api/v1/analyses/" + analysisId + "/test-plans", "/api/v1/analyses/" + analysisId + "/test-runs",
                "/api/v1/test-plans/" + suite.get("id").asText() + "/postman",
                "/api/v1/repositories/" + repo + "/test-targets")) {
            perform(get(path), null).andExpect(status().isNotFound());
        }
        perform(delete("/api/v1/test-targets/" + target), null).andExpect(status().isNotFound());
        runRequest(target, suite.get("contentSha256").asText()).andExpect(status().isNotFound());
        org = mine;
        // Deleting a target ends a run that has not started instead of sending it somewhere.
        perform(delete("/api/v1/test-targets/" + target), null).andExpect(status().isNoContent());
        claimRaw("container").andExpect(status().isNoContent());
        assertThat(body(perform(get("/api/v1/test-runs/" + runId), null)).at("/run/errorCode").asText())
                .isEqualTo("TARGET_DELETED");
    }

    // ------------------------------------------------------------------ helpers

    private Map<String, Object> passed(JsonNode test) {
        int status = test.at("/expect/statuses/0").asInt();
        Map<String, Object> out = new HashMap<>(Map.of("id", test.get("id").asText(), "status", "PASSED",
                "httpStatus", status, "durationMs", 5));
        out.put("assertions", List.of(Map.of("name", "status", "outcome", "PASSED", "detail", "ok")));
        return out;
    }

    private Map<String, Object> failed(JsonNode test, int status, String excerpt) {
        return Map.of("id", test.get("id").asText(), "status", "FAILED", "reason", "STATUS", "httpStatus", status,
                "bodyExcerpt", excerpt, "assertions", List.of(Map.of("name", "status", "outcome", "FAILED",
                        "detail", "received " + status)));
    }

    private String target(boolean mutations, Map<String, String> values) throws Exception {
        return body(perform(post("/api/v1/repositories/" + repo + "/test-targets"), Map.of("name", "staging",
                "baseUrl", "https://staging.example.com/api/", "allowMutations", mutations, "parameterValues", values))
                .andExpect(status().isCreated())).get("id").asText();
    }

    private ResultActions runRequest(String target, String sha256) throws Exception {
        return perform(post("/api/v1/test-runs"), Map.of("testPlanId", suite.get("id").asText(), "targetId", target,
                "contentSha256", sha256));
    }

    private String start(String target) throws Exception {
        return body(runRequest(target, suite.get("contentSha256").asText()).andExpect(status().isAccepted()))
                .get("id").asText();
    }

    private String claimBody(String isolation) throws Exception {
        return json.writeValueAsString(Map.of("runnerId", "r1", "version", "test", "isolation", isolation));
    }

    private ResultActions claimRaw(String isolation) throws Exception {
        return mvc.perform(post("/internal/v1/test-runner/claim").header("X-Runner-Token", TOKEN)
                .contentType(MediaType.APPLICATION_JSON).content(claimBody(isolation)));
    }

    private JsonNode claim() throws Exception {
        return body(claimRaw("container").andExpect(status().isOk()));
    }

    private ResultActions report(JsonNode job, List<Map<String, Object>> results) throws Exception {
        return mvc.perform(post("/internal/v1/test-runner/runs/" + job.get("runId").asText() + "/results")
                .header("X-Runner-Token", TOKEN).header("X-Run-Lease", job.get("lease").asText())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("results", results, "durationMs", 10))));
    }

    private boolean heartbeat(JsonNode job, String lease) throws Exception {
        return body(mvc.perform(post("/internal/v1/test-runner/runs/" + job.get("runId").asText() + "/heartbeat")
                .header("X-Runner-Token", TOKEN).header("X-Run-Lease", lease))).get("active").asBoolean();
    }

    private String analysisStatus() throws Exception {
        return body(perform(get("/api/v1/analyses/" + analysisId), null)).get("testStatus").asText();
    }

    private String upload(String spec, String fixture) throws Exception {
        return body(perform(post("/api/v1/specifications/" + spec + "/snapshots"),
                Map.of("content", Fixtures.sample(fixture)))).get("id").asText();
    }

    private ResultActions perform(MockHttpServletRequestBuilder request, Object content) throws Exception {
        request.header("X-Organization-Id", org.toString()).contentType(MediaType.APPLICATION_JSON);
        if (content != null) {
            request.content(json.writeValueAsString(content));
        }
        return mvc.perform(request);
    }

    private JsonNode body(ResultActions result) throws Exception {
        return json.readTree(result.andReturn().getResponse().getContentAsString());
    }
}
