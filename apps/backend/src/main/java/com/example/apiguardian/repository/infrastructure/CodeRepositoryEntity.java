package com.example.apiguardian.repository.infrastructure;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.UUID;

/** A source repository (GitHub initially) registered by an organization. */
@Entity
@Table(name = "code_repository")
public class CodeRepositoryEntity {

    public enum Status { ACTIVE, DISCONNECTED }

    @Id
    private UUID id;
    @Column(name = "organization_id", nullable = false, updatable = false)
    private UUID organizationId;
    @Column(nullable = false)
    private String provider;
    @Column(name = "external_repository_id")
    private String externalRepositoryId;
    @Column(nullable = false)
    private String owner;
    @Column(nullable = false)
    private String name;
    @Column(name = "default_branch", nullable = false)
    private String defaultBranch;
    @Column(name = "installation_id")
    private String installationId;
    @Column(nullable = false)
    @jakarta.persistence.Enumerated(jakarta.persistence.EnumType.STRING)
    private Status status;
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;
    @Version
    private long version;

    protected CodeRepositoryEntity() {
    }

    public CodeRepositoryEntity(UUID organizationId, String provider, String externalRepositoryId, String owner,
                                String name, String defaultBranch, String installationId) {
        this.id = UUID.randomUUID();
        this.organizationId = organizationId;
        this.provider = provider;
        this.externalRepositoryId = externalRepositoryId;
        this.owner = owner;
        this.name = name;
        this.defaultBranch = defaultBranch;
        this.installationId = installationId;
        this.status = Status.ACTIVE;
        this.createdAt = Instant.now();
        this.updatedAt = this.createdAt;
    }

    public void update(String defaultBranch) {
        if (defaultBranch != null) {
            this.defaultBranch = defaultBranch;
        }
        this.updatedAt = Instant.now();
    }

    public void disconnect() {
        this.status = Status.DISCONNECTED;
        this.installationId = null;
        this.updatedAt = Instant.now();
    }

    public UUID getId() { return id; }
    public UUID getOrganizationId() { return organizationId; }
    public String getProvider() { return provider; }
    public String getExternalRepositoryId() { return externalRepositoryId; }
    public String getOwner() { return owner; }
    public String getName() { return name; }
    public String getDefaultBranch() { return defaultBranch; }
    public String getInstallationId() { return installationId; }
    public Status getStatus() { return status; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
}
