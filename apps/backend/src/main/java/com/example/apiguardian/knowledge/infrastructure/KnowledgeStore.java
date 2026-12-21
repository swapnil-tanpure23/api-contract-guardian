package com.example.apiguardian.knowledge.infrastructure;

import com.example.apiguardian.knowledge.domain.Chunk;
import com.example.apiguardian.knowledge.domain.ChunkKind;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Knowledge chunks, documents and index state. Every query is scoped by organization. */
@Repository
public class KnowledgeStore {

    /** Where a chunk comes from, for citations. Snapshot chunks carry repository and commit; documents a title. */
    public record ChunkSource(String sourceType, UUID snapshotId, UUID documentId, UUID repositoryId,
                              UUID specificationId, String commitSha, String sourcePath, String documentTitle) {
    }

    public record NewChunk(Chunk chunk, ChunkSource source, String openApiVersion, String contentSha256,
                           float[] embedding) {
    }

    public record StoredChunk(UUID id, ChunkKind kind, String chunkKey, String pointer, String httpMethod,
                              String operationPath, String operationKey, String operationId, String schemaName,
                              String section, Integer line, String text, String contentSha256, String searchText,
                              float[] embedding, ChunkSource source) {
    }

    public record DocumentRow(UUID id, UUID repositoryId, String kind, String title, String contentSha256,
                              int length, int chunkCount, String createdBy, Instant createdAt) {
    }

    private static final String CHUNK_COLUMNS = """
            c.id, c.kind, c.chunk_key, c.pointer, c.http_method, c.operation_path, c.operation_key, c.operation_id,
            c.schema_name, c.section, c.line, c.text, c.content_sha256, c.search_text, c.embedding, c.source_type,
            c.snapshot_id, c.document_id, c.repository_id, c.specification_id, c.commit_sha, c.source_path,
            d.title AS document_title
            """;

    private final JdbcTemplate jdbc;

    public KnowledgeStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    // ------------------------------------------------------------------ index state

    public boolean isIndexed(UUID snapshotId, String indexVersion, String model) {
        Integer n = jdbc.queryForObject("SELECT count(*) FROM knowledge_index_state WHERE snapshot_id = ? "
                + "AND index_version = ? AND embedding_model = ?", Integer.class, snapshotId, indexVersion, model);
        return n != null && n > 0;
    }

    public void markIndexed(UUID org, UUID snapshotId, String indexVersion, String model, int chunks, int reused) {
        jdbc.update("INSERT INTO knowledge_index_state (snapshot_id, organization_id, index_version, embedding_model, "
                + "chunk_count, reused_vectors) VALUES (?, ?, ?, ?, ?, ?)",
                snapshotId, org, indexVersion, model, chunks, reused);
    }

    /** Vectors already computed for identical content with the same model, by content hash. */
    public Map<String, float[]> reusableEmbeddings(UUID org, String model, Collection<String> contentHashes) {
        Map<String, float[]> out = new HashMap<>();
        if (contentHashes.isEmpty()) {
            return out;
        }
        jdbc.query("SELECT DISTINCT ON (content_sha256) content_sha256, embedding FROM knowledge_chunk "
                        + "WHERE organization_id = ? AND embedding_model = ? AND content_sha256 = ANY (?)",
                rs -> {
                    out.put(rs.getString(1), floats(rs, 2));
                }, org, model, contentHashes.toArray(String[]::new));
        return out;
    }

