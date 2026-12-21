package com.example.apiguardian.specification.application;

import com.example.apiguardian.repository.application.RepositoryService;
import com.example.apiguardian.repository.infrastructure.CodeRepositoryEntity;
import com.example.apiguardian.shared.error.ConflictException;
import com.example.apiguardian.shared.error.NotFoundException;
import com.example.apiguardian.shared.tenant.TenantId;
import com.example.apiguardian.specification.domain.ContractParser;
import com.example.apiguardian.specification.infrastructure.ApiSpecificationEntity;
import com.example.apiguardian.specification.infrastructure.ApiSpecificationJpaRepository;
import com.example.apiguardian.specification.infrastructure.SpecificationSnapshotEntity;
import com.example.apiguardian.specification.infrastructure.SpecificationSnapshotJpaRepository;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class SpecificationService {

    public record SnapshotResult(SpecificationSnapshotEntity snapshot, boolean created,
                                 List<com.example.apiguardian.specification.domain.ValidationIssue> warnings) {
    }

    private final RepositoryService repositories;
    private final ApiSpecificationJpaRepository specifications;
    private final SpecificationSnapshotJpaRepository snapshots;
    private final ContractParser parser;
    private final ArtifactStore artifactStore;

    public SpecificationService(RepositoryService repositories, ApiSpecificationJpaRepository specifications,
                                SpecificationSnapshotJpaRepository snapshots, ContractParser parser,
                                ArtifactStore artifactStore) {
        this.repositories = repositories;
        this.specifications = specifications;
        this.snapshots = snapshots;
        this.parser = parser;
        this.artifactStore = artifactStore;
    }

    @Transactional
    public ApiSpecificationEntity register(TenantId tenant, UUID repositoryId, String specPath) {
        CodeRepositoryEntity repository = repositories.get(tenant, repositoryId);
        String normalizedPath = normalizePath(specPath);
        if (specifications.existsByRepositoryIdAndSpecPath(repository.getId(), normalizedPath)) {
            throw new ConflictException("SPECIFICATION_EXISTS", "Specification path is already registered: " + normalizedPath);
        }
        return specifications.save(new ApiSpecificationEntity(tenant.value(), repository.getId(), normalizedPath));
    }

    @Transactional(readOnly = true)
    public List<ApiSpecificationEntity> listForRepository(TenantId tenant, UUID repositoryId) {
        repositories.get(tenant, repositoryId); // tenant check + 404
        return specifications.findAllByRepositoryIdAndOrganizationIdOrderBySpecPath(repositoryId, tenant.value());
    }

    @Transactional(readOnly = true)
    public ApiSpecificationEntity get(TenantId tenant, UUID specificationId) {
        return specifications.findByIdAndOrganizationId(specificationId, tenant.value())
                .orElseThrow(() -> new NotFoundException("Specification", specificationId));
    }

    /**
     * Validates, stores and records an immutable snapshot. Identical content for the same
     * specification returns the existing snapshot (idempotent upload).
     */
    @Transactional
    public SnapshotResult addSnapshot(TenantId tenant, UUID specificationId, String content, String commitSha, String label) {
        ApiSpecificationEntity specification = get(tenant, specificationId);
        ContractParser.ParsedContract parsed = parser.parse(content); // throws 422 on invalid input

        byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
        String hash = sha256(bytes);
        var existing = snapshots.findBySpecificationIdAndContentHash(specification.getId(), hash);
        if (existing.isPresent()) {
            return new SnapshotResult(existing.get(), false, parsed.warnings());
        }
        String storageUri = artifactStore.put(hash, bytes);
        try {
            SpecificationSnapshotEntity snapshot = snapshots.saveAndFlush(new SpecificationSnapshotEntity(
                    tenant.value(), specification.getId(), commitSha, label, detectFormat(content),
                    parsed.openApiVersion(), hash, bytes.length, storageUri, parsed.contract().operations().size()));
            return new SnapshotResult(snapshot, true, parsed.warnings());
        } catch (DataIntegrityViolationException race) {
            throw new ConflictException("SNAPSHOT_CONCURRENT_UPLOAD", "Identical snapshot was uploaded concurrently; retry");
        }
    }

    /** A provider contract as last uploaded: its newest snapshot, integrity-checked and parsed. */
    public record LatestContract(SpecificationSnapshotEntity snapshot,
                                 com.example.apiguardian.specification.domain.NormalizedContract contract) {
    }

    /**
     * The newest snapshot of a specification, parsed. Empty when there is none, or when it cannot
     * be read or parsed (callers then treat the provider's current contract as unknown).
     */
    @Transactional(readOnly = true)
    public java.util.Optional<LatestContract> latestContract(TenantId tenant, UUID specificationId) {
        return listSnapshots(tenant, specificationId).stream().findFirst().flatMap(snapshot ->
                artifactStore.get(snapshot.getStorageUri())
                        .filter(bytes -> sha256(bytes).equals(snapshot.getContentHash()))
                        .flatMap(bytes -> {
                            try {
                                return java.util.Optional.of(new LatestContract(snapshot,
                                        parser.parse(new String(bytes, StandardCharsets.UTF_8)).contract()));
                            } catch (RuntimeException e) {
                                return java.util.Optional.empty();
                            }
                        }));
    }

    @Transactional(readOnly = true)
    public List<SpecificationSnapshotEntity> listSnapshots(TenantId tenant, UUID specificationId) {
        get(tenant, specificationId);
        return snapshots.findAllBySpecificationIdAndOrganizationIdOrderByCreatedAtDesc(specificationId, tenant.value());
    }

    @Transactional(readOnly = true)
    public SpecificationSnapshotEntity getSnapshot(TenantId tenant, UUID snapshotId) {
        return snapshots.findByIdAndOrganizationId(snapshotId, tenant.value())
                .orElseThrow(() -> new NotFoundException("Snapshot", snapshotId));
    }

    /** Validates without storing anything. */
    public ContractParser.ParsedContract validate(TenantId tenant, UUID specificationId, String content) {
        get(tenant, specificationId);
        return parser.parse(content);
    }

    static String normalizePath(String path) {
        String p = path.strip().replace('\\', '/');
        while (p.startsWith("/")) {
            p = p.substring(1);
        }
        if (p.isEmpty() || p.contains("..") || p.length() > 512) {
            throw new IllegalArgumentException("Invalid specification path");
        }
        return p;
    }

    static String detectFormat(String content) {
        String trimmed = content.stripLeading();
        return trimmed.startsWith("{") ? "JSON" : "YAML";
    }

    public static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
