package com.example.apiguardian.testing.application;

import com.example.apiguardian.agent.domain.Capability;
import com.example.apiguardian.analysis.infrastructure.AnalysisEntity;
import com.example.apiguardian.analysis.infrastructure.AnalysisJpaRepository;
import com.example.apiguardian.analysis.infrastructure.ContractFindingJpaRepository;
import com.example.apiguardian.audit.application.AuditLog;
import com.example.apiguardian.identity.application.CurrentActor;
import com.example.apiguardian.repository.application.RepositoryService;
import com.example.apiguardian.shared.error.ConflictException;
import com.example.apiguardian.shared.error.NotFoundException;
import com.example.apiguardian.shared.tenant.TenantId;
import com.example.apiguardian.specification.application.ArtifactStore;
import com.example.apiguardian.specification.application.SpecificationService;
import com.example.apiguardian.specification.domain.ContractParser;
import com.example.apiguardian.specification.domain.NormalizedContract;
import com.example.apiguardian.specification.infrastructure.SpecificationSnapshotEntity;
import com.example.apiguardian.testing.domain.ContractTestGenerator;
import com.example.apiguardian.testing.domain.ContractTestGenerator.FindingRef;
import com.example.apiguardian.testing.domain.PostmanExporter;
import com.example.apiguardian.testing.domain.TargetUrl;
import com.example.apiguardian.testing.domain.TestSuite;
import com.example.apiguardian.testing.infrastructure.TestStore;
import com.example.apiguardian.testing.infrastructure.TestStore.Suite;
import com.example.apiguardian.testing.infrastructure.TestStore.Target;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;

/** Generated test suites and the targets they may run against (ADR 0011). */
@Service
public class TestSuiteService {

    private static final int MAX_SUITE_CHARS = 2_000_000;
    private static final int MAX_FINDINGS = 5000;

    private final TestStore store;
    private final AnalysisJpaRepository analyses;
    private final ContractFindingJpaRepository findings;
    private final SpecificationService specifications;
    private final RepositoryService repositories;
    private final ArtifactStore artifacts;
    private final ContractParser parser;
    private final AuditLog audit;
    private final TestingProperties properties;
    private final ObjectMapper json;

    public TestSuiteService(TestStore store, AnalysisJpaRepository analyses, ContractFindingJpaRepository findings,
                            SpecificationService specifications, RepositoryService repositories,
                            ArtifactStore artifacts, ContractParser parser, AuditLog audit,
                            TestingProperties properties, ObjectMapper json) {
        this.store = store;
        this.analyses = analyses;
        this.findings = findings;
        this.specifications = specifications;
        this.repositories = repositories;
        this.artifacts = artifacts;
        this.parser = parser;
        this.audit = audit;
        this.properties = properties;
        this.json = json;
    }

