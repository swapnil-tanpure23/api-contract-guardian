package com.example.apiguardian.analysis.domain;

import static com.example.apiguardian.support.Fixtures.contract;
import static org.assertj.core.api.Assertions.assertThat;

import com.example.apiguardian.analysis.domain.rules.RuleCatalog;
import com.example.apiguardian.specification.domain.NormalizedContract;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Detections added in rule set 2026.12.1: constraints, response headers, deprecation,
 * oneOf/anyOf members, security scheme definitions and moved operations.
 */
class EngineCoverageTest {

    private final ContractAnalyzer analyzer = ContractAnalyzer.withBuiltInRules();

    /** One POST operation; {@code %REQ%} and {@code %RES%} are the property schema of field "a". */
    private static String doc(String requestField, String responseField) {
        return """
                {"openapi":"3.0.3","info":{"title":"t","version":"1"},
                 "paths":{"/items":{"post":{
                   "requestBody":{"content":{"application/json":{"schema":
                      {"type":"object","properties":{"a":%s}}}}},
                   "responses":{"200":{"description":"ok","content":{"application/json":{"schema":
                      {"type":"object","properties":{"a":%s}}}}}}}}}}
                """.formatted(requestField, responseField);
    }

    private static final String S = "{\"type\":\"string\"}";

    static Stream<Arguments> constraintCases() {
        return Stream.of(
                // request side: narrowing breaks callers, widening is safe
                Arguments.of("req maxLength added", doc(S, S), doc("{\"type\":\"string\",\"maxLength\":10}", S), "CG-REQ-025", Compatibility.BREAKING),
                Arguments.of("req maxLength lowered", doc("{\"type\":\"string\",\"maxLength\":64}", S), doc("{\"type\":\"string\",\"maxLength\":32}", S), "CG-REQ-025", Compatibility.BREAKING),
                Arguments.of("req maxLength raised", doc("{\"type\":\"string\",\"maxLength\":32}", S), doc("{\"type\":\"string\",\"maxLength\":64}", S), "CG-REQ-026", Compatibility.NON_BREAKING),
                Arguments.of("req minimum raised", doc("{\"type\":\"integer\",\"minimum\":0}", S), doc("{\"type\":\"integer\",\"minimum\":1}", S), "CG-REQ-025", Compatibility.BREAKING),
                Arguments.of("req minimum made exclusive", doc("{\"type\":\"integer\",\"minimum\":0}", S), doc("{\"type\":\"integer\",\"minimum\":0,\"exclusiveMinimum\":true}", S), "CG-REQ-025", Compatibility.BREAKING),
                Arguments.of("req maximum removed", doc("{\"type\":\"integer\",\"maximum\":10}", S), doc("{\"type\":\"integer\"}", S), "CG-REQ-026", Compatibility.NON_BREAKING),
                Arguments.of("req pattern changed", doc("{\"type\":\"string\",\"pattern\":\"^a\"}", S), doc("{\"type\":\"string\",\"pattern\":\"^b\"}", S), "CG-REQ-027", Compatibility.POTENTIALLY_BREAKING),
                Arguments.of("req pattern added", doc(S, S), doc("{\"type\":\"string\",\"pattern\":\"^a\"}", S), "CG-REQ-025", Compatibility.BREAKING),
                Arguments.of("req maxItems lowered", doc("{\"type\":\"array\",\"items\":" + S + ",\"maxItems\":5}", S), doc("{\"type\":\"array\",\"items\":" + S + ",\"maxItems\":3}", S), "CG-REQ-025", Compatibility.BREAKING),
                // response side: narrowing is safe, widening may surprise consumers
                Arguments.of("res maxLength raised", doc(S, "{\"type\":\"string\",\"maxLength\":32}"), doc(S, "{\"type\":\"string\",\"maxLength\":64}"), "CG-RES-024", Compatibility.POTENTIALLY_BREAKING),
                Arguments.of("res maxLength lowered", doc(S, "{\"type\":\"string\",\"maxLength\":64}"), doc(S, "{\"type\":\"string\",\"maxLength\":32}"), "CG-RES-023", Compatibility.NON_BREAKING),
                // deprecation
                Arguments.of("property deprecated", doc(S, S), doc(S, "{\"type\":\"string\",\"deprecated\":true}"), "CG-SCH-004", Compatibility.INFORMATIONAL));
    }

    @ParameterizedTest(name = "{0} -> {3}")
    @MethodSource("constraintCases")
    void classifiesSchemaLevelChanges(String name, String base, String head, String rule, Compatibility expected) {
        assertSingleRule(name, base, head, rule, expected);
    }

