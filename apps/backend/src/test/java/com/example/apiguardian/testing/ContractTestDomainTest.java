package com.example.apiguardian.testing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.apiguardian.analysis.domain.CompatibilityContext;
import com.example.apiguardian.analysis.domain.ContractAnalyzer;
import com.example.apiguardian.analysis.domain.ContractFinding;
import com.example.apiguardian.specification.domain.NormalizedContract;
import com.example.apiguardian.support.Fixtures;
import com.example.apiguardian.testing.domain.ContractTestGenerator;
import com.example.apiguardian.testing.domain.ContractTestGenerator.FindingRef;
import com.example.apiguardian.testing.domain.FailureAnalyzer;
import com.example.apiguardian.testing.domain.PostmanExporter;
import com.example.apiguardian.testing.domain.RequestResolver;
import com.example.apiguardian.testing.domain.RunOutcome;
import com.example.apiguardian.testing.domain.TargetUrl;
import com.example.apiguardian.testing.domain.TestDefinition;
import com.example.apiguardian.testing.domain.TestDefinition.Kind;
import com.example.apiguardian.testing.domain.TestStatus;
import com.example.apiguardian.testing.domain.TestSuite;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ContractTestDomainTest {

    private final ObjectMapper json = new ObjectMapper();

    // ------------------------------------------------------------------ generation

    @Test
    void theSampleChangeGivesOneTestPerWayItCanBreakAClient() {
        TestSuite suite = suite(Fixtures.sampleContract("openapi/payments-v1.yaml"),
                Fixtures.sampleContract("openapi/payments-v2.yaml"));
        assertThat(suite.notCovered()).isEmpty();
        assertThat(suite.tests()).extracting(t -> t.kind() + " " + t.operation()).containsExactlyInAnyOrder(
                "POSITIVE GET /payments", "POSITIVE POST /payments", "BOUNDARY POST /payments",
                "NEGATIVE POST /payments", "POSITIVE DELETE /payments/{paymentId}",
                "SERIALIZATION GET /payments/{paymentId}");

        TestDefinition list = one(suite, Kind.POSITIVE, "GET /payments");
        assertThat(list.request().parameters()).as("a base client does not know the new parameter").isEmpty();
        assertThat(list.mutating()).isFalse();
        assertThat(list.expect().bodies().get("200").present()).containsExactly(List.of("*", "legacyStatus"));
        assertThat(list.findings()).hasSize(3);

        TestDefinition create = one(suite, Kind.POSITIVE, "POST /payments");
        assertThat(create.request().body().toString()).isEqualTo("{\"amount\":1,\"currency\":\"USD\"}");
        assertThat(create.mutating()).isTrue();
        TestDefinition enumValue = one(suite, Kind.BOUNDARY, "POST /payments");
        assertThat(enumValue.name()).isEqualTo("currency: value JPY is still accepted");
        assertThat(enumValue.request().body().get("currency").asText()).isEqualTo("JPY");
        assertThat(enumValue.request().body().has("reference"))
                .as("the newly required field is sent, so only the enum value can be refused").isTrue();
        assertThat(one(suite, Kind.NEGATIVE, "POST /payments").request().body().toString())
                .contains("reference").doesNotContain("amount");
        assertThat(enumValue.findings()).as("linked to exactly the enum finding").hasSize(1);
        assertThat(one(suite, Kind.NEGATIVE, "POST /payments").expect().statuses()).containsExactly("400", "422");
        assertThat(one(suite, Kind.SERIALIZATION, "GET /payments/{paymentId}").expect().bodies().get("200")
                .schema().at("/properties/status/enum").toString()).isEqualTo("[\"PENDING\",\"SETTLED\",\"FAILED\"]");
    }

    @Test
    void generationIsDeterministicAndAnUnchangedContractNeedsNoTests() throws Exception {
        NormalizedContract v1 = Fixtures.sampleContract("openapi/payments-v1.yaml");
        NormalizedContract v2 = Fixtures.sampleContract("openapi/payments-v2.yaml");
        assertThat(json.writeValueAsString(suite(v1, v2))).isEqualTo(json.writeValueAsString(suite(v1, v2)));
        assertThat(suite(v1, v1).tests()).isEmpty();
    }

    @Test
    void boundsAuthenticationAndTypesAreCovered() {
        TestSuite suite = suite(contract("""
                { type: object, required: [n, s], properties: {
                    n: { type: integer, minimum: 1, maximum: 100 }, s: { type: string, maxLength: 20 },
                    note: { type: string, nullable: true }, extra: { type: string } } }"""), contract("""
                { type: object, required: [n, s], properties: {
                    n: { type: integer, minimum: 1, maximum: 50 }, s: { type: string, maxLength: 10 },
                    note: { type: string } } }"""));
        assertThat(suite.tests()).filteredOn(t -> t.kind() == Kind.BOUNDARY).extracting(TestDefinition::name)
                .contains("n: 51 is still accepted", "s: a string of length 11 is still accepted",
                        "note: null is still accepted", "extra: the property is still accepted");
        assertThat(suite.tests()).filteredOn(t -> t.name().startsWith("extra:")).singleElement()
                .satisfies(t -> assertThat(t.request().body().has("extra")).isTrue());
        TestDefinition anonymous = one(suite, Kind.AUTHENTICATION, "PUT /things/{id}");
        assertThat(anonymous.request().sendCredentials()).isFalse();
        assertThat(anonymous.expect().statuses()).containsExactly("401", "403");
        assertThat(one(suite, Kind.POSITIVE, "PUT /things/{id}").request().sendCredentials()).isTrue();
    }

    @Test
    void whatCannotBeTestedIsListedWithItsReason() {
        TestSuite suite = suite(contract("{ type: object, required: [c], properties: { c: { type: string, "
                + "pattern: '^[A-Z]{3}$' }, n: { type: integer } } }"), contract("{ type: object, required: [c, n], "
                + "properties: { c: { type: string, pattern: '^[A-Z]{3}$' }, n: { type: integer } } }"));
        assertThat(suite.tests()).isEmpty();
        assertThat(suite.notCovered()).singleElement().satisfies(g -> {
            assertThat(g.operation()).isEqualTo("PUT /things/{id}");
            assertThat(g.reason()).contains("pattern");
        });
    }

    // ------------------------------------------------------------------ requests

    @Test
    void requestsNeedConsentForChangesAndRealPathValues() {
        TestSuite suite = suite(Fixtures.sampleContract("openapi/payments-v1.yaml"),
                Fixtures.sampleContract("openapi/payments-v2.yaml"));
        TestDefinition get = one(suite, Kind.SERIALIZATION, "GET /payments/{paymentId}");
        TestDefinition delete = one(suite, Kind.POSITIVE, "DELETE /payments/{paymentId}");
        assertThat(RequestResolver.resolve(get, false, Map.of()).skipReason()).isEqualTo("NO_PARAMETER_VALUE");
        assertThat(RequestResolver.resolve(delete, false, Map.of("paymentId", "p1")).skipReason())
                .isEqualTo("MUTATION_NOT_ALLOWED");
        assertThat(RequestResolver.resolve(delete, true, Map.of("paymentId", "p1")).pathAndQuery())
                .isEqualTo("/payments/p1");
        assertThat(RequestResolver.resolve(get, false, Map.of("paymentId", "../a b?x=1#y")).pathAndQuery())
                .as("a value cannot leave its path segment").isEqualTo("/payments/..%2Fa%20b%3Fx%3D1%23y");
        assertThat(RequestResolver.resolve(get, false, Map.of("paymentId", "..")).skipped()).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"http://api.example.com", "ftp://x", "https://user:pw@x.example", "https://x.example/?a=1",
            "https://x.example/#f", "https:///path", "not a url", "https://x.example/a/../b"})
    void onlyPlainHttpsTargetsAreAccepted(String url) {
        assertThatThrownBy(() -> TargetUrl.normalize(url, false)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void targetUrlsAreNormalized() {
        assertThat(TargetUrl.normalize(" https://API.example.com:8443/v1/ ", false))
                .isEqualTo("https://api.example.com:8443/v1");
        assertThat(TargetUrl.normalize("http://localhost:9000", true)).isEqualTo("http://localhost:9000");
    }

    @Test
    void thePostmanExportCarriesContractTextOnlyAsLiterals() {
        String hostile = "\"); pm.sendRequest('https://evil.example'); (\"";
        NormalizedContract base = contract("{ type: object, properties: { a: { type: string, enum: ['"
                + hostile.replace("'", "''") + "', '{{secret}}'] } } }");
        TestSuite suite = suite(base, contract("{ type: object, properties: { a: { type: string, enum: [x] } } }"));
        var export = new PostmanExporter(json).export("Suite", suite);
        assertThat(export.at("/item")).hasSize(suite.tests().size());
        assertThat(export.toString()).doesNotContain("{{secret}}");
        export.at("/item").forEach(i -> i.at("/event/0/script/exec")
                .forEach(line -> assertThat(line.asText()).doesNotContain("evil.example")));
        assertThat(export.at("/item/0/request/url").asText()).startsWith("{{baseUrl}}/things/");
    }

    // ------------------------------------------------------------------ outcome and analysis

    @Test
    void aRunPassesOnlyWithAPassAndWithoutFailuresOrErrors() {
        assertThat(status(TestStatus.PASSED, TestStatus.SKIPPED)).isEqualTo("PASSED");
        assertThat(status(TestStatus.PASSED, TestStatus.ERROR)).isEqualTo("ERROR");
        assertThat(status(TestStatus.PASSED, TestStatus.ERROR, TestStatus.FAILED)).isEqualTo("FAILED");
        assertThat(status(TestStatus.SKIPPED)).isEqualTo("INCONCLUSIVE");
        assertThat(status()).isEqualTo("INCONCLUSIVE");
    }

    @Test
    void failuresAreGroupedAndLinkedToTheFindingsThatPredictThem() {
        var groups = FailureAnalyzer.analyze(List.of(
                failure("T1", Kind.POSITIVE, TestStatus.FAILED, 400, "STATUS", "f1"),
                failure("T2", Kind.BOUNDARY, TestStatus.FAILED, 422, "STATUS", "f2"),
                failure("T3", Kind.BOUNDARY, TestStatus.FAILED, 400, "STATUS"),
                failure("T4", Kind.SERIALIZATION, TestStatus.FAILED, 200, "PROPERTY_MISSING", "f3"),
                failure("T5", Kind.AUTHENTICATION, TestStatus.FAILED, 200, "STATUS"),
                failure("T6", Kind.POSITIVE, TestStatus.ERROR, null, "TIMEOUT", "f1"),
                failure("T7", Kind.POSITIVE, TestStatus.PASSED, 200, null, "f1")));
        assertThat(groups).extracting(g -> g.category() + ":" + g.predicted() + ":" + g.tests() + g.findings())
                .containsExactly("REQUEST_REJECTED:true:[T1, T2][f1, f2]", "REQUEST_REJECTED:false:[T3][]",
                        "RESPONSE_CHANGED:true:[T4][f3]", "AUTHENTICATION_NOT_ENFORCED:false:[T5][]",
                        "TIMEOUT:false:[T6][]");
        assertThat(groups.get(1).likelyCause()).contains("No finding predicts this");
    }

    // ------------------------------------------------------------------ helpers

    private static FailureAnalyzer.Failure failure(String id, Kind kind, TestStatus status, Integer http,
                                                   String reason, String... findings) {
        return new FailureAnalyzer.Failure(id, kind, status, http, reason, List.of(findings));
    }

    private static String status(TestStatus... results) {
        return RunOutcome.of(List.of(results)).status();
    }

    private static TestDefinition one(TestSuite suite, Kind kind, String operation) {
        return suite.tests().stream().filter(t -> t.kind() == kind && t.operation().equals(operation)).findFirst()
                .orElseThrow();
    }

    private static TestSuite suite(NormalizedContract base, NormalizedContract head) {
        List<ContractFinding> findings = ContractAnalyzer.withBuiltInRules()
                .analyze(base, head, CompatibilityContext.defaults()).findings();
        return ContractTestGenerator.generate(base, head, findings.stream().map(f -> new FindingRef(f.fingerprint(),
                f.operation(), f.location(), f.direction().name(), f.compatibility().name())).toList());
    }

    private static NormalizedContract contract(String bodySchema) {
        return Fixtures.contract("""
                openapi: 3.0.3
                info: { title: Things, version: "1" }
                security: [{ key: [] }]
                paths:
                  /things/{id}:
                    put:
                      parameters: [{ name: id, in: path, required: true, schema: { type: string } }]
                      requestBody:
                        required: true
                        content:
                          application/json:
                            schema: %s
                      responses:
                        "200": { description: OK }
                components:
                  securitySchemes: { key: { type: apiKey, in: header, name: X-Key } }
                """.formatted(bodySchema.replace("\n", " ")));
    }
}
