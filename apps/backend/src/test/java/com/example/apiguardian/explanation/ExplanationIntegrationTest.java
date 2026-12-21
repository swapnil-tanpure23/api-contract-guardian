package com.example.apiguardian.explanation;

import static com.example.apiguardian.support.Fixtures.sample;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.example.apiguardian.analysis.application.AnalysisWorker;
import com.example.apiguardian.explanation.application.AiExplanationWorker;
import com.example.apiguardian.explanation.application.AiServiceClient.ContextItem;
import com.example.apiguardian.explanation.application.AiServiceClient.ExplanationRequest;
import com.example.apiguardian.explanation.application.AiServiceClient.FindingInput;
import com.example.apiguardian.knowledge.application.KnowledgeRetriever;
import com.example.apiguardian.knowledge.application.KnowledgeService;
import com.example.apiguardian.knowledge.application.KnowledgeService.DocumentKind;
import com.example.apiguardian.knowledge.infrastructure.KnowledgeStore.StoredChunk;
import com.example.apiguardian.shared.tenant.TenantId;
import com.example.apiguardian.support.FakeAiServiceClient;
import com.example.apiguardian.support.IntegrationTest;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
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
 * Phase 5 exit criteria over HTTP + PostgreSQL: explanations cite deterministic findings and indexed
 * evidence, missing evidence is reported honestly, and AI failure never erases deterministic analysis.
 * Also runs the retrieval evaluation (src/test/resources/evals/retrieval.json) with thresholds.
 */
@TestPropertySource(properties = {
        "guardian.ai.enabled=true",
        "guardian.ai.worker.poll-interval=1h",
        "guardian.ai.worker.retry-base-delay=0s",
        "guardian.ai.worker.max-attempts=3"
})
@Import(ExplanationIntegrationTest.TestAi.class)
class ExplanationIntegrationTest extends IntegrationTest {

    @TestConfiguration
    static class TestAi {
        @Bean
        @Primary
        FakeAiServiceClient fakeAiServiceClient() {
            return new FakeAiServiceClient();
        }
    }

    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper json;
    @Autowired
    AnalysisWorker analysisWorker;
    @Autowired
    AiExplanationWorker aiWorker;
    @Autowired
    FakeAiServiceClient ai;
    @Autowired
    KnowledgeService knowledge;
    @Autowired
    KnowledgeRetriever retriever;

    UUID org;

    @BeforeEach
    void setUp() {
        analysisWorker.poll();
        aiWorker.poll();
        ai.reset();
        org = createOrganization("Explain " + UUID.randomUUID());
    }

    @Test
    void explanationsCiteFindingsAndIndexedEvidenceAndReportMissingEvidence() throws Exception {
        String repo = createRepository("payments");
        perform(post("/api/v1/knowledge/documents").content(json.writeValueAsString(Map.of(
                "kind", "POLICY", "title", "API deprecation policy", "repositoryId", repo,
                "content", "# Deprecation\n\n## Removing response fields\n\nlegacyStatus must stay deprecated for two "
                        + "releases before removal."))))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.chunkCount").value(1));
        // Another tenant's document with the same vocabulary must never reach the prompt.
        UUID other = createOrganization("Other " + UUID.randomUUID());
        knowledge.create(new TenantId(other), null, DocumentKind.POLICY, "Foreign policy",
                "# Foreign\n\n## Removing response fields\n\nlegacyStatus region JPY cancelPayment", "test");

        String analysisId = analyze(registerSpec(repo));
        JsonNode before = body(perform(get("/api/v1/analyses/" + analysisId)));
        assertThat(before.get("aiStatus").asText()).isEqualTo("PENDING");

        aiWorker.poll();

        JsonNode result = body(perform(get("/api/v1/analyses/" + analysisId + "/explanations"))
                .andExpect(status().isOk()));
        assertThat(result.get("aiStatus").asText()).isEqualTo("COMPLETED");
        assertThat(result.get("model").asText()).isEqualTo("fake-model");
        assertThat(result.get("promptVersion").asText()).isEqualTo("explain-findings/v2");
        JsonNode explanations = result.get("explanations");
        assertThat(explanations.size()).isEqualTo(jdbc.queryForObject(
                "SELECT count(*) FROM contract_finding WHERE analysis_id = ?::uuid", Integer.class, analysisId));

        // Every explanation cites its deterministic finding first; context citations carry source metadata.
        for (JsonNode e : explanations) {
            assertThat(e.get("citations").get(0).get("kind").asText()).isEqualTo("FINDING");
        }
        JsonNode legacy = findExplanation(explanations, analysisId, "legacyStatus");
        assertThat(legacy.get("evidenceStatus").asText()).isEqualTo("GROUNDED");
        List<String> titles = new ArrayList<>();
        List<String> commits = new ArrayList<>();
        for (JsonNode c : legacy.get("citations")) {
            if (c.has("source")) {
                if (c.get("source").has("documentTitle")) {
                    titles.add(c.get("source").get("documentTitle").asText());
                }
                if (c.get("source").has("commitSha")) {
                    commits.add(c.get("source").get("commitSha").asText());
                }
            }
        }
        assertThat(titles).contains("API deprecation policy").doesNotContain("Foreign policy");
        assertThat(commits).isNotEmpty().allMatch(sha -> sha.equals("a".repeat(40)) || sha.equals("b".repeat(40)));

        // The request was bounded, tenant-scoped, and linked each finding only to context it was sent.
        ExplanationRequest request = ai.requests().getFirst();
        assertThat(request.context()).hasSizeLessThanOrEqualTo(40)
                .allMatch(c -> c.text().length() <= 1500)
                .noneMatch(c -> c.text().contains("Foreign"));
        List<String> ids = request.context().stream().map(ContextItem::id).toList();
        for (FindingInput f : request.findings()) {
            assertThat(f.contextIds()).hasSizeLessThanOrEqualTo(4);
            assertThat(ids).containsAll(f.contextIds());
        }
        // One explanation request per root cause, worst first.
        assertThat(request.findings().getFirst().compatibility()).isEqualTo("BREAKING");

        // Knowledge search exposes the same retrieval for inspection.
        JsonNode hits = body(perform(get("/api/v1/analyses/" + analysisId + "/knowledge/search")
                .param("q", "legacyStatus removal")).andExpect(status().isOk()));
        assertThat(hits.get(0).get("title").asText()).isNotBlank();
    }

