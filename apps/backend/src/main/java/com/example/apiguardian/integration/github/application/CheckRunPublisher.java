package com.example.apiguardian.integration.github.application;

import com.example.apiguardian.analysis.infrastructure.AnalysisEntity;
import com.example.apiguardian.analysis.infrastructure.AnalysisJpaRepository;
import com.example.apiguardian.analysis.infrastructure.ContractFindingEntity;
import com.example.apiguardian.analysis.infrastructure.ContractFindingJpaRepository;
import com.example.apiguardian.dependency.application.ImpactService;
import com.example.apiguardian.integration.github.application.GitHubClient.RepoRef;
import com.example.apiguardian.integration.github.domain.CheckRun;
import com.example.apiguardian.integration.github.domain.CheckRunReport;
import com.example.apiguardian.integration.github.domain.CheckRunReport.AnalysisView;
import com.example.apiguardian.integration.github.domain.CheckRunReport.FindingView;
import com.example.apiguardian.integration.github.domain.CheckRunReport.ImpactView;
import com.example.apiguardian.explanation.infrastructure.ExplanationQueue;
import com.example.apiguardian.explanation.infrastructure.ExplanationStore;
import com.example.apiguardian.shared.tenant.TenantId;
import com.example.apiguardian.integration.github.infrastructure.PullRequestCheckStore;
import com.example.apiguardian.integration.github.infrastructure.PullRequestCheckStore.Check;
import com.example.apiguardian.repository.infrastructure.CodeRepositoryEntity;
import com.example.apiguardian.repository.infrastructure.CodeRepositoryJpaRepository;
import com.example.apiguardian.specification.infrastructure.ApiSpecificationEntity;
import com.example.apiguardian.specification.infrastructure.ApiSpecificationJpaRepository;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.List;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Renders the current state of one PR check and publishes it: create the check run the first
 * time, update it afterwards (so re-publication never creates duplicate checks on the PR).
 */
@Component
public class CheckRunPublisher {

    /** Findings rendered into a check run; beyond this the report links to the dashboard. */
    private static final int MAX_FINDINGS = 1000;

    private final PullRequestCheckStore checks;
    private final CodeRepositoryJpaRepository repositories;
    private final ApiSpecificationJpaRepository specifications;
    private final AnalysisJpaRepository analyses;
    private final ContractFindingJpaRepository findings;
    private final GitHubClient github;
    private final GitHubProperties properties;
    private final TransactionTemplate readOnly;
    private final MeterRegistry metrics;
    private final ImpactService impact;
    private final ExplanationQueue aiQueue;
    private final ExplanationStore explanations;

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(CheckRunPublisher.class);

    private record Snapshot(Check check, CodeRepositoryEntity repo, ApiSpecificationEntity spec, CheckRun run) {
    }

    public CheckRunPublisher(PullRequestCheckStore checks, CodeRepositoryJpaRepository repositories,
                             ApiSpecificationJpaRepository specifications, AnalysisJpaRepository analyses,
                             ContractFindingJpaRepository findings, GitHubClient github, GitHubProperties properties,
                             TransactionTemplate tx, MeterRegistry metrics, ImpactService impact,
                             ExplanationQueue aiQueue, ExplanationStore explanations) {
        this.checks = checks;
        this.repositories = repositories;
        this.specifications = specifications;
        this.analyses = analyses;
        this.findings = findings;
        this.github = github;
        this.properties = properties;
        this.readOnly = new TransactionTemplate(tx.getTransactionManager());
        this.readOnly.setReadOnly(true);
        this.metrics = metrics;
        this.impact = impact;
        this.aiQueue = aiQueue;
        this.explanations = explanations;
    }

    public void publish(PullRequestCheckStore.Claimed claimed) {
        // Read and render in a short read-only transaction; call GitHub outside of it.
        Snapshot s = readOnly.execute(status -> render(claimed.id()));
        if (s == null) {
            return;
        }
        if (s.repo().getStatus() != CodeRepositoryEntity.Status.ACTIVE) {
            throw new GitHubApiException("REPOSITORY_DISCONNECTED", "Repository was disconnected", true);
        }
        RepoRef ref = new RepoRef(s.repo().getInstallationId(), s.repo().getOwner(), s.repo().getName());
        long checkRunId;
        if (s.check().checkRunId() == null) {
            checkRunId = github.createCheckRun(ref, s.run());
        } else {
            checkRunId = s.check().checkRunId();
            github.updateCheckRun(ref, checkRunId, s.run());
        }
        checks.markPublished(s.check().id(), claimed.requestedSeq(), checkRunId,
                s.run().conclusion(), s.run().title(), s.run().summary());
        metrics.counter("guardian.checkrun.published", "conclusion",
                s.run().conclusion() == null ? s.run().status() : s.run().conclusion()).increment();
    }

