package com.example.apiguardian.dependency.domain;

import static com.example.apiguardian.support.Fixtures.contract;
import static com.example.apiguardian.support.Fixtures.sampleContract;
import static org.assertj.core.api.Assertions.assertThat;

import com.example.apiguardian.analysis.domain.CompatibilityContext;
import com.example.apiguardian.analysis.domain.ContractAnalyzer;
import com.example.apiguardian.analysis.domain.ContractFinding;
import com.example.apiguardian.specification.domain.OperationKey;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Matching rules of ADR 0008, against the engine's real findings for the sample v1 → v2 change. */
class ImpactMatcherTest {

    static List<FindingRef> findings;

    @BeforeAll
    static void analyze() {
        List<ContractFinding> result = ContractAnalyzer.withBuiltInRules().analyze(
                sampleContract("openapi/payments-v1.yaml"), sampleContract("openapi/payments-v2.yaml"),
                CompatibilityContext.defaults()).findings();
        findings = result.stream().map(f -> new FindingRef(UUID.randomUUID(), f.ruleId(), f.compatibility().name(),
                f.title(), f.direction().name(), f.operation(), f.location(), f.basePointer(), f.headPointer()))
                .toList();
    }

    @Test
    void wholeApiDependencyIsOnlyPossible() {
        Dependency d = dependency(DependencyScope.API, null, Set.of(), Set.of(), null, VerificationStatus.CONFIRMED);
        assertThat(matched(d)).hasSameSizeAs(findings);
        assertThat(ImpactMatcher.match(d, findings.getFirst()).orElseThrow().confidence()).isEqualTo(Confidence.POSSIBLE);
    }

    @Test
    void operationDependencyMatchesEveryFindingOfThatOperationDespiteRenamedPathParameter() {
        Dependency d = dependency(DependencyScope.OPERATION, "DELETE /payments/{id}", Set.of(), Set.of(), null,
                VerificationStatus.CONFIRMED);
        List<FindingRef> hits = matched(d);
        assertThat(hits).extracting(FindingRef::operation).containsOnly("DELETE /payments/{paymentId}");
        assertThat(hits).isNotEmpty();
        assertThat(ImpactMatcher.match(d, hits.getFirst()).orElseThrow().confidence()).isEqualTo(Confidence.CONFIRMED);
    }

    @Test
    void requestSideChangesAffectEveryCallerEvenWithFieldPreciseUsage() {
        Dependency d = dependency(DependencyScope.OPERATION, "GET /payments",
                Set.of("response 200", "response 200[application/json]", "response 200[application/json][]",
                        "response 200[application/json][].id"), Set.of(), null, VerificationStatus.INFERRED);
        List<FindingRef> hits = matched(d);
        assertThat(hits).isNotEmpty().allSatisfy(f -> assertThat(f.direction()).isNotEqualTo("RESPONSE"));
        assertThat(hits).extracting(FindingRef::location).anySatisfy(l -> assertThat(l).contains("region"));
    }

    @Test
    void fieldPreciseUsageOnlyMatchesFieldsTheConsumerReads() {
        Dependency readsStatus = dependency(DependencyScope.OPERATION, "GET /payments/{paymentId}",
                Set.of("response 200", "response 200[application/json]", "response 200[application/json].id",
                        "response 200[application/json].status"), Set.of(), null, VerificationStatus.INFERRED);
        List<FindingRef> hits = matched(readsStatus);
        assertThat(hits).extracting(FindingRef::location).containsExactly("response 200[application/json].status");
        assertThat(ImpactMatcher.match(readsStatus, hits.getFirst()).orElseThrow())
                .satisfies(m -> assertThat(m.confidence()).isEqualTo(Confidence.INFERRED))
                .satisfies(m -> assertThat(m.reason()).contains("reads response 200[application/json].status"));

        Dependency readsLegacy = dependency(DependencyScope.OPERATION, "GET /payments/{paymentId}",
                Set.of("response 200[application/json].legacyStatus"), Set.of(), null, VerificationStatus.INFERRED);
        assertThat(matched(readsLegacy)).extracting(FindingRef::ruleId).containsExactly("CG-RES-010");
    }

    @Test
    void openFieldsMatchAnythingBelowThem() {
        Dependency d = dependency(DependencyScope.OPERATION, "GET /payments/{paymentId}",
                Set.of("response 200[application/json]"), Set.of("response 200[application/json]"), null,
                VerificationStatus.INFERRED);
        assertThat(matched(d)).extracting(FindingRef::location)
                .contains("response 200[application/json].legacyStatus", "response 200[application/json].status");
    }

