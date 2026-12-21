package com.example.apiguardian.audit.application;

import com.example.apiguardian.identity.application.CurrentActor;
import com.example.apiguardian.shared.tenant.Actor;
import com.example.apiguardian.shared.tenant.TenantId;
import com.example.apiguardian.shared.web.CorrelationIdFilter;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * Append-only record of sensitive actions (spec §5.4). Never pass secrets or document content in
 * {@code details}. Writing an entry never fails the caller's request: a failure is logged.
 */
@Service
public class AuditLog {

    private static final Logger log = LoggerFactory.getLogger(AuditLog.class);

    public enum Outcome { SUCCESS, DENIED, FAILURE }

    public record Entry(UUID id, UUID organizationId, String actorType, UUID actorId, String actorLabel,
                        String action, String targetType, String targetId, String outcome,
                        Map<String, Object> details, String correlationId, Instant createdAt) {
    }

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    public AuditLog(JdbcTemplate jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    public void success(TenantId tenant, String action, String targetType, Object targetId, Map<String, ?> details) {
        record(tenant == null ? null : tenant.value(), CurrentActor.get(), action, targetType, targetId,
                Outcome.SUCCESS, details);
    }

    public void denied(UUID organizationId, String action, String targetType, Object targetId, Map<String, ?> details) {
        record(organizationId, CurrentActor.get(), action, targetType, targetId, Outcome.DENIED, details);
    }

    public void record(UUID organizationId, Actor actor, String action, String targetType, Object targetId,
                       Outcome outcome, Map<String, ?> details) {
        try {
            jdbc.update("""
                    INSERT INTO audit_event (id, organization_id, actor_type, actor_id, actor_label, action,
                                             target_type, target_id, outcome, details, correlation_id)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb, ?)
                    """, UUID.randomUUID(), organizationId, actor.type().name(), actor.userId(), actor.label(),
                    action, targetType, targetId == null ? null : targetId.toString(), outcome.name(),
                    json.writeValueAsString(details == null ? Map.of() : details), CorrelationIdFilter.current());
        } catch (JsonProcessingException | RuntimeException e) {
            log.error("Could not write audit event action={} outcome={} organization={}", action, outcome,
                    organizationId, e);
        }
    }

    public List<Entry> list(TenantId tenant, String action, int page, int size) {
        return jdbc.query("""
                SELECT id, organization_id, actor_type, actor_id, actor_label, action, target_type, target_id,
                       outcome, details::text, correlation_id, created_at
                  FROM audit_event
                 WHERE organization_id = ? AND (CAST(? AS VARCHAR) IS NULL OR action = ?)
                 ORDER BY created_at DESC, id
                 LIMIT ? OFFSET ?
                """, (rs, i) -> new Entry(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3),
                rs.getObject(4, UUID.class), rs.getString(5), rs.getString(6), rs.getString(7), rs.getString(8),
                rs.getString(9), readDetails(rs.getString(10)), rs.getString(11),
                rs.getTimestamp(12, java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC"))).toInstant()),
                tenant.value(), action, action, size, (long) page * size);
    }

    public long count(TenantId tenant, String action) {
        Long n = jdbc.queryForObject("SELECT count(*) FROM audit_event WHERE organization_id = ? "
                + "AND (CAST(? AS VARCHAR) IS NULL OR action = ?)", Long.class, tenant.value(), action, action);
        return n == null ? 0 : n;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> readDetails(String text) {
        try {
            return json.readValue(text, Map.class);
        } catch (JsonProcessingException e) {
            return Map.of();
        }
    }

}