    @Test
    void retryableAiFailuresEndInFailedWithoutTouchingTheDeterministicResult() throws Exception {
        String analysisId = analyze(registerSpec(createRepository("payments")));
        JsonNode before = body(perform(get("/api/v1/analyses/" + analysisId)));
        Integer findingsBefore = jdbc.queryForObject("SELECT count(*) FROM contract_finding WHERE analysis_id = ?::uuid",
                Integer.class, analysisId);
        ai.mode(FakeAiServiceClient.Mode.RETRYABLE_ERROR);

        for (int i = 0; i < 3; i++) {
            Thread.sleep(5); // backoff with a 0s base is at most a millisecond
            aiWorker.poll();
        }

        JsonNode result = body(perform(get("/api/v1/analyses/" + analysisId + "/explanations")));
        assertThat(result.get("aiStatus").asText()).isEqualTo("FAILED");
        assertThat(result.get("attempts").asInt()).isEqualTo(3);
        assertThat(result.get("errorCode").asText()).isEqualTo("AI_SERVICE_ERROR");
        assertThat(result.get("explanations").size()).isZero();
        assertThat(ai.requests()).hasSize(3);

        JsonNode after = body(perform(get("/api/v1/analyses/" + analysisId)));
        assertThat(after.get("status").asText()).isEqualTo("COMPLETED");
        assertThat(after.get("summary")).isEqualTo(before.get("summary"));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM contract_finding WHERE analysis_id = ?::uuid",
                Integer.class, analysisId)).isEqualTo(findingsBefore);
        perform(get("/api/v1/analyses/" + analysisId + "/findings")).andExpect(status().isOk());

        // A permanent error is not retried; re-requesting runs the stage again.
        perform(post("/api/v1/analyses/" + analysisId + "/explanations")).andExpect(status().isAccepted());
        ai.mode(FakeAiServiceClient.Mode.PERMANENT_ERROR);
        aiWorker.poll();
        assertThat(body(perform(get("/api/v1/analyses/" + analysisId + "/explanations"))).get("attempts").asInt())
                .isEqualTo(1);
        assertThat(ai.requests()).hasSize(4);
    }

    @Test
    void providerFallbackIsStoredAsTemplateAndLabelledFallback() throws Exception {
        String analysisId = analyze(registerSpec(createRepository("payments")));
        ai.mode(FakeAiServiceClient.Mode.FALLBACK);
        aiWorker.poll();

        JsonNode result = body(perform(get("/api/v1/analyses/" + analysisId + "/explanations")));
        assertThat(result.get("aiStatus").asText()).isEqualTo("FALLBACK");
        assertThat(result.get("explanations").size()).isPositive();
        for (JsonNode e : result.get("explanations")) {
            assertThat(e.get("generatedBy").asText()).isEqualTo("TEMPLATE");
        }
    }

    @Test
    void knowledgeDocumentsAreTenantScopedAndAudited() throws Exception {
        String id = body(perform(post("/api/v1/knowledge/documents").content(json.writeValueAsString(Map.of(
                "kind", "MIGRATION_GUIDE", "title", "Guide", "content", "# Guide\n\n## Step\n\nDo it."))))
                .andExpect(status().isCreated())).get("id").asText();
        perform(get("/api/v1/knowledge/documents")).andExpect(jsonPath("$.length()").value(1));
        UUID stranger = createOrganization("Stranger " + UUID.randomUUID());
        perform(stranger, get("/api/v1/knowledge/documents/" + id)).andExpect(status().isNotFound());
        perform(stranger, delete("/api/v1/knowledge/documents/" + id)).andExpect(status().isNotFound());
        perform(post("/api/v1/knowledge/documents").content(json.writeValueAsString(Map.of(
                "kind", "NOPE", "title", "x", "content", "y")))).andExpect(status().isBadRequest());

        JsonNode reindex = body(perform(post("/api/v1/knowledge/reindex")).andExpect(status().isOk()));
        assertThat(reindex.get("documents").asInt()).isEqualTo(1);
        assertThat(reindex.get("documentChunks").asInt()).isEqualTo(1);
        perform(delete("/api/v1/knowledge/documents/" + id)).andExpect(status().isNoContent());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM knowledge_chunk WHERE organization_id = ?",
                Integer.class, org)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_event WHERE organization_id = ? AND action LIKE "
                + "'knowledge.%'", Integer.class, org)).isEqualTo(3);
    }

    @Test
    void snapshotIndexingIsIdempotentAndReusesVectorsForUnchangedEntities() throws Exception {
        String analysisId = analyze(registerSpec(createRepository("payments")));
        aiWorker.poll();
        aiWorker.poll();
        List<Map<String, Object>> state = jdbc.queryForList("SELECT chunk_count, reused_vectors FROM "
                + "knowledge_index_state WHERE organization_id = ? ORDER BY indexed_at", org);
        assertThat(state).hasSize(2);
        // The head snapshot shares most entities with the base, so their vectors are reused.
        assertThat(((Number) state.get(1).get("reused_vectors")).intValue()).isPositive();
        perform(post("/api/v1/analyses/" + analysisId + "/explanations")).andExpect(status().isAccepted());
        aiWorker.poll();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM knowledge_index_state WHERE organization_id = ?",
                Integer.class, org)).isEqualTo(2);
    }

    // ------------------------------------------------------------------ retrieval evaluation

    @Test
    void retrievalEvaluationMeetsThresholds() throws Exception {
        JsonNode eval;
        try (InputStream in = getClass().getResourceAsStream("/evals/retrieval.json")) {
            eval = json.readTree(in);
        }
        String repo = createRepository("payments");
        String otherRepo = createRepository("ledger");
        UUID otherOrg = createOrganization("Eval other " + UUID.randomUUID());
        for (JsonNode d : eval.get("documents")) {
            String scope = d.get("scope").asText();
            TenantId tenant = new TenantId("OTHER_ORGANIZATION".equals(scope) ? otherOrg : org);
            UUID repository = switch (scope) {
                case "REPOSITORY" -> UUID.fromString(repo);
                case "OTHER_REPOSITORY" -> UUID.fromString(otherRepo);
                default -> null;
            };
            knowledge.create(tenant, repository, DocumentKind.valueOf(d.get("kind").asText()), d.get("title").asText(),
                    d.get("content").asText(), "eval");
        }
        String analysisId = analyze(registerSpec(repo));
        aiWorker.poll(); // indexes both snapshots
        Map<String, Object> a = jdbc.queryForMap("SELECT base_snapshot_id, head_snapshot_id FROM analysis WHERE id = ?::uuid",
                analysisId);
        KnowledgeRetriever.Scope scope = retriever.scope(org, UUID.fromString(repo), (UUID) a.get("base_snapshot_id"),
                (UUID) a.get("head_snapshot_id"));

        int k = eval.get("thresholds").get("k").asInt();
        double recallSum = 0;
        double mrrSum = 0;
        int leaks = 0;
        Map<String, String> report = new LinkedHashMap<>();
        for (JsonNode q : eval.get("queries")) {
            List<String> expected = new ArrayList<>();
            q.get("expected").forEach(e -> expected.add(e.asText()));
            List<String> got = retriever.retrieve(scope, new KnowledgeRetriever.Query(q.get("text").asText(),
                    text(q, "operation"), text(q, "basePointer"), text(q, "headPointer")), k)
                    .stream().map(h -> id(h.chunk())).toList();
            leaks += (int) got.stream().filter(g -> g.startsWith("doc:Other ")).count();
            long found = expected.stream().filter(got::contains).count();
            recallSum += (double) found / expected.size();
            int first = -1;
            for (int i = 0; i < got.size() && first < 0; i++) {
                if (expected.contains(got.get(i))) {
                    first = i;
                }
            }
            mrrSum += first < 0 ? 0 : 1.0 / (first + 1);
            report.put(q.get("id").asText(), found + "/" + expected.size() + " " + got);
        }
        int n = eval.get("queries").size();
        double recall = recallSum / n;
        double mrr = mrrSum / n;
        System.out.printf("retrieval eval: recall@%d=%.3f mrr=%.3f leaks=%d%n", k, recall, mrr, leaks);
        report.forEach((id, line) -> System.out.println("  " + id + ": " + line));
        assertThat(leaks).as("cross-tenant or cross-repository leaks").isLessThanOrEqualTo(
                eval.get("thresholds").get("maxLeaks").asInt());
        assertThat(recall).as("recall@" + k + " " + report).isGreaterThanOrEqualTo(
                eval.get("thresholds").get("recallAtK").asDouble());
        assertThat(mrr).as("MRR " + report).isGreaterThanOrEqualTo(eval.get("thresholds").get("mrr").asDouble());
    }

    private static String id(StoredChunk c) {
        return c.source().documentTitle() != null ? "doc:" + c.source().documentTitle() + "#" + c.chunkKey()
                : "spec:" + c.pointer();
    }

    private static String text(JsonNode node, String field) {
        return node.hasNonNull(field) ? node.get(field).asText() : null;
    }

    // ------------------------------------------------------------------ helpers

    private JsonNode findExplanation(JsonNode explanations, String analysisId, String locationFragment) throws Exception {
        JsonNode findings = body(perform(get("/api/v1/analyses/" + analysisId + "/findings").param("size", "100")));
        JsonNode items = findings.get("items");
        String findingId = null;
        for (JsonNode f : items) {
            if (f.get("location").asText().contains(locationFragment)) {
                findingId = f.get("id").asText();
            }
        }
        assertThat(findingId).as("finding at " + locationFragment).isNotNull();
        for (JsonNode e : explanations) {
            if (e.get("findingId").asText().equals(findingId)) {
                return e;
            }
        }
        throw new AssertionError("no explanation for " + locationFragment);
    }

    private String analyze(String spec) throws Exception {
        String base = upload(spec, "openapi/payments-v1.yaml", "a".repeat(40));
        String head = upload(spec, "openapi/payments-v2.yaml", "b".repeat(40));
        String id = body(perform(post("/api/v1/analyses").content(json.writeValueAsString(Map.of(
                "specificationId", spec, "baseSnapshotId", base, "headSnapshotId", head)))))
                .get("analysisId").asText();
        analysisWorker.poll();
        perform(get("/api/v1/analyses/" + id)).andExpect(jsonPath("$.status").value("COMPLETED"));
        return id;
    }

    private String createRepository(String name) throws Exception {
        return body(perform(post("/api/v1/repositories").content(json.writeValueAsString(Map.of(
                "provider", "GITHUB", "owner", "acme", "name", name + "-" + UUID.randomUUID().toString().substring(0, 8),
                "defaultBranch", "main")))).andExpect(status().isCreated())).get("id").asText();
    }

    private String registerSpec(String repo) throws Exception {
        return body(perform(post("/api/v1/repositories/" + repo + "/specifications")
                .content(json.writeValueAsString(Map.of("specPath", "openapi.yaml"))))
                .andExpect(status().isCreated())).get("id").asText();
    }

    private String upload(String spec, String fixture, String commit) throws Exception {
        return body(perform(post("/api/v1/specifications/" + spec + "/snapshots").content(json.writeValueAsString(
                Map.of("content", sample(fixture), "commitSha", commit))))).get("id").asText();
    }

    private ResultActions perform(MockHttpServletRequestBuilder request) throws Exception {
        return perform(org, request);
    }

    private ResultActions perform(UUID tenant, MockHttpServletRequestBuilder request) throws Exception {
        return mvc.perform(request.header("X-Organization-Id", tenant.toString()).contentType(MediaType.APPLICATION_JSON));
    }

    private JsonNode body(ResultActions result) throws Exception {
        return json.readTree(result.andReturn().getResponse().getContentAsString());
    }
}
