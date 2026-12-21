package com.example.apiguardian.repository.api;

import com.example.apiguardian.repository.application.RepositoryService;
import com.example.apiguardian.repository.infrastructure.CodeRepositoryEntity;
import com.example.apiguardian.shared.tenant.TenantId;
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

    public RepositoryController(RepositoryService service) {
        this.service = service;
    }

    @PostMapping
    public ResponseEntity<RepositoryResponse> create(TenantId tenant, @Valid @RequestBody CreateRepositoryRequest body) {
        CodeRepositoryEntity created = service.register(tenant, new RepositoryService.RegisterRepository(
                body.provider(), body.owner(), body.name(), body.defaultBranch(), body.externalRepositoryId(),
                body.installationId()));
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
    public RepositoryResponse update(TenantId tenant, @PathVariable UUID repositoryId,
                                     @Valid @RequestBody UpdateRepositoryRequest body) {
        return RepositoryResponse.from(service.update(tenant, repositoryId, body.defaultBranch()));
    }

    @DeleteMapping("/{repositoryId}")
    public ResponseEntity<Void> disconnect(TenantId tenant, @PathVariable UUID repositoryId) {
        service.disconnect(tenant, repositoryId);
        return ResponseEntity.noContent().build();
    }
}
