package com.example.apiguardian.dependency.application;

import com.example.apiguardian.dependency.domain.ConsumerUsage;
import com.example.apiguardian.dependency.domain.Dependency;
import com.example.apiguardian.dependency.domain.DependencyScope;
import com.example.apiguardian.dependency.domain.EvidenceSource;
import com.example.apiguardian.dependency.domain.FindingRef;
import com.example.apiguardian.dependency.domain.SchemaPointers;
import com.example.apiguardian.dependency.domain.VerificationStatus;
import com.example.apiguardian.dependency.infrastructure.ConsumerStore;
import com.example.apiguardian.dependency.infrastructure.ConsumerStore.ConsumerRow;
import com.example.apiguardian.dependency.infrastructure.ConsumerStore.ImportRow;
import com.example.apiguardian.repository.application.RepositoryService;
import com.example.apiguardian.shared.error.ConflictException;
import com.example.apiguardian.shared.error.NotFoundException;
import com.example.apiguardian.shared.tenant.Actor;
import com.example.apiguardian.shared.tenant.TenantId;
import com.example.apiguardian.specification.application.SpecificationService;
import com.example.apiguardian.specification.domain.ContractParser;
import com.example.apiguardian.specification.domain.OperationKey;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Consumer registry: consumers, manually confirmed dependencies and consumer-spec imports. */
@Service
public class ConsumerService {

    /** A schema reference: {@code Payment} or {@code Payment.legacyStatus.code}. */
    private static final Pattern SCHEMA_REF = Pattern.compile("[A-Za-z0-9._-]{1,200}(\\.[A-Za-z0-9_$@-]{1,200}){0,20}");
    private static final int MAX_FIELDS_PER_DEPENDENCY = 500;

    public record CreateConsumer(String name, String serviceIdentifier, UUID repositoryId, String description) {
    }

    public record RegisterDependency(UUID providerSpecificationId, DependencyScope scope, String operation,
                                     List<String> fields, String schema, String evidenceReference, String revision) {
    }

    /** {@code knownInLatestSnapshot} is null when the provider has no readable snapshot to check against. */
    public record Registered(Dependency dependency, Boolean knownInLatestSnapshot) {
    }

    public record ImportResult(ImportRow importRow, int dependencies, int removedPrevious, boolean providerChecked) {
    }

    private final ConsumerStore store;
    private final RepositoryService repositories;
    private final SpecificationService specifications;
    private final ContractParser parser;

    public ConsumerService(ConsumerStore store, RepositoryService repositories, SpecificationService specifications,
                           ContractParser parser) {
        this.store = store;
        this.repositories = repositories;
        this.specifications = specifications;
        this.parser = parser;
    }

    // ------------------------------------------------------------------ consumers

    @Transactional
    public ConsumerRow create(TenantId tenant, CreateConsumer command) {
        if (command.repositoryId() != null) {
            repositories.get(tenant, command.repositoryId());
        }
        UUID id = UUID.randomUUID();
        try {
            store.insertConsumer(tenant.value(), id, command.name().strip(), command.serviceIdentifier().strip(),
                    command.repositoryId(), blankToNull(command.description()));
        } catch (DuplicateKeyException e) {
            throw new ConflictException("CONSUMER_EXISTS",
                    "A consumer with service identifier '" + command.serviceIdentifier() + "' already exists");
        }
        return get(tenant, id);
    }

    @Transactional(readOnly = true)
    public List<ConsumerRow> list(TenantId tenant) {
        return store.listConsumers(tenant.value());
    }

    @Transactional(readOnly = true)
    public ConsumerRow get(TenantId tenant, UUID id) {
        return store.findConsumer(tenant.value(), id).orElseThrow(() -> new NotFoundException("Consumer", id));
    }

