package com.example.apiguardian.analysis.infrastructure;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Durable job queue backed by the {@code analysis} table (see ADR 0003).
 *
 * <p>{@code FOR UPDATE SKIP LOCKED} lets several worker instances claim jobs concurrently without
 * double-processing. A claim takes a lease; if a worker dies mid-job, the lease expires and the
 * job becomes claimable again. Processing is idempotent (findings are replaced atomically), so
 * at-least-once execution is safe. Replace with broker + transactional outbox in Phase 3.
 */
@Component
public class AnalysisJobQueue {

    private static final String CLAIM_SQL = """
            UPDATE analysis
               SET status = 'RUNNING',
                   attempts = attempts + 1,
                   started_at = COALESCE(started_at, now()),
                   lease_expires_at = now() + make_interval(secs => ?),
                   version = version + 1
             WHERE id = (
                   SELECT id FROM analysis
                    WHERE (status = 'QUEUED' AND next_attempt_at <= now())
                       OR (status = 'RUNNING' AND lease_expires_at < now())
                    ORDER BY next_attempt_at
                    LIMIT 1
                    FOR UPDATE SKIP LOCKED)
            RETURNING id
            """;

    private final JdbcTemplate jdbc;

    public AnalysisJobQueue(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional
    public Optional<UUID> claimNext(Duration lease) {
        List<UUID> ids = jdbc.query(CLAIM_SQL, (rs, i) -> rs.getObject(1, UUID.class),
                (double) lease.toSeconds());
        return ids.stream().findFirst();
    }
}
