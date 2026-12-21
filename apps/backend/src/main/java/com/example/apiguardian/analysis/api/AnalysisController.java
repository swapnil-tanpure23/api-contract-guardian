package com.example.apiguardian.analysis.api;

import com.example.apiguardian.audit.application.AuditLog;
import com.example.apiguardian.analysis.application.AnalysisService;
import com.example.apiguardian.analysis.domain.Compatibility;
import com.example.apiguardian.analysis.infrastructure.AnalysisEntity;
import com.example.apiguardian.analysis.infrastructure.ContractFindingEntity;
import com.example.apiguardian.shared.tenant.TenantId;
import com.example.apiguardian.shared.web.PageResponse;
import com.example.apiguardian.shared.web.Paging;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.data.domain.Sort;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/analyses")
public class AnalysisController {

    public record CreateAnalysisRequest(@NotNull UUID specificationId, @NotNull UUID baseSnapshotId,
                                        @NotNull UUID headSnapshotId, @Positive Integer pullRequestNumber) {
    }

    public record Summary(int breaking, int potentiallyBreaking, int nonBreaking, int informational, int unknown) {
    }

    public record AnalysisResponse(UUID analysisId, String status, UUID repositoryId, UUID specificationId,
                                   UUID baseSnapshotId, UUID headSnapshotId, Integer pullRequestNumber,
                                   String baseCommit, String headCommit, Summary summary, String aiStatus,
                                   String testStatus, String ruleSetVersion, String policyVersion, int attempts,
                                   String errorCode, String errorMessage, Instant createdAt, Instant startedAt,
                                   Instant completedAt) {
        static AnalysisResponse from(AnalysisEntity a) {
            boolean finished = a.getStatus() == AnalysisEntity.Status.COMPLETED
                    || a.getStatus() == AnalysisEntity.Status.PARTIALLY_COMPLETED;
            // Counts are only meaningful once analysis finished; never show "0 breaking" for unfinished work.
            Summary summary = finished ? new Summary(a.getBreakingCount(), a.getPotentiallyBreakingCount(),
                    a.getNonBreakingCount(), a.getInformationalCount(), a.getUnknownCount()) : null;
            return new AnalysisResponse(a.getId(), a.getStatus().name(), a.getRepositoryId(), a.getSpecificationId(),
                    a.getBaseSnapshotId(), a.getHeadSnapshotId(), a.getPullRequestNumber(), a.getBaseCommitSha(),
                    a.getHeadCommitSha(), summary, a.getAiStatus(), a.getTestStatus(), a.getRuleSetVersion(),
                    a.getPolicyVersion(), a.getAttempts(), a.getErrorCode(), a.getErrorMessage(), a.getCreatedAt(),
                    a.getStartedAt(), a.getCompletedAt());
        }
    }

    public record FindingResponse(UUID id, String fingerprint, String ruleId, String changeType, String direction,
                                  String compatibility, String severity, String title, String description,
                                  String operation, String location, String basePointer, String headPointer,
                                  String baseValue, String headValue, Integer baseLine, Integer headLine,
                                  String rootCauseKey, Map<String, Object> evidence, boolean aiContributed) {
        static FindingResponse from(ContractFindingEntity f) {
            return new FindingResponse(f.getId(), f.getFingerprint(), f.getRuleId(), f.getChangeType(), f.getDirection(),
                    f.getCompatibility(), f.getSeverity(), f.getTitle(), f.getDescription(), f.getOperation(),
                    f.getLocation(), f.getBasePointer(), f.getHeadPointer(), f.getBaseValue(), f.getHeadValue(),
                    f.getBaseLine(), f.getHeadLine(), f.getRootCauseKey(), f.getEvidence(), f.isAiContributed());
        }
    }

    private final AnalysisService service;

    private final AuditLog audit;

    public AnalysisController(AnalysisService service, AuditLog audit) {
        this.service = service;
        this.audit = audit;
    }

    /** Asynchronous: returns 202 with the resource URL; replays return the existing analysis. */
    @PostMapping
    public ResponseEntity<AnalysisResponse> create(TenantId tenant,
                                                   @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
                                                   @Valid @RequestBody CreateAnalysisRequest body) {
        if (idempotencyKey != null && (idempotencyKey.isBlank() || idempotencyKey.length() > 128)) {
            throw new IllegalArgumentException("Idempotency-Key must be 1-128 characters");
        }
        AnalysisService.Requested requested = service.request(tenant, new AnalysisService.RequestAnalysis(
                body.specificationId(), body.baseSnapshotId(), body.headSnapshotId(), body.pullRequestNumber()), idempotencyKey);
        URI location = URI.create("/api/v1/analyses/" + requested.analysis().getId());
        audit.success(tenant, "analysis.requested", "analysis", requested.analysis().getId(),
                Map.of("specificationId", body.specificationId().toString()));
        return ResponseEntity.accepted().location(location).body(AnalysisResponse.from(requested.analysis()));
    }

    @GetMapping
    public PageResponse<AnalysisResponse> list(TenantId tenant,
                                               @RequestParam(required = false) UUID repositoryId,
                                               @RequestParam(required = false) AnalysisEntity.Status status,
                                               @RequestParam(defaultValue = "0") int page,
                                               @RequestParam(defaultValue = "20") int size) {
        return PageResponse.of(service.search(tenant, repositoryId, status,
                Paging.of(page, size, Sort.by(Sort.Direction.DESC, "createdAt"))), AnalysisResponse::from);
    }

    @GetMapping("/{analysisId}")
    public AnalysisResponse get(TenantId tenant, @PathVariable UUID analysisId) {
        return AnalysisResponse.from(service.get(tenant, analysisId));
    }

    @GetMapping("/{analysisId}/findings")
    public PageResponse<FindingResponse> findings(TenantId tenant, @PathVariable UUID analysisId,
                                                  @RequestParam(required = false) List<Compatibility> compatibility,
                                                  @RequestParam(defaultValue = "0") int page,
                                                  @RequestParam(defaultValue = "50") int size) {
        List<String> filter = compatibility == null ? null : compatibility.stream().map(Enum::name).toList();
        return PageResponse.of(service.findings(tenant, analysisId, filter,
                Paging.of(page, size, Sort.by("position"))), FindingResponse::from);
    }

    @PostMapping("/{analysisId}/reprocess")
    public ResponseEntity<AnalysisResponse> reprocess(TenantId tenant, @PathVariable UUID analysisId) {
        AnalysisResponse response = AnalysisResponse.from(service.reprocess(tenant, analysisId));
        audit.success(tenant, "analysis.reprocessed", "analysis", analysisId, Map.of());
        return ResponseEntity.accepted().body(response);
    }

}