    private Snapshot render(UUID checkId) {
        Check check = checks.find(checkId).orElse(null);
        if (check == null) {
            return null;
        }
        CodeRepositoryEntity repo = repositories.findById(check.repositoryId()).orElseThrow();
        ApiSpecificationEntity spec = specifications.findById(check.specificationId()).orElseThrow();
        AnalysisView view = null;
        List<FindingView> rows = List.of();
        ImpactView impactView = null;
        CheckRunReport.AiView aiView = null;
        if (check.analysisId() != null) {
            AnalysisEntity a = analyses.findById(check.analysisId()).orElseThrow();
            view = new AnalysisView(a.getStatus().name(), a.getBreakingCount(), a.getPotentiallyBreakingCount(),
                    a.getNonBreakingCount(), a.getInformationalCount(), a.getUnknownCount(), a.getErrorCode(),
                    a.getErrorMessage());
            if (a.getStatus() == AnalysisEntity.Status.COMPLETED || a.getStatus() == AnalysisEntity.Status.PARTIALLY_COMPLETED) {
                rows = findings.findByAnalysisIdAndOrganizationId(a.getId(), a.getOrganizationId(),
                                PageRequest.of(0, MAX_FINDINGS, Sort.by("position")))
                        .map(CheckRunPublisher::view).getContent();
                impactView = impact(a);
                aiView = ai(a);
            }
        }
        RepoRef ref = new RepoRef(repo.getInstallationId(), repo.getOwner(), repo.getName());
        CheckRun run = CheckRunReport.render(new CheckRunReport.Input(properties.checkName(), spec.getSpecPath(),
                check.baseSha(), check.headSha(), CheckRunReport.Outcome.valueOf(check.outcome()), check.outcomeDetail(),
                view, rows, github.blobUrlBase(ref), detailsUrl(check), impactView, aiView));
        return new Snapshot(check, repo, spec, run);
    }

    /** Consumer impact from the registry; a failure here must not block the check, so it is reported as unknown. */
    private ImpactView impact(AnalysisEntity a) {
        try {
            ImpactService.Impact i = impact.forAnalysis(new TenantId(a.getOrganizationId()), a.getId());
            return new ImpactView(i.status().name(), i.registeredConsumers(), i.consumers().stream()
                    .map(c -> new CheckRunReport.ConsumerImpactView(c.consumer().name(),
                            c.consumer().serviceIdentifier(), c.confidence().name(), c.matchedFindings(),
                            c.breakingFindings()))
                    .toList(), i.transitive().size(), i.findingsWithoutKnownConsumers().size());
        } catch (RuntimeException e) {
            log.warn("Consumer impact for analysis {} could not be computed", a.getId(), e);
            return null;
        }
    }

    /** AI explanations keyed by root cause; a failure here is reported as "unavailable", never blocks the check. */
    private CheckRunReport.AiView ai(AnalysisEntity a) {
        try {
            String status = aiQueue.state(a.getOrganizationId(), a.getId())
                    .map(ExplanationQueue.State::status).orElse("NOT_REQUESTED");
            Map<String, CheckRunReport.ExplanationView> byRoot = new LinkedHashMap<>();
            if ("COMPLETED".equals(status) || "FALLBACK".equals(status)) {
                for (ExplanationStore.Row r : explanations.forAnalysis(a.getOrganizationId(), a.getId())) {
                    byRoot.putIfAbsent(r.rootCauseKey(), new CheckRunReport.ExplanationView(r.summary(),
                            r.consumerImpact(), r.evidenceStatus(), r.generatedBy(), sources(r.citations())));
                }
            }
            return new CheckRunReport.AiView(status, byRoot);
        } catch (RuntimeException e) {
            log.warn("AI explanations for analysis {} could not be read", a.getId(), e);
            return new CheckRunReport.AiView("FAILED", Map.of());
        }
    }

    @SuppressWarnings("unchecked")
    static List<String> sources(List<Map<String, Object>> citations) {
        List<String> out = new ArrayList<>();
        for (Map<String, Object> c : citations) {
            if (!"CONTEXT".equals(c.get("kind")) || !(c.get("source") instanceof Map<?, ?> raw)) {
                continue;
            }
            Map<String, Object> s = (Map<String, Object>) raw;
            String label;
            if (s.get("documentTitle") != null) {
                label = s.get("documentTitle") + (s.get("section") != null ? " › " + s.get("section") : "");
            } else {
                label = String.valueOf(s.getOrDefault("path", "specification"))
                        + (s.get("line") != null ? " line " + s.get("line") : "")
                        + (s.get("pointer") != null ? " " + s.get("pointer") : "");
            }
            if (!out.contains(label)) {
                out.add(label);
            }
        }
        return out;
    }

    private String detailsUrl(Check check) {
        String base = properties.dashboardUrl();
        if (base == null || base.isBlank() || check.analysisId() == null) {
            return null;
        }
        return (base.endsWith("/") ? base : base + "/") + "analyses/" + check.analysisId();
    }

    private static FindingView view(ContractFindingEntity f) {
        Object remediation = f.getEvidence() == null ? null : f.getEvidence().get("remediation");
        return new FindingView(f.getRuleId(), f.getCompatibility(), f.getTitle(), f.getOperation(), f.getLocation(),
                f.getBaseValue(), f.getHeadValue(), f.getBaseLine(), f.getHeadLine(),
                remediation == null ? null : remediation.toString(), f.getRootCauseKey());
    }
}
