package com.example.apiguardian.analysis.infrastructure;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.UUID;

/**
 * Persistent analysis record. Status transitions are explicit methods (state machine):
 * QUEUED → RUNNING → COMPLETED | FAILED, and RUNNING → QUEUED for a bounded retry.
 */
@Entity
@Table(name = "analysis")
public class AnalysisEntity {

    public enum Status { QUEUED, RUNNING, COMPLETED, PARTIALLY_COMPLETED, FAILED }

    @Id
    private UUID id;
    @Column(name = "organization_id", nullable = false, updatable = false)
    private UUID organizationId;
    @Column(name = "repository_id", nullable = false, updatable = false)
    private UUID repositoryId;
    @Column(name = "specification_id", nullable = false, updatable = false)
    private UUID specificationId;
    @Column(name = "base_snapshot_id", nullable = false, updatable = false)
    private UUID baseSnapshotId;
    @Column(name = "head_snapshot_id", nullable = false, updatable = false)
    private UUID headSnapshotId;
    @Column(name = "pull_request_number", updatable = false)
    private Integer pullRequestNumber;
    @Column(name = "base_commit_sha", updatable = false)
    private String baseCommitSha;
    @Column(name = "head_commit_sha", updatable = false)
    private String headCommitSha;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private Status status;
    /** Written by the AI stage through JDBC (ADR 0009); JPA never overwrites it after insert. */
    @Column(name = "ai_status", nullable = false, updatable = false)
    private String aiStatus;
    /** Written by test runs through JDBC (ADR 0011); JPA never overwrites it after insert. */
    @Column(name = "test_status", nullable = false, updatable = false)
    private String testStatus;
    @Column(name = "rule_set_version", nullable = false, updatable = false)
    private String ruleSetVersion;
    @Column(name = "policy_version", nullable = false, updatable = false)
    private String policyVersion;
    @Column(name = "idempotency_key", updatable = false)
    private String idempotencyKey;
    @Column(name = "breaking_count", nullable = false)
    private int breakingCount;
    @Column(name = "potentially_breaking_count", nullable = false)
    private int potentiallyBreakingCount;
    @Column(name = "non_breaking_count", nullable = false)
    private int nonBreakingCount;
    @Column(name = "informational_count", nullable = false)
    private int informationalCount;
    @Column(name = "unknown_count", nullable = false)
    private int unknownCount;
    @Column(nullable = false)
    private int attempts;
    @Column(name = "next_attempt_at", nullable = false)
    private Instant nextAttemptAt;
    @Column(name = "lease_expires_at")
    private Instant leaseExpiresAt;
    @Column(name = "error_code")
    private String errorCode;
    @Column(name = "error_message")
    private String errorMessage;
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;
    @Column(name = "started_at")
    private Instant startedAt;
    @Column(name = "completed_at")
    private Instant completedAt;
    @Version
    private long version;

    protected AnalysisEntity() {
    }

    public AnalysisEntity(UUID organizationId, UUID repositoryId, UUID specificationId, UUID baseSnapshotId,
                          UUID headSnapshotId, Integer pullRequestNumber, String baseCommitSha, String headCommitSha,
                          String ruleSetVersion, String policyVersion, String idempotencyKey) {
        this.id = UUID.randomUUID();
        this.organizationId = organizationId;
        this.repositoryId = repositoryId;
        this.specificationId = specificationId;
        this.baseSnapshotId = baseSnapshotId;
        this.headSnapshotId = headSnapshotId;
        this.pullRequestNumber = pullRequestNumber;
        this.baseCommitSha = baseCommitSha;
        this.headCommitSha = headCommitSha;
        this.ruleSetVersion = ruleSetVersion;
        this.policyVersion = policyVersion;
        this.idempotencyKey = idempotencyKey;
        this.status = Status.QUEUED;
        this.aiStatus = "NOT_REQUESTED";
        this.testStatus = "NOT_RUN";
        this.createdAt = Instant.now();
        this.nextAttemptAt = this.createdAt;
    }

    public void complete(int breaking, int potentiallyBreaking, int nonBreaking, int informational, int unknown) {
        requireStatus(Status.RUNNING);
        this.breakingCount = breaking;
        this.potentiallyBreakingCount = potentiallyBreaking;
        this.nonBreakingCount = nonBreaking;
        this.informationalCount = informational;
        this.unknownCount = unknown;
        this.status = Status.COMPLETED;
        this.completedAt = Instant.now();
        this.leaseExpiresAt = null;
        this.errorCode = null;
        this.errorMessage = null;
    }

    public void fail(String code, String message) {
        this.status = Status.FAILED;
        this.errorCode = code;
        this.errorMessage = truncate(message);
        this.completedAt = Instant.now();
        this.leaseExpiresAt = null;
    }

    public void scheduleRetry(Instant nextAttempt, String code, String message) {
        requireStatus(Status.RUNNING);
        this.status = Status.QUEUED;
        this.nextAttemptAt = nextAttempt;
        this.leaseExpiresAt = null;
        this.errorCode = code;
        this.errorMessage = truncate(message);
    }

    /** Manual reprocessing (runbook): only terminal failures can be re-queued. */
    public void requeue() {
        requireStatus(Status.FAILED);
        this.status = Status.QUEUED;
        this.attempts = 0;
        this.nextAttemptAt = Instant.now();
        this.completedAt = null;
    }

    private void requireStatus(Status expected) {
        if (status != expected) {
            throw new IllegalStateException("Analysis " + id + " is " + status + ", expected " + expected);
        }
    }

    private static String truncate(String message) {
        if (message == null) {
            return null;
        }
        return message.length() > 1000 ? message.substring(0, 1000) : message;
    }

    public UUID getId() { return id; }
    public UUID getOrganizationId() { return organizationId; }
    public UUID getRepositoryId() { return repositoryId; }
    public UUID getSpecificationId() { return specificationId; }
    public UUID getBaseSnapshotId() { return baseSnapshotId; }
    public UUID getHeadSnapshotId() { return headSnapshotId; }
    public Integer getPullRequestNumber() { return pullRequestNumber; }
    public String getBaseCommitSha() { return baseCommitSha; }
    public String getHeadCommitSha() { return headCommitSha; }
    public Status getStatus() { return status; }
    public String getAiStatus() { return aiStatus; }
    public String getTestStatus() { return testStatus; }
    public String getRuleSetVersion() { return ruleSetVersion; }
    public String getPolicyVersion() { return policyVersion; }
    public int getBreakingCount() { return breakingCount; }
    public int getPotentiallyBreakingCount() { return potentiallyBreakingCount; }
    public int getNonBreakingCount() { return nonBreakingCount; }
    public int getInformationalCount() { return informationalCount; }
    public int getUnknownCount() { return unknownCount; }
    public int getAttempts() { return attempts; }
    public String getErrorCode() { return errorCode; }
    public String getErrorMessage() { return errorMessage; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getStartedAt() { return startedAt; }
    public Instant getCompletedAt() { return completedAt; }
}
