package com.example.apiguardian.dependency.api;

import com.example.apiguardian.audit.application.AuditLog;
import com.example.apiguardian.dependency.application.ConsumerService;
import com.example.apiguardian.dependency.domain.Dependency;
import com.example.apiguardian.dependency.domain.DependencyScope;
import com.example.apiguardian.dependency.infrastructure.ConsumerStore.ConsumerRow;
import com.example.apiguardian.dependency.infrastructure.ConsumerStore.ImportRow;
import com.example.apiguardian.identity.application.CurrentActor;
import com.example.apiguardian.shared.tenant.TenantId;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.net.URI;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * Consumer registry. Reading needs VIEWER; registering consumers and dependencies needs MEMBER
 * (the default for unsafe methods): consumers' owners are expected to record their own usage.
 */
@RestController
public class ConsumerController {

    public record CreateConsumerRequest(
            @NotBlank @Size(max = 200) String name,
            @NotBlank @Size(max = 200) @Pattern(regexp = "[A-Za-z0-9._:/@-]+",
                    message = "letters, digits and . _ : / @ - only") String serviceIdentifier,
            UUID repositoryId,
            @Size(max = 2000) String description) {
    }

    /** {@code clearRepository} unlinks the repository; a null field is left unchanged. */
    public record UpdateConsumerRequest(@Size(min = 1, max = 200) String name, @Size(max = 2000) String description,
                                        UUID repositoryId, boolean clearRepository) {
    }

    public record ConsumerResponse(UUID id, String name, String serviceIdentifier, UUID repositoryId,
                                   String description, int dependencyCount, Instant createdAt, Instant updatedAt) {
        static ConsumerResponse from(ConsumerRow c) {
            return new ConsumerResponse(c.id(), c.name(), c.serviceIdentifier(), c.repositoryId(), c.description(),
                    c.dependencyCount(), c.createdAt(), c.updatedAt());
        }
    }

    public record RegisterDependencyRequest(
            @NotNull UUID providerSpecificationId,
            @NotNull DependencyScope scope,
            @Size(max = 600) String operation,
            @Size(max = 500) List<@NotBlank @Size(max = 1000) String> fields,
            @Size(max = 1000) String schema,
            @NotBlank @Size(max = 1000) String evidenceReference,
            @Size(max = 200) String revision) {
    }

    public record DependencyResponse(UUID id, UUID consumerId, UUID providerSpecificationId, String scope,
                                     String operation, List<String> fields, List<String> openFields,
                                     String schemaPointer, String uses, String verificationStatus,
                                     String evidenceSource, String evidenceReference, Instant lastObservedAt,
                                     String lastObservedRevision, Boolean knownInLatestSnapshot) {
        static DependencyResponse from(Dependency d, Boolean known) {
            return new DependencyResponse(d.id(), d.consumerId(), d.providerSpecificationId(), d.scope().name(),
                    d.operationDisplay(), d.fields().stream().sorted().toList(),
                    d.openFields().stream().sorted().toList(), d.schemaPointer(), d.describe(),
                    d.verification().name(), d.source().name(), d.evidenceReference(), d.lastObservedAt(),
                    d.lastObservedRevision(), known);
        }
    }

    public record ImportRequest(@NotNull UUID providerSpecificationId, @NotBlank String content,
                                @Size(max = 200) String revision) {
    }

    public record ImportResponse(UUID importId, UUID consumerId, UUID providerSpecificationId, String contentSha256,
                                 String revision, int operationCount, int dependencies, int replacedDependencies,
                                 List<String> unmatchedOperations, boolean checkedAgainstProvider,
                                 Instant importedAt) {
        static ImportResponse from(ImportRow r, int dependencies, int replaced, boolean checked) {
            return new ImportResponse(r.id(), r.consumerId(), r.providerSpecificationId(), r.contentSha256(),
                    r.revision(), r.operationCount(), dependencies, replaced, r.unmatchedOperations(), checked,
                    r.importedAt());
        }
    }

    private final ConsumerService service;
    private final AuditLog audit;

    public ConsumerController(ConsumerService service, AuditLog audit) {
        this.service = service;
        this.audit = audit;
    }

    // ------------------------------------------------------------------ consumers

    @PostMapping("/api/v1/consumers")
    public ResponseEntity<ConsumerResponse> create(TenantId tenant, @Valid @RequestBody CreateConsumerRequest body) {
        ConsumerRow created = service.create(tenant, new ConsumerService.CreateConsumer(body.name(),
                body.serviceIdentifier(), body.repositoryId(), body.description()));
        audit.success(tenant, "consumer.created", "consumer", created.id(),
                Map.of("serviceIdentifier", created.serviceIdentifier()));
        return ResponseEntity.created(URI.create("/api/v1/consumers/" + created.id()))
                .body(ConsumerResponse.from(created));
    }

