package com.example.apiguardian.agent.api;

import com.example.apiguardian.agent.application.AgentProperties;
import com.example.apiguardian.agent.application.ToolException;
import com.example.apiguardian.agent.application.ToolGateway;
import com.example.apiguardian.agent.infrastructure.WorkflowRunStore;
import com.fasterxml.jackson.databind.JsonNode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/** Internal API for the AI service and MCP server: the tool gateway and checkpoint storage (ADR 0010). */
@RestController
public class InternalAgentController {

    public record CheckpointBody(int expectedVersion, String data) {
    }

    private final ToolGateway gateway;
    private final WorkflowRunStore runs;
    private final AgentProperties properties;

    public InternalAgentController(ToolGateway gateway, WorkflowRunStore runs, AgentProperties properties) {
        this.gateway = gateway;
        this.runs = runs;
        this.properties = properties;
    }

    @PostMapping("/internal/v1/tools/{tool}")
    public Map<String, Object> call(@PathVariable String tool,
                                    @RequestHeader(value = "X-Internal-Token", required = false) String token,
                                    @RequestHeader(value = "X-Workflow-Capability", required = false) String capability,
                                    @RequestHeader(value = "X-Tool-Server", required = false) String server,
                                    @RequestBody(required = false) JsonNode arguments) {
        requireInternal(token);
        ToolGateway.Result result = gateway.call(capability, tool, server, arguments);
        return Map.of("output", result.output());
    }

    @GetMapping("/internal/v1/workflows/{runId}/checkpoint")
    public Map<String, Object> getCheckpoint(@PathVariable UUID runId,
                                             @RequestHeader(value = "X-Internal-Token", required = false) String token,
                                             @RequestHeader(value = "X-Workflow-Capability", required = false) String capability) {
        requireInternal(token);
        requireRun(capability, runId);
        WorkflowRunStore.Checkpoint c = runs.checkpoint(runId);
        java.util.HashMap<String, Object> out = new java.util.HashMap<>();
        out.put("version", c.version());
        out.put("data", c.data());
        return out;
    }

    @PutMapping("/internal/v1/workflows/{runId}/checkpoint")
    public Map<String, Object> putCheckpoint(@PathVariable UUID runId,
                                             @RequestHeader(value = "X-Internal-Token", required = false) String token,
                                             @RequestHeader(value = "X-Workflow-Capability", required = false) String capability,
                                             @RequestBody CheckpointBody body) {
        requireInternal(token);
        requireRun(capability, runId);
        if (body.data() == null || body.data().length() > 4_194_304) {
            throw new ToolException("CHECKPOINT_TOO_LARGE", "Checkpoint missing or over 4 MB", 413, true);
        }
        if (!runs.putCheckpoint(runId, body.expectedVersion(), body.data())) {
            throw new ToolException("CHECKPOINT_CONFLICT", "Checkpoint version changed", 409, false);
        }
        return Map.of("version", body.expectedVersion() + 1);
    }

    private void requireRun(String capability, UUID runId) {
        if (!gateway.authorize(capability).runId().equals(runId)) {
            throw ToolException.denied("CAPABILITY_SCOPE", "Capability is bound to another run");
        }
    }

    private void requireInternal(String token) {
        if (!properties.internalApiEnabled()) {
            throw new ToolException("INTERNAL_API_DISABLED", "Internal API is not configured", 503, true);
        }
        if (token == null || !MessageDigest.isEqual(token.getBytes(StandardCharsets.UTF_8),
                properties.internalToken().getBytes(StandardCharsets.UTF_8))) {
            throw new ToolException("UNAUTHENTICATED", "Invalid internal token", 401, true);
        }
    }

    @ExceptionHandler(ToolException.class)
    ResponseEntity<Map<String, Object>> toolError(ToolException e) {
        return ResponseEntity.status(e.httpStatus())
                .body(Map.of("error", Map.of("code", e.code(), "message", String.valueOf(e.getMessage()))));
    }
}