    @Transactional
    public ConsumerRow update(TenantId tenant, UUID id, String name, String description, UUID repositoryId,
                              boolean clearRepository) {
        ConsumerRow current = get(tenant, id);
        if (repositoryId != null) {
            repositories.get(tenant, repositoryId);
        }
        store.updateConsumer(tenant.value(), id, name == null ? current.name() : name.strip(),
                description == null ? current.description() : blankToNull(description),
                clearRepository ? null : repositoryId != null ? repositoryId : current.repositoryId());
        return get(tenant, id);
    }

    @Transactional
    public void delete(TenantId tenant, UUID id) {
        if (!store.deleteConsumer(tenant.value(), id)) {
            throw new NotFoundException("Consumer", id);
        }
    }

    // ------------------------------------------------------------------ dependencies

    @Transactional(readOnly = true)
    public List<Dependency> dependencies(TenantId tenant, UUID consumerId) {
        get(tenant, consumerId);
        return store.dependenciesOfConsumer(tenant.value(), consumerId);
    }

    /** Dependencies of every consumer on the given specification, for the repository and explorer views. */
    @Transactional(readOnly = true)
    public List<Dependency> dependenciesOn(TenantId tenant, UUID specificationId) {
        specifications.get(tenant, specificationId);
        return store.dependenciesOn(tenant.value(), List.of(specificationId));
    }

    /** Registers a dependency stated by a person: always {@code CONFIRMED}, always with evidence. */
    @Transactional
    public Registered register(TenantId tenant, UUID consumerId, RegisterDependency command, Actor actor) {
        get(tenant, consumerId);
        specifications.get(tenant, command.providerSpecificationId());
        OperationKey operation = null;
        String operationDisplay = null;
        String schemaPointer = null;
        List<String> fields = command.fields() == null ? List.of() : command.fields().stream()
                .map(String::strip).filter(s -> !s.isEmpty()).distinct().toList();
        switch (command.scope()) {
            case API -> requireAbsent(command.operation() == null && command.schema() == null && fields.isEmpty(),
                    "API-scope dependencies take no operation, schema or fields");
            case OPERATION -> {
                requireAbsent(command.schema() == null, "OPERATION-scope dependencies take no schema");
                operation = FindingRef.parseOperation(command.operation()).orElseThrow(() ->
                        new IllegalArgumentException("operation must look like 'GET /payments/{id}'"));
                operationDisplay = operation.method() + " " + command.operation().strip()
                        .substring(command.operation().strip().indexOf(' ') + 1).strip();
                if (fields.size() > MAX_FIELDS_PER_DEPENDENCY) {
                    throw new IllegalArgumentException("At most " + MAX_FIELDS_PER_DEPENDENCY + " fields per dependency");
                }
                for (String field : fields) {
                    if (!field.startsWith("response ") || field.length() > 1000) {
                        throw new IllegalArgumentException("fields are response locations such as "
                                + "'response 200[application/json].status'");
                    }
                }
            }
            case SCHEMA -> {
                requireAbsent(command.operation() == null && fields.isEmpty(),
                        "SCHEMA-scope dependencies take no operation or fields");
                String ref = command.schema() == null ? "" : command.schema().strip();
                if (ref.startsWith("#/components/schemas/")) {
                    ref = SchemaPointers.display(ref.substring(1));
                }
                if (!SCHEMA_REF.matcher(ref).matches()) {
                    throw new IllegalArgumentException("schema must name a component schema, optionally with a "
                            + "property path, such as 'Payment' or 'Payment.status'");
                }
                String[] parts = ref.split("\\.");
                schemaPointer = SchemaPointers.pointer(parts[0], Arrays.asList(parts).subList(1, parts.length));
            }
        }
        Dependency dependency = new Dependency(UUID.randomUUID(), consumerId, command.providerSpecificationId(),
                command.scope(), operation, operationDisplay, java.util.Set.copyOf(fields), java.util.Set.of(), schemaPointer,
                VerificationStatus.CONFIRMED, EvidenceSource.MANUAL, command.evidenceReference().strip(),
                Instant.now(), blankToNull(command.revision()));
        try {
            store.insertDependency(tenant.value(), dependency, null, actor.label());
        } catch (DuplicateKeyException e) {
            throw new ConflictException("DEPENDENCY_EXISTS", "This consumer already has a confirmed dependency "
                    + "on " + dependency.describe());
        }
        return new Registered(dependency, knownInLatest(tenant, dependency));
    }

