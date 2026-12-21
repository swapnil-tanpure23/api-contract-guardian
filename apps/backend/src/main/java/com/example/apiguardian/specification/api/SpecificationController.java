package com.example.apiguardian.specification.api;

import com.example.apiguardian.audit.application.AuditLog;
import com.example.apiguardian.shared.tenant.RequireRole;
import com.example.apiguardian.shared.tenant.Role;
import java.util.Map;
import com.example.apiguardian.shared.tenant.TenantId;
import com.example.apiguardian.specification.application.SpecificationService;
import com.example.apiguardian.specification.domain.ContractParser;
import com.example.apiguardian.specification.domain.ValidationIssue;
import com.example.apiguardian.specification.infrastructure.ApiSpecificationEntity;
import com.example.apiguardian.specification.infrastructure.SpecificationSnapshotEntity;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class SpecificationController {

    public record RegisterSpecificationRequest(@NotBlank @Size(max = 512) String specPath) {
    }

    /** Document content is sent inline; the parser enforces the size limit. */
    public record SnapshotRequest(
            @NotBlank String content,
            @Pattern(regexp = "[0-9a-f]{7,40}", message = "must be a hex commit SHA") String commitSha,
            @Size(max = 200) String label) {
    }

    public record ValidateRequest(@NotBlank String content) {
    }

    public record SpecificationResponse(UUID id, UUID repositoryId, String specPath, Instant createdAt) {
        static SpecificationResponse from(ApiSpecificationEntity e) {
            return new SpecificationResponse(e.getId(), e.getRepositoryId(), e.getSpecPath(), e.getCreatedAt());
        }
    }

    public record SnapshotResponse(UUID id, UUID specificationId, String commitSha, String label, String format,
                                   String openApiVersion, String contentHash, long sizeBytes, int operationCount,
                                   Instant createdAt, List<ValidationIssue> warnings) {
        static SnapshotResponse from(SpecificationSnapshotEntity e, List<ValidationIssue> warnings) {
            return new SnapshotResponse(e.getId(), e.getSpecificationId(), e.getCommitSha(), e.getLabel(), e.getFormat(),
                    e.getOpenApiVersion(), e.getContentHash(), e.getSizeBytes(), e.getOperationCount(), e.getCreatedAt(),
                    warnings == null || warnings.isEmpty() ? null : warnings);
        }
    }

    public record ValidationResponse(boolean valid, String openApiVersion, int operationCount, List<ValidationIssue> warnings) {
    }

    private final SpecificationService service;
    private final AuditLog audit;

    public SpecificationController(SpecificationService service, AuditLog audit) {
        this.service = service;
        this.audit = audit;
    }

    @PostMapping("/api/v1/repositories/{repositoryId}/specifications")
    @RequireRole(Role.ADMIN)
    public ResponseEntity<SpecificationResponse> register(TenantId tenant, @PathVariable UUID repositoryId,
                                                          @Valid @RequestBody RegisterSpecificationRequest body) {
        ApiSpecificationEntity spec = service.register(tenant, repositoryId, body.specPath());
        audit.success(tenant, "specification.registered", "specification", spec.getId(),
                Map.of("repositoryId", repositoryId.toString(), "specPath", body.specPath()));
        return ResponseEntity.created(URI.create("/api/v1/specifications/" + spec.getId()))
                .body(SpecificationResponse.from(spec));
    }

    @GetMapping("/api/v1/repositories/{repositoryId}/specifications")
    public List<SpecificationResponse> list(TenantId tenant, @PathVariable UUID repositoryId) {
        return service.listForRepository(tenant, repositoryId).stream().map(SpecificationResponse::from).toList();
    }

    @GetMapping("/api/v1/specifications/{specificationId}")
    public SpecificationResponse get(TenantId tenant, @PathVariable UUID specificationId) {
        return SpecificationResponse.from(service.get(tenant, specificationId));
    }

    @PostMapping("/api/v1/specifications/{specificationId}/snapshots")
    public ResponseEntity<SnapshotResponse> addSnapshot(TenantId tenant, @PathVariable UUID specificationId,
                                                        @Valid @RequestBody SnapshotRequest body) {
        SpecificationService.SnapshotResult result =
                service.addSnapshot(tenant, specificationId, body.content(), body.commitSha(), body.label());
        SnapshotResponse response = SnapshotResponse.from(result.snapshot(), result.warnings());
        return result.created()
                ? ResponseEntity.created(URI.create("/api/v1/snapshots/" + result.snapshot().getId())).body(response)
                : ResponseEntity.ok(response);
    }

    @GetMapping("/api/v1/specifications/{specificationId}/snapshots")
    public List<SnapshotResponse> listSnapshots(TenantId tenant, @PathVariable UUID specificationId) {
        return service.listSnapshots(tenant, specificationId).stream().map(s -> SnapshotResponse.from(s, null)).toList();
    }

    @GetMapping("/api/v1/snapshots/{snapshotId}")
    public SnapshotResponse getSnapshot(TenantId tenant, @PathVariable UUID snapshotId) {
        return SnapshotResponse.from(service.getSnapshot(tenant, snapshotId), null);
    }

    /** Returns 200 when valid; invalid documents produce a 422 problem with structured errors. */
    @PostMapping("/api/v1/specifications/{specificationId}/validate")
    @org.springframework.web.bind.annotation.ResponseStatus(HttpStatus.OK)
    public ValidationResponse validate(TenantId tenant, @PathVariable UUID specificationId,
                                       @Valid @RequestBody ValidateRequest body) {
        ContractParser.ParsedContract parsed = service.validate(tenant, specificationId, body.content());
        return new ValidationResponse(true, parsed.openApiVersion(), parsed.contract().operations().size(), parsed.warnings());
    }
}
