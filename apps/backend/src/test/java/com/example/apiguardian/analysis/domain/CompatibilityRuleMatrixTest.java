package com.example.apiguardian.analysis.domain;

import static com.example.apiguardian.support.Fixtures.contract;
import static org.assertj.core.api.Assertions.assertThat;

import com.example.apiguardian.analysis.domain.rules.RuleCatalog;
import com.example.apiguardian.specification.domain.NormalizedContract;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Parameterized compatibility matrix (spec §18.1). Each case changes exactly one thing in an
 * otherwise identical single-operation contract and asserts the rule that fires.
 */
class CompatibilityRuleMatrixTest {

    private static final String OBJ = "{\"type\":\"object\",\"properties\":{\"a\":{\"type\":\"string\"}}}";
    private static final String OBJ_A_REQ = "{\"type\":\"object\",\"required\":[\"a\"],\"properties\":{\"a\":{\"type\":\"string\"}}}";
    private static final String OBJ_AB = "{\"type\":\"object\",\"properties\":{\"a\":{\"type\":\"string\"},\"b\":{\"type\":\"string\"}}}";
    private static final String OBJ_AB_REQ = "{\"type\":\"object\",\"required\":[\"b\"],\"properties\":{\"a\":{\"type\":\"string\"},\"b\":{\"type\":\"string\"}}}";
    private static final String OBJ_EMPTY = "{\"type\":\"object\",\"properties\":{}}";
    private static final String OBJ_A_INT = "{\"type\":\"object\",\"properties\":{\"a\":{\"type\":\"integer\"}}}";
    private static final String OBJ_A_NUM = "{\"type\":\"object\",\"properties\":{\"a\":{\"type\":\"number\"}}}";
    private static final String OBJ_A_DATE = "{\"type\":\"object\",\"properties\":{\"a\":{\"type\":\"string\",\"format\":\"date\"}}}";
    private static final String OBJ_A_DATETIME = "{\"type\":\"object\",\"properties\":{\"a\":{\"type\":\"string\",\"format\":\"date-time\"}}}";
    private static final String OBJ_A_NULLABLE = "{\"type\":\"object\",\"properties\":{\"a\":{\"type\":\"string\",\"nullable\":true}}}";
    private static final String ENUM_XY = "{\"type\":\"string\",\"enum\":[\"X\",\"Y\"]}";
    private static final String ENUM_X = "{\"type\":\"string\",\"enum\":[\"X\"]}";
    private static final String ENUM_XYZ = "{\"type\":\"string\",\"enum\":[\"X\",\"Y\",\"Z\"]}";
    private static final String CLOSED = "{\"type\":\"object\",\"additionalProperties\":false,\"properties\":{\"a\":{\"type\":\"string\"}}}";
    private static final String ONE_OF = "{\"oneOf\":[{\"type\":\"string\"},{\"type\":\"integer\"}]}";
    private static final String STR = "{\"type\":\"string\"}";

    private static final String Q_OPT = "[{\"name\":\"q\",\"in\":\"query\",\"schema\":{\"type\":\"string\"}}]";
    private static final String Q_REQ = "[{\"name\":\"q\",\"in\":\"query\",\"required\":true,\"schema\":{\"type\":\"string\"}}]";
    private static final String NONE = "[]";

    private static final String KEY = "[{\"k\":[]}]";
    private static final String KEY_OR_ANON = "[{\"k\":[]},{}]";

    private final ContractAnalyzer analyzer = ContractAnalyzer.withBuiltInRules();

    record Op(String params, String request, String response, String security, String status) {
        static Op base() {
            return new Op(NONE, OBJ, OBJ, null, "200");
        }

        Op params(String p) { return new Op(p, request, response, security, status); }
        Op request(String r) { return new Op(params, r, response, security, status); }
        Op response(String r) { return new Op(params, request, r, security, status); }
        Op security(String s) { return new Op(params, request, response, s, status); }
        Op status(String s) { return new Op(params, request, response, security, s); }

        String json() {
            return """
                    {"openapi":"3.0.3","info":{"title":"t","version":"1"},
                     "paths":{"/items":{"post":{
                        "parameters":%s,
                        "requestBody":{"required":true,"content":{"application/json":{"schema":%s}}},
                        "responses":{"%s":{"description":"ok","content":{"application/json":{"schema":%s}}}}
                        %s}}},
                     "components":{"securitySchemes":{"k":{"type":"apiKey","in":"header","name":"X-Key"}}}}
                    """.formatted(params, request, status, response, security == null ? "" : ",\"security\":" + security);
        }
    }

