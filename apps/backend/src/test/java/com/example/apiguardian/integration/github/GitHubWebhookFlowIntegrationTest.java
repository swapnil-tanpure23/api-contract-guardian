package com.example.apiguardian.integration.github;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.example.apiguardian.analysis.application.AnalysisWorker;
import com.example.apiguardian.integration.github.application.GitHubApiException;
import com.example.apiguardian.integration.github.application.GitHubWorkers;
import com.example.apiguardian.integration.github.domain.CheckRun;
import com.example.apiguardian.integration.github.domain.WebhookSignature;
import com.example.apiguardian.support.FakeGitHubClient;
import com.example.apiguardian.support.Fixtures;
import com.example.apiguardian.support.IntegrationTest;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

/**
 * Spec §31 acceptance flow over the GitHub path: a signed pull_request webhook is acknowledged,
 * the analysis runs asynchronously, and exactly one check run is created and then updated.
 */
class GitHubWebhookFlowIntegrationTest extends IntegrationTest {

    private static final String SPEC_PATH = "api/openapi.yaml";

    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper json;
    @Autowired
    FakeGitHubClient github;
    @Autowired
    GitHubWorkers workers;
    @Autowired
    AnalysisWorker analysisWorker;

    UUID org;
    String owner;
    long repoExternalId;
    long installationId;

    @BeforeEach
    void setUp() throws Exception {
        drain();
        org = createOrganization("Acme " + UUID.randomUUID());
        owner = "acme-" + UUID.randomUUID().toString().substring(0, 8);
        repoExternalId = ThreadLocalRandom.current().nextLong(1, Long.MAX_VALUE / 2);
        installationId = ThreadLocalRandom.current().nextLong(1, 1_000_000);
        String repositoryId = body(api(post("/api/v1/repositories").content(json.writeValueAsString(Map.of(
                "provider", "GITHUB", "owner", owner, "name", "payments", "defaultBranch", "main",
                "externalRepositoryId", Long.toString(repoExternalId), "installationId", Long.toString(installationId)))))
                .andExpect(status().isCreated())).get("id").asText();
        api(post("/api/v1/repositories/" + repositoryId + "/specifications")
                .content(json.writeValueAsString(Map.of("specPath", SPEC_PATH))))
                .andExpect(status().isCreated());
    }

    @Test
    void pullRequestIsAnalyzedAndOneCheckRunIsCreatedThenCompleted() throws Exception {
        String base = sha(), head = sha();
        github.putFile(owner, "payments", SPEC_PATH, base, Fixtures.sample("openapi/payments-v1.yaml"));
        github.putFile(owner, "payments", SPEC_PATH, head, Fixtures.sample("openapi/payments-v2.yaml"));

        String delivery = UUID.randomUUID().toString();
        webhook(delivery, pullRequest("opened", base, head)).andExpect(status().isAccepted())
                .andExpect(jsonPath("$.result").value("ACCEPTED"));
        webhook(delivery, pullRequest("opened", base, head)).andExpect(status().isAccepted())
                .andExpect(jsonPath("$.result").value("DUPLICATE"));

        workers.pollDeliveries();     // fetch files, snapshot, request analysis, queue check
        workers.pollChecks();         // publish "in progress"
        analysisWorker.poll();        // deterministic analysis (outbox bump in the same transaction)
        workers.pollChecks();         // publish the completed result

        List<FakeGitHubClient.Published> runs = github.published(owner, "payments");
        assertThat(runs).hasSize(2);
        assertThat(runs.get(0).created()).isTrue();
        assertThat(runs.get(0).checkRun().status()).isEqualTo("in_progress");
        assertThat(runs.get(1).created()).as("second publication updates the same check run").isFalse();
        assertThat(runs.get(1).checkRunId()).isEqualTo(runs.get(0).checkRunId());

        CheckRun done = runs.get(1).checkRun();
        assertThat(done.headSha()).isEqualTo(head);
        assertThat(done.conclusion()).isEqualTo("failure");
        assertThat(done.title()).isEqualTo("7 breaking changes (13 findings)");
        assertThat(done.text()).contains("CG-REQ-013", "Request property became required")
                .contains("https://github.example/" + owner + "/payments/blob/" + head + "/" + SPEC_PATH + "#L82")
                .as("legacyStatus removal is one root cause listing three operations")
                .contains("`GET /payments`, `POST /payments`, `GET /payments/{paymentId}`");
        assertThat(done.detailsUrl()).isNull();

        JsonNode checks = body(api(get("/api/v1/integrations/github/checks")).andExpect(status().isOk()));
        assertThat(checks.get("totalItems").asInt()).isEqualTo(1);
        JsonNode check = checks.get("items").get(0);
        assertThat(check.get("publication").asText()).isEqualTo("PUBLISHED");
        assertThat(check.get("conclusion").asText()).isEqualTo("failure");
        String analysisId = check.get("analysisId").asText();

        api(get("/api/v1/analyses/" + analysisId)).andExpect(jsonPath("$.pullRequestNumber").value(42))
                .andExpect(jsonPath("$.headCommit").value(head))
                .andExpect(jsonPath("$.summary.breaking").value(7));

        // A redelivery under a new delivery ID for the same head commit changes nothing.
        webhook(UUID.randomUUID().toString(), pullRequest("synchronize", base, head)).andExpect(status().isAccepted());
        workers.pollDeliveries();
        workers.pollChecks();
        assertThat(github.published(owner, "payments")).hasSize(2);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM analysis WHERE organization_id = ?", Integer.class, org))
                .isEqualTo(1);

        JsonNode deliveries = body(api(get("/api/v1/integrations/github/deliveries")).andExpect(status().isOk()));
        assertThat(deliveries.get("totalItems").asInt()).isEqualTo(2);
        assertThat(deliveries.get("items").findValuesAsText("status")).containsOnly("PROCESSED");
    }

