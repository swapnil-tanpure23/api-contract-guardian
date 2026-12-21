package com.example.apiguardian.explanation.infrastructure;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Stored explanations, one row per finding (findings sharing a root cause share the text). */
@Repository
public class ExplanationStore {

    public record Row(UUID findingId, String rootCauseKey, String summary, String consumerImpact,
                      List<String> suggestedTests, String evidenceStatus, List<Map<String, Object>> citations,
                      String generatedBy, Instant createdAt) {
    }

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    public ExplanationStore(JdbcTemplate jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    public void replace(UUID org, UUID analysisId, List<Row> rows) {
        jdbc.update("DELETE FROM finding_explanation WHERE analysis_id = ?", analysisId);
        jdbc.batchUpdate("""
                INSERT INTO finding_explanation (id, organization_id, analysis_id, finding_id, root_cause_key,
                    summary, consumer_impact, suggested_tests, evidence_status, citations, generated_by)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?::jsonb, ?, ?::jsonb, ?)
                """, rows, 200, (ps, r) -> {
                    ps.setObject(1, UUID.randomUUID());
                    ps.setObject(2, org);
                    ps.setObject(3, analysisId);
                    ps.setObject(4, r.findingId());
                    ps.setString(5, r.rootCauseKey());
                    ps.setString(6, bound(r.summary(), 800));
                    ps.setString(7, bound(r.consumerImpact(), 1500));
                    ps.setString(8, write(r.suggestedTests()));
                    ps.setString(9, r.evidenceStatus());
                    ps.setString(10, write(r.citations()));
                    ps.setString(11, r.generatedBy());
                });
    }

    public List<Row> forAnalysis(UUID org, UUID analysisId) {
        return jdbc.query("""
                SELECT e.finding_id, e.root_cause_key, e.summary, e.consumer_impact, e.suggested_tests::text,
                       e.evidence_status, e.citations::text, e.generated_by, e.created_at
                  FROM finding_explanation e JOIN contract_finding f ON f.id = e.finding_id
                 WHERE e.organization_id = ? AND e.analysis_id = ? ORDER BY f.position
                """, (rs, i) -> new Row(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
                rs.getString(4), read(rs.getString(5), new TypeReference<>() { }), rs.getString(6),
                read(rs.getString(7), new TypeReference<>() { }), rs.getString(8),
                rs.getTimestamp(9).toInstant()), org, analysisId);
    }

    private String write(Object value) {
        try {
            return json.writeValueAsString(value == null ? List.of() : value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    private <T> T read(String text, TypeReference<T> type) {
        try {
            return json.readValue(text, type);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Corrupt explanation row", e);
        }
    }

    private static String bound(String s, int max) {
        return s == null ? "" : s.length() <= max ? s : s.substring(0, max - 1) + "…";
    }
}
