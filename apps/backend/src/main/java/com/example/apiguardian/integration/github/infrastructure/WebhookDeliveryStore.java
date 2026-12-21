package com.example.apiguardian.integration.github.infrastructure;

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
 * Inbox of verified webhook deliveries; also the durable work queue for processing them
 * (same SKIP LOCKED + lease pattern as the analysis queue, ADR 0003).
 */
@Component
public class WebhookDeliveryStore {

    public enum Status { RECEIVED, PROCESSING, PROCESSED, IGNORED, FAILED }

    public record NewDelivery(String deliveryId, String event, String action, String installationId,
                              String repositoryExternalId, String repositoryFullName, Integer pullRequestNumber,
                              String baseSha, String headSha, String payloadSha256, Status status, String outcome) {
    }

    /** {@code inserted=false} with a present ID means a FAILED delivery was re-armed by a redelivery. */
    public record StoreResult(UUID id, boolean inserted) {
    }

    public record Delivery(UUID id, String deliveryId, String event, String action, String installationId,
                           String repositoryExternalId, String repositoryFullName, Integer pullRequestNumber,
                           String baseSha, String headSha, UUID organizationId, UUID repositoryId, Status status,
                           String outcome, int attempts, String errorCode, String errorMessage, Instant receivedAt,
                           Instant processedAt) {
    }

    private static final String PROVIDER = "GITHUB";
    private static final String COLUMNS = """
            id, delivery_id, event, action, installation_id, repository_external_id, repository_full_name,
            pull_request_number, base_sha, head_sha, organization_id, repository_id, status, outcome, attempts,
            error_code, error_message, received_at, processed_at""";

    private final JdbcTemplate jdbc;

    public WebhookDeliveryStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Records a delivery exactly once per GitHub delivery GUID. A repeat of an already handled
     * delivery is a no-op (empty result); a repeat of a FAILED one re-queues it, so GitHub's
     * "Redeliver" button doubles as a manual retry.
     */
    @Transactional
    public Optional<StoreResult> store(NewDelivery d) {
        List<StoreResult> rows = jdbc.query("""
                INSERT INTO webhook_delivery (id, provider, delivery_id, event, action, installation_id,
                       repository_external_id, repository_full_name, pull_request_number, base_sha, head_sha,
                       payload_sha256, status, outcome, processed_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, CASE WHEN ? THEN now() END)
                ON CONFLICT (provider, delivery_id) DO UPDATE
                   SET status = 'RECEIVED', attempts = 0, next_attempt_at = now(), lease_expires_at = NULL,
                       error_code = NULL, error_message = NULL, processed_at = NULL
                 WHERE webhook_delivery.status = 'FAILED'
                RETURNING id, (xmax = 0) AS inserted
                """, (rs, i) -> new StoreResult(rs.getObject(1, UUID.class), rs.getBoolean(2)),
                UUID.randomUUID(), PROVIDER, d.deliveryId(), d.event(), d.action(), d.installationId(),
                d.repositoryExternalId(), d.repositoryFullName(), d.pullRequestNumber(), d.baseSha(), d.headSha(),
                d.payloadSha256(), d.status().name(), d.outcome(), d.status() != Status.RECEIVED);
        return rows.stream().findFirst();
    }

    @Transactional
    public Optional<UUID> claimNext(Duration lease) {
        return jdbc.query("""
                UPDATE webhook_delivery
                   SET status = 'PROCESSING', attempts = attempts + 1,
                       lease_expires_at = now() + make_interval(secs => ?)
                 WHERE id = (
                       SELECT id FROM webhook_delivery
                        WHERE (status = 'RECEIVED' AND next_attempt_at <= now())
                           OR (status = 'PROCESSING' AND lease_expires_at < now())
                        ORDER BY next_attempt_at
                        LIMIT 1
                        FOR UPDATE SKIP LOCKED)
                RETURNING id
                """, (rs, i) -> rs.getObject(1, UUID.class), (double) lease.toSeconds()).stream().findFirst();
    }

    public Optional<Delivery> find(UUID id) {
        return jdbc.query("SELECT " + COLUMNS + " FROM webhook_delivery WHERE id = ?", WebhookDeliveryStore::map, id)
                .stream().findFirst();
    }

