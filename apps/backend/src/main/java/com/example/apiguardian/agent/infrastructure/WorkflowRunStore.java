package com.example.apiguardian.agent.infrastructure;

import com.fasterxml.jackson.annotation.JsonRawValue;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/** Workflow runs: a durable queue with leases, like the analysis queue (ADR 0003, ADR 0010). */
@Repository
public class WorkflowRunStore {

    public record Run(UUID id, UUID organizationId, UUID analysisId, String workflowType, String status,
                      boolean publishComment, String requestedBy, int attempts,
                      @JsonRawValue String result, String provider,
                      String model, String promptVersion, String errorCode, String errorMessage, Instant createdAt,
                      Instant startedAt, Instant completedAt, Instant updatedAt, int checkpointVersion) {
    }

    /** Scope bound to a capability: everything a tool call may touch. */
    public record Scope(UUID runId, UUID organizationId, UUID analysisId, String workflowType, String status) {
    }

    private static final String COLUMNS = """
            id, organization_id, analysis_id, workflow_type, status, publish_comment, requested_by, attempts,
            result::text AS result, provider, model, prompt_version, error_code, error_message, created_at,
            started_at, completed_at, updated_at, checkpoint_version
            """;

    private final JdbcTemplate jdbc;

    public WorkflowRunStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void insert(UUID id, UUID org, UUID analysisId, String type, boolean publishComment, String requestedBy) {
        jdbc.update("""
                INSERT INTO workflow_run (id, organization_id, analysis_id, workflow_type, status, publish_comment,
                                          requested_by)
                VALUES (?, ?, ?, ?, 'QUEUED', ?, ?)
                """, id, org, analysisId, type, publishComment, requestedBy);
    }

    public Optional<Run> active(UUID org, UUID analysisId, String type) {
        return jdbc.query("SELECT " + COLUMNS + " FROM workflow_run WHERE organization_id = ? AND analysis_id = ? "
                + "AND workflow_type = ? AND status IN ('QUEUED', 'RUNNING', 'AWAITING_APPROVAL')", this::run,
                org, analysisId, type).stream().findFirst();
    }

    public Optional<Run> find(UUID org, UUID id) {
        return jdbc.query("SELECT " + COLUMNS + " FROM workflow_run WHERE organization_id = ? AND id = ?", this::run,
                org, id).stream().findFirst();
    }

    public List<Run> forAnalysis(UUID org, UUID analysisId) {
        return jdbc.query("SELECT " + COLUMNS + " FROM workflow_run WHERE organization_id = ? AND analysis_id = ? "
                + "ORDER BY created_at DESC LIMIT 50", this::run, org, analysisId);
    }

    /** Claims the next due run and binds a fresh capability to it (hash only). */
    @Transactional
    public Optional<Scope> claimNext(Duration lease, String capabilitySha256) {
        return jdbc.query("""
                UPDATE workflow_run
                   SET status = 'RUNNING', attempts = attempts + 1, started_at = coalesce(started_at, now()),
                       lease_expires_at = now() + make_interval(secs => ?),
                       capability_sha256 = ?, capability_expires_at = now() + make_interval(secs => ?),
                       updated_at = now()
                 WHERE id = (
                       SELECT id FROM workflow_run
                        WHERE (status = 'QUEUED' AND next_attempt_at <= now())
                           OR (status = 'RUNNING' AND lease_expires_at < now())
                        ORDER BY next_attempt_at
                        LIMIT 1
                        FOR UPDATE SKIP LOCKED)
                RETURNING id, organization_id, analysis_id, workflow_type, status
                """, (rs, i) -> new Scope(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                rs.getObject(3, UUID.class), rs.getString(4), rs.getString(5)),
                (double) lease.toSeconds(), capabilitySha256, (double) lease.toSeconds())
                .stream().findFirst();
    }

    /** The run a capability is bound to, while it is running and unexpired. */
    public Optional<Scope> byCapability(String capabilitySha256) {
        return jdbc.query("""
                SELECT id, organization_id, analysis_id, workflow_type, status FROM workflow_run
                 WHERE capability_sha256 = ? AND status = 'RUNNING' AND capability_expires_at > now()
                """, (rs, i) -> new Scope(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                rs.getObject(3, UUID.class), rs.getString(4), rs.getString(5)), capabilitySha256)
                .stream().findFirst();
    }

