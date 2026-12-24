package com.example.apiguardian.agent.infrastructure;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Append-only record of every tool call, including denied ones (spec §14.2). */
@Repository
public class ToolExecutionStore {

    private static final Logger log = LoggerFactory.getLogger(ToolExecutionStore.class);

    public record Execution(UUID id, UUID workflowRunId, String toolName, String serverName, String inputHash,
                            String status, int durationMs, String approvalStatus, UUID approvalId,
                            Integer outputBytes, boolean truncated, String errorCode, Instant createdAt) {
    }

    private final JdbcTemplate jdbc;

    public ToolExecutionStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** Never fails the caller: the tool result is returned even if recording fails, but it is logged loudly. */
    public void record(UUID org, UUID runId, String tool, String server, String inputHash, String status,
                       long durationMs, String approvalStatus, UUID approvalId, Integer outputBytes,
                       boolean truncated, String errorCode) {
        try {
            jdbc.update("""
                    INSERT INTO tool_execution (id, organization_id, workflow_run_id, tool_name, server_name,
                        input_hash, status, duration_ms, approval_status, approval_id, output_bytes, truncated,
                        error_code)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """, UUID.randomUUID(), org, runId, tool, server, inputHash, status,
                    (int) Math.min(Integer.MAX_VALUE, durationMs), approvalStatus, approvalId, outputBytes, truncated,
                    errorCode);
        } catch (RuntimeException e) {
            log.error("Could not record tool execution tool={} run={} status={}", tool, runId, status, e);
        }
    }

    public List<Execution> forRun(UUID org, UUID runId) {
        return jdbc.query("""
                SELECT id, workflow_run_id, tool_name, server_name, input_hash, status, duration_ms, approval_status,
                       approval_id, output_bytes, truncated, error_code, created_at
                  FROM tool_execution WHERE organization_id = ? AND workflow_run_id = ? ORDER BY created_at, id
                 LIMIT 500
                """, (rs, i) -> new Execution(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                rs.getString(3), rs.getString(4), rs.getString(5), rs.getString(6), rs.getInt(7), rs.getString(8),
                rs.getObject(9, UUID.class), (Integer) rs.getObject(10), rs.getBoolean(11), rs.getString(12),
                rs.getTimestamp(13).toInstant()), org, runId);
    }
}
