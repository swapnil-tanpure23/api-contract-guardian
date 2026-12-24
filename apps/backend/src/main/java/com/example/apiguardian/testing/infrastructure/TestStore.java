package com.example.apiguardian.testing.infrastructure;

import com.example.apiguardian.testing.domain.RunOutcome;
import com.example.apiguardian.testing.domain.TestStatus;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonRawValue;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Targets, suites, runs and results. Every user-facing query is scoped to the organization. */
@Repository
public class TestStore {

    public record Target(UUID id, UUID repositoryId, String name, String baseUrl, boolean allowMutations,
                         Map<String, String> parameterValues, String createdBy, Instant createdAt) {
    }

    public record Suite(UUID id, UUID analysisId, String generator, String contentSha256, int testCount,
                        String createdBy, Instant createdAt, @JsonRawValue String content) {
    }

    public record Run(UUID id, @JsonIgnore UUID organizationId, UUID analysisId, UUID testSuiteId, UUID targetId,
                      String targetName, String baseUrl, String status, String requestedBy, String runnerId,
                      String runnerVersion, String isolation, int totalTests, int passedTests, int failedTests,
                      int erroredTests, int skippedTests, Long durationMs, @JsonIgnore String reportUri,
                      String errorCode, Instant createdAt, Instant startedAt, Instant completedAt) {
    }

    public record CaseResult(String testId, int position, String requestLine, TestStatus status, String reason,
                             String message, Integer httpStatus, String contentType, String bodyExcerpt,
                             @JsonRawValue String assertions, Long durationMs) {
    }