    @Transactional
    public void removeDependency(TenantId tenant, UUID consumerId, UUID dependencyId) {
        if (!store.deleteDependency(tenant.value(), consumerId, dependencyId)) {
            throw new NotFoundException("Dependency", dependencyId);
        }
    }

    // ------------------------------------------------------------------ consumer spec import

    /**
     * Imports a consumer's copy of a provider API as {@code INFERRED} evidence, replacing that
     * consumer's earlier imported dependencies on the same API. Confirmed dependencies stay.
     */
    @Transactional
    public ImportResult importSpecification(TenantId tenant, UUID consumerId, UUID providerSpecificationId,
                                            String content, String revision, Actor actor) {
        get(tenant, consumerId);
        specifications.get(tenant, providerSpecificationId);
        Map<OperationKey, ConsumerUsage.OperationUsage> usage = ConsumerUsage.extract(parser.parse(content).contract());
        if (usage.isEmpty()) {
            throw new IllegalArgumentException("The consumer specification declares no operations");
        }
        Optional<SpecificationService.LatestContract> latest =
                specifications.latestContract(tenant, providerSpecificationId);
        List<String> unmatched = new ArrayList<>();
        UUID importId = UUID.randomUUID();
        String sha = SpecificationService.sha256(content.getBytes(StandardCharsets.UTF_8));
        String rev = blankToNull(revision);
        // The revision has its own field (lastObservedRevision); the reference names the imported document.
        String evidence = "consumer spec import sha256:" + sha.substring(0, 12);
        List<Dependency> toInsert = new ArrayList<>();
        for (Map.Entry<OperationKey, ConsumerUsage.OperationUsage> e : usage.entrySet()) {
            if (latest.isPresent() && !latest.get().contract().operations().containsKey(e.getKey())) {
                unmatched.add(e.getValue().display());
                continue;
            }
            toInsert.add(new Dependency(UUID.randomUUID(), consumerId, providerSpecificationId,
                    DependencyScope.OPERATION, e.getKey(), e.getValue().display(), e.getValue().fields(),
                    e.getValue().openFields(), null, VerificationStatus.INFERRED, EvidenceSource.CONSUMER_SPEC,
                    evidence, Instant.now(), rev));
        }
        int removed = store.deleteImported(tenant.value(), consumerId, providerSpecificationId);
        ImportRow row = new ImportRow(importId, consumerId, providerSpecificationId, sha, rev, usage.size(),
                List.copyOf(unmatched), Instant.now());
        store.insertImport(tenant.value(), row);
        for (Dependency d : toInsert) {
            store.insertDependency(tenant.value(), d, importId, actor.label());
        }
        return new ImportResult(row, toInsert.size(), removed, latest.isPresent());
    }

    @Transactional(readOnly = true)
    public List<ImportRow> imports(TenantId tenant, UUID consumerId) {
        get(tenant, consumerId);
        return store.imports(tenant.value(), consumerId);
    }

    // ------------------------------------------------------------------ helpers

    private Boolean knownInLatest(TenantId tenant, Dependency d) {
        if (d.scope() == DependencyScope.API) {
            return null;
        }
        return specifications.latestContract(tenant, d.providerSpecificationId()).map(latest -> {
            if (d.scope() == DependencyScope.OPERATION) {
                return latest.contract().operations().containsKey(d.operation());
            }
            return null; // component schemas are inlined by the parser; existence is not checked
        }).orElse(null);
    }

    private static void requireAbsent(boolean ok, String message) {
        if (!ok) {
            throw new IllegalArgumentException(message);
        }
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }
}