    @GetMapping("/api/v1/consumers")
    public List<ConsumerResponse> list(TenantId tenant) {
        return service.list(tenant).stream().map(ConsumerResponse::from).toList();
    }

    @GetMapping("/api/v1/consumers/{consumerId}")
    public ConsumerResponse get(TenantId tenant, @PathVariable UUID consumerId) {
        return ConsumerResponse.from(service.get(tenant, consumerId));
    }

    @PatchMapping("/api/v1/consumers/{consumerId}")
    public ConsumerResponse update(TenantId tenant, @PathVariable UUID consumerId,
                                   @Valid @RequestBody UpdateConsumerRequest body) {
        ConsumerRow updated = service.update(tenant, consumerId, body.name(), body.description(),
                body.repositoryId(), body.clearRepository());
        audit.success(tenant, "consumer.updated", "consumer", consumerId, Map.of());
        return ConsumerResponse.from(updated);
    }

    @DeleteMapping("/api/v1/consumers/{consumerId}")
    public ResponseEntity<Void> delete(TenantId tenant, @PathVariable UUID consumerId) {
        ConsumerRow consumer = service.get(tenant, consumerId);
        service.delete(tenant, consumerId);
        audit.success(tenant, "consumer.deleted", "consumer", consumerId,
                Map.of("serviceIdentifier", consumer.serviceIdentifier()));
        return ResponseEntity.noContent().build();
    }

    // ------------------------------------------------------------------ dependencies

    @GetMapping("/api/v1/consumers/{consumerId}/dependencies")
    public List<DependencyResponse> dependencies(TenantId tenant, @PathVariable UUID consumerId) {
        return service.dependencies(tenant, consumerId).stream().map(d -> DependencyResponse.from(d, null)).toList();
    }

    @PostMapping("/api/v1/consumers/{consumerId}/dependencies")
    public ResponseEntity<DependencyResponse> register(TenantId tenant, @PathVariable UUID consumerId,
                                                       @Valid @RequestBody RegisterDependencyRequest body) {
        ConsumerService.Registered registered = service.register(tenant, consumerId,
                new ConsumerService.RegisterDependency(body.providerSpecificationId(), body.scope(), body.operation(),
                        body.fields(), body.schema(), body.evidenceReference(), body.revision()), CurrentActor.get());
        Dependency d = registered.dependency();
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("providerSpecificationId", d.providerSpecificationId());
        details.put("uses", d.describe());
        details.put("evidence", d.evidenceReference());
        audit.success(tenant, "dependency.registered", "dependency", d.id(), details);
        return ResponseEntity.created(URI.create("/api/v1/consumers/" + consumerId + "/dependencies/" + d.id()))
                .body(DependencyResponse.from(d, registered.knownInLatestSnapshot()));
    }

    @DeleteMapping("/api/v1/consumers/{consumerId}/dependencies/{dependencyId}")
    public ResponseEntity<Void> removeDependency(TenantId tenant, @PathVariable UUID consumerId,
                                                 @PathVariable UUID dependencyId) {
        service.removeDependency(tenant, consumerId, dependencyId);
        audit.success(tenant, "dependency.removed", "dependency", dependencyId, Map.of("consumerId", consumerId));
        return ResponseEntity.noContent().build();
    }

    /** Every consumer dependency on one provider specification: the repository / explorer view. */
    @GetMapping("/api/v1/specifications/{specificationId}/dependents")
    public List<DependencyResponse> dependents(TenantId tenant, @PathVariable UUID specificationId) {
        return service.dependenciesOn(tenant, specificationId).stream()
                .map(d -> DependencyResponse.from(d, null)).toList();
    }

    // ------------------------------------------------------------------ imports

    @PostMapping("/api/v1/consumers/{consumerId}/spec-imports")
    public ResponseEntity<ImportResponse> importSpecification(TenantId tenant, @PathVariable UUID consumerId,
                                                              @Valid @RequestBody ImportRequest body) {
        ConsumerService.ImportResult result = service.importSpecification(tenant, consumerId,
                body.providerSpecificationId(), body.content(), body.revision(), CurrentActor.get());
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("providerSpecificationId", body.providerSpecificationId());
        details.put("dependencies", result.dependencies());
        details.put("unmatchedOperations", result.importRow().unmatchedOperations().size());
        details.put("sha256", result.importRow().contentSha256());
        audit.success(tenant, "consumer.spec_imported", "consumer", consumerId, details);
        return ResponseEntity.status(201).body(ImportResponse.from(result.importRow(), result.dependencies(),
                result.removedPrevious(), result.providerChecked()));
    }

    @GetMapping("/api/v1/consumers/{consumerId}/spec-imports")
    public List<ImportResponse> imports(TenantId tenant, @PathVariable UUID consumerId) {
        return service.imports(tenant, consumerId).stream()
                .map(r -> ImportResponse.from(r, -1, -1, true)).toList();
    }
}