    static Stream<Arguments> cases() {
        Op b = Op.base();
        return Stream.of(
                // parameters
                Arguments.of("required param added", b, b.params(Q_REQ), "CG-PARAM-001", Compatibility.BREAKING),
                Arguments.of("optional param added", b, b.params(Q_OPT), "CG-PARAM-002", Compatibility.NON_BREAKING),
                Arguments.of("param removed", b.params(Q_OPT), b, "CG-PARAM-003", Compatibility.POTENTIALLY_BREAKING),
                Arguments.of("param became required", b.params(Q_OPT), b.params(Q_REQ), "CG-PARAM-004", Compatibility.BREAKING),
                Arguments.of("param became optional", b.params(Q_REQ), b.params(Q_OPT), "CG-PARAM-005", Compatibility.NON_BREAKING),
                // request schema
                Arguments.of("required request prop added", b, b.request(OBJ_AB_REQ), "CG-REQ-010", Compatibility.BREAKING),
                Arguments.of("optional request prop added", b, b.request(OBJ_AB), "CG-REQ-011", Compatibility.NON_BREAKING),
                Arguments.of("request prop removed", b, b.request(OBJ_EMPTY), "CG-REQ-012", Compatibility.POTENTIALLY_BREAKING),
                Arguments.of("request prop became required", b, b.request(OBJ_A_REQ), "CG-REQ-013", Compatibility.BREAKING),
                Arguments.of("request prop became optional", b.request(OBJ_A_REQ), b, "CG-REQ-014", Compatibility.NON_BREAKING),
                Arguments.of("request enum value removed", b.request(ENUM_XY), b.request(ENUM_X), "CG-REQ-015", Compatibility.BREAKING),
                Arguments.of("request enum value added", b.request(ENUM_XY), b.request(ENUM_XYZ), "CG-REQ-016", Compatibility.NON_BREAKING),
                Arguments.of("request enum constraint added", b.request(STR), b.request(ENUM_XY), "CG-REQ-017", Compatibility.BREAKING),
                Arguments.of("request type widened int->number", b.request(OBJ_A_INT), b.request(OBJ_A_NUM), "CG-REQ-019", Compatibility.NON_BREAKING),
                Arguments.of("request type changed string->int", b, b.request(OBJ_A_INT), "CG-REQ-020", Compatibility.BREAKING),
                Arguments.of("request no longer nullable", b.request(OBJ_A_NULLABLE), b, "CG-REQ-022", Compatibility.BREAKING),
                Arguments.of("request additionalProperties closed", b, b.request(CLOSED), "CG-REQ-023", Compatibility.BREAKING),
                // responses
                Arguments.of("success status removed", b, b.status("201"), "CG-RES-002", Compatibility.BREAKING),
                Arguments.of("response prop removed", b, b.response(OBJ_EMPTY), "CG-RES-010", Compatibility.BREAKING),
                Arguments.of("response prop added", b, b.response(OBJ_AB), "CG-RES-011", Compatibility.NON_BREAKING),
                Arguments.of("response prop became required", b, b.response(OBJ_A_REQ), "CG-RES-013", Compatibility.NON_BREAKING),
                Arguments.of("response prop became optional", b.response(OBJ_A_REQ), b, "CG-RES-012", Compatibility.POTENTIALLY_BREAKING),
                Arguments.of("response enum value added", b.response(ENUM_XY), b.response(ENUM_XYZ), "CG-RES-014", Compatibility.POTENTIALLY_BREAKING),
                Arguments.of("response enum value removed", b.response(ENUM_XY), b.response(ENUM_X), "CG-RES-015", Compatibility.NON_BREAKING),
                Arguments.of("response type changed", b, b.response(OBJ_A_INT), "CG-RES-018", Compatibility.BREAKING),
                Arguments.of("response became nullable", b, b.response(OBJ_A_NULLABLE), "CG-RES-019", Compatibility.POTENTIALLY_BREAKING),
                // either direction
                Arguments.of("format changed", b.response(OBJ_A_DATE), b.response(OBJ_A_DATETIME), "CG-SCH-001", Compatibility.POTENTIALLY_BREAKING),
                Arguments.of("composition changed", b.response(ONE_OF), b.response("{\"oneOf\":[{\"type\":\"string\"}]}"), "CG-SCH-010", Compatibility.UNKNOWN),
                // security
                Arguments.of("auth newly required", b, b.security(KEY), "CG-SEC-001", Compatibility.BREAKING),
                Arguments.of("auth removed", b.security(KEY), b.security("[]"), "CG-SEC-002", Compatibility.POTENTIALLY_BREAKING),
                Arguments.of("anonymous alternative added", b.security(KEY), b.security(KEY_OR_ANON), "CG-SEC-002", Compatibility.POTENTIALLY_BREAKING)
        );
    }

    @ParameterizedTest(name = "{0} -> {3}")
    @MethodSource("cases")
    void classifiesSingleChange(String name, Op base, Op head, String expectedRule, Compatibility expected) {
        NormalizedContract b = contract(base.json());
        NormalizedContract h = contract(head.json());

        List<ContractFinding> findings = analyzer.analyze(b, h, CompatibilityContext.defaults()).findings();

        assertThat(findings).as(name).extracting(ContractFinding::ruleId).contains(expectedRule);
        assertThat(findings).filteredOn(f -> f.ruleId().equals(expectedRule))
                .allSatisfy(f -> assertThat(f.compatibility()).isEqualTo(expected));
        assertThat(findings).as("no change may fall through to the fallback rule")
                .noneMatch(f -> f.ruleId().equals(RuleCatalog.FALLBACK_RULE_ID));
    }

    @Test
    void operationRemovedAndAdded() {
        String a = "{\"openapi\":\"3.0.3\",\"info\":{\"title\":\"t\",\"version\":\"1\"},\"paths\":{\"/a\":{\"get\":{\"responses\":{\"200\":{\"description\":\"ok\"}}}}}}";
        String b = a.replace("/a", "/b");
        List<ContractFinding> findings = analyzer.analyze(contract(a), contract(b), CompatibilityContext.defaults()).findings();
        assertThat(findings).extracting(ContractFinding::ruleId).containsExactly("CG-OP-001", "CG-OP-002");
    }

    @Test
    void identicalContractsProduceNoFindings() {
        NormalizedContract c = contract(Op.base().json());
        assertThat(analyzer.analyze(c, c, CompatibilityContext.defaults()).findings()).isEmpty();
    }

    @Test
    void everyBuiltInRuleIdIsUnique() {
        assertThat(RuleCatalog.builtIn()).extracting(CompatibilityRule::ruleId).doesNotHaveDuplicates();
    }
}