    private static final TypeReference<Map<String, String>> VALUES = new TypeReference<>() {
    };
    private static final String TARGET = "id, repository_id, name, base_url, allow_mutations, "
            + "parameter_values::text AS parameter_values, created_by, created_at";
    private static final String SUITE = "id, analysis_id, generator, content_sha256, test_count, created_by, "
            + "created_at, content";
    private static final String RUN = "id, organization_id, analysis_id, test_suite_id, target_id, target_name, "
            + "base_url, status, requested_by, runner_id, runner_version, isolation, total_tests, passed_tests, "
            + "failed_tests, errored_tests, skipped_tests, duration_ms, report_uri, error_code, created_at, "
            + "started_at, completed_at";

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    public TestStore(JdbcTemplate jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    // ------------------------------------------------------------------ targets

    public void insertTarget(UUID id, UUID org, UUID repositoryId, String name, String baseUrl,
                             boolean allowMutations, Map<String, String> values, String createdBy) {
        jdbc.update("""
                INSERT INTO test_target (id, organization_id, repository_id, name, base_url, allow_mutations,
                                         parameter_values, created_by)
                VALUES (?, ?, ?, ?, ?, ?, ?::jsonb, ?)
                """, id, org, repositoryId, name, baseUrl, allowMutations, write(values), createdBy);
    }

    public List<Target> targets(UUID org, UUID repositoryId) {
        return jdbc.query("SELECT " + TARGET + " FROM test_target WHERE organization_id = ? AND repository_id = ? "
                + "ORDER BY name", this::target, org, repositoryId);
    }

    public Optional<Target> target(UUID org, UUID id) {
        return jdbc.query("SELECT " + TARGET + " FROM test_target WHERE organization_id = ? AND id = ?",
                this::target, org, id).stream().findFirst();
    }

    public boolean deleteTarget(UUID org, UUID id) {
        return jdbc.update("DELETE FROM test_target WHERE organization_id = ? AND id = ?", org, id) == 1;
    }

    // ------------------------------------------------------------------ suites

    /** Returns false when the same suite already exists. */
    public boolean insertSuite(UUID id, UUID org, UUID analysisId, String generator, String content, String sha256,
                               int count, String createdBy) {
        return jdbc.update("""
                INSERT INTO test_suite (id, organization_id, analysis_id, generator, content, content_sha256,
                                        test_count, created_by)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (analysis_id, content_sha256) DO NOTHING
                """, id, org, analysisId, generator, content, sha256, count, createdBy) == 1;
    }

    public List<Suite> suites(UUID org, UUID analysisId) {
        return jdbc.query("SELECT " + SUITE + " FROM test_suite WHERE organization_id = ? AND analysis_id = ? "
                + "ORDER BY created_at DESC LIMIT 20", this::suite, org, analysisId);
    }

    public Optional<Suite> suite(UUID org, UUID id) {
        return jdbc.query("SELECT " + SUITE + " FROM test_suite WHERE organization_id = ? AND id = ?", this::suite,
                org, id).stream().findFirst();
    }

    // ------------------------------------------------------------------ runs

    public void insertRun(UUID id, UUID org, Suite suite, Target target, String requestedBy) {
        jdbc.update("""
                INSERT INTO test_run (id, organization_id, analysis_id, test_suite_id, target_id, target_name,
                                      base_url, status, requested_by, total_tests)
                VALUES (?, ?, ?, ?, ?, ?, ?, 'QUEUED', ?, ?)
                """, id, org, suite.analysisId(), suite.id(), target.id(), target.name(), target.baseUrl(),
                requestedBy, suite.testCount());
    }

    public Optional<Run> run(UUID org, UUID id) {
        return jdbc.query("SELECT " + RUN + " FROM test_run WHERE organization_id = ? AND id = ?", this::run, org,
                id).stream().findFirst();
    }

    public List<Run> runs(UUID org, UUID analysisId) {
        return jdbc.query("SELECT " + RUN + " FROM test_run WHERE organization_id = ? AND analysis_id = ? "
                + "ORDER BY created_at DESC LIMIT 20", this::run, org, analysisId);
    }

    public Optional<Run> activeRun(UUID org, UUID analysisId) {
        return jdbc.query("SELECT " + RUN + " FROM test_run WHERE organization_id = ? AND analysis_id = ? "
                + "AND status IN ('QUEUED', 'RUNNING')", this::run, org, analysisId).stream().findFirst();
    }

    /** Hands the oldest waiting run to a runner. A run is handed out once, ever. */
    public Optional<Run> claim(String leaseSha256, Duration lease, String runnerId, String version,
                               String isolation) {
        return jdbc.query("""
                UPDATE test_run
                   SET status = 'RUNNING', started_at = now(), runner_id = ?, runner_version = ?, isolation = ?,
                       lease_sha256 = ?, lease_expires_at = now() + make_interval(secs => ?)
                 WHERE id = (SELECT id FROM test_run WHERE status = 'QUEUED'
                              ORDER BY created_at LIMIT 1 FOR UPDATE SKIP LOCKED)
                RETURNING\s""" + RUN, this::run, runnerId, version, isolation, leaseSha256,
                (double) lease.toSeconds()).stream().findFirst();
    }

    /** False when the run was cancelled or ended, or the lease is not the current one. */
    public boolean heartbeat(UUID id, String leaseSha256, Duration lease) {
        return jdbc.update("""
                UPDATE test_run SET lease_expires_at = now() + make_interval(secs => ?)
                 WHERE id = ? AND lease_sha256 = ? AND status = 'RUNNING'
                """, (double) lease.toSeconds(), id, leaseSha256) == 1;
    }

    /** Locks the run for its lease holder until the transaction ends. */
    public Optional<Run> lockForResults(UUID id, String leaseSha256) {
        return jdbc.query("SELECT " + RUN + " FROM test_run WHERE id = ? AND lease_sha256 = ? "
                + "AND status = 'RUNNING' FOR UPDATE", this::run, id, leaseSha256).stream().findFirst();
    }

    public void finish(UUID id, RunOutcome o, Long durationMs, String reportUri, String errorCode) {
        jdbc.update("""
                UPDATE test_run
                   SET status = ?, total_tests = ?, passed_tests = ?, failed_tests = ?, errored_tests = ?,
                       skipped_tests = ?, duration_ms = ?, report_uri = ?, error_code = ?, lease_sha256 = NULL,
                       lease_expires_at = NULL, completed_at = now()
                 WHERE id = ?
                """, o.status(), o.total(), o.passed(), o.failed(), o.errored(), o.skipped(), durationMs, reportUri,
                errorCode, id);
    }

    public boolean cancel(UUID org, UUID id) {
        return jdbc.update("""
                UPDATE test_run SET status = 'CANCELLED', lease_sha256 = NULL, lease_expires_at = NULL,
                       completed_at = now()
                 WHERE organization_id = ? AND id = ? AND status IN ('QUEUED', 'RUNNING')
                """, org, id) == 1;
    }

    /** Runs whose runner went silent, or that no runner picked up in time. Locked until commit. */
    public List<Run> overdue(Duration queueTimeout) {
        return jdbc.query("SELECT " + RUN + """
                 FROM test_run
                 WHERE (status = 'RUNNING' AND lease_expires_at < now())
                    OR (status = 'QUEUED' AND created_at < now() - make_interval(secs => ?))
                 LIMIT 50 FOR UPDATE SKIP LOCKED
                """, this::run, (double) queueTimeout.toSeconds());
    }

    // ------------------------------------------------------------------ results

    public void insertResults(UUID runId, List<CaseResult> results) {
        jdbc.batchUpdate("""
                INSERT INTO test_case_result (test_run_id, test_id, position, request_line, status, reason, message,
                                              http_status, content_type, body_excerpt, assertions, duration_ms)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb, ?)
                """, results, 100, (ps, r) -> {
            ps.setObject(1, runId);
            ps.setString(2, r.testId());
            ps.setInt(3, r.position());
            ps.setString(4, r.requestLine());
            ps.setString(5, r.status().name());
            ps.setString(6, r.reason());
            ps.setString(7, r.message());
            ps.setObject(8, r.httpStatus(), java.sql.Types.INTEGER);
            ps.setString(9, r.contentType());
            ps.setString(10, r.bodyExcerpt());
            ps.setString(11, r.assertions() == null ? "[]" : r.assertions());
            ps.setObject(12, r.durationMs(), java.sql.Types.BIGINT);
        });
    }

    public List<CaseResult> results(UUID runId) {
        return jdbc.query("""
                SELECT test_id, position, request_line, status, reason, message, http_status, content_type,
                       body_excerpt, assertions::text, duration_ms
                  FROM test_case_result WHERE test_run_id = ? ORDER BY position
                """, (rs, i) -> new CaseResult(rs.getString(1), rs.getInt(2), rs.getString(3),
                TestStatus.valueOf(rs.getString(4)), rs.getString(5), rs.getString(6),
                rs.getObject(7, Integer.class), rs.getString(8), rs.getString(9), rs.getString(10),
                rs.getObject(11, Long.class)), runId);
    }

    /** The analysis shows the status of its latest run. */
    public void updateAnalysisStatus(UUID analysisId) {
        jdbc.update("""
                UPDATE analysis SET test_status = coalesce((SELECT status FROM test_run WHERE analysis_id = ?
                                                             ORDER BY created_at DESC LIMIT 1), 'NOT_RUN')
                 WHERE id = ?
                """, analysisId, analysisId);
    }

    // ------------------------------------------------------------------ mapping

    private Target target(ResultSet rs, int i) throws SQLException {
        try {
            return new Target(rs.getObject("id", UUID.class), rs.getObject("repository_id", UUID.class),
                    rs.getString("name"), rs.getString("base_url"), rs.getBoolean("allow_mutations"),
                    json.readValue(rs.getString("parameter_values"), VALUES), rs.getString("created_by"),
                    instant(rs, "created_at"));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Stored parameter values are not readable", e);
        }
    }

    private Suite suite(ResultSet rs, int i) throws SQLException {
        return new Suite(rs.getObject("id", UUID.class), rs.getObject("analysis_id", UUID.class),
                rs.getString("generator"), rs.getString("content_sha256"), rs.getInt("test_count"),
                rs.getString("created_by"), instant(rs, "created_at"), rs.getString("content"));
    }

    private Run run(ResultSet rs, int i) throws SQLException {
        return new Run(rs.getObject("id", UUID.class), rs.getObject("organization_id", UUID.class),
                rs.getObject("analysis_id", UUID.class), rs.getObject("test_suite_id", UUID.class),
                rs.getObject("target_id", UUID.class), rs.getString("target_name"), rs.getString("base_url"),
                rs.getString("status"), rs.getString("requested_by"), rs.getString("runner_id"),
                rs.getString("runner_version"), rs.getString("isolation"), rs.getInt("total_tests"),
                rs.getInt("passed_tests"), rs.getInt("failed_tests"), rs.getInt("errored_tests"),
                rs.getInt("skipped_tests"), rs.getObject("duration_ms", Long.class), rs.getString("report_uri"),
                rs.getString("error_code"), instant(rs, "created_at"), instant(rs, "started_at"),
                instant(rs, "completed_at"));
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp t = rs.getTimestamp(column);
        return t == null ? null : t.toInstant();
    }

    private String write(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }
}
