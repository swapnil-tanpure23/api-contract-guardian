package com.example.apiguardian.dependency;

import static com.example.apiguardian.support.Fixtures.sample;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.example.apiguardian.analysis.application.AnalysisWorker;
import com.example.apiguardian.support.IntegrationTest;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * Phase 4 exit criteria over HTTP + PostgreSQL: a contract change lists the affected consumers with
 * traceable evidence, confirmed and inferred apart, and unknown impact is reported as unknown.
 */
class ConsumerImpactIntegrationTest extends IntegrationTest {

    /** The mobile app's copy of the payments API: it reads only id and status, and calls one unknown operation. */
    private static final String MOBILE_CLIENT_SPEC = """
            openapi: 3.0.3
            info: {title: Payments client (mobile), version: '7'}
            paths:
              /payments/{id}:
                get:
                  parameters:
                    - {name: id, in: path, required: true, schema: {type: string}}
                  responses:
                    '200':
                      description: ok
                      content:
                        application/json:
                          schema:
                            type: object
                            properties:
                              id: {type: string}
                              status: {type: string, enum: [PENDING, SETTLED, FAILED]}
              /refunds:
                get:
                  responses:
                    '200': {description: ok}
            """;

    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper json;
    @Autowired
    AnalysisWorker worker;

    UUID org;

    @BeforeEach
    void setUp() {
        worker.poll();
        org = createOrganization("Impact " + UUID.randomUUID());
    }

