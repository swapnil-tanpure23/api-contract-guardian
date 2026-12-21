package com.example.apiguardian.analysis.application;

import com.example.apiguardian.analysis.domain.CompatibilityContext;
import com.example.apiguardian.analysis.domain.ContractAnalyzer;
import com.example.apiguardian.analysis.infrastructure.AnalysisEntity;
import com.example.apiguardian.analysis.infrastructure.AnalysisJpaRepository;
import com.example.apiguardian.analysis.infrastructure.ContractFindingEntity;
import com.example.apiguardian.analysis.infrastructure.ContractFindingJpaRepository;
import com.example.apiguardian.shared.error.ConflictException;
import com.example.apiguardian.shared.error.NotFoundException;
import com.example.apiguardian.shared.tenant.TenantId;
import com.example.apiguardian.specification.application.SpecificationService;
import com.example.apiguardian.specification.infrastructure.ApiSpecificationEntity;
import com.example.apiguardian.specification.infrastructure.SpecificationSnapshotEntity;
import java.util.Collection;
import java.util.Optional;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Application facade for requesting and reading analyses. Never runs analysis inline. */
@Service
public class AnalysisService {

    /**
     * @param baseCommitSha commit the base snapshot was read from; defaults to the snapshot's own
     *                      commit (snapshots are content-addressed, so that may be an older commit)
     */
    public record RequestAnalysis(UUID specificationId, UUID baseSnapshotId, UUID headSnapshotId,
                                  Integer pullRequestNumber, String baseCommitSha, String headCommitSha) {

        public RequestAnalysis(UUID specificationId, UUID baseSnapshotId, UUID headSnapshotId, Integer pullRequestNumber) {
            this(specificationId, baseSnapshotId, headSnapshotId, pullRequestNumber, null, null);
        }
    }

    /** {@code created=false} means an equivalent analysis already existed (idempotent replay). */
    public record Requested(AnalysisEntity analysis, boolean created) {
    }

    private final AnalysisJpaRepository analyses;
    private final ContractFindingJpaRepository findings;
    private final SpecificationService specifications;
    private final ContractAnalyzer analyzer;
    private final ApplicationEventPublisher events;

    public AnalysisService(AnalysisJpaRepository analyses, ContractFindingJpaRepository findings,
                           SpecificationService specifications, ContractAnalyzer analyzer,
                           ApplicationEventPublisher events) {
        this.analyses = analyses;
        this.findings = findings;
        this.specifications = specifications;
        this.analyzer = analyzer;
        this.events = events;
    }

    @Transactional
    public Requested request(TenantId tenant, RequestAnalysis command, String idempotencyKey) {
        if (idempotencyKey != null) {
            Optional<AnalysisEntity> replay = analyses.findByOrganizationIdAndIdempotencyKey(tenant.value(), idempotencyKey);
            if (replay.isPresent()) {
                AnalysisEntity existing = replay.get();
                if (!existing.getSpecificationId().equals(command.specificationId())
                        || !existing.getBaseSnapshotId().equals(command.baseSnapshotId())
                        || !existing.getHeadSnapshotId().equals(command.headSnapshotId())) {
                    throw new ConflictException("IDEMPOTENCY_KEY_REUSED",
                            "Idempotency-Key was already used for a different analysis request");
                }
                return new Requested(existing, false);
            }
        }

        ApiSpecificationEntity specification = specifications.get(tenant, command.specificationId());
        SpecificationSnapshotEntity base = specifications.getSnapshot(tenant, command.baseSnapshotId());
        SpecificationSnapshotEntity head = specifications.getSnapshot(tenant, command.headSnapshotId());
        if (!base.getSpecificationId().equals(specification.getId()) || !head.getSpecificationId().equals(specification.getId())) {
            throw new IllegalArgumentException("Both snapshots must belong to the given specification");
        }

        String policyVersion = CompatibilityContext.defaults().policyVersion();
        Optional<AnalysisEntity> equivalent = analyses
                .findBySpecificationIdAndBaseSnapshotIdAndHeadSnapshotIdAndRuleSetVersionAndPolicyVersion(
                        specification.getId(), base.getId(), head.getId(), analyzer.ruleSetVersion(), policyVersion);
        if (equivalent.isPresent()) {
            return new Requested(equivalent.get(), false);
        }

        try {
            AnalysisEntity analysis = analyses.saveAndFlush(new AnalysisEntity(tenant.value(), specification.getRepositoryId(),
                    specification.getId(), base.getId(), head.getId(), command.pullRequestNumber(),
                    command.baseCommitSha() != null ? command.baseCommitSha() : base.getCommitSha(),
                    command.headCommitSha() != null ? command.headCommitSha() : head.getCommitSha(),
                    analyzer.ruleSetVersion(), policyVersion, idempotencyKey));
            return new Requested(analysis, true);
        } catch (DataIntegrityViolationException race) {
            throw new ConflictException("ANALYSIS_CONCURRENT_REQUEST", "An equivalent analysis was requested concurrently; retry");
        }
    }

    @Transactional(readOnly = true)
    public AnalysisEntity get(TenantId tenant, UUID id) {
        return analyses.findByIdAndOrganizationId(id, tenant.value())
                .orElseThrow(() -> new NotFoundException("Analysis", id));
    }

    @Transactional(readOnly = true)
    public Page<AnalysisEntity> search(TenantId tenant, UUID repositoryId, AnalysisEntity.Status status, Pageable pageable) {
        return analyses.search(tenant.value(), repositoryId, status, pageable);
    }

    @Transactional(readOnly = true)
    public Page<ContractFindingEntity> findings(TenantId tenant, UUID analysisId, Collection<String> compatibility,
                                                Pageable pageable) {
        get(tenant, analysisId);
        return compatibility == null || compatibility.isEmpty()
                ? findings.findByAnalysisIdAndOrganizationId(analysisId, tenant.value(), pageable)
                : findings.findByAnalysisIdAndOrganizationIdAndCompatibilityIn(analysisId, tenant.value(), compatibility, pageable);
    }

    /** Re-queues a FAILED analysis (runbook: docs/runbooks/reprocess-analysis.md). */
    @Transactional
    public AnalysisEntity reprocess(TenantId tenant, UUID analysisId) {
        AnalysisEntity analysis = get(tenant, analysisId);
        if (analysis.getStatus() != AnalysisEntity.Status.FAILED) {
            throw new ConflictException("ANALYSIS_NOT_FAILED", "Only FAILED analyses can be reprocessed");
        }
        analysis.requeue();
        events.publishEvent(new AnalysisStateChanged(analysis.getId(), analysis.getOrganizationId(), analysis.getStatus().name()));
        return analysis;
    }
}