    /**
     * Terminal or waiting state; revokes the capability. Only from RUNNING, and only by the attempt
     * that still holds the run: a worker whose lease expired cannot overwrite its successor.
     */
    public boolean finish(UUID id, String capabilitySha256, String status, String resultJson, String provider, String model,
                          String promptVersion, String errorCode, String errorMessage) {
        boolean terminal = !"AWAITING_APPROVAL".equals(status);
        return jdbc.update("""
                UPDATE workflow_run
                   SET status = ?, result = coalesce(?::jsonb, result), provider = coalesce(?, provider),
                       model = coalesce(?, model), prompt_version = coalesce(?, prompt_version),
                       error_code = ?, error_message = ?, lease_expires_at = NULL,
                       capability_sha256 = NULL, capability_expires_at = NULL,
                       completed_at = CASE WHEN ? THEN now() ELSE completed_at END, updated_at = now()
                 WHERE id = ? AND status = 'RUNNING' AND capability_sha256 = ?
                """, status, resultJson, provider, model, promptVersion, errorCode, truncate(errorMessage),
                terminal, id, capabilitySha256) == 1;
    }

    public void retry(UUID id, String capabilitySha256, Instant next, String errorCode, String errorMessage) {
        jdbc.update("""
                UPDATE workflow_run
                   SET status = 'QUEUED', next_attempt_at = ?, lease_expires_at = NULL, capability_sha256 = NULL,
                       capability_expires_at = NULL, error_code = ?, error_message = ?, updated_at = now()
                 WHERE id = ? AND status = 'RUNNING' AND capability_sha256 = ?
                """, Timestamp.from(next), errorCode, truncate(errorMessage), id, capabilitySha256);
    }

    /** An approval decision resumes a waiting run. */
    public boolean resume(UUID id) {
        return jdbc.update("""
                UPDATE workflow_run SET status = 'QUEUED', next_attempt_at = now(), attempts = 0, updated_at = now()
                 WHERE id = ? AND status = 'AWAITING_APPROVAL'
                """, id) == 1;
    }

    public boolean cancel(UUID org, UUID id) {
        return jdbc.update("""
                UPDATE workflow_run
                   SET status = 'CANCELLED', capability_sha256 = NULL, capability_expires_at = NULL,
                       lease_expires_at = NULL, completed_at = now(), updated_at = now()
                 WHERE organization_id = ? AND id = ? AND status IN ('QUEUED', 'RUNNING', 'AWAITING_APPROVAL')
                """, org, id) == 1;
    }

    public record Checkpoint(int version, String data) {
    }

    public Checkpoint checkpoint(UUID id) {
        return jdbc.queryForObject("SELECT checkpoint_version, checkpoint FROM workflow_run WHERE id = ?",
                (rs, i) -> new Checkpoint(rs.getInt(1), rs.getString(2)), id);
    }

    /** Optimistic: succeeds only if the stored version is still {@code expectedVersion}. */
    public boolean putCheckpoint(UUID id, int expectedVersion, String data) {
        return jdbc.update("""
                UPDATE workflow_run SET checkpoint = ?, checkpoint_version = checkpoint_version + 1, updated_at = now()
                 WHERE id = ? AND checkpoint_version = ? AND status = 'RUNNING'
                """, data, id, expectedVersion) == 1;
    }

    private Run run(ResultSet rs, int i) throws SQLException {
        return new Run(rs.getObject("id", UUID.class), rs.getObject("organization_id", UUID.class),
                rs.getObject("analysis_id", UUID.class), rs.getString("workflow_type"), rs.getString("status"),
                rs.getBoolean("publish_comment"), rs.getString("requested_by"), rs.getInt("attempts"),
                rs.getString("result"), rs.getString("provider"), rs.getString("model"),
                rs.getString("prompt_version"), rs.getString("error_code"), rs.getString("error_message"),
                instant(rs, "created_at"), instant(rs, "started_at"), instant(rs, "completed_at"),
                instant(rs, "updated_at"), rs.getInt("checkpoint_version"));
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp t = rs.getTimestamp(column);
        return t == null ? null : t.toInstant();
    }

    private static String truncate(String s) {
        return s == null || s.length() <= 1000 ? s : s.substring(0, 1000);
    }
}
