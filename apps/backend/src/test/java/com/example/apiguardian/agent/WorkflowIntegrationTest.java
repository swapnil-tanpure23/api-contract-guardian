package com.example.apiguardian.agent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.example.apiguardian.agent.application.WorkflowWorker;
import com.example.apiguardian.analysis.application.AnalysisWorker;
import com.example.apiguardian.explanation.application.AiServiceClient.AiServiceException;
import com.example.apiguardian.explanation.application.AiServiceClient.WorkflowRunRequest;
import com.example.apiguardian.explanation.application.AiServiceClient.WorkflowRunResponse;
import com.example.apiguardian.integration.github.application.GitHubApiException;
import com.example.apiguardian.support.FakeAiServiceClient;
import com.example.apiguardian.support.FakeGitHubClient;
import com.example.apiguardian.support.Fixtures;
import com.example.apiguardian.support.IntegrationTest;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * Phase 6 exit criteria, with the agent scripted (so also with a misbehaving agent): allowlisted
 * tools only, every call recorded, writes only through approval, interrupted runs resume.
 */
@TestPropertySource(properties = {
        "guardian.agents.enabled=true",
        "guardian.agents.internal-token=" + WorkflowIntegrationTest.TOKEN,
        "guardian.agents.worker.poll-interval=1h",
        "guardian.agents.worker.retry-base-delay=0s"
})
@Import(WorkflowIntegrationTest.TestAi.class)
class WorkflowIntegrationTest extends IntegrationTest {

    static final String TOKEN = "internal-test-token";
    private static final String BASE = "a".repeat(40);
    private static final String HEAD = "b".repeat(40);

    @TestConfiguration
    static class TestAi {
        @Bean
        @Primary
        FakeAiServiceClient fakeAiServiceClient() {
            return new FakeAiServiceClient();
        }
    }

    record Reply(int status, JsonNode body) {
        String error() {
            return body.path("error").path("code").asText();
        }

        JsonNode output() {
            assertThat(status).as(body.toString()).isEqualTo(200);
            return body.get("output");
        }
    }

    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper json;
    @Autowired
    AnalysisWorker analysisWorker;
    @Autowired
    WorkflowWorker worker;
    @Autowired
    FakeAiServiceClient ai;
    @Autowired
    FakeGitHubClient github;

    UUID org;
    String owner;
    String analysisId;

    @BeforeEach
    void setUp() throws Exception {
        jdbc.update("UPDATE workflow_run SET status = 'CANCELLED' WHERE status IN ('QUEUED', 'RUNNING')");
        analysisWorker.poll();
        org = createOrganization("Agents " + UUID.randomUUID());
        owner = "acme-" + UUID.randomUUID().toString().substring(0, 8);
        analysisId = pullRequestAnalysis();
    }

    // ------------------------------------------------------------------ approval gate

