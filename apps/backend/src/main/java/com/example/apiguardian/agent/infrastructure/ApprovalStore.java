package com.example.apiguardian.agent.infrastructure;

import com.fasterxml.jackson.annotation.JsonRawValue;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Approval requests for write tools (spec §13.3). One per run and action. */
@Repository
public class ApprovalStore {

    public record Approval(UUID id, UUID organizationId, UUID workflowRunId, UUID analysisId, String action,
                           @JsonRawValue String scope, String payload, String payloadSha256, String status, Instant requestedAt,
                           String decidedBy, Instant decidedAt, String decisionNote, Instant executedAt,
                           @JsonRawValue String executionResult) {
    }

    private static final String COLUMNS = """
            id, organization_id, workflow_run_id, analysis_id, action, scope::text AS scope, payload, payload_sha256,
            status, requested_at, decided_by, decided_at, decision_note, executed_at,
            execution_result::text AS execution_result
            """;

    private final JdbcTemplate jdbc;

    public ApprovalStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public record Requested(Approval approval, boolean created) {
    }

    /** Creates the run's request for {@code action}, or returns the existing one (idempotent). */
    public Requested requestOnce(UUID org, UUID runId, UUID analysisId, String action, String scopeJson,
                                String payload, String payloadSha256) {
        Optional<Approval> existing = forRun(runId, action);
        if (existing.isPresent()) {
            return new Requested(existing.get(), false);
        }
        try {
            jdbc.update("""
                    INSERT INTO approval_request (id, organization_id, workflow_run_id, analysis_id, action, scope,
                                                  payload, payload_sha256, status)
                    VALUES (?, ?, ?, ?, ?, ?::jsonb, ?, ?, 'PENDING')
                    """, UUID.randomUUID(), org, runId, analysisId, action, scopeJson, payload, payloadSha256);
        } catch (DuplicateKeyException e) {
            // Concurrent replay of the same step: the other insert won.
            return new Requested(forRun(runId, action).orElseThrow(), false);
        }
        return new Requested(forRun(runId, action).orElseThrow(), true);
    }

    public Optional<Approval> forRun(UUID runId, String action) {
        return jdbc.query("SELECT " + COLUMNS + " FROM approval_request WHERE workflow_run_id = ? AND action = ?",
                this::approval, runId, action).stream().findFirst();
    }

    public Optional<Approval> find(UUID org, UUID id) {
        return jdbc.query("SELECT " + COLUMNS + " FROM approval_request WHERE organization_id = ? AND id = ?",
                this::approval, org, id).stream().findFirst();
    }

    public List<Approval> list(UUID org, String status) {
        return jdbc.query("SELECT " + COLUMNS + " FROM approval_request WHERE organization_id = ? "
                + "AND (CAST(? AS VARCHAR) IS NULL OR status = ?) ORDER BY requested_at DESC LIMIT 100",
                this::approval, org, status, status);
    }

    public boolean decide(UUID org, UUID id, boolean approve, String actor, String note) {
        return jdbc.update("""
                UPDATE approval_request SET status = ?, decided_by = ?, decided_at = now(), decision_note = ?
                 WHERE organization_id = ? AND id = ? AND status = 'PENDING'
                """, approve ? "APPROVED" : "REJECTED", actor, note, org, id) == 1;
    }

    /**
     * Claims an approved request for execution, exactly once. A request left in EXECUTING (crash
     * between claim and completion) is never executed again automatically: its outcome is in doubt.
     */
    public boolean claimForExecution(UUID id) {
        return jdbc.update("UPDATE approval_request SET status = 'EXECUTING' WHERE id = ? AND status = 'APPROVED'",
                id) == 1;
    }

    public void markExecuted(UUID id, String resultJson) {
        jdbc.update("""
                UPDATE approval_request SET status = 'EXECUTED', executed_at = now(), execution_result = ?::jsonb
                 WHERE id = ? AND status = 'EXECUTING'
                """, resultJson, id);
    }

    /** The external call failed definitively (nothing was created): the approval can be used again. */
    public void releaseClaim(UUID id) {
        jdbc.update("UPDATE approval_request SET status = 'APPROVED' WHERE id = ? AND status = 'EXECUTING'", id);
    }

    public void expireForRun(UUID runId) {
        jdbc.update("UPDATE approval_request SET status = 'EXPIRED' WHERE workflow_run_id = ? AND status = 'PENDING'",
                runId);
    }

    private Approval approval(ResultSet rs, int i) throws SQLException {
        return new Approval(rs.getObject("id", UUID.class), rs.getObject("organization_id", UUID.class),
                rs.getObject("workflow_run_id", UUID.class), rs.getObject("analysis_id", UUID.class),
                rs.getString("action"), rs.getString("scope"), rs.getString("payload"),
                rs.getString("payload_sha256"), rs.getString("status"), instant(rs, "requested_at"),
                rs.getString("decided_by"), instant(rs, "decided_at"), rs.getString("decision_note"),
                instant(rs, "executed_at"), rs.getString("execution_result"));
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp t = rs.getTimestamp(column);
        return t == null ? null : t.toInstant();
    }
}