    public void insertChunks(UUID org, String indexVersion, String model, List<NewChunk> chunks) {
        jdbc.batchUpdate("""
                INSERT INTO knowledge_chunk (id, organization_id, source_type, snapshot_id, document_id, repository_id,
                    specification_id, commit_sha, openapi_version, source_path, kind, chunk_key, pointer, http_method,
                    operation_path, operation_key, operation_id, schema_name, section, line, text, content_sha256,
                    index_version, embedding_model, embedding, search_text)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?::real[], ?)
                """, chunks, 200, (ps, n) -> {
                    Chunk c = n.chunk();
                    ChunkSource s = n.source();
                    int i = 1;
                    ps.setObject(i++, UUID.randomUUID());
                    ps.setObject(i++, org);
                    ps.setString(i++, s.sourceType());
                    ps.setObject(i++, s.snapshotId());
                    ps.setObject(i++, s.documentId());
                    ps.setObject(i++, s.repositoryId());
                    ps.setObject(i++, s.specificationId());
                    ps.setString(i++, s.commitSha());
                    ps.setString(i++, n.openApiVersion());
                    ps.setString(i++, s.sourcePath());
                    ps.setString(i++, c.kind().name());
                    ps.setString(i++, c.key());
                    ps.setString(i++, c.pointer());
                    ps.setString(i++, c.httpMethod());
                    ps.setString(i++, c.operationPath());
                    ps.setString(i++, c.operationKey());
                    ps.setString(i++, c.operationId());
                    ps.setString(i++, c.schemaName());
                    ps.setString(i++, c.section());
                    ps.setObject(i++, c.line());
                    ps.setString(i++, c.text());
                    ps.setString(i++, n.contentSha256());
                    ps.setString(i++, indexVersion);
                    ps.setString(i++, model);
                    ps.setString(i++, literal(n.embedding()));
                    ps.setString(i, c.searchText());
                });
    }

    /** Drops the organization's index so it is rebuilt: snapshots lazily, documents by the caller. */
    public int deleteIndex(UUID org) {
        jdbc.update("DELETE FROM knowledge_index_state WHERE organization_id = ?", org);
        return jdbc.update("DELETE FROM knowledge_chunk WHERE organization_id = ?", org);
    }

    public void deleteDocumentChunks(UUID org, UUID documentId) {
        jdbc.update("DELETE FROM knowledge_chunk WHERE organization_id = ? AND document_id = ?", org, documentId);
    }

    // ------------------------------------------------------------------ retrieval

    /**
     * Every chunk an analysis may draw on: its snapshots' chunks (in the order given, so the head comes first)
     * plus the organization's documents and the repository's documents. Tenant filtering happens here.
     */
    public List<StoredChunk> candidates(UUID org, List<UUID> snapshotIds, UUID repositoryId, String indexVersion,
                                        String model) {
        UUID[] snapshots = snapshotIds.toArray(UUID[]::new);
        return jdbc.query("SELECT " + CHUNK_COLUMNS + """
                  FROM knowledge_chunk c LEFT JOIN knowledge_document d ON d.id = c.document_id
                 WHERE c.organization_id = ? AND c.index_version = ? AND c.embedding_model = ?
                   AND ((c.source_type = 'SNAPSHOT' AND c.snapshot_id = ANY (?))
                     OR (c.source_type = 'DOCUMENT' AND (c.repository_id IS NULL OR c.repository_id = ?)))
                 ORDER BY array_position(?, c.snapshot_id) NULLS LAST, c.chunk_key
                """, this::chunk, org, indexVersion, model, snapshots, repositoryId, snapshots);
    }

    /**
     * Full-text ranking over the same candidate scope. {@code tokens} come from the tokenizer and contain only
     * {@code [a-z0-9]}, so the OR-query cannot inject tsquery syntax.
     */
    public List<UUID> keyword(UUID org, List<UUID> snapshotIds, UUID repositoryId, String indexVersion, String model,
                              List<String> tokens, int limit) {
        if (tokens.isEmpty()) {
            return List.of();
        }
        String query = tokens.stream().distinct().limit(32).collect(Collectors.joining(" | "));
        return jdbc.queryForList("""
                SELECT c.id FROM knowledge_chunk c
                 WHERE c.organization_id = ? AND c.index_version = ? AND c.embedding_model = ?
                   AND ((c.source_type = 'SNAPSHOT' AND c.snapshot_id = ANY (?))
                     OR (c.source_type = 'DOCUMENT' AND (c.repository_id IS NULL OR c.repository_id = ?)))
                   AND c.search @@ to_tsquery('simple', ?)
                 ORDER BY ts_rank(c.search, to_tsquery('simple', ?)) DESC, c.chunk_key
                 LIMIT ?
                """, UUID.class, org, indexVersion, model, snapshotIds.toArray(UUID[]::new), repositoryId, query,
                query, limit);
    }