    @Test
    void unchangedSpecificationPassesAndInvalidHeadFailsTheCheck() throws Exception {
        String base = sha(), same = sha(), broken = sha();
        String v1 = Fixtures.sample("openapi/payments-v1.yaml");
        github.putFile(owner, "payments", SPEC_PATH, base, v1);
        github.putFile(owner, "payments", SPEC_PATH, same, v1);
        github.putFile(owner, "payments", SPEC_PATH, broken, "openapi: 3.0.3\npaths: [not, a, map]\n");

        webhook(UUID.randomUUID().toString(), pullRequest("opened", base, same)).andExpect(status().isAccepted());
        webhook(UUID.randomUUID().toString(), pullRequest("synchronize", base, broken)).andExpect(status().isAccepted());
        drain();

        List<CheckRun> completed = github.published(owner, "payments").stream()
                .map(FakeGitHubClient.Published::checkRun).filter(CheckRun::completed).toList();
        assertThat(completed).extracting(CheckRun::headSha, CheckRun::conclusion, CheckRun::title)
                .containsExactlyInAnyOrder(
                        tuple(same, "success", "No contract changes"),
                        tuple(broken, "failure", "API specification is invalid"));
    }

    @Test
    void eventsForUnregisteredOrMismatchedRepositoriesAreIgnored() throws Exception {
        String base = sha(), head = sha();
        Map<String, Object> other = pullRequest("opened", base, head);
        ((Map<String, Object>) other.get("repository")).put("id", repoExternalId + 1);
        webhook(UUID.randomUUID().toString(), other).andExpect(status().isAccepted());

        Map<String, Object> wrongInstallation = pullRequest("opened", base, head);
        ((Map<String, Object>) wrongInstallation.get("installation")).put("id", installationId + 1);
        webhook(UUID.randomUUID().toString(), wrongInstallation).andExpect(status().isAccepted());

        workers.pollDeliveries();
        assertThat(jdbc.queryForList("SELECT outcome FROM webhook_delivery WHERE repository_external_id IN (?, ?)"
                        + " AND status = 'IGNORED'", String.class, Long.toString(repoExternalId),
                Long.toString(repoExternalId + 1)))
                .containsExactlyInAnyOrder("REPOSITORY_NOT_REGISTERED", "INSTALLATION_MISMATCH");
        assertThat(github.published(owner, "payments")).isEmpty();
    }

