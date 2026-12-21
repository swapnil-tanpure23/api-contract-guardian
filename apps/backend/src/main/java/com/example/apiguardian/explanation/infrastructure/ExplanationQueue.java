package com.example.apiguardian.explanation.infrastructure;

import java.time.Duration;
import java.time.Instant;
import java.sql.Timestamp;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * The AI stage's durable queue: the {@code ai_*} columns of {@code analysis}, claimed with
 * {@code FOR UPDATE SKIP LOCKED} and a lease, like the analysis queue (ADR 0003, ADR 0009).
 * Only the {@code ai_*} columns are ever written here.
 */
@Component
public class ExplanationQueue {

    public record Claimed(UUID analysisId, UUID organizationId, int attempts) {
    }

    private final JdbcTemplate jdbc;

    public ExplanationQueue(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** Queues (or re-queues) the stage. Returns false when the analysis is unknown or not finished. */
    public boolean request(UUID analysisId) {
        return jdbc.update("""
                UPDATE analysis SET ai_status = 'PENDING', ai_attempts = 0, ai_next_attempt_at = now(),
                       ai_lease_expires_at = NULL, ai_error_code = NULL, ai_error_message = NULL
                 WHERE id = ? AND status IN ('COMPLETED', 'PARTIALLY_COMPLETED')
                """, analysisId) == 1;
    }

    /**
     * Queues the stage from inside the transaction completing the analysis. No status condition: that
     * transaction's own status change may not be flushed yet when this statement runs.
     */
    public void enqueue(UUID analysisId) {
        jdbc.update("""
                UPDATE analysis SET ai_status = 'PENDING', ai_attempts = 0, ai_next_attempt_at = now(),
                       ai_lease_expires_at = NULL, ai_error_code = NULL, ai_error_message = NULL
                 WHERE id = ?
                """, analysisId);
    }

    @Transactional
    public Optional<Claimed> claimNext(Duration lease) {
        List<Claimed> rows = jdbc.query("""
                UPDATE analysis
                   SET ai_status = 'RUNNING', ai_attempts = ai_attempts + 1,
                       ai_lease_expires_at = now() + make_interval(secs => ?)
                 WHERE id = (
                       SELECT id FROM analysis
                        WHERE (ai_status = 'PENDING' AND ai_next_attempt_at <= now())
                           OR (ai_status = 'RUNNING' AND ai_lease_expires_at < now())
                        ORDER BY ai_next_attempt_at
                        LIMIT 1
                        FOR UPDATE SKIP LOCKED)
                RETURNING id, organization_id, ai_attempts
                """, (rs, i) -> new Claimed(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getInt(3)),
                (double) lease.toSeconds());
        return rows.stream().findFirst();
    }

    public boolean complete(UUID analysisId, String status, String provider, String model, String promptVersion) {
        return jdbc.update("""
                UPDATE analysis SET ai_status = ?, ai_provider = ?, ai_model = ?, ai_prompt_version = ?,
                       ai_completed_at = now(), ai_lease_expires_at = NULL, ai_error_code = NULL,
                       ai_error_message = NULL
                 WHERE id = ? AND ai_status = 'RUNNING'
                """, status, provider, model, promptVersion, analysisId) == 1;
    }

    public void retry(UUID analysisId, Instant next, String code, String message) {
        jdbc.update("""
                UPDATE analysis SET ai_status = 'PENDING', ai_next_attempt_at = ?, ai_lease_expires_at = NULL,
                       ai_error_code = ?, ai_error_message = ?
                 WHERE id = ? AND ai_status = 'RUNNING'
                """, Timestamp.from(next), code, truncate(message), analysisId);
    }

    public boolean fail(UUID analysisId, String code, String message) {
        return jdbc.update("""
                UPDATE analysis SET ai_status = 'FAILED', ai_lease_expires_at = NULL, ai_completed_at = now(),
                       ai_error_code = ?, ai_error_message = ?
                 WHERE id = ? AND ai_status = 'RUNNING'
                """, code, truncate(message), analysisId) == 1;
    }

    public record State(String status, int attempts, String provider, String model, String promptVersion,
                        String errorCode, String errorMessage, Instant completedAt) {
    }

    public Optional<State> state(UUID organizationId, UUID analysisId) {
        return jdbc.query("""
                SELECT ai_status, ai_attempts, ai_provider, ai_model, ai_prompt_version, ai_error_code,
                       ai_error_message, ai_completed_at
                  FROM analysis WHERE organization_id = ? AND id = ?
                """, (rs, i) -> new State(rs.getString(1), rs.getInt(2), rs.getString(3), rs.getString(4),
                rs.getString(5), rs.getString(6), rs.getString(7),
                rs.getTimestamp(8) == null ? null : rs.getTimestamp(8).toInstant()), organizationId, analysisId)
                .stream().findFirst();
    }

    private static String truncate(String s) {
        return s == null || s.length() <= 1000 ? s : s.substring(0, 1000);
    }
}
