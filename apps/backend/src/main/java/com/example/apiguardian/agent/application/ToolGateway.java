package com.example.apiguardian.agent.application;

import com.example.apiguardian.agent.domain.CanonicalJson;
import com.example.apiguardian.agent.domain.Capability;
import com.example.apiguardian.agent.domain.ToolName;
import com.example.apiguardian.agent.domain.WorkflowType;
import com.example.apiguardian.agent.infrastructure.ToolExecutionStore;
import com.example.apiguardian.agent.infrastructure.WorkflowRunStore;
import com.example.apiguardian.agent.infrastructure.WorkflowRunStore.Scope;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import jakarta.annotation.PreDestroy;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;
import java.nio.charset.StandardCharsets;
import java.util.Comparator;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * The only way an agent touches platform data or GitHub (ADR 0010). Order of checks: capability →
 * allowlist → argument schema → handler (which enforces scope) → redaction → output size. Every
 * call, allowed or not, leaves a {@code tool_execution} row.
 */
@Service
public class ToolGateway {

    private static final Logger log = LoggerFactory.getLogger(ToolGateway.class);
    public static final int MAX_ARGUMENT_BYTES = 1_100_000;

    public record Result(JsonNode output, boolean truncated) {
    }

    private final AgentTools tools;
    private final WorkflowRunStore runs;
    private final ToolExecutionStore executions;
    private final Validator validator;
    private final ObjectMapper output;
    private final ObjectMapper strict;
    private final AgentProperties properties;
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();

    public ToolGateway(AgentTools tools, WorkflowRunStore runs, ToolExecutionStore executions, Validator validator,
                       ObjectMapper json, AgentProperties properties) {
        this.tools = tools;
        this.runs = runs;
        this.executions = executions;
        this.validator = validator;
        this.output = json;
        this.strict = JsonMapper.builder()
                .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, true)
                .configure(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES, true)
                .configure(DeserializationFeature.ACCEPT_SINGLE_VALUE_AS_ARRAY, false)
                .configure(MapperFeature.ALLOW_COERCION_OF_SCALARS, false)
                .findAndAddModules()
                .build();
        this.properties = properties;
    }

    @PreDestroy
    void shutdown() {
        executor.shutdownNow();
    }

    /** The run a capability is bound to, or a denial. */
    public Scope authorize(String capability) {
        if (!Capability.wellFormed(capability)) {
            throw ToolException.denied("CAPABILITY_INVALID", "Missing or malformed workflow capability");
        }
        return runs.byCapability(Capability.hash(capability))
                .orElseThrow(() -> ToolException.denied("CAPABILITY_INVALID",
                        "The capability is unknown, expired or its run is not running"));
    }

    public Result call(String capability, String toolWireName, String server, JsonNode arguments) {
        long started = System.nanoTime();
        JsonNode args = arguments == null || arguments.isNull() ? JsonNodeFactory.instance.objectNode() : arguments;
        String inputHash = CanonicalJson.sha256(args);
        String serverName = server == null || server.isBlank() ? "direct" : server.strip();
        if (serverName.length() > 64 || !serverName.matches("[a-z0-9._-]+")) {
            serverName = "invalid";
        }
        String toolLabel = toolWireName == null ? "" : toolWireName.length() > 64 ? toolWireName.substring(0, 64)
                : toolWireName;
        Scope scope = null;
        Optional<ToolName> tool = ToolName.fromWire(toolWireName);
        try {
            scope = authorize(capability);
            if (tool.isEmpty() || !WorkflowType.valueOf(scope.workflowType()).allows(tool.get())) {
                throw ToolException.denied("TOOL_NOT_ALLOWED", "Tool is not on this workflow's allowlist");
            }
            if (!args.isObject()) {
                throw ToolException.invalid("Arguments must be a JSON object");
            }
            if (CanonicalJson.write(args).getBytes(StandardCharsets.UTF_8).length > MAX_ARGUMENT_BYTES) {
                throw ToolException.invalid("Arguments are too large");
            }
            AgentTools.Handler handler = tools.handler(tool.get());
            Object typed = parse(args, handler.argsType());
            Scope bound = scope;
            ToolOutput result = withTimeout(() -> handler.run().apply(bound, typed));
            JsonNode node = Redactor.redact(output.valueToTree(result.value()));
            byte[] bytes = output.writeValueAsBytes(node);
            if (bytes.length > tool.get().maxOutputBytes()) {
                throw new ToolException("OUTPUT_TOO_LARGE", "Tool output exceeds " + tool.get().maxOutputBytes()
                        + " bytes; narrow the request", 413, false, result.approvalStatus());
            }
            executions.record(scope.organizationId(), scope.runId(), toolLabel, serverName, inputHash, "SUCCEEDED",
                    millis(started), result.approvalStatus(), result.approvalId(), bytes.length, false, null);
            return new Result(node, false);
        } catch (ToolException e) {
            String status = e.denied() ? "DENIED" : "TIMEOUT".equals(e.code()) ? "TIMED_OUT" : "FAILED";
            String approval = e.approvalStatus() != null ? e.approvalStatus()
                    : tool.map(t -> t.write() ? "MISSING" : "NOT_REQUIRED").orElse("NOT_REQUIRED");
            executions.record(scope == null ? null : scope.organizationId(), scope == null ? null : scope.runId(),
                    toolLabel.isEmpty() ? "unknown" : toolLabel, serverName, inputHash, status, millis(started),
                    approval, null, null, false, e.code());
            throw e;
        } catch (JsonProcessingException | RuntimeException e) {
            log.warn("Tool {} failed for run {}", toolLabel, scope == null ? null : scope.runId(), e);
            executions.record(scope == null ? null : scope.organizationId(), scope == null ? null : scope.runId(),
                    toolLabel, serverName, inputHash, "FAILED", millis(started), "NOT_REQUIRED", null, null, false,
                    "INTERNAL_ERROR");
            throw new ToolException("INTERNAL_ERROR", "The tool failed", 500, false);
        }
    }

    private Object parse(JsonNode args, Class<?> type) {
        Object typed;
        try {
            typed = strict.treeToValue(args, type);
        } catch (JsonProcessingException | IllegalArgumentException e) {
            throw ToolException.invalid("Arguments do not match the tool's schema");
        }
        Set<ConstraintViolation<Object>> violations = validator.validate(typed);
        if (!violations.isEmpty()) {
            ConstraintViolation<Object> first = violations.stream()
                    .min(Comparator.comparing(v -> v.getPropertyPath().toString())).orElseThrow();
            throw ToolException.invalid(first.getPropertyPath() + ": " + first.getMessage());
        }
        return typed;
    }

    private ToolOutput withTimeout(java.util.concurrent.Callable<ToolOutput> work) {
        Future<ToolOutput> future = executor.submit(work);
        try {
            return future.get(properties.toolTimeout().toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            future.cancel(true);
            throw new ToolException("TIMEOUT", "Tool call exceeded " + properties.toolTimeout().toSeconds() + "s",
                    504, false);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ToolException("TIMEOUT", "Interrupted", 504, false);
        } catch (ExecutionException e) {
            if (e.getCause() instanceof RuntimeException r) {
                throw r;
            }
            throw new IllegalStateException(e.getCause());
        }
    }

    private static long millis(long startedNanos) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedNanos);
    }
}