    // ------------------------------------------------------------------ documents

    public void insertDocument(UUID org, UUID id, UUID repositoryId, String kind, String title, String content,
                               String sha, String createdBy) {
        jdbc.update("INSERT INTO knowledge_document (id, organization_id, repository_id, kind, title, content, "
                + "content_sha256, created_by) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                id, org, repositoryId, kind, title, content, sha, createdBy);
    }

    public List<DocumentRow> documents(UUID org) {
        return jdbc.query("""
                SELECT d.id, d.repository_id, d.kind, d.title, d.content_sha256, length(d.content), d.created_by,
                       d.created_at,
                       (SELECT count(*) FROM knowledge_chunk c WHERE c.document_id = d.id) AS chunks
                  FROM knowledge_document d WHERE d.organization_id = ? ORDER BY d.created_at DESC
                """, (rs, i) -> new DocumentRow(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                rs.getString(3), rs.getString(4), rs.getString(5), rs.getInt(6), rs.getInt(9), rs.getString(7),
                rs.getTimestamp(8).toInstant()), org);
    }

    public record DocumentContent(UUID id, UUID repositoryId, String title, String content) {
    }

    public Optional<DocumentContent> document(UUID org, UUID id) {
        return jdbc.query("SELECT id, repository_id, title, content FROM knowledge_document "
                        + "WHERE organization_id = ? AND id = ?",
                (rs, i) -> new DocumentContent(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getString(3), rs.getString(4)), org, id).stream().findFirst();
    }

    public List<DocumentContent> allDocuments(UUID org) {
        return jdbc.query("SELECT id, repository_id, title, content FROM knowledge_document WHERE organization_id = ?",
                (rs, i) -> new DocumentContent(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getString(3), rs.getString(4)), org);
    }

    public boolean deleteDocument(UUID org, UUID id) {
        return jdbc.update("DELETE FROM knowledge_document WHERE organization_id = ? AND id = ?", org, id) == 1;
    }

    // ------------------------------------------------------------------ mapping

    private StoredChunk chunk(ResultSet rs, int i) throws SQLException {
        ChunkSource source = new ChunkSource(rs.getString("source_type"), rs.getObject("snapshot_id", UUID.class),
                rs.getObject("document_id", UUID.class), rs.getObject("repository_id", UUID.class),
                rs.getObject("specification_id", UUID.class), rs.getString("commit_sha"),
                rs.getString("source_path"), rs.getString("document_title"));
        return new StoredChunk(rs.getObject("id", UUID.class), ChunkKind.valueOf(rs.getString("kind")),
                rs.getString("chunk_key"), rs.getString("pointer"), rs.getString("http_method"),
                rs.getString("operation_path"), rs.getString("operation_key"), rs.getString("operation_id"),
                rs.getString("schema_name"), rs.getString("section"), (Integer) rs.getObject("line"),
                rs.getString("text"), rs.getString("content_sha256"), rs.getString("search_text"),
                floats(rs, "embedding"), source);
    }

    private static float[] floats(ResultSet rs, String column) throws SQLException {
        return toFloats(rs.getArray(column));
    }

    private static float[] floats(ResultSet rs, int column) throws SQLException {
        return toFloats(rs.getArray(column));
    }

    private static float[] toFloats(java.sql.Array array) throws SQLException {
        if (array == null) {
            return new float[0];
        }
        Object[] values = (Object[]) array.getArray();
        float[] out = new float[values.length];
        for (int i = 0; i < values.length; i++) {
            out[i] = ((Number) values[i]).floatValue();
        }
        return out;
    }

    /** A PostgreSQL array literal of finite numbers only. */
    static String literal(float[] v) {
        List<String> parts = new ArrayList<>(v.length);
        for (float x : v) {
            parts.add(Float.isFinite(x) ? Float.toString(x) : "0");
        }
        return "{" + String.join(",", parts) + "}";
    }
}