    /** Generates the suite of a completed analysis. The same input gives the same, existing suite. */
    public Suite generate(TenantId tenant, UUID analysisId) {
        AnalysisEntity analysis = analysis(tenant, analysisId);
        if (analysis.getStatus() != AnalysisEntity.Status.COMPLETED) {
            throw new ConflictException("ANALYSIS_NOT_COMPLETED", "Tests are generated from completed analyses only");
        }
        var page = findings.findByAnalysisIdAndOrganizationId(analysisId, tenant.value(),
                PageRequest.of(0, MAX_FINDINGS, Sort.by("position")));
        List<FindingRef> refs = page.map(f -> new FindingRef(f.getFingerprint(), f.getOperation(), f.getLocation(),
                f.getDirection(), f.getCompatibility())).getContent();
        TestSuite suite = ContractTestGenerator.generate(contract(tenant, analysis.getBaseSnapshotId()),
                contract(tenant, analysis.getHeadSnapshotId()), refs);
        String content;
        try {
            content = json.writeValueAsString(suite);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
        if (content.length() > MAX_SUITE_CHARS) {
            throw new ConflictException("SUITE_TOO_LARGE", "The generated tests are too large to store");
        }
        String sha256 = Capability.sha256(content);
        UUID id = UUID.randomUUID();
        if (store.insertSuite(id, tenant.value(), analysisId, suite.generator(), content, sha256,
                suite.tests().size(), CurrentActor.get().label())) {
            audit.success(tenant, "test_suite.generated", "test_suite", id,
                    Map.of("analysisId", analysisId.toString(), "tests", suite.tests().size()));
        }
        return store.suites(tenant.value(), analysisId).stream().filter(s -> s.contentSha256().equals(sha256))
                .findFirst().orElseThrow();
    }

    public List<Suite> suites(TenantId tenant, UUID analysisId) {
        analysis(tenant, analysisId);
        return store.suites(tenant.value(), analysisId);
    }

    public Suite suite(TenantId tenant, UUID id) {
        return store.suite(tenant.value(), id).orElseThrow(() -> new NotFoundException("Test plan", id));
    }

    public JsonNode postman(TenantId tenant, UUID id) {
        Suite suite = suite(tenant, id);
        return new PostmanExporter(json).export("Contract tests " + suite.analysisId(), read(suite));
    }

    TestSuite read(Suite suite) {
        try {
            return json.readValue(suite.content(), TestSuite.class);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Stored test suite is not readable", e);
        }
    }

    // ------------------------------------------------------------------ targets

    public Target createTarget(TenantId tenant, UUID repositoryId, String name, String baseUrl,
                               boolean allowMutations, Map<String, String> values) {
        repositories.get(tenant, repositoryId); // tenant check + 404
        String url = TargetUrl.normalize(baseUrl, properties.allowHttpTargets());
        Map<String, String> parameters = values == null ? Map.of() : values;
        if (parameters.size() > 50 || parameters.entrySet().stream().anyMatch(e -> e.getKey().isBlank()
                || e.getKey().length() > 100 || e.getValue() == null || e.getValue().isEmpty()
                || e.getValue().length() > 200 || !e.getValue().matches("[^\\p{Cntrl}]*"))) {
            throw new IllegalArgumentException("Parameter values must be 1 to 200 characters, at most 50 of them");
        }
        UUID id = UUID.randomUUID();
        try {
            store.insertTarget(id, tenant.value(), repositoryId, name.strip(), url, allowMutations, parameters,
                    CurrentActor.get().label());
        } catch (DuplicateKeyException e) {
            throw new ConflictException("TARGET_EXISTS", "This repository already has a target with that name");
        }
        audit.success(tenant, "test_target.created", "test_target", id,
                Map.of("baseUrl", url, "allowMutations", allowMutations));
        return store.target(tenant.value(), id).orElseThrow();
    }

    public List<Target> targets(TenantId tenant, UUID repositoryId) {
        repositories.get(tenant, repositoryId);
        return store.targets(tenant.value(), repositoryId);
    }

    public void deleteTarget(TenantId tenant, UUID id) {
        if (!store.deleteTarget(tenant.value(), id)) {
            throw new NotFoundException("Test target", id);
        }
        audit.success(tenant, "test_target.deleted", "test_target", id, Map.of());
    }

    AnalysisEntity analysis(TenantId tenant, UUID analysisId) {
        return analyses.findByIdAndOrganizationId(analysisId, tenant.value())
                .orElseThrow(() -> new NotFoundException("Analysis", analysisId));
    }

    private NormalizedContract contract(TenantId tenant, UUID snapshotId) {
        SpecificationSnapshotEntity snapshot = specifications.getSnapshot(tenant, snapshotId);
        byte[] bytes = artifacts.get(snapshot.getStorageUri())
                .filter(b -> SpecificationService.sha256(b).equals(snapshot.getContentHash()))
                .orElseThrow(() -> new ConflictException("ARTIFACT_UNAVAILABLE",
                        "A stored specification is missing or damaged"));
        return parser.parse(new String(bytes, StandardCharsets.UTF_8)).contract();
    }
}