    @Test
    void aCommentIsPostedOnceExactlyAsApprovedAndOnlyAfterApproval() throws Exception {
        String runId = start(true);
        AtomicReference<String> firstCapability = new AtomicReference<>();
        ai.workflow(r -> {
            firstCapability.set(r.capability());
            assertThat(tool(r, "get_findings", Map.of()).output().get("total").asInt()).isEqualTo(13);
            JsonNode requested = tool(r, "request_pr_comment_approval", Map.of("body", "Reviewed text")).output();
            assertThat(requested.get("status").asText()).isEqualTo("PENDING");
            // A replayed step cannot swap the content under review.
            JsonNode replay = tool(r, "request_pr_comment_approval", Map.of("body", "Other text")).output();
            assertThat(replay.get("approvalId")).isEqualTo(requested.get("approvalId"));
            assertThat(replay.get("payloadMatchesRequest").asBoolean()).isFalse();
            Reply early = tool(r, "post_pr_comment", Map.of("approvalId", requested.get("approvalId").asText()));
            assertThat(early.status()).isEqualTo(409);
            assertThat(early.error()).isEqualTo("APPROVAL_PENDING");
            return response(r, "AWAITING_APPROVAL", Map.of());
        });
        assertThat(worker.runOnce()).isTrue();
        assertThat(run(runId).get("status").asText()).isEqualTo("AWAITING_APPROVAL");
        assertThat(github.comments(owner, "payments")).isEmpty();
        assertThat(worker.runOnce()).as("a waiting run is not claimed").isFalse();
        assertThat(callRaw(firstCapability.get(), "get_analysis", Map.of()).error()).isEqualTo("CAPABILITY_INVALID");

        JsonNode approval = body(perform(get("/api/v1/approvals").param("status", "PENDING"))).get(0);
        assertThat(approval.get("payload").asText()).isEqualTo("Reviewed text");
        assertThat(approval.get("scope").get("pullRequestNumber").asInt()).isEqualTo(42);
        String decision = "/api/v1/approvals/" + approval.get("id").asText() + "/approve";
        perform(post(decision).content(json.writeValueAsString(Map.of("payloadSha256", "0".repeat(64)))))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("PAYLOAD_CHANGED"));
        String approve = json.writeValueAsString(Map.of("payloadSha256", approval.get("payloadSha256").asText()));
        perform(post(decision).content(approve)).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("APPROVED"));
        perform(post(decision).content(approve)).andExpect(status().isConflict());

        ai.workflow(r -> {
            Map<String, Object> args = Map.of("approvalId", approval.get("id").asText());
            assertThat(callRaw(r.capability(), "post_pr_comment", Map.of("approvalId", approval.get("id").asText(),
                    "body", "Injected")).error()).isEqualTo("INVALID_ARGUMENTS");
            JsonNode posted = tool(r, "post_pr_comment", args).output();
            JsonNode again = tool(r, "post_pr_comment", args).output();
            assertThat(posted.get("alreadyExecuted").asBoolean()).isFalse();
            assertThat(again.get("alreadyExecuted").asBoolean()).isTrue();
            assertThat(again.get("result")).isEqualTo(posted.get("result"));
            return response(r, "COMPLETED", Map.of("summary", "Done"));
        });
        assertThat(worker.runOnce()).isTrue();

        JsonNode done = run(runId);
        assertThat(done.get("status").asText()).isEqualTo("COMPLETED");
        assertThat(done.get("result").get("summary").asText()).isEqualTo("Done");
        assertThat(github.comments(owner, "payments")).singleElement().satisfies(c -> {
            assertThat(c.body()).isEqualTo("Reviewed text");
            assertThat(c.pullRequestNumber()).isEqualTo(42);
        });
        JsonNode calls = body(perform(get("/api/v1/workflows/" + runId + "/tool-calls")));
        List<String> log = new ArrayList<>();
        calls.forEach(c -> log.add(c.get("toolName").asText() + ":" + c.get("status").asText() + ":"
                + c.get("approvalStatus").asText()));
        assertThat(log).containsExactly("get_findings:SUCCEEDED:NOT_REQUIRED",
                "request_pr_comment_approval:SUCCEEDED:PENDING", "request_pr_comment_approval:SUCCEEDED:PENDING",
                "post_pr_comment:DENIED:PENDING", "post_pr_comment:DENIED:MISSING",
                "post_pr_comment:SUCCEEDED:EXECUTED", "post_pr_comment:SUCCEEDED:EXECUTED");
        assertThat(jdbc.queryForList("SELECT action FROM audit_event WHERE organization_id = ? ORDER BY created_at",
                String.class, org)).contains("workflow.started", "approval.requested", "approval.approved",
                "approval.executed");
    }

    @Test
    void aRejectedCommentIsNeverPosted() throws Exception {
        String runId = start(true);
        awaitApproval("Text");
        JsonNode approval = body(perform(get("/api/v1/approvals"))).get(0);
        decide(approval, "reject").andExpect(status().isOk());
        ai.workflow(r -> {
            Reply reply = tool(r, "post_pr_comment", Map.of("approvalId", approval.get("id").asText()));
            assertThat(reply.status()).isEqualTo(403);
            assertThat(reply.error()).isEqualTo("APPROVAL_REJECTED");
            return response(r, "COMPLETED", Map.of());
        });
        worker.runOnce();
        assertThat(run(runId).get("status").asText()).isEqualTo("COMPLETED");
        assertThat(github.comments(owner, "payments")).isEmpty();
    }

    @Test
    void anAmbiguousPostIsNotRepeatedButADefiniteRefusalCanBeRetried() throws Exception {
        start(true);
        awaitApproval("Text");
        JsonNode approval = body(perform(get("/api/v1/approvals"))).get(0);
        decide(approval, "approve").andExpect(status().isOk());
        Map<String, Object> args = Map.of("approvalId", approval.get("id").asText());
        ai.workflow(r -> {
            github.failNextComment(new GitHubApiException("GITHUB_FORBIDDEN", "no permission", true));
            assertThat(tool(r, "post_pr_comment", args).error()).isEqualTo("GITHUB_REJECTED");
            github.failNextComment(new GitHubApiException("GITHUB_UNREACHABLE", "timeout", false));
            assertThat(tool(r, "post_pr_comment", args).error()).isEqualTo("EXECUTION_IN_DOUBT");
            assertThat(tool(r, "post_pr_comment", args).error()).isEqualTo("EXECUTION_IN_DOUBT");
            return response(r, "COMPLETED", Map.of());
        });
        worker.runOnce();
        assertThat(github.comments(owner, "payments")).isEmpty();
        assertThat(body(perform(get("/api/v1/approvals"))).get(0).get("status").asText()).isEqualTo("EXECUTING");
    }

    @Test
    void anApprovalFromAnotherRunIsUseless() throws Exception {
        start(true);
        awaitApproval("Text");
        JsonNode approval = body(perform(get("/api/v1/approvals"))).get(0);
        decide(approval, "approve").andExpect(status().isOk());
        perform(post("/api/v1/workflows/" + approval.get("workflowRunId").asText() + "/cancel"))
                .andExpect(status().isOk());
        start(true);
        ai.workflow(r -> {
            Reply reply = tool(r, "post_pr_comment", Map.of("approvalId", approval.get("id").asText()));
            assertThat(reply.error()).isEqualTo("APPROVAL_MISSING");
            return response(r, "COMPLETED", Map.of());
        });
        worker.runOnce();
        assertThat(github.comments(owner, "payments")).isEmpty();
    }

    // ------------------------------------------------------------------ gateway

    @Test
    void theGatewayRefusesWhatIsNotAllowedAndRecordsIt() throws Exception {
        String runId = start(false);
        github.putFile(owner, "payments", "docs/guide.md", HEAD, "# Guide\npassword: hunter2hunter2");
        ai.workflow(r -> {
            String c = r.capability();
            assertThat(callRaw(c, "run_shell", Map.of("cmd", "ls")).error()).isEqualTo("TOOL_NOT_ALLOWED");
            assertThat(callRaw(c, "get_analysis", Map.of("analysisId", UUID.randomUUID().toString())).error())
                    .as("no argument can name another analysis").isEqualTo("INVALID_ARGUMENTS");
            assertThat(callRaw(c, "get_findings", Map.of("limit", 5000)).error()).isEqualTo("INVALID_ARGUMENTS");
            assertThat(callRaw(c, "get_findings", Map.of("limit", "5")).error()).isEqualTo("INVALID_ARGUMENTS");
            for (String path : List.of(".env", "docs/secrets.yaml", "docs/server.pem", "src/Main.java")) {
                assertThat(file(c, path).error()).as(path).isEqualTo("PATH_NOT_ALLOWED");
            }
            assertThat(file(c, "docs/../.env").error()).isEqualTo("INVALID_ARGUMENTS");
            assertThat(file(c, "docs/guide.md").output().get("content").asText())
                    .isEqualTo("# Guide\npassword: [REDACTED]");
            assertThat(callRaw(c, "request_pr_comment_approval", Map.of("body", "x")).error())
                    .isEqualTo("PUBLISH_NOT_REQUESTED");
            for (String tool : List.of("get_analysis", "get_consumer_impact", "get_explanations", "generate_test_plan",
                    "get_pull_request", "get_check_status", "get_explanation_context")) {
                callRaw(c, tool, Map.of()).output();
            }
            assertThat(callRaw(c, "explain_rule", Map.of("ruleId", "CG-OP-001")).output().get("variants")).hasSize(1);
            assertThat(callRaw(c, "validate_openapi", Map.of("content", "nope")).output().get("valid").asBoolean())
                    .isFalse();
            assertThat(callRaw(c, "search_documentation", Map.of("query", "payment")).output().has("hits")).isTrue();
            return response(r, "COMPLETED", Map.of());
        });
        worker.runOnce();
        assertThat(run(runId).get("status").asText()).isEqualTo("COMPLETED");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM tool_execution WHERE workflow_run_id = ?::uuid "
                + "AND status = 'DENIED'", Integer.class, runId)).isEqualTo(10);
    }

    @Test
    void theInternalApiNeedsBothTheTokenAndACapability() throws Exception {
        mvc.perform(post("/internal/v1/tools/get_analysis").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isUnauthorized());
        int before = denied();
        assertThat(callRaw("wfc_" + "x".repeat(43), "get_analysis", Map.of()).status()).isEqualTo(403);
        assertThat(denied()).isEqualTo(before + 1);
    }

    @Test
    void theToolLogIsAppendOnly() throws Exception {
        callRaw("wfc_" + "x".repeat(43), "get_analysis", Map.of());
        assertThatThrownBy(() -> jdbc.update("DELETE FROM tool_execution"))
                .hasMessageContaining("append-only");
    }

    // ------------------------------------------------------------------ durability

    @Test
    void anInterruptedRunIsRetriedFromItsCheckpoint() throws Exception {
        String runId = start(false);
        AtomicReference<String> dead = new AtomicReference<>();
        ai.workflow(r -> {
            dead.set(r.capability());
            assertThat(checkpoint(r.capability(), r.runId()).body().get("version").asInt()).isZero();
            assertThat(save(r.capability(), r.runId(), 0, "step-1").status()).isEqualTo(200);
            assertThat(save(r.capability(), r.runId(), 0, "stale").error()).isEqualTo("CHECKPOINT_CONFLICT");
            assertThat(save(r.capability(), UUID.randomUUID().toString(), 0, "x").error()).isEqualTo("CAPABILITY_SCOPE");
            throw new AiServiceException("connection lost", true, null);
        });
        worker.runOnce();
        assertThat(run(runId).get("status").asText()).isEqualTo("QUEUED");
        assertThat(save(dead.get(), runId, 1, "late").error()).isEqualTo("CAPABILITY_INVALID");
        ai.workflow(r -> {
            JsonNode c = checkpoint(r.capability(), r.runId()).body();
            assertThat(c.get("data").asText()).isEqualTo("step-1");
            assertThat(c.get("version").asInt()).isEqualTo(1);
            return response(r, "COMPLETED", Map.of());
        });
        worker.runOnce();
        assertThat(run(runId).get("status").asText()).isEqualTo("COMPLETED");
        assertThat(run(runId).get("attempts").asInt()).isEqualTo(2);
    }

    @Test
    void retriesAreBoundedAndCancellingRevokesTheCapability() throws Exception {
        String failing = start(false);
        ai.workflow(r -> {
            throw new AiServiceException("down", true, null);
        });
        while (worker.runOnce()) {
            // until exhausted
        }
        assertThat(run(failing).get("status").asText()).isEqualTo("FAILED");
        assertThat(run(failing).get("attempts").asInt()).isEqualTo(3);

        String cancelled = start(false);
        ai.workflow(r -> {
            quietly(() -> perform(post("/api/v1/workflows/" + cancelled + "/cancel")).andExpect(status().isOk()));
            assertThat(callRaw(r.capability(), "get_analysis", Map.of()).error()).isEqualTo("CAPABILITY_INVALID");
            return response(r, "COMPLETED", Map.of());
        });
        worker.runOnce();
        assertThat(run(cancelled).get("status").asText()).isEqualTo("CANCELLED");
    }

    @Test
    void aStaleAttemptCannotOverwriteTheOneThatReplacedIt() throws Exception {
        String runId = start(false);
        ai.workflow(stale -> {
            jdbc.update("UPDATE workflow_run SET lease_expires_at = now() - interval '1 second' WHERE id = ?::uuid", runId);
            ai.workflow(current -> response(current, "COMPLETED", Map.of("summary", "current")));
            assertThat(worker.runOnce()).as("expired lease is re-claimed").isTrue();
            assertThat(callRaw(stale.capability(), "get_analysis", Map.of()).error()).isEqualTo("CAPABILITY_INVALID");
            throw new AiServiceException("late failure", false, null);
        });
        worker.runOnce();
        assertThat(run(runId).get("status").asText()).isEqualTo("COMPLETED");
        assertThat(run(runId).get("result").get("summary").asText()).isEqualTo("current");
    }

    // ------------------------------------------------------------------ results and access

    @Test
    void agentScenariosAreValidatedAndTheBaselineCannotBeDropped() throws Exception {
        String runId = start(false);
        ai.workflow(r -> {
            String real = tool(r, "get_findings", Map.of("limit", 1)).output().get("items").get(0).get("fingerprint")
                    .asText();
            return response(r, "COMPLETED", Map.of("testPlan", Map.of("scenarios", List.of(
                    scenario("Good", real, "PLANNED"), scenario("Invented finding", "made-up", "PLANNED"),
                    scenario("Claims it ran", real, "PASSED")))));
        });
        worker.runOnce();
        JsonNode result = run(runId).get("result");
        assertThat(result.get("agentScenariosAccepted").asInt()).isEqualTo(1);
        assertThat(result.get("agentScenariosRejected").asInt()).isEqualTo(2);
        List<String> agentTitles = new ArrayList<>();
        int baseline = 0;
        for (JsonNode s : result.get("testPlan").get("scenarios")) {
            assertThat(s.get("status").asText()).isEqualTo("PLANNED");
            if (s.get("source").asText().equals("AGENT")) {
                agentTitles.add(s.get("title").asText());
            } else {
                baseline++;
            }
        }
        assertThat(agentTitles).containsExactly("Good");
        assertThat(baseline).isPositive();
    }

    @Test
    void startingTwiceReturnsTheActiveRunAndTenantsAreIsolated() throws Exception {
        String runId = start(false);
        perform(post("/api/v1/analyses/" + analysisId + "/workflows").content(
                "{\"workflowType\":\"CONTRACT_REVIEW\"}")).andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(runId));
        UUID other = createOrganization("Other " + UUID.randomUUID());
        for (String path : List.of("/api/v1/workflows/" + runId, "/api/v1/workflows/" + runId + "/tool-calls",
                "/api/v1/analyses/" + analysisId + "/workflows")) {
            mvc.perform(get(path).header("X-Organization-Id", other.toString())).andExpect(status().isNotFound());
        }
    }

    // ------------------------------------------------------------------ helpers

    private static Map<String, Object> scenario(String title, String fingerprint, String status) {
        return Map.of("title", title, "operation", "GET /payments", "kind", "REGRESSION", "priority", "LOW",
                "findings", List.of(fingerprint), "steps", List.of("Do it"), "expected", "Works", "status", status,
                "source", "AGENT");
    }

    private void awaitApproval(String text) {
        ai.workflow(r -> {
            tool(r, "request_pr_comment_approval", Map.of("body", text)).output();
            return response(r, "AWAITING_APPROVAL", Map.of());
        });
        worker.runOnce();
    }

    private ResultActions decide(JsonNode approval, String verb) throws Exception {
        return perform(post("/api/v1/approvals/" + approval.get("id").asText() + "/" + verb).content(
                json.writeValueAsString(Map.of("payloadSha256", approval.get("payloadSha256").asText()))));
    }

    private static WorkflowRunResponse response(WorkflowRunRequest r, String status, Map<String, Object> result) {
        return new WorkflowRunResponse(r.runId(), status, "fake", "fake-model", "plan-tests/v1", result, null, null);
    }

    private Reply tool(WorkflowRunRequest r, String name, Map<String, Object> args) {
        return callRaw(r.capability(), name, args);
    }

    private Reply file(String capability, String path) {
        return callRaw(capability, "read_file_at_commit", Map.of("path", path, "side", "HEAD"));
    }

    private Reply callRaw(String capability, String name, Map<String, Object> args) {
        return internal(post("/internal/v1/tools/" + name), capability, args);
    }

    private Reply checkpoint(String capability, String runId) {
        return internal(get("/internal/v1/workflows/" + runId + "/checkpoint"), capability, null);
    }

    private Reply save(String capability, String runId, int version, String data) {
        return internal(put("/internal/v1/workflows/" + runId + "/checkpoint"), capability,
                Map.of("expectedVersion", version, "data", data));
    }

    private Reply internal(MockHttpServletRequestBuilder request, String capability, Object body) {
        return quietly(() -> {
            request.header("X-Internal-Token", TOKEN).header("X-Workflow-Capability", capability)
                    .header("X-Tool-Server", "contract-server").contentType(MediaType.APPLICATION_JSON);
            if (body != null) {
                request.content(json.writeValueAsString(body));
            }
            var response = mvc.perform(request).andReturn().getResponse();
            return new Reply(response.getStatus(), json.readTree(response.getContentAsString()));
        });
    }

    private static <T> T quietly(java.util.concurrent.Callable<T> work) {
        try {
            return work.call();
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    private int denied() {
        return jdbc.queryForObject("SELECT count(*) FROM tool_execution WHERE workflow_run_id IS NULL", Integer.class);
    }

    private String start(boolean publish) throws Exception {
        return body(perform(post("/api/v1/analyses/" + analysisId + "/workflows").content(json.writeValueAsString(
                Map.of("workflowType", "CONTRACT_REVIEW", "publishComment", publish))))
                .andExpect(status().isAccepted())).get("id").asText();
    }

    private JsonNode run(String id) throws Exception {
        return body(perform(get("/api/v1/workflows/" + id)).andExpect(status().isOk()));
    }

    private String pullRequestAnalysis() throws Exception {
        String repo = body(perform(post("/api/v1/repositories").content(json.writeValueAsString(Map.of("provider",
                "GITHUB", "owner", owner, "name", "payments", "defaultBranch", "main"))))).get("id").asText();
        String spec = body(perform(post("/api/v1/repositories/" + repo + "/specifications")
                .content("{\"specPath\":\"openapi.yaml\"}"))).get("id").asText();
        String base = upload(spec, "openapi/payments-v1.yaml", BASE);
        String head = upload(spec, "openapi/payments-v2.yaml", HEAD);
        String id = body(perform(post("/api/v1/analyses").content(json.writeValueAsString(Map.of("specificationId",
                spec, "baseSnapshotId", base, "headSnapshotId", head))))).get("analysisId").asText();
        analysisWorker.poll();
        jdbc.update("UPDATE analysis SET pull_request_number = 42 WHERE id = ?::uuid", id);
        jdbc.update("""
                INSERT INTO pull_request_check (id, organization_id, repository_id, specification_id,
                       pull_request_number, base_sha, head_sha, analysis_id, outcome, published_seq)
                VALUES (?, ?, ?::uuid, ?::uuid, 42, ?, ?, ?::uuid, 'ANALYSIS', 1)
                """, UUID.randomUUID(), org, repo, spec, BASE, HEAD, id);
        return id;
    }

    private String upload(String spec, String fixture, String commit) throws Exception {
        return body(perform(post("/api/v1/specifications/" + spec + "/snapshots").content(json.writeValueAsString(
                Map.of("content", Fixtures.sample(fixture), "commitSha", commit))))).get("id").asText();
    }

    private ResultActions perform(MockHttpServletRequestBuilder request) throws Exception {
        return mvc.perform(request.header("X-Organization-Id", org.toString()).contentType(MediaType.APPLICATION_JSON));
    }

    private JsonNode body(ResultActions result) throws Exception {
        return json.readTree(result.andReturn().getResponse().getContentAsString());
    }
}