    public void finish(UUID id, Status status, String outcome, UUID organizationId, UUID repositoryId) {
        jdbc.update("""
                UPDATE webhook_delivery
                   SET status = ?, outcome = ?, organization_id = COALESCE(?, organization_id),
                       repository_id = COALESCE(?, repository_id), processed_at = now(),
                       lease_expires_at = NULL, error_code = NULL, error_message = NULL
                 WHERE id = ?
                """, status.name(), outcome, organizationId, repositoryId, id);
    }

    public void retryLater(UUID id, Instant nextAttempt, String code, String message) {
        jdbc.update("""
                UPDATE webhook_delivery
                   SET status = 'RECEIVED', next_attempt_at = ?, lease_expires_at = NULL, error_code = ?, error_message = ?
                 WHERE id = ?
                """, Timestamp.from(nextAttempt), code, truncate(message), id);
    }

    /** Dead letter: stays FAILED until redelivered by GitHub or via the API. */
    public void fail(UUID id, String code, String message) {
        jdbc.update("""
                UPDATE webhook_delivery
                   SET status = 'FAILED', processed_at = now(), lease_expires_at = NULL, error_code = ?, error_message = ?
                 WHERE id = ?
                """, code, truncate(message), id);
    }

    /** Records the tenant as soon as it is known, so failures are visible to that tenant. */
    public void assignTenant(UUID id, UUID organizationId, UUID repositoryId) {
        jdbc.update("UPDATE webhook_delivery SET organization_id = ?, repository_id = ? WHERE id = ?",
                organizationId, repositoryId, id);
    }

    public List<Delivery> listForOrganization(UUID organizationId, Status status, int limit, int offset) {
        return jdbc.query("SELECT " + COLUMNS + " FROM webhook_delivery WHERE organization_id = ?"
                        + " AND (?::text IS NULL OR status = ?) ORDER BY received_at DESC LIMIT ? OFFSET ?",
                WebhookDeliveryStore::map, organizationId, status == null ? null : status.name(),
                status == null ? null : status.name(), limit, offset);
    }

    public long countForOrganization(UUID organizationId, Status status) {
        Long n = jdbc.queryForObject("SELECT count(*) FROM webhook_delivery WHERE organization_id = ?"
                        + " AND (?::text IS NULL OR status = ?)", Long.class, organizationId,
                status == null ? null : status.name(), status == null ? null : status.name());
        return n == null ? 0 : n;
    }

    /** Manual retry of a dead-lettered delivery owned by the tenant. */
    public boolean requeueFailed(UUID organizationId, UUID id) {
        return jdbc.update("""
                UPDATE webhook_delivery
                   SET status = 'RECEIVED', attempts = 0, next_attempt_at = now(), processed_at = NULL,
                       error_code = NULL, error_message = NULL
                 WHERE id = ? AND organization_id = ? AND status = 'FAILED'
                """, id, organizationId) == 1;
    }

    public int disconnectInstallation(String installationId) {
        return jdbc.update("""
                UPDATE code_repository
                   SET status = 'DISCONNECTED', installation_id = NULL, updated_at = now(), version = version + 1
                 WHERE provider = 'GITHUB' AND installation_id = ?
                """, installationId);
    }

    private static Delivery map(ResultSet rs, int row) throws SQLException {
        return new Delivery(rs.getObject("id", UUID.class), rs.getString("delivery_id"), rs.getString("event"),
                rs.getString("action"), rs.getString("installation_id"), rs.getString("repository_external_id"),
                rs.getString("repository_full_name"), (Integer) rs.getObject("pull_request_number"),
                rs.getString("base_sha"), rs.getString("head_sha"), rs.getObject("organization_id", UUID.class),
                rs.getObject("repository_id", UUID.class), Status.valueOf(rs.getString("status")),
                rs.getString("outcome"), rs.getInt("attempts"), rs.getString("error_code"),
                rs.getString("error_message"), instant(rs.getTimestamp("received_at")),
                instant(rs.getTimestamp("processed_at")));
    }

    static Instant instant(Timestamp ts) {
        return ts == null ? null : ts.toInstant();
    }

    static String truncate(String message) {
        return message == null || message.length() <= 1000 ? message : message.substring(0, 1000);
    }
}