    @Test
    void numericBoundsCompareByValueNotText() {
        String base = doc("{\"type\":\"number\",\"maximum\":1.0}", S);
        String head = doc("{\"type\":\"number\",\"maximum\":1}", S);
        assertThat(analyze(base, head)).isEmpty();
    }

    // ------------------------------------------------------------------ response headers

    private static String headers(String headersJson) {
        return """
                {"openapi":"3.0.3","info":{"title":"t","version":"1"},
                 "paths":{"/items":{"get":{"responses":{"200":{"description":"ok","headers":%s}}}}}}
                """.formatted(headersJson);
    }

    @Test
    void responseHeaders() {
        String optional = headers("{\"X-Rate-Limit\":{\"schema\":{\"type\":\"integer\"}}}");
        String required = headers("{\"X-Rate-Limit\":{\"required\":true,\"schema\":{\"type\":\"integer\"}}}");
        String none = headers("{}");
        String renamedCase = headers("{\"x-rate-limit\":{\"schema\":{\"type\":\"integer\"}}}");

        assertThat(rules(none, optional)).containsExactly("CG-RES-008");
        assertThat(rules(optional, none)).containsExactly("CG-RES-007");
        assertThat(rules(required, none)).containsExactly("CG-RES-006");
        assertThat(rules(optional, required)).containsExactly("CG-RES-009");
        assertThat(rules(required, optional)).containsExactly("CG-RES-030");
        assertThat(rules(optional, renamedCase)).as("header names are case-insensitive").isEmpty();
    }

    // ------------------------------------------------------------------ oneOf / anyOf members

    private static String variants(String keyword, String... refs) {
        String members = Stream.of(refs).map(r -> "{\"$ref\":\"#/components/schemas/" + r + "\"}")
                .collect(Collectors.joining(","));
        return """
                {"openapi":"3.0.3","info":{"title":"t","version":"1"},
                 "paths":{"/pets":{"post":{
                   "requestBody":{"content":{"application/json":{"schema":{"%1$s":[%2$s]}}}},
                   "responses":{"200":{"description":"ok","content":{"application/json":{"schema":{"%1$s":[%2$s]}}}}}}}},
                 "components":{"schemas":{
                   "Cat":{"type":"object","properties":{"meow":{"type":"string"}}},
                   "Dog":{"type":"object","properties":{"bark":{"type":"string"}}},
                   "Fox":{"type":"object","properties":{"say":{"type":"string"}}}}}}
                """.formatted(keyword, members);
    }

    @Test
    void oneOfMembersAreMatchedByReference() {
        List<ContractFinding> added = analyze(variants("oneOf", "Cat", "Dog"), variants("oneOf", "Cat", "Dog", "Fox"));
        assertThat(added).extracting(ContractFinding::ruleId).containsExactlyInAnyOrder("CG-REQ-029", "CG-RES-025");

        List<ContractFinding> removed = analyze(variants("oneOf", "Cat", "Dog"), variants("oneOf", "Cat"));
        assertThat(removed).extracting(ContractFinding::ruleId).containsExactlyInAnyOrder("CG-REQ-028", "CG-RES-026");

        List<ContractFinding> anyOf = analyze(variants("anyOf", "Cat"), variants("anyOf", "Cat", "Dog"));
        assertThat(anyOf).extracting(ContractFinding::ruleId).contains("CG-REQ-030");

        assertThat(analyze(variants("oneOf", "Cat", "Dog"), variants("oneOf", "Dog", "Cat")))
                .as("member order is not significant").isEmpty();
    }

    @Test
    void changesInsideAVariantAreDiffedRatherThanUnknown() {
        String base = variants("oneOf", "Cat", "Dog");
        String head = base.replace("\"bark\":{\"type\":\"string\"}", "\"bark\":{\"type\":\"integer\"}");
        assertThat(rules(base, head)).containsExactlyInAnyOrder("CG-REQ-020", "CG-RES-018");
    }

    // ------------------------------------------------------------------ security schemes

    private static String scheme(String schemeJson) {
        return """
                {"openapi":"3.0.3","info":{"title":"t","version":"1"},"paths":{},
                 "components":{"securitySchemes":{"auth":%s}}}
                """.formatted(schemeJson);
    }

