package com.example.apiguardian.dependency.infrastructure;

import com.example.apiguardian.dependency.domain.Dependency;
import com.example.apiguardian.dependency.domain.DependencyScope;
import com.example.apiguardian.dependency.domain.EvidenceSource;
import com.example.apiguardian.dependency.domain.VerificationStatus;
import com.example.apiguardian.specification.domain.OperationKey;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Consumers, their dependencies and spec imports. Every query is scoped by organization. */
@Repository
public class ConsumerStore {

    public record ConsumerRow(UUID id, String name, String serviceIdentifier, UUID repositoryId, String description,
                              int dependencyCount, Instant createdAt, Instant updatedAt) {
    }

    public record ImportRow(UUID id, UUID consumerId, UUID providerSpecificationId, String contentSha256,
                            String revision, int operationCount, List<String> unmatchedOperations, Instant importedAt) {
    }

    private static final String CONSUMER_COLUMNS = """
            c.id, c.name, c.service_identifier, c.repository_id, c.description,
            (SELECT count(*) FROM api_dependency d WHERE d.consumer_id = c.id) AS dependency_count,
            c.created_at, c.updated_at
            """;
    private static final String DEPENDENCY_COLUMNS = """
            id, consumer_id, provider_specification_id, scope, operation_key, operation_display, fields::text,
            open_fields::text, schema_pointer, verification_status, evidence_source, evidence_reference,
            last_observed_at, last_observed_revision
            """;

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    public ConsumerStore(JdbcTemplate jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    // ------------------------------------------------------------------ consumers

    public void insertConsumer(UUID org, UUID id, String name, String serviceIdentifier, UUID repositoryId,
                               String description) {
        jdbc.update("INSERT INTO consumer (id, organization_id, name, service_identifier, repository_id, description) "
                + "VALUES (?, ?, ?, ?, ?, ?)", id, org, name, serviceIdentifier, repositoryId, description);
    }

    public Optional<ConsumerRow> findConsumer(UUID org, UUID id) {
        return jdbc.query("SELECT " + CONSUMER_COLUMNS + " FROM consumer c WHERE c.organization_id = ? AND c.id = ?",
                ConsumerStore::consumer, org, id).stream().findFirst();
    }

    public List<ConsumerRow> listConsumers(UUID org) {
        return jdbc.query("SELECT " + CONSUMER_COLUMNS + " FROM consumer c WHERE c.organization_id = ? "
                + "ORDER BY lower(c.name), c.id", ConsumerStore::consumer, org);
    }

    public List<ConsumerRow> consumersById(UUID org, Collection<UUID> ids) {
        if (ids.isEmpty()) {
            return List.of();
        }
        return jdbc.query("SELECT " + CONSUMER_COLUMNS + " FROM consumer c WHERE c.organization_id = ? "
                + "AND c.id = ANY (?)", ConsumerStore::consumer, org, ids.toArray(UUID[]::new));
    }

    public boolean updateConsumer(UUID org, UUID id, String name, String description, UUID repositoryId) {
        return jdbc.update("UPDATE consumer SET name = ?, description = ?, repository_id = ?, updated_at = now() "
                + "WHERE organization_id = ? AND id = ?", name, description, repositoryId, org, id) == 1;
    }

    public boolean deleteConsumer(UUID org, UUID id) {
        return jdbc.update("DELETE FROM consumer WHERE organization_id = ? AND id = ?", org, id) == 1;
    }

    // ------------------------------------------------------------------ dependencies

    public void insertDependency(UUID org, Dependency d, UUID specImportId, String createdBy) {
        jdbc.update("""
                INSERT INTO api_dependency (id, organization_id, consumer_id, provider_specification_id, scope,
                    operation_key, operation_display, fields, open_fields, schema_pointer, verification_status,
                    evidence_source, evidence_reference, spec_import_id, last_observed_at, last_observed_revision,
                    created_by)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?::jsonb, ?::jsonb, ?, ?, ?, ?, ?, ?, ?, ?)
                """, d.id(), org, d.consumerId(), d.providerSpecificationId(), d.scope().name(),
                d.operation() == null ? null : d.operation().toString(), d.operationDisplay(),
                write(d.fields()), write(d.openFields()), d.schemaPointer(), d.verification().name(),
                d.source().name(), d.evidenceReference(), specImportId,
                java.sql.Timestamp.from(d.lastObservedAt()), d.lastObservedRevision(), createdBy);
    }

    public List<Dependency> dependenciesOfConsumer(UUID org, UUID consumerId) {
        return jdbc.query("SELECT " + DEPENDENCY_COLUMNS + " FROM api_dependency WHERE organization_id = ? "
                + "AND consumer_id = ? ORDER BY verification_status, scope, operation_key, schema_pointer",
                this::dependency, org, consumerId);
    }

    /** Every dependency on any of the given provider specifications. */
    public List<Dependency> dependenciesOn(UUID org, Collection<UUID> specificationIds) {
        if (specificationIds.isEmpty()) {
            return List.of();
        }
        return jdbc.query("SELECT " + DEPENDENCY_COLUMNS + " FROM api_dependency WHERE organization_id = ? "
                        + "AND provider_specification_id = ANY (?)", this::dependency, org,
                specificationIds.toArray(UUID[]::new));
    }

    public boolean deleteDependency(UUID org, UUID consumerId, UUID dependencyId) {
        return jdbc.update("DELETE FROM api_dependency WHERE organization_id = ? AND consumer_id = ? AND id = ?",
                org, consumerId, dependencyId) == 1;
    }

    /** Removes inferred dependencies from earlier imports; confirmed (manual) ones are never touched. */
    public int deleteImported(UUID org, UUID consumerId, UUID specificationId) {
        return jdbc.update("DELETE FROM api_dependency WHERE organization_id = ? AND consumer_id = ? "
                        + "AND provider_specification_id = ? AND evidence_source = 'CONSUMER_SPEC'",
                org, consumerId, specificationId);
    }

    /** Specifications registered on the given repositories, for following transitive impact. */
    public List<UUID> specificationsOfRepository(UUID org, UUID repositoryId) {
        return jdbc.queryForList("SELECT id FROM api_specification WHERE organization_id = ? AND repository_id = ?",
                UUID.class, org, repositoryId);
    }

    // ------------------------------------------------------------------ imports

    public void insertImport(UUID org, ImportRow row) {
        jdbc.update("""
                INSERT INTO consumer_spec_import (id, organization_id, consumer_id, provider_specification_id,
                    content_sha256, revision, operation_count, unmatched_operations)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?::jsonb)
                """, row.id(), org, row.consumerId(), row.providerSpecificationId(), row.contentSha256(),
                row.revision(), row.operationCount(), write(row.unmatchedOperations()));
    }

    public List<ImportRow> imports(UUID org, UUID consumerId) {
        return jdbc.query("""
                SELECT id, consumer_id, provider_specification_id, content_sha256, revision, operation_count,
                       unmatched_operations::text, imported_at
                  FROM consumer_spec_import WHERE organization_id = ? AND consumer_id = ?
                 ORDER BY imported_at DESC LIMIT 50
                """, (rs, i) -> new ImportRow(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                rs.getObject(3, UUID.class), rs.getString(4), rs.getString(5), rs.getInt(6),
                List.copyOf(read(rs.getString(7))), rs.getTimestamp(8).toInstant()), org, consumerId);
    }

    // ------------------------------------------------------------------ mapping

    private static ConsumerRow consumer(ResultSet rs, int i) throws SQLException {
        return new ConsumerRow(rs.getObject("id", UUID.class), rs.getString("name"), rs.getString("service_identifier"),
                rs.getObject("repository_id", UUID.class), rs.getString("description"), rs.getInt("dependency_count"),
                rs.getTimestamp("created_at").toInstant(), rs.getTimestamp("updated_at").toInstant());
    }

    private Dependency dependency(ResultSet rs, int i) throws SQLException {
        String key = rs.getString("operation_key");
        OperationKey operation = null;
        if (key != null) {
            int space = key.indexOf(' ');
            operation = new OperationKey(key.substring(space + 1), key.substring(0, space));
        }
        return new Dependency(rs.getObject("id", UUID.class), rs.getObject("consumer_id", UUID.class),
                rs.getObject("provider_specification_id", UUID.class),
                DependencyScope.valueOf(rs.getString("scope")), operation, rs.getString("operation_display"),
                read(rs.getString("fields")), read(rs.getString("open_fields")), rs.getString("schema_pointer"),
                VerificationStatus.valueOf(rs.getString("verification_status")),
                EvidenceSource.valueOf(rs.getString("evidence_source")), rs.getString("evidence_reference"),
                rs.getTimestamp("last_observed_at").toInstant(), rs.getString("last_observed_revision"));
    }

    private String write(Collection<String> values) {
        try {
            return json.writeValueAsString(values == null ? List.of() : values.stream().sorted().toList());
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    private Set<String> read(String text) {
        try {
            return new java.util.TreeSet<>(json.readValue(text, new TypeReference<List<String>>() { }));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Corrupt dependency field list", e);
        }
    }
}