    @Test
    void transientFailuresRetryAndPermanentFailuresAreDeadLetteredAndRecoverable() throws Exception {
        String base = sha(), head = sha();
        github.putFile(owner, "payments", SPEC_PATH, base, Fixtures.sample("openapi/payments-v1.yaml"));
        github.putFile(owner, "payments", SPEC_PATH, head, Fixtures.sample("openapi/payments-v2.yaml"));
        webhook(UUID.randomUUID().toString(), pullRequest("opened", base, head)).andExpect(status().isAccepted());

        // Retry delay is 0 in tests, so one tick sees: transient failure -> retry -> permanent failure.
        github.failNext(new GitHubApiException("GITHUB_UNAVAILABLE", "HTTP 502", false),
                new GitHubApiException("GITHUB_FORBIDDEN", "HTTP 403", true));
        workers.pollDeliveries();
        assertThat(deliveryStatus()).isEqualTo("FAILED");
        assertThat(jdbc.queryForObject("SELECT attempts FROM webhook_delivery WHERE repository_external_id = ?",
                Integer.class, Long.toString(repoExternalId))).isEqualTo(2);

        JsonNode failed = body(api(get("/api/v1/integrations/github/deliveries?status=FAILED")).andExpect(status().isOk()));
        assertThat(failed.get("totalItems").asInt()).isEqualTo(1);
        JsonNode item = failed.get("items").get(0);
        assertThat(item.get("errorCode").asText()).isEqualTo("GITHUB_FORBIDDEN");

        api(post("/api/v1/integrations/github/deliveries/" + item.get("id").asText() + "/redeliver"))
                .andExpect(status().isAccepted());
        UUID otherOrg = createOrganization("Other");
        mvc.perform(post("/api/v1/integrations/github/deliveries/" + item.get("id").asText() + "/redeliver")
                        .header("X-Organization-Id", otherOrg.toString()))
                .andExpect(status().isConflict());

        drain();
        assertThat(deliveryStatus()).isEqualTo("PROCESSED");
        assertThat(github.published(owner, "payments")).last()
                .satisfies(p -> assertThat(p.checkRun().conclusion()).isEqualTo("failure"));
    }

    @Test
    void rejectsUnsignedOrForgedWebhooks() throws Exception {
        byte[] payload = json.writeValueAsBytes(pullRequest("opened", sha(), sha()));
        mvc.perform(post("/api/v1/webhooks/github").contentType(MediaType.APPLICATION_JSON).content(payload)
                        .header("X-GitHub-Delivery", UUID.randomUUID().toString()).header("X-GitHub-Event", "pull_request"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("WEBHOOK_SIGNATURE_INVALID"));
        mvc.perform(post("/api/v1/webhooks/github").contentType(MediaType.APPLICATION_JSON).content(payload)
                        .header("X-GitHub-Delivery", UUID.randomUUID().toString()).header("X-GitHub-Event", "pull_request")
                        .header("X-Hub-Signature-256", WebhookSignature.sign("wrong-secret", payload)))
                .andExpect(status().isUnauthorized());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM webhook_delivery WHERE repository_external_id = ?",
                Integer.class, Long.toString(repoExternalId))).isZero();
    }

    // ------------------------------------------------------------------ helpers

    private void drain() {
        for (int i = 0; i < 5; i++) {
            workers.pollDeliveries();
            analysisWorker.poll();
            workers.pollChecks();
        }
    }

    private String deliveryStatus() {
        return jdbc.queryForObject("SELECT status FROM webhook_delivery WHERE repository_external_id = ?", String.class,
                Long.toString(repoExternalId));
    }

    private Map<String, Object> pullRequest(String action, String base, String head) {
        Map<String, Object> repository = new java.util.HashMap<>(Map.of("id", repoExternalId,
                "full_name", owner + "/payments", "name", "payments"));
        Map<String, Object> installation = new java.util.HashMap<>(Map.of("id", installationId));
        return new java.util.HashMap<>(Map.of(
                "action", action,
                "number", 42,
                "installation", installation,
                "repository", repository,
                "pull_request", Map.of("number", 42, "base", Map.of("sha", base, "ref", "main"),
                        "head", Map.of("sha", head, "ref", "feature"))));
    }

    private ResultActions webhook(String deliveryId, Object payload) throws Exception {
        byte[] body = json.writeValueAsBytes(payload);
        return mvc.perform(post("/api/v1/webhooks/github").contentType(MediaType.APPLICATION_JSON).content(body)
                .header("X-GitHub-Delivery", deliveryId)
                .header("X-GitHub-Event", "pull_request")
                .header("X-Hub-Signature-256", WebhookSignature.sign(WEBHOOK_SECRET, body)));
    }

    private ResultActions api(org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder request)
            throws Exception {
        return mvc.perform(request.header("X-Organization-Id", org.toString()).contentType(MediaType.APPLICATION_JSON));
    }

    private JsonNode body(ResultActions actions) throws Exception {
        return json.readTree(actions.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    private static String sha() {
        byte[] bytes = new byte[20];
        ThreadLocalRandom.current().nextBytes(bytes);
        return HexFormat.of().formatHex(bytes);
    }
}