    @Test
    void schemaDependencyMatchesThroughJsonPointersInEveryOperation() {
        Dependency legacy = dependency(DependencyScope.SCHEMA, null, Set.of(), Set.of(),
                SchemaPointers.pointer("Payment", List.of("legacyStatus")), VerificationStatus.CONFIRMED);
        List<FindingRef> hits = matched(legacy);
        assertThat(hits).hasSize(3).extracting(FindingRef::ruleId).containsOnly("CG-RES-010");
        assertThat(hits).extracting(FindingRef::operation).doesNotHaveDuplicates();

        Dependency whole = dependency(DependencyScope.SCHEMA, null, Set.of(), Set.of(),
                SchemaPointers.pointer("Payment", List.of()), VerificationStatus.CONFIRMED);
        assertThat(matched(whole)).extracting(FindingRef::location)
                .anySatisfy(l -> assertThat(l).endsWith(".status"))
                .noneSatisfy(l -> assertThat(l).contains("region"));

        Dependency prefixTrap = dependency(DependencyScope.SCHEMA, null, Set.of(), Set.of(),
                SchemaPointers.pointer("Pay", List.of()), VerificationStatus.CONFIRMED);
        assertThat(matched(prefixTrap)).as("Pay must not match Payment").isEmpty();
    }

    @Test
    void apiWideFindingsReachOperationDependencies() {
        FindingRef global = new FindingRef(UUID.randomUUID(), "CG-SEC-001", "BREAKING", "Security scheme removed",
                "OPERATION", null, "securitySchemes.oauth", "/components/securitySchemes/oauth", null);
        Dependency d = dependency(DependencyScope.OPERATION, "GET /payments", Set.of("response 200"), Set.of(), null,
                VerificationStatus.CONFIRMED);
        assertThat(ImpactMatcher.match(d, global)).isPresent();
    }

    @Test
    void locationAncestryRespectsSegmentBoundaries() {
        assertThat(ImpactMatcher.isAncestor("response 200[application/json].status",
                "response 200[application/json].statusCode")).isFalse();
        assertThat(ImpactMatcher.isAncestor("response 200[application/json].status",
                "response 200[application/json].status.code")).isTrue();
        assertThat(ImpactMatcher.isAncestor("response 200", "response 200[application/json]")).isTrue();
        assertThat(ImpactMatcher.isAncestor("response 200", "response 2000")).isFalse();
    }

    @Test
    void consumerUsageUsesTheEngineLocationSyntax() {
        Map<OperationKey, ConsumerUsage.OperationUsage> usage = ConsumerUsage.extract(contract("""
                openapi: 3.0.3
                info: {title: Payments client, version: '1'}
                paths:
                  /payments/{id}:
                    get:
                      parameters:
                        - {name: id, in: path, required: true, schema: {type: string}}
                      responses:
                        '200':
                          description: ok
                          headers:
                            ETag: {schema: {type: string}}
                          content:
                            application/json:
                              schema:
                                type: object
                                properties:
                                  id: {type: string}
                                  status: {type: string}
                                  metadata: {type: object}
                                  items:
                                    type: array
                                    items: {type: object, properties: {sku: {type: string}}}
                """));
        ConsumerUsage.OperationUsage op = usage.get(OperationKey.of("/payments/{paymentId}", "GET"));
        assertThat(op.display()).isEqualTo("GET /payments/{id}");
        assertThat(op.fields()).contains("response 200", "response 200 header etag",
                "response 200[application/json].status", "response 200[application/json].items[].sku");
        assertThat(op.openFields()).containsExactly("response 200[application/json].metadata");
    }

    private static List<FindingRef> matched(Dependency d) {
        return findings.stream().filter(f -> ImpactMatcher.match(d, f).isPresent()).toList();
    }

    private static Dependency dependency(DependencyScope scope, String operation, Set<String> fields,
                                         Set<String> open, String schema, VerificationStatus status) {
        OperationKey key = operation == null ? null : FindingRef.parseOperation(operation).orElseThrow();
        return new Dependency(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), scope, key, operation, fields,
                open, schema, status, status == VerificationStatus.CONFIRMED ? EvidenceSource.MANUAL
                : EvidenceSource.CONSUMER_SPEC, "test", Instant.now(), null);
    }
}