    @Test
    void listsAffectedConsumersWithEvidenceAndMarksUnknownImpact() throws Exception {
        String paymentsRepo = createRepository("payments");
        String paymentsSpec = registerSpec(paymentsRepo);
        String analysisId = analyze(paymentsSpec);

        // Nobody registered: impact is unknown, never "none".
        JsonNode unknown = body(perform(get("/api/v1/analyses/" + analysisId + "/impact")).andExpect(status().isOk()));
        assertThat(unknown.get("status").asText()).isEqualTo("NO_CONSUMERS_REGISTERED");
        assertThat(unknown.get("relevantFindings").asInt()).isEqualTo(10); // 7 breaking + 3 potentially breaking
        assertThat(unknown.get("findingsWithoutKnownConsumers")).hasSize(10);

        // checkout-web: confirmed use of the operation the PR removes (its path parameter was registered as {id}).
        String checkout = createConsumer("Checkout web", "checkout-web", null);
        perform(post("/api/v1/consumers/" + checkout + "/dependencies").content(json.writeValueAsString(Map.of(
                "providerSpecificationId", paymentsSpec, "scope", "OPERATION", "operation", "DELETE /payments/{id}",
                "evidenceReference", "checkout-web/src/api/payments.ts#L88", "revision", "a1b2c3d"))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.verificationStatus").value("CONFIRMED"))
                .andExpect(jsonPath("$.knownInLatestSnapshot").value(false)); // the latest upload removed it

        // ledger: confirmed use of Payment.legacyStatus, and it owns an API of its own.
        String ledgerRepo = createRepository("ledger");
        String ledgerSpec = registerSpec(ledgerRepo);
        String ledger = createConsumer("Ledger", "ledger-service", ledgerRepo);
        registerSchema(ledger, paymentsSpec, "Payment.legacyStatus", "LEDGER-412 reconciliation job");

        // finance-dashboard depends on the ledger's API: transitive.
        String finance = createConsumer("Finance dashboard", "finance-dashboard", null);
        perform(post("/api/v1/consumers/" + finance + "/dependencies").content(json.writeValueAsString(Map.of(
                "providerSpecificationId", ledgerSpec, "scope", "API", "evidenceReference", "architecture review"))))
                .andExpect(status().isCreated());

        // billing: uses a field nothing changed.
        String billing = createConsumer("Billing", "billing", null);
        registerSchema(billing, paymentsSpec, "PaymentRequest.amount", "billing/Invoice.java");

        // mobile-app: inferred from its own copy of the API.
        String mobile = createConsumer("Mobile app", "mobile-app", null);
        JsonNode imported = body(perform(post("/api/v1/consumers/" + mobile + "/spec-imports").content(
                json.writeValueAsString(Map.of("providerSpecificationId", paymentsSpec, "content", MOBILE_CLIENT_SPEC,
                        "revision", "mobile@7.0.1")))).andExpect(status().isCreated()));
        assertThat(imported.get("dependencies").asInt()).isEqualTo(1);
        assertThat(imported.get("checkedAgainstProvider").asBoolean()).isTrue();
        assertThat(imported.get("unmatchedOperations")).extracting(JsonNode::asText).containsExactly("GET /refunds");

        JsonNode impact = body(perform(get("/api/v1/analyses/" + analysisId + "/impact")).andExpect(status().isOk()));
        assertThat(impact.get("status").asText()).isEqualTo("IMPACT_FOUND");
        assertThat(impact.get("registeredConsumers").asInt()).isEqualTo(4);
        Map<String, JsonNode> affected = new HashMap<>();
        impact.get("consumers").forEach(c -> affected.put(c.get("consumer").get("serviceIdentifier").asText(), c));
        assertThat(affected).containsOnlyKeys("checkout-web", "ledger-service", "mobile-app");

        JsonNode checkoutImpact = affected.get("checkout-web");
        assertThat(checkoutImpact.get("confidence").asText()).isEqualTo("CONFIRMED");
        JsonNode removal = checkoutImpact.get("findings").get(0);
        assertThat(removal.get("finding").get("operation").asText()).isEqualTo("DELETE /payments/{paymentId}");
        assertThat(removal.get("dependency").get("evidenceReference").asText())
                .isEqualTo("checkout-web/src/api/payments.ts#L88");
        assertThat(removal.get("dependency").get("lastObservedRevision").asText()).isEqualTo("a1b2c3d");
        assertThat(removal.get("dependency").get("source").asText()).isEqualTo("MANUAL");

        JsonNode ledgerImpact = affected.get("ledger-service");
        assertThat(ledgerImpact.get("confidence").asText()).isEqualTo("CONFIRMED");
        assertThat(ledgerImpact.get("matchedFindings").asInt()).isEqualTo(3); // removed from three operations
        assertThat(ledgerImpact.get("breakingFindings").asInt()).isEqualTo(3);
        assertThat(ledgerImpact.get("findings")).allSatisfy(m ->
                assertThat(m.get("finding").get("ruleId").asText()).isEqualTo("CG-RES-010"));

        JsonNode mobileImpact = affected.get("mobile-app");
        assertThat(mobileImpact.get("confidence").asText()).isEqualTo("INFERRED");
        assertThat(mobileImpact.get("findings")).hasSize(1);
        JsonNode enumAdded = mobileImpact.get("findings").get(0);
        assertThat(enumAdded.get("finding").get("location").asText()).isEqualTo("response 200[application/json].status");
        assertThat(enumAdded.get("reason").asText()).contains("reads response 200[application/json].status");
        assertThat(enumAdded.get("dependency").get("source").asText()).isEqualTo("CONSUMER_SPEC");
        assertThat(enumAdded.get("dependency").get("lastObservedRevision").asText()).isEqualTo("mobile@7.0.1");

        // Confirmed consumers are listed before inferred ones.
        assertThat(impact.get("consumers").get(impact.get("consumers").size() - 1).get("confidence").asText())
                .isEqualTo("INFERRED");

        assertThat(impact.get("transitive")).hasSize(1);
        JsonNode transitive = impact.get("transitive").get(0);
        assertThat(transitive.get("consumer").get("serviceIdentifier").asText()).isEqualTo("finance-dashboard");
        assertThat(transitive.get("confidence").asText()).isEqualTo("TRANSITIVE");
        assertThat(transitive.get("path")).extracting(p -> p.get("serviceIdentifier").asText())
                .containsExactly("ledger-service");

        // Request-side changes to GET and POST /payments match nobody: their consumers stay unknown.
        List<String> unmatched = StreamSupport.stream(impact.get("findingsWithoutKnownConsumers").spliterator(), false)
                .map(f -> f.get("operation").asText() + " " + f.get("location").asText()).toList();
        assertThat(unmatched).contains("GET /payments parameter query:region")
                .noneMatch(u -> u.contains("legacyStatus") || u.startsWith("DELETE"));
    }

    @Test
    void reimportReplacesInferredDependenciesButKeepsConfirmedOnes() throws Exception {
        String spec = registerSpec(createRepository("orders"));
        upload(spec, "openapi/payments-v1.yaml", "1".repeat(40));
        String consumer = createConsumer("Web", "web", null);
        registerSchema(consumer, spec, "Payment", "web/models.ts");
        String content = json.writeValueAsString(Map.of("providerSpecificationId", spec, "content", MOBILE_CLIENT_SPEC));

        JsonNode first = body(perform(post("/api/v1/consumers/" + consumer + "/spec-imports").content(content))
                .andExpect(status().isCreated()));
        assertThat(first.get("replacedDependencies").asInt()).isZero();
        JsonNode second = body(perform(post("/api/v1/consumers/" + consumer + "/spec-imports").content(content))
                .andExpect(status().isCreated()));
        assertThat(second.get("replacedDependencies").asInt()).isEqualTo(1);

        JsonNode deps = body(perform(get("/api/v1/consumers/" + consumer + "/dependencies")).andExpect(status().isOk()));
        assertThat(deps).extracting(d -> d.get("verificationStatus").asText())
                .containsExactlyInAnyOrder("CONFIRMED", "INFERRED");
        perform(get("/api/v1/consumers/" + consumer + "/spec-imports"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(2));
        perform(get("/api/v1/specifications/" + spec + "/dependents"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(2));

        // Deleting the consumer removes its dependencies.
        perform(delete("/api/v1/consumers/" + consumer)).andExpect(status().isNoContent());
        perform(get("/api/v1/specifications/" + spec + "/dependents")).andExpect(jsonPath("$.length()").value(0));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_event WHERE organization_id = ? AND action IN "
                + "('consumer.created', 'dependency.registered', 'consumer.spec_imported', 'consumer.deleted')",
                Long.class, org)).isEqualTo(5);
    }

    @Test
    void rejectsDependenciesWithoutEvidenceOrWithMalformedTargets() throws Exception {
        String spec = registerSpec(createRepository("catalog"));
        String consumer = createConsumer("Shop", "shop", null);
        String path = "/api/v1/consumers/" + consumer + "/dependencies";

        perform(post(path).content(json.writeValueAsString(Map.of("providerSpecificationId", spec,
                "scope", "OPERATION", "operation", "GET /items")))).andExpect(status().isBadRequest());
        perform(post(path).content(json.writeValueAsString(Map.of("providerSpecificationId", spec,
                "scope", "OPERATION", "operation", "FETCH items", "evidenceReference", "x"))))
                .andExpect(status().isBadRequest());
        perform(post(path).content(json.writeValueAsString(Map.of("providerSpecificationId", spec,
                "scope", "SCHEMA", "schema", "../../etc", "evidenceReference", "x"))))
                .andExpect(status().isBadRequest());
        perform(post(path).content(json.writeValueAsString(Map.of("providerSpecificationId", spec,
                "scope", "API", "operation", "GET /items", "evidenceReference", "x"))))
                .andExpect(status().isBadRequest());

        String ok = json.writeValueAsString(Map.of("providerSpecificationId", spec, "scope", "OPERATION",
                "operation", "GET /items/{id}", "evidenceReference", "shop/client.go"));
        perform(post(path).content(ok)).andExpect(status().isCreated())
                .andExpect(jsonPath("$.knownInLatestSnapshot").doesNotExist()); // no snapshot to check against
        String samePathRenamed = json.writeValueAsString(Map.of("providerSpecificationId", spec, "scope", "OPERATION",
                "operation", "get /items/{itemId}", "evidenceReference", "elsewhere"));
        perform(post(path).content(samePathRenamed)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DEPENDENCY_EXISTS"));

        perform(post("/api/v1/consumers").content(json.writeValueAsString(Map.of("name", "Shop again",
                "serviceIdentifier", "shop")))).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CONSUMER_EXISTS"));
        perform(post("/api/v1/consumers/" + consumer + "/spec-imports").content(json.writeValueAsString(Map.of(
                "providerSpecificationId", spec, "content", "not: [an openapi document"))))
                .andExpect(status().is4xxClientError());
    }

    @Test
    void registryIsTenantScoped() throws Exception {
        String spec = registerSpec(createRepository("secret"));
        String analysisId = analyze(spec);
        String consumer = createConsumer("Internal", "internal", null);

        UUID other = createOrganization("Other " + UUID.randomUUID());
        String otherConsumer = body(perform(other, post("/api/v1/consumers").content(json.writeValueAsString(
                Map.of("name", "Spy", "serviceIdentifier", "internal"))))   // same identifier is fine elsewhere
                .andExpect(status().isCreated())).get("id").asText();

        perform(other, get("/api/v1/analyses/" + analysisId + "/impact")).andExpect(status().isNotFound());
        perform(other, get("/api/v1/consumers/" + consumer)).andExpect(status().isNotFound());
        perform(other, get("/api/v1/consumers/" + consumer + "/dependencies")).andExpect(status().isNotFound());
        perform(other, get("/api/v1/specifications/" + spec + "/dependents")).andExpect(status().isNotFound());
        perform(other, get("/api/v1/consumers")).andExpect(jsonPath("$.length()").value(1));
        // Another tenant cannot attach a dependency to this tenant's API, nor link this tenant's repository.
        perform(other, post("/api/v1/consumers/" + otherConsumer + "/dependencies").content(json.writeValueAsString(
                Map.of("providerSpecificationId", spec, "scope", "API", "evidenceReference", "x"))))
                .andExpect(status().isNotFound());
        perform(other, delete("/api/v1/consumers/" + consumer)).andExpect(status().isNotFound());
        perform(get("/api/v1/consumers/" + consumer)).andExpect(status().isOk());
    }

    // ------------------------------------------------------------------ helpers

    private void registerSchema(String consumer, String spec, String schema, String evidence) throws Exception {
        perform(post("/api/v1/consumers/" + consumer + "/dependencies").content(json.writeValueAsString(Map.of(
                "providerSpecificationId", spec, "scope", "SCHEMA", "schema", schema, "evidenceReference", evidence))))
                .andExpect(status().isCreated());
    }

    private String analyze(String spec) throws Exception {
        String base = upload(spec, "openapi/payments-v1.yaml", "a".repeat(40));
        String head = upload(spec, "openapi/payments-v2.yaml", "b".repeat(40));
        String id = body(perform(post("/api/v1/analyses").content(json.writeValueAsString(Map.of(
                "specificationId", spec, "baseSnapshotId", base, "headSnapshotId", head)))))
                .get("analysisId").asText();
        worker.poll();
        perform(get("/api/v1/analyses/" + id)).andExpect(jsonPath("$.status").value("COMPLETED"));
        return id;
    }

    private String createConsumer(String name, String serviceIdentifier, String repositoryId) throws Exception {
        Map<String, Object> request = new HashMap<>(Map.of("name", name, "serviceIdentifier", serviceIdentifier));
        if (repositoryId != null) {
            request.put("repositoryId", repositoryId);
        }
        return body(perform(post("/api/v1/consumers").content(json.writeValueAsString(request)))
                .andExpect(status().isCreated())).get("id").asText();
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
