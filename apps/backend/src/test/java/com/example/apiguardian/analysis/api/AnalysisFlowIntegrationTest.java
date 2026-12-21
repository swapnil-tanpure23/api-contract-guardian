package com.example.apiguardian.analysis.api;

import static com.example.apiguardian.support.Fixtures.sample;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.example.apiguardian.analysis.application.AnalysisWorker;
import com.example.apiguardian.analysis.infrastructure.AnalysisJobQueue;
import com.example.apiguardian.support.IntegrationTest;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * End-to-end over HTTP + real PostgreSQL: register repository and specification, upload base/head
 * snapshots, request analysis, run the worker, read evidence-backed findings.
 */
class AnalysisFlowIntegrationTest extends IntegrationTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper json;
    @Autowired
    AnalysisWorker worker;
    @Autowired
    AnalysisJobQueue queue;

    UUID org;

    @BeforeEach
    void setUp() {
        worker.poll(); // drain anything left by other tests
        org = createOrganization("Acme " + UUID.randomUUID());
    }

    @Test
    void detectsBreakingChangesEndToEnd() throws Exception {
        Setup s = setUpSpecification(org, "payments-service");

        JsonNode requested = body(perform(org, post("/api/v1/analyses")
                .header("Idempotency-Key", "pr-42-" + UUID.randomUUID())
                .content(json.writeValueAsString(Map.of("specificationId", s.specId, "baseSnapshotId", s.base,
                        "headSnapshotId", s.head, "pullRequestNumber", 42))))
                .andExpect(status().isAccepted())
                .andExpect(header().string("Location", startsWith("/api/v1/analyses/")))
                .andExpect(jsonPath("$.status").value("QUEUED"))
                .andExpect(jsonPath("$.summary").doesNotExist()));
        String analysisId = requested.get("analysisId").asText();

        worker.poll();

        perform(org, get("/api/v1/analyses/" + analysisId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("COMPLETED"))
                .andExpect(jsonPath("$.summary.breaking").value(7))
                .andExpect(jsonPath("$.summary.potentiallyBreaking").value(3))
                .andExpect(jsonPath("$.summary.nonBreaking").value(3))
                .andExpect(jsonPath("$.aiStatus").value("NOT_REQUESTED"))
                .andExpect(jsonPath("$.ruleSetVersion").value("2026.12.1"));

        perform(org, get("/api/v1/analyses/" + analysisId + "/findings?size=100"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalItems").value(13))
                .andExpect(jsonPath("$.items[*].ruleId", hasItem("CG-REQ-013")));

        JsonNode breaking = body(perform(org, get("/api/v1/analyses/" + analysisId + "/findings?compatibility=BREAKING"))
                .andExpect(status().isOk()));
        assertThat(breaking.get("totalItems").asInt()).isEqualTo(7);
        JsonNode reference = Stream.of(json.treeToValue(breaking.get("items"), JsonNode[].class))
                .filter(f -> f.get("ruleId").asText().equals("CG-REQ-013")).findFirst().orElseThrow();
        assertThat(reference.get("headPointer").asText()).isEqualTo("/components/schemas/PaymentRequest/properties/reference");
        assertThat(reference.get("evidence").get("remediation").asText()).isNotBlank();
        assertThat(reference.get("aiContributed").asBoolean()).isFalse();
        assertThat(reference.get("baseLine").asInt()).as("line in payments-v1.yaml").isEqualTo(79);
        assertThat(reference.get("headLine").asInt()).as("line in payments-v2.yaml").isEqualTo(82);

        // legacyStatus is removed once from the shared Payment schema but affects three operations.
        List<JsonNode> legacy = Stream.of(json.treeToValue(breaking.get("items"), JsonNode[].class))
                .filter(f -> f.get("ruleId").asText().equals("CG-RES-010")).toList();
        assertThat(legacy).hasSize(3);
        assertThat(legacy.stream().map(f -> f.get("rootCauseKey").asText()).distinct()).hasSize(1);
        assertThat(legacy).allSatisfy(f -> assertThat(f.get("baseLine").asInt()).isEqualTo(96));
    }

    @Test
    void duplicateRequestsDoNotCreateDuplicateAnalyses() throws Exception {
        Setup s = setUpSpecification(org, "dup-service");
        String body = json.writeValueAsString(Map.of("specificationId", s.specId, "baseSnapshotId", s.base, "headSnapshotId", s.head));

        String first = body(perform(org, post("/api/v1/analyses").header("Idempotency-Key", "k-1").content(body))
                .andExpect(status().isAccepted())).get("analysisId").asText();
        String replay = body(perform(org, post("/api/v1/analyses").header("Idempotency-Key", "k-1").content(body))
                .andExpect(status().isAccepted())).get("analysisId").asText();
        String sameInputsNoKey = body(perform(org, post("/api/v1/analyses").content(body))
                .andExpect(status().isAccepted())).get("analysisId").asText();

        assertThat(replay).isEqualTo(first);
        assertThat(sameInputsNoKey).isEqualTo(first);

        String different = json.writeValueAsString(Map.of("specificationId", s.specId, "baseSnapshotId", s.head, "headSnapshotId", s.base));
        perform(org, post("/api/v1/analyses").header("Idempotency-Key", "k-1").content(different))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_REUSED"));
    }

    @Test
    void tenantsCannotSeeEachOthersData() throws Exception {
        Setup s = setUpSpecification(org, "private-service");
        String analysisId = body(perform(org, post("/api/v1/analyses").content(json.writeValueAsString(
                Map.of("specificationId", s.specId, "baseSnapshotId", s.base, "headSnapshotId", s.head)))))
                .get("analysisId").asText();

        UUID other = createOrganization("Other");
        perform(other, get("/api/v1/analyses/" + analysisId)).andExpect(status().isNotFound());
        perform(other, get("/api/v1/analyses/" + analysisId + "/findings")).andExpect(status().isNotFound());
        perform(other, get("/api/v1/specifications/" + s.specId)).andExpect(status().isNotFound());
        perform(other, get("/api/v1/repositories")).andExpect(jsonPath("$.totalItems").value(0));
        perform(other, post("/api/v1/analyses").content(json.writeValueAsString(
                Map.of("specificationId", s.specId, "baseSnapshotId", s.base, "headSnapshotId", s.head))))
                .andExpect(status().isNotFound());
    }

    @Test
    void requestsWithoutTenantAreRejected() throws Exception {
        mvc.perform(get("/api/v1/repositories"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"))
                .andExpect(jsonPath("$.correlationId").isNotEmpty());
        mvc.perform(get("/api/v1/repositories").header("X-Organization-Id", UUID.randomUUID().toString()))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void invalidSpecificationIsRejectedWithStructuredErrors() throws Exception {
        UUID repo = createRepository(org, "bad-spec-service");
        String specId = registerSpec(org, repo);
        perform(org, post("/api/v1/specifications/" + specId + "/snapshots").content(json.writeValueAsString(
                Map.of("content", "swagger: '2.0'\ninfo: {title: t, version: '1'}\npaths: {}"))))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("SPEC_INVALID"))
                .andExpect(jsonPath("$.errors[0].code").exists());
    }

    @Test
    void uploadingIdenticalContentIsIdempotent() throws Exception {
        UUID repo = createRepository(org, "idem-service");
        String specId = registerSpec(org, repo);
        String content = json.writeValueAsString(Map.of("content", sample("openapi/payments-v1.yaml")));
        String first = body(perform(org, post("/api/v1/specifications/" + specId + "/snapshots").content(content))
                .andExpect(status().isCreated())).get("id").asText();
        String second = body(perform(org, post("/api/v1/specifications/" + specId + "/snapshots").content(content))
                .andExpect(status().isOk())).get("id").asText();
        assertThat(second).isEqualTo(first);
    }

    @Test
    void corruptedArtifactFailsTheAnalysisInsteadOfReportingNoIssues() throws Exception {
        Setup s = setUpSpecification(org, "tamper-service");
        String headHash = jdbc.queryForObject("SELECT content_hash FROM specification_snapshot WHERE id = ?",
                String.class, UUID.fromString(s.head));
        Path artifact = ARTIFACT_ROOT.resolve(headHash.substring(0, 2)).resolve(headHash.substring(2, 4)).resolve(headHash);
        Files.writeString(artifact, sample("openapi/payments-v1.yaml")); // would otherwise yield "no changes"

        String analysisId = body(perform(org, post("/api/v1/analyses").content(json.writeValueAsString(
                Map.of("specificationId", s.specId, "baseSnapshotId", s.base, "headSnapshotId", s.head)))))
                .get("analysisId").asText();
        worker.poll();

        perform(org, get("/api/v1/analyses/" + analysisId))
                .andExpect(jsonPath("$.status").value("FAILED"))
                .andExpect(jsonPath("$.errorCode").value("ARTIFACT_INTEGRITY"))
                .andExpect(jsonPath("$.summary").doesNotExist());

        perform(org, post("/api/v1/analyses/" + analysisId + "/reprocess"))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.status").value("QUEUED"));
        Files.writeString(artifact, sample("openapi/payments-v2.yaml")); // restore the original bytes
        worker.poll();
        perform(org, get("/api/v1/analyses/" + analysisId)).andExpect(jsonPath("$.status").value("COMPLETED"));
    }

    @Test
    void aClaimedJobCannotBeClaimedTwice() throws Exception {
        Setup s = setUpSpecification(org, "claim-service");
        perform(org, post("/api/v1/analyses").content(json.writeValueAsString(
                Map.of("specificationId", s.specId, "baseSnapshotId", s.base, "headSnapshotId", s.head))))
                .andExpect(status().isAccepted());

        assertThat(queue.claimNext(Duration.ofMinutes(5))).isPresent();
        assertThat(queue.claimNext(Duration.ofMinutes(5))).isEmpty();
        jdbc.update("UPDATE analysis SET lease_expires_at = now() - interval '1 second' WHERE status = 'RUNNING'");
        assertThat(queue.claimNext(Duration.ofMinutes(5))).as("expired lease is reclaimable").isPresent();
        worker.poll();
        jdbc.update("UPDATE analysis SET status = 'FAILED' WHERE status = 'RUNNING'");
    }

    // ------------------------------------------------------------------ helpers

    record Setup(String specId, String base, String head) {
    }

    private Setup setUpSpecification(UUID tenant, String repoName) throws Exception {
        UUID repo = createRepository(tenant, repoName);
        String specId = registerSpec(tenant, repo);
        String base = upload(tenant, specId, "openapi/payments-v1.yaml", "abc1234");
        String head = upload(tenant, specId, "openapi/payments-v2.yaml", "def5678");
        return new Setup(specId, base, head);
    }

    private UUID createRepository(UUID tenant, String name) throws Exception {
        JsonNode repo = body(perform(tenant, post("/api/v1/repositories").content(json.writeValueAsString(
                Map.of("provider", "github", "owner", "acme", "name", name, "defaultBranch", "main"))))
                .andExpect(status().isCreated()));
        return UUID.fromString(repo.get("id").asText());
    }

    private String registerSpec(UUID tenant, UUID repo) throws Exception {
        return body(perform(tenant, post("/api/v1/repositories/" + repo + "/specifications")
                .content(json.writeValueAsString(Map.of("specPath", "api/openapi.yaml"))))
                .andExpect(status().isCreated())).get("id").asText();
    }

    private String upload(UUID tenant, String specId, String fixture, String commit) throws Exception {
        return body(perform(tenant, post("/api/v1/specifications/" + specId + "/snapshots").content(json.writeValueAsString(
                Map.of("content", sample(fixture), "commitSha", commit))))
                .andExpect(status().isCreated())).get("id").asText();
    }

    private ResultActions perform(UUID tenant, MockHttpServletRequestBuilder request) throws Exception {
        return mvc.perform(request.header("X-Organization-Id", tenant.toString()).contentType(MediaType.APPLICATION_JSON));
    }

    private JsonNode body(ResultActions result) throws Exception {
        return json.readTree(result.andReturn().getResponse().getContentAsString());
    }
}
