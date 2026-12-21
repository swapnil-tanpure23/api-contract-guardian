package com.example.apiguardian.integration.github.infrastructure;

import static com.example.apiguardian.integration.github.infrastructure.WebhookDeliveryStore.instant;
import static com.example.apiguardian.integration.github.infrastructure.WebhookDeliveryStore.truncate;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * PR check rows, used as a transactional outbox for check-run publication.
 *
 * <p>{@code publish_requested_seq} is incremented in the same transaction as any analysis state
 * change; the publisher records the sequence it rendered. A row is pending while
 * {@code requested > published}, so a state change that races with an in-flight publication is
 * never lost: it simply leaves the row pending for one more round.
 */
@Component
public class PullRequestCheckStore {

    public record NewCheck(UUID organizationId, UUID repositoryId, UUID specificationId, int pullRequestNumber,
                           String baseSha, String headSha, UUID analysisId, String outcome, String outcomeDetail) {
    }

    public record Claimed(UUID id, int requestedSeq) {
    }

    public record Check(UUID id, UUID organizationId, UUID repositoryId, UUID specificationId, int pullRequestNumber,
                        String baseSha, String headSha, UUID analysisId, String outcome, String outcomeDetail,
                        Long checkRunId, String conclusion, String title, String summary, int publishRequestedSeq,
                        int publishedSeq, int attempts, String errorCode, String errorMessage, Instant deadLetteredAt,
                        Instant createdAt, Instant updatedAt) {

        public boolean pending() {
            return publishRequestedSeq > publishedSeq && deadLetteredAt == null;
        }
    }

    private final JdbcTemplate jdbc;

