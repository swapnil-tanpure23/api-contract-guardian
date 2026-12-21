package com.example.apiguardian.repository.api;

import com.example.apiguardian.audit.application.AuditLog;
import com.example.apiguardian.integration.github.application.InstallationAccessVerifier;
import com.example.apiguardian.repository.application.RepositoryService;
import com.example.apiguardian.repository.infrastructure.CodeRepositoryEntity;
import com.example.apiguardian.shared.tenant.RequireRole;
import com.example.apiguardian.shared.tenant.Role;
import com.example.apiguardian.shared.tenant.TenantId;
import jakarta.servlet.http.HttpServletRequest;
import java.util.LinkedHashMap;
import java.util.Map;
import com.example.apiguardian.shared.web.PageResponse;
import com.example.apiguardian.shared.web.Paging;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.net.URI;
import java.time.Instant;
import java.util.UUID;
import org.springframework.data.domain.Sort;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/repositories")
public class RepositoryController {

    private static final String NAME = "[A-Za-z0-9._-]{1,100}";

    public record CreateRepositoryRequest(
            @NotBlank @Pattern(regexp = "(?i)github", message = "only GITHUB is supported") String provider,
            @NotBlank @Pattern(regexp = NAME) String owner,
            @NotBlank @Pattern(regexp = NAME) String name,
            @NotBlank @Size(max = 255) String defaultBranch,
            @Size(max = 64) @Pattern(regexp = "\\d+", message = "must be the numeric GitHub repository ID") String externalRepositoryId,
            @Size(max = 32) @Pattern(regexp = "\\d+", message = "must be the numeric GitHub App installation ID") String installationId) {
    }

    public record UpdateRepositoryRequest(@Size(min = 1, max = 255) String defaultBranch) {
    }

    public record RepositoryResponse(UUID id, String provider, String owner, String name, String fullName,
                                     String defaultBranch, String externalRepositoryId, String installationId,
                                     String status, Instant createdAt, Instant updatedAt) {
        static RepositoryResponse from(CodeRepositoryEntity e) {
            return new RepositoryResponse(e.getId(), e.getProvider(), e.getOwner(), e.getName(),
                    e.getOwner() + "/" + e.getName(), e.getDefaultBranch(), e.getExternalRepositoryId(),
                    e.getInstallationId(), e.getStatus().name(),
                    e.getCreatedAt(), e.getUpdatedAt());
        }
    }

    private final RepositoryService service;
    private final InstallationAccessVerifier installations;
    private final AuditLog audit;

    public RepositoryController(RepositoryService service, InstallationAccessVerifier installations, AuditLog audit) {
        this.service = service;
        this.installations = installations;
        this.audit = audit;
    }

    /**
     * Registers a repository. Binding a GitHub App installation requires GitHub to confirm that
     * the signed-in user can access the repository through it; the repository ID is then taken
     * from GitHub and may be omitted.
     */
    @PostMapping
    @RequireRole(Role.ADMIN)
    public ResponseEntity<RepositoryResponse> create(TenantId tenant, @Valid @RequestBody CreateRepositoryRequest body,
                                                     HttpServletRequest request) {
        String externalId = body.externalRepositoryId();
        if (body.installationId() != null) {
            externalId = installations.verify(tenant, request, body.owner(), body.name(), externalId,
                    body.installationId());
        }
        CodeRepositoryEntity created = service.register(tenant, new RepositoryService.RegisterRepository(
                body.provider(), body.owner(), body.name(), body.defaultBranch(), externalId,
                body.installationId()));
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("repository", created.getOwner() + "/" + created.getName());
        if (created.getInstallationId() != null) {
            details.put("installationId", created.getInstallationId());
        }
        audit.success(tenant, "repository.registered", "repository", created.getId(), details);
        return ResponseEntity.created(URI.create("/api/v1/repositories/" + created.getId()))
                .body(RepositoryResponse.from(created));
    }

    @GetMapping
    public PageResponse<RepositoryResponse> list(TenantId tenant,
                                                 @RequestParam(defaultValue = "0") int page,
                                                 @RequestParam(defaultValue = "50") int size) {
        return PageResponse.of(service.list(tenant, Paging.of(page, size, Sort.by(Sort.Direction.DESC, "createdAt"))),
                RepositoryResponse::from);
    }

    @GetMapping("/{repositoryId}")
    public RepositoryResponse get(TenantId tenant, @PathVariable UUID repositoryId) {
        return RepositoryResponse.from(service.get(tenant, repositoryId));
    }

    @PatchMapping("/{repositoryId}")
    @RequireRole(Role.ADMIN)
    public RepositoryResponse update(TenantId tenant, @PathVariable UUID repositoryId,
                                     @Valid @RequestBody UpdateRepositoryRequest body) {
        RepositoryResponse updated = RepositoryResponse.from(service.update(tenant, repositoryId, body.defaultBranch()));
        audit.success(tenant, "repository.updated", "repository", repositoryId,
                body.defaultBranch() == null ? Map.of() : Map.of("defaultBranch", body.defaultBranch()));
        return updated;
    }

    @DeleteMapping("/{repositoryId}")
    @RequireRole(Role.ADMIN)
    public ResponseEntity<Void> disconnect(TenantId tenant, @PathVariable UUID repositoryId) {
        service.disconnect(tenant, repositoryId);
        audit.success(tenant, "repository.disconnected", "repository", repositoryId, Map.of());
        return ResponseEntity.noContent().build();
    }
}
