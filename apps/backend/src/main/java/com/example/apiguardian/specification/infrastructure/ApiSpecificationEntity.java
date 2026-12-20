package com.example.apiguardian.specification.infrastructure;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

/** A specification file location within a repository (e.g. {@code api/openapi.yaml}). */
@Entity
@Table(name = "api_specification")
public class ApiSpecificationEntity {

    @Id
    private UUID id;
    @Column(name = "organization_id", nullable = false, updatable = false)
    private UUID organizationId;
    @Column(name = "repository_id", nullable = false, updatable = false)
    private UUID repositoryId;
    @Column(name = "spec_path", nullable = false)
    private String specPath;
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected ApiSpecificationEntity() {
    }

    public ApiSpecificationEntity(UUID organizationId, UUID repositoryId, String specPath) {
        this.id = UUID.randomUUID();
        this.organizationId = organizationId;
        this.repositoryId = repositoryId;
        this.specPath = specPath;
        this.createdAt = Instant.now();
    }

    public UUID getId() { return id; }
    public UUID getOrganizationId() { return organizationId; }
    public UUID getRepositoryId() { return repositoryId; }
    public String getSpecPath() { return specPath; }
    public Instant getCreatedAt() { return createdAt; }
}