    public PullRequestCheckStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public boolean exists(UUID repositoryId, UUID specificationId, String headSha) {
        Boolean exists = jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM pull_request_check
                                WHERE repository_id = ? AND specification_id = ? AND head_sha = ?)
                """, Boolean.class, repositoryId, specificationId, headSha);
        return Boolean.TRUE.equals(exists);
    }

    /** Inserts a pending check; a concurrent duplicate is ignored. */
    public boolean insertIfAbsent(NewCheck c) {
        return jdbc.update("""
                INSERT INTO pull_request_check (id, organization_id, repository_id, specification_id,
                       pull_request_number, base_sha, head_sha, analysis_id, outcome, outcome_detail)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (repository_id, specification_id, head_sha) DO NOTHING
                """, UUID.randomUUID(), c.organizationId(), c.repositoryId(), c.specificationId(),
                c.pullRequestNumber(), c.baseSha(), c.headSha(), c.analysisId(), c.outcome(),
                truncate(c.outcomeDetail())) == 1;
    }

    /** Outbox write: must run inside the transaction that changed the analysis. */
    public int requestPublishForAnalysis(UUID analysisId) {
        return jdbc.update("""
                UPDATE pull_request_check
                   SET publish_requested_seq = publish_requested_seq + 1, attempts = 0, next_attempt_at = now(),
                       dead_lettered_at = NULL, error_code = NULL, error_message = NULL, updated_at = now()
                 WHERE analysis_id = ?
                """, analysisId);
    }

    @Transactional
    public Optional<Claimed> claimNext(Duration lease) {
        return jdbc.query("""
                UPDATE pull_request_check
                   SET lease_expires_at = now() + make_interval(secs => ?), attempts = attempts + 1
                 WHERE id = (
                       SELECT id FROM pull_request_check
                        WHERE publish_requested_seq > published_seq AND dead_lettered_at IS NULL
                          AND next_attempt_at <= now()
                          AND (lease_expires_at IS NULL OR lease_expires_at < now())
                        ORDER BY next_attempt_at
                        LIMIT 1
                        FOR UPDATE SKIP LOCKED)
                RETURNING id, publish_requested_seq
                """, (rs, i) -> new Claimed(rs.getObject(1, UUID.class), rs.getInt(2)), (double) lease.toSeconds())
                .stream().findFirst();
    }

    public Optional<Check> find(UUID id) {
        return jdbc.query("SELECT * FROM pull_request_check WHERE id = ?", PullRequestCheckStore::map, id)
                .stream().findFirst();
    }

    public void markPublished(UUID id, int seq, long checkRunId, String conclusion, String title, String summary) {
        jdbc.update("""
                UPDATE pull_request_check
                   SET check_run_id = ?, conclusion = ?, title = ?, summary = ?,
                       published_seq = GREATEST(published_seq, ?), lease_expires_at = NULL, attempts = 0,
                       error_code = NULL, error_message = NULL, updated_at = now()
                 WHERE id = ?
                """, checkRunId, conclusion, title, summary, seq, id);
    }

    public void retryLater(UUID id, Instant nextAttempt, String code, String message) {
        jdbc.update("""
                UPDATE pull_request_check
                   SET next_attempt_at = ?, lease_expires_at = NULL, error_code = ?, error_message = ?, updated_at = now()
                 WHERE id = ?
                """, Timestamp.from(nextAttempt), code, truncate(message), id);
    }

    public void deadLetter(UUID id, String code, String message) {
        jdbc.update("""
                UPDATE pull_request_check
                   SET dead_lettered_at = now(), lease_expires_at = NULL, error_code = ?, error_message = ?, updated_at = now()
                 WHERE id = ?
                """, code, truncate(message), id);
    }

    public List<Check> list(UUID organizationId, UUID analysisId, boolean deadLetteredOnly, int limit, int offset) {
        return jdbc.query("""
                SELECT * FROM pull_request_check
                 WHERE organization_id = ? AND (?::uuid IS NULL OR analysis_id = ?)
                   AND (NOT ? OR dead_lettered_at IS NOT NULL)
                 ORDER BY created_at DESC LIMIT ? OFFSET ?
                """, PullRequestCheckStore::map, organizationId, analysisId, analysisId, deadLetteredOnly, limit, offset);
    }

    public long count(UUID organizationId, UUID analysisId, boolean deadLetteredOnly) {
        Long n = jdbc.queryForObject("""
                SELECT count(*) FROM pull_request_check
                 WHERE organization_id = ? AND (?::uuid IS NULL OR analysis_id = ?)
                   AND (NOT ? OR dead_lettered_at IS NOT NULL)
                """, Long.class, organizationId, analysisId, analysisId, deadLetteredOnly);
        return n == null ? 0 : n;
    }

    /** Manual re-publication (e.g. after fixing app permissions). */
    public boolean republish(UUID organizationId, UUID id) {
        return jdbc.update("""
                UPDATE pull_request_check
                   SET publish_requested_seq = publish_requested_seq + 1, attempts = 0, next_attempt_at = now(),
                       dead_lettered_at = NULL, error_code = NULL, error_message = NULL, updated_at = now()
                 WHERE id = ? AND organization_id = ?
                """, id, organizationId) == 1;
    }

    private static Check map(ResultSet rs, int row) throws SQLException {
        return new Check(rs.getObject("id", UUID.class), rs.getObject("organization_id", UUID.class),
                rs.getObject("repository_id", UUID.class), rs.getObject("specification_id", UUID.class),
                rs.getInt("pull_request_number"), rs.getString("base_sha"), rs.getString("head_sha"),
                rs.getObject("analysis_id", UUID.class), rs.getString("outcome"), rs.getString("outcome_detail"),
                rs.getObject("check_run_id", Long.class),
                rs.getString("conclusion"), rs.getString("title"), rs.getString("summary"),
                rs.getInt("publish_requested_seq"), rs.getInt("published_seq"), rs.getInt("attempts"),
                rs.getString("error_code"), rs.getString("error_message"), instant(rs.getTimestamp("dead_lettered_at")),
                instant(rs.getTimestamp("created_at")), instant(rs.getTimestamp("updated_at")));
    }
}