    @Test
    void securitySchemeDefinitions() {
        String apiKey = scheme("{\"type\":\"apiKey\",\"in\":\"header\",\"name\":\"X-Key\"}");
        String renamed = scheme("{\"type\":\"apiKey\",\"in\":\"header\",\"name\":\"X-Api-Key\"}");
        assertThat(rules(apiKey, renamed)).containsExactly("CG-SEC-005");

        String oauth = scheme("""
                {"type":"oauth2","flows":{"clientCredentials":{"tokenUrl":"https://a/token","scopes":{"read":"r","write":"w"}}}}""");
        String fewerScopes = oauth.replace(",\"write\":\"w\"", "");
        String moreScopes = oauth.replace("\"write\":\"w\"", "\"write\":\"w\",\"admin\":\"a\"");
        String newTokenUrl = oauth.replace("https://a/token", "https://b/token");
        assertThat(rules(oauth, fewerScopes)).containsExactly("CG-SEC-005");
        assertThat(rules(oauth, moreScopes)).containsExactly("CG-SEC-006");
        assertThat(rules(oauth, newTokenUrl)).containsExactly("CG-SEC-005");

        String none = "{\"openapi\":\"3.0.3\",\"info\":{\"title\":\"t\",\"version\":\"1\"},\"paths\":{}}";
        assertThat(rules(none, apiKey)).containsExactly("CG-SEC-008");
        assertThat(rules(apiKey, none)).containsExactly("CG-SEC-007");
    }

    // ------------------------------------------------------------------ operations

    @Test
    void sameOperationIdAtNewPathIsReportedAsAMove() {
        String base = """
                {"openapi":"3.0.3","info":{"title":"t","version":"1"},"paths":{"/pets":{"get":{
                  "operationId":"listPets","responses":{"200":{"description":"ok"}}}}}}""";
        String head = base.replace("/pets", "/animals");
        List<ContractFinding> findings = analyze(base, head);
        assertThat(findings).extracting(ContractFinding::ruleId).containsExactly("CG-OP-005");
        assertThat(findings.getFirst().baseValue()).isEqualTo("GET /pets");
        assertThat(findings.getFirst().headValue()).isEqualTo("GET /animals");
    }

    @Test
    void parameterDeprecation() {
        String base = """
                {"openapi":"3.0.3","info":{"title":"t","version":"1"},"paths":{"/pets":{"get":{
                  "parameters":[{"name":"q","in":"query","schema":{"type":"string"}}],
                  "responses":{"200":{"description":"ok"}}}}}}""";
        String head = base.replace("\"in\":\"query\",", "\"in\":\"query\",\"deprecated\":true,");
        assertThat(rules(base, head)).containsExactly("CG-PARAM-007");
    }

    // ------------------------------------------------------------------ root-cause grouping

    @Test
    void sharedComponentChangeHasOneRootCauseAcrossOperations() {
        String base = """
                {"openapi":"3.0.3","info":{"title":"t","version":"1"},"paths":{
                  "/a":{"get":{"responses":{"200":{"description":"ok","content":{"application/json":{"schema":{"$ref":"#/components/schemas/P"}}}}}}},
                  "/b":{"get":{"responses":{"200":{"description":"ok","content":{"application/json":{"schema":{"$ref":"#/components/schemas/P"}}}}}}}},
                 "components":{"schemas":{"P":{"type":"object","properties":{"x":{"type":"string"},"y":{"type":"string"}}}}}}""";
        String head = base.replace(",\"y\":{\"type\":\"string\"}", "");
        List<ContractFinding> findings = analyze(base, head);
        assertThat(findings).hasSize(2).extracting(ContractFinding::ruleId).containsOnly("CG-RES-010");
        assertThat(findings.stream().map(ContractFinding::rootCauseKey).distinct()).hasSize(1);
        assertThat(findings).extracting(ContractFinding::fingerprint).doesNotHaveDuplicates();
    }

    // ------------------------------------------------------------------ helpers

    private void assertSingleRule(String name, String base, String head, String rule, Compatibility expected) {
        List<ContractFinding> findings = analyze(base, head);
        assertThat(findings).as(name).extracting(ContractFinding::ruleId).containsExactly(rule);
        assertThat(findings.getFirst().compatibility()).as(name).isEqualTo(expected);
    }

    private List<String> rules(String base, String head) {
        return analyze(base, head).stream().map(ContractFinding::ruleId).toList();
    }

    private List<ContractFinding> analyze(String base, String head) {
        NormalizedContract b = contract(base);
        NormalizedContract h = contract(head);
        List<ContractFinding> findings = analyzer.analyze(b, h, CompatibilityContext.defaults()).findings();
        assertThat(findings).as("no change may fall through to the fallback rule")
                .noneMatch(f -> f.ruleId().equals(RuleCatalog.FALLBACK_RULE_ID));
        return findings;
    }
}
