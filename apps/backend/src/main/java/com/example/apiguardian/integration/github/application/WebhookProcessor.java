package com.example.apiguardian.integration.github.application;

import com.example.apiguardian.analysis.application.AnalysisService;
import com.example.apiguardian.integration.github.application.GitHubClient.RepoRef;
import com.example.apiguardian.integration.github.domain.CheckRunReport.Outcome;
import com.example.apiguardian.integration.github.infrastructure.PullRequestCheckStore;
import com.example.apiguardian.integration.github.infrastructure.PullRequestCheckStore.NewCheck;
import com.example.apiguardian.integration.github.infrastructure.WebhookDeliveryStore;
import com.example.apiguardian.integration.github.infrastructure.WebhookDeliveryStore.Delivery;
import com.example.apiguardian.integration.github.infrastructure.WebhookDeliveryStore.Status;
import com.example.apiguardian.repository.infrastructure.CodeRepositoryEntity;
import com.example.apiguardian.repository.infrastructure.CodeRepositoryJpaRepository;
import com.example.apiguardian.shared.tenant.TenantId;
import com.example.apiguardian.specification.application.SpecificationService;
import com.example.apiguardian.specification.domain.SpecificationValidationException;
import com.example.apiguardian.specification.domain.ValidationIssue;
import com.example.apiguardian.specification.infrastructure.ApiSpecificationEntity;
import com.example.apiguardian.specification.infrastructure.SpecificationSnapshotEntity;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Processes one stored delivery. Runs outside a DB transaction because it calls GitHub; every
 * write it makes is idempotent (content-addressed snapshots, analysis identity, unique PR check
 * per head commit), so a crash or retry at any point is safe.
 */
@Component
public class WebhookProcessor {

    private static final Logger log = LoggerFactory.getLogger(WebhookProcessor.class);

    public record Result(Status status, String outcome) {
    }

    private final WebhookDeliveryStore deliveries;
    private final PullRequestCheckStore checks;
    private final CodeRepositoryJpaRepository repositories;
    private final SpecificationService specifications;
    private final AnalysisService analyses;
    private final GitHubClient github;

    public WebhookProcessor(WebhookDeliveryStore deliveries, PullRequestCheckStore checks,
                            CodeRepositoryJpaRepository repositories, SpecificationService specifications,
                            AnalysisService analyses, GitHubClient github) {
        this.deliveries = deliveries;
        this.checks = checks;
        this.repositories = repositories;
        this.specifications = specifications;
        this.analyses = analyses;
        this.github = github;
    }

    public Result process(Delivery d) {
        return switch (d.event()) {
            case "pull_request" -> pullRequest(d);
            case "installation" -> {
                int n = d.installationId() == null ? 0 : deliveries.disconnectInstallation(d.installationId());
                log.info("installation {} {}: disconnected {} repositories", d.installationId(), d.action(), n);
                yield new Result(Status.PROCESSED, "REPOSITORIES_DISCONNECTED:" + n);
            }
            default -> new Result(Status.IGNORED, "EVENT_NOT_HANDLED");
        };
    }

    private Result pullRequest(Delivery d) {
        // Tenant resolution: only by GitHub's immutable repository ID, and only if the installation
        // that sent the event is the one bound to the registration. Never by owner/name.
        Optional<CodeRepositoryEntity> found = repositories.findByProviderAndExternalRepositoryId("GITHUB",
                d.repositoryExternalId());
        if (found.isEmpty()) {
            return new Result(Status.IGNORED, "REPOSITORY_NOT_REGISTERED");
        }
        CodeRepositoryEntity repo = found.get();
        if (repo.getStatus() != CodeRepositoryEntity.Status.ACTIVE) {
            return new Result(Status.IGNORED, "REPOSITORY_DISCONNECTED");
        }
        if (repo.getInstallationId() == null || !Objects.equals(repo.getInstallationId(), d.installationId())) {
            log.warn("webhook installation {} does not match registration of repository {}", d.installationId(),
                    repo.getId());
            return new Result(Status.IGNORED, "INSTALLATION_MISMATCH");
        }
        deliveries.assignTenant(d.id(), repo.getOrganizationId(), repo.getId());

        TenantId tenant = new TenantId(repo.getOrganizationId());
        List<ApiSpecificationEntity> specs = specifications.listForRepository(tenant, repo.getId());
        if (specs.isEmpty()) {
            return new Result(Status.IGNORED, "NO_SPECIFICATIONS");
        }
        RepoRef ref = new RepoRef(repo.getInstallationId(), repo.getOwner(), repo.getName());
        int queued = 0;
        for (ApiSpecificationEntity spec : specs) {
            if (checks.exists(repo.getId(), spec.getId(), d.headSha())) {
                continue; // this head commit was already handled for this spec
            }
            Optional<NewCheck> check = evaluate(d, tenant, repo, spec, ref);
            if (check.isPresent() && checks.insertIfAbsent(check.get())) {
                queued++;
            }
        }
        return new Result(Status.PROCESSED, "CHECKS_QUEUED:" + queued);
    }

    private Optional<NewCheck> evaluate(Delivery d, TenantId tenant, CodeRepositoryEntity repo,
                                        ApiSpecificationEntity spec, RepoRef ref) {
        Optional<String> head = github.readFile(ref, spec.getSpecPath(), d.headSha());
        Optional<String> base = github.readFile(ref, spec.getSpecPath(), d.baseSha());
        if (head.isEmpty() && base.isEmpty()) {
            return Optional.empty(); // the spec is not part of this pull request's branches
        }
        if (head.isEmpty()) {
            return Optional.of(check(d, repo, spec, null, Outcome.SPEC_REMOVED, null));
        }
        String label = "pr-" + d.pullRequestNumber();
        SpecificationSnapshotEntity headSnapshot;
        try {
            headSnapshot = specifications.addSnapshot(tenant, spec.getId(), head.get(), d.headSha(), label + "-head").snapshot();
        } catch (SpecificationValidationException e) {
            return Optional.of(check(d, repo, spec, null, Outcome.SPEC_INVALID, describe(e)));
        }
        if (base.isEmpty()) {
            return Optional.of(check(d, repo, spec, null, Outcome.SPEC_ADDED, null));
        }
        SpecificationSnapshotEntity baseSnapshot;
        try {
            baseSnapshot = specifications.addSnapshot(tenant, spec.getId(), base.get(), d.baseSha(), label + "-base").snapshot();
        } catch (SpecificationValidationException e) {
            return Optional.of(check(d, repo, spec, null, Outcome.BASE_INVALID, describe(e)));
        }
        UUID analysisId = analyses.request(tenant, new AnalysisService.RequestAnalysis(spec.getId(),
                baseSnapshot.getId(), headSnapshot.getId(), d.pullRequestNumber(), d.baseSha(), d.headSha()), null)
                .analysis().getId();
        return Optional.of(check(d, repo, spec, analysisId, Outcome.ANALYSIS, null));
    }

    private static NewCheck check(Delivery d, CodeRepositoryEntity repo, ApiSpecificationEntity spec, UUID analysisId,
                                  Outcome outcome,
                                  String detail) {
        return new NewCheck(repo.getOrganizationId(), repo.getId(), spec.getId(), d.pullRequestNumber(), d.baseSha(),
                d.headSha(), analysisId, outcome.name(), detail);
    }

    private static String describe(SpecificationValidationException e) {
        return e.issues().stream().limit(10)
                .map((ValidationIssue i) -> i.code() + (i.pointer() == null ? "" : " at " + i.pointer()) + ": " + i.message())
                .collect(Collectors.joining("\n"));
    }
}
