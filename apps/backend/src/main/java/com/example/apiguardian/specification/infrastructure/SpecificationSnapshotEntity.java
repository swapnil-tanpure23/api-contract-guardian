package com.example.apiguardian.specification.infrastructure;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

/** Immutable metadata of one specification document version. No setters by design. */
@Entity
@Table(name = "specification_snapshot")
public class SpecificationSnapshotEntity {

    @Id
    private UUID id;
    @Column(name = "organization_id", nullable = false, updatable = false)
    private UUID organizationId;
    @Column(name = "specification_id", nullable = false, updatable = false)
    private UUID specificationId;
    @Column(name = "commit_sha", updatable = false)
    private String commitSha;
    @Column(updatable = false)
    private String label;
    @Column(nullable = false, updatable = false)
    private String format;
    @Column(name = "openapi_version", nullable = false, updatable = false)
    private String openApiVersion;
    @Column(name = "content_hash", nullable = false, updatable = false)
    private String contentHash;
    @Column(name = "size_bytes", nullable = false, updatable = false)
    private long sizeBytes;
    @Column(name = "storage_uri", nullable = false, updatable = false)
    private String storageUri;
    @Column(name = "operation_count", nullable = false, updatable = false)
    private int operationCount;
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected SpecificationSnapshotEntity() {
    }

    public SpecificationSnapshotEntity(UUID organizationId, UUID specificationId, String commitSha, String label,
                                       String format, String openApiVersion, String contentHash, long sizeBytes,
                                       String storageUri, int operationCount) {
        this.id = UUID.randomUUID();
        this.organizationId = organizationId;
        this.specificationId = specificationId;
        this.commitSha = commitSha;
        this.label = label;
        this.format = format;
        this.openApiVersion = openApiVersion;
        this.contentHash = contentHash;
        this.sizeBytes = sizeBytes;
        this.storageUri = storageUri;
        this.operationCount = operationCount;
        this.createdAt = Instant.now();
    }

    public UUID getId() { return id; }
    public UUID getOrganizationId() { return organizationId; }
    public UUID getSpecificationId() { return specificationId; }
    public String getCommitSha() { return commitSha; }
    public String getLabel() { return label; }
    public String getFormat() { return format; }
    public String getOpenApiVersion() { return openApiVersion; }
    public String getContentHash() { return contentHash; }
    public long getSizeBytes() { return sizeBytes; }
    public String getStorageUri() { return storageUri; }
    public int getOperationCount() { return operationCount; }
    public Instant getCreatedAt() { return createdAt; }
}
