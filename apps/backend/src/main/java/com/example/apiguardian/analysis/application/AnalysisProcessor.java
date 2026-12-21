package com.example.apiguardian.analysis.application;

import com.example.apiguardian.analysis.domain.Compatibility;
import com.example.apiguardian.analysis.domain.CompatibilityContext;
import com.example.apiguardian.analysis.domain.ContractAnalyzer;
import com.example.apiguardian.analysis.domain.ContractFinding;
import com.example.apiguardian.analysis.infrastructure.AnalysisEntity;
import com.example.apiguardian.analysis.infrastructure.AnalysisJpaRepository;
import com.example.apiguardian.analysis.infrastructure.ContractFindingEntity;
import com.example.apiguardian.analysis.infrastructure.ContractFindingJpaRepository;
import com.example.apiguardian.specification.application.ArtifactStore;
import com.example.apiguardian.specification.application.SpecificationService;
import com.example.apiguardian.specification.domain.ContractParser;
import com.example.apiguardian.specification.domain.NormalizedContract;
import com.example.apiguardian.specification.domain.SourceLocator;
import com.example.apiguardian.specification.domain.SpecificationValidationException;
import com.example.apiguardian.specification.infrastructure.SpecificationSnapshotEntity;
import com.example.apiguardian.specification.infrastructure.SpecificationSnapshotJpaRepository;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Executes one claimed analysis: load immutable snapshots, parse, diff, classify, persist.
 * Idempotent: running it twice for the same analysis yields the same stored findings.
 */
@Component
public class AnalysisProcessor {

    /** Permanent failure: retrying cannot help (bad input, missing artifact, tampering). */
    public static class PermanentAnalysisFailure extends RuntimeException {
        private final String code;

        public PermanentAnalysisFailure(String code, String message) {
            super(message);
            this.code = code;
        }

        public String code() {
            return code;
        }
    }

    private final AnalysisJpaRepository analyses;
    private final ContractFindingJpaRepository findings;
    private final SpecificationSnapshotJpaRepository snapshots;
    private final ArtifactStore artifactStore;
    private final ContractParser parser;
    private final ContractAnalyzer analyzer;
    private final SourceLocator sourceLocator;
    private final ApplicationEventPublisher events;

    private record Loaded(NormalizedContract contract, SourceLocator.SourceIndex index) {
    }

    public AnalysisProcessor(AnalysisJpaRepository analyses, ContractFindingJpaRepository findings,
                             SpecificationSnapshotJpaRepository snapshots, ArtifactStore artifactStore,
                             ContractParser parser, ContractAnalyzer analyzer, SourceLocator sourceLocator,
                             ApplicationEventPublisher events) {
        this.analyses = analyses;
        this.findings = findings;
        this.snapshots = snapshots;
        this.artifactStore = artifactStore;
        this.parser = parser;
        this.analyzer = analyzer;
        this.sourceLocator = sourceLocator;
        this.events = events;
    }

    @Transactional
    public void process(UUID analysisId) {
        AnalysisEntity analysis = analyses.findById(analysisId)
                .orElseThrow(() -> new PermanentAnalysisFailure("ANALYSIS_MISSING", "Analysis no longer exists"));
        if (analysis.getStatus() != AnalysisEntity.Status.RUNNING) {
            return; // claimed by someone else or already finished
        }

        Loaded base = load(analysis, analysis.getBaseSnapshotId());
        Loaded head = load(analysis, analysis.getHeadSnapshotId());

        if (!analyzer.ruleSetVersion().equals(analysis.getRuleSetVersion())) {
            throw new PermanentAnalysisFailure("RULE_SET_VERSION_MISMATCH",
                    "Analysis requires rule set " + analysis.getRuleSetVersion() + " but worker runs " + analyzer.ruleSetVersion());
        }
        ContractAnalyzer.Result result = analyzer.analyze(base.contract(), head.contract(),
                new CompatibilityContext(analysis.getPolicyVersion(), Map.of()));

        findings.deleteByAnalysisId(analysis.getId());
        List<ContractFindingEntity> rows = new ArrayList<>(result.findings().size());
        for (int i = 0; i < result.findings().size(); i++) {
            rows.add(toEntity(analysis, i, result.findings().get(i), base.index(), head.index()));
        }
        findings.saveAll(rows);

        Map<Compatibility, Long> summary = result.summary();
        analysis.complete(
                summary.get(Compatibility.BREAKING).intValue(),
                summary.get(Compatibility.POTENTIALLY_BREAKING).intValue(),
                summary.get(Compatibility.NON_BREAKING).intValue(),
                summary.get(Compatibility.INFORMATIONAL).intValue(),
                summary.get(Compatibility.UNKNOWN).intValue());
        events.publishEvent(new AnalysisStateChanged(analysis.getId(), analysis.getOrganizationId(), analysis.getStatus().name()));
        events.publishEvent(new AnalysisFindingsReady(analysis.getId(), analysis.getOrganizationId()));
    }

    private Loaded load(AnalysisEntity analysis, UUID snapshotId) {
        SpecificationSnapshotEntity snapshot = snapshots.findByIdAndOrganizationId(snapshotId, analysis.getOrganizationId())
                .orElseThrow(() -> new PermanentAnalysisFailure("SNAPSHOT_MISSING", "Snapshot " + snapshotId + " not found"));
        byte[] bytes = artifactStore.get(snapshot.getStorageUri())
                .orElseThrow(() -> new PermanentAnalysisFailure("ARTIFACT_MISSING", "Artifact for snapshot " + snapshotId + " not found"));
        if (!SpecificationService.sha256(bytes).equals(snapshot.getContentHash())) {
            throw new PermanentAnalysisFailure("ARTIFACT_INTEGRITY", "Artifact content hash mismatch for snapshot " + snapshotId);
        }
        String text = new String(bytes, StandardCharsets.UTF_8);
        try {
            return new Loaded(parser.parse(text).contract(), sourceLocator.index(text));
        } catch (SpecificationValidationException e) {
            throw new PermanentAnalysisFailure(e.issues().isEmpty() ? "SPEC_INVALID" : e.issues().getFirst().code(), e.getMessage());
        }
    }

    private static ContractFindingEntity toEntity(AnalysisEntity analysis, int position, ContractFinding f,
                                                  SourceLocator.SourceIndex baseIndex, SourceLocator.SourceIndex headIndex) {
        Map<String, Object> evidence = new LinkedHashMap<>();
        evidence.put("clientImpact", f.clientImpact());
        evidence.put("assumptions", f.assumptions());
        evidence.put("remediation", f.remediation());
        evidence.put("classificationSource", f.classificationSource());
        evidence.put("ruleSetVersion", analysis.getRuleSetVersion());
        evidence.put("policyVersion", analysis.getPolicyVersion());
        evidence.put("baseSnapshotId", analysis.getBaseSnapshotId().toString());
        evidence.put("headSnapshotId", analysis.getHeadSnapshotId().toString());
        return new ContractFindingEntity(analysis.getId(), analysis.getOrganizationId(), position, f.fingerprint(),
                f.ruleId(), f.changeType().name(), f.direction().name(), f.compatibility().name(), f.severity().name(),
                f.title(), f.description(), f.operation(), f.location(), f.basePointer(), f.headPointer(),
                f.baseValue(), f.headValue(), evidence, f.aiContributed(),
                baseIndex.line(f.basePointer()), headIndex.line(f.headPointer()), f.rootCauseKey());
    }
}
