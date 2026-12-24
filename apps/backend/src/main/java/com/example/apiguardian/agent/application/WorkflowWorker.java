package com.example.apiguardian.agent.application;

import com.example.apiguardian.agent.domain.Capability;
import com.example.apiguardian.agent.infrastructure.ApprovalStore;
import com.example.apiguardian.agent.infrastructure.WorkflowRunStore;
import com.example.apiguardian.agent.infrastructure.WorkflowRunStore.Scope;
import com.example.apiguardian.explanation.application.AiServiceClient;
import com.example.apiguardian.explanation.application.AiServiceClient.AiServiceException;
import com.example.apiguardian.explanation.application.AiServiceClient.WorkflowRunRequest;
import com.example.apiguardian.explanation.application.AiServiceClient.WorkflowRunResponse;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Lazy;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Drives workflow runs: claims one, issues it a fresh capability, and asks the AI service to run or
 * resume it. The AI service checkpoints through the backend, so a re-claimed run resumes where the
 * last attempt stopped (ADR 0010).
 */
@Component
public class WorkflowWorker {

    private static final Logger log = LoggerFactory.getLogger(WorkflowWorker.class);
    private static final int MAX_RESULT_BYTES = 512_000;

    private final WorkflowRunStore runs;
    private final ApprovalStore approvals;
    private final AiServiceClient ai;
    private final AgentProperties properties;
    private final ResultValidator validator;
    private final ObjectMapper json;

    public WorkflowWorker(WorkflowRunStore runs, ApprovalStore approvals, @Lazy AiServiceClient ai,
                          AgentProperties properties, ResultValidator validator, ObjectMapper json) {
        this.runs = runs;
        this.approvals = approvals;
        this.ai = ai;
        this.properties = properties;
        this.validator = validator;
        this.json = json;
    }

    @Scheduled(fixedDelayString = "${guardian.agents.worker.poll-interval}")
    public void poll() {
        if (!properties.enabled() || !properties.worker().enabled()) {
            return;
        }
        while (runOnce()) {
            // drain
        }
    }

    /** Processes one due run; returns false when none was due. */
    public boolean runOnce() {
        String capability = Capability.generate();
        String attempt = Capability.hash(capability);
        Duration lease = properties.runTimeout().plus(properties.worker().lease());
        Optional<Scope> claimed = runs.claimNext(lease, attempt);
        if (claimed.isEmpty()) {
            return false;
        }
        Scope run = claimed.get();
        WorkflowRunStore.Run row = runs.find(run.organizationId(), run.runId()).orElseThrow();
        if (row.attempts() > properties.worker().maxAttempts()) {
            // Only reachable when earlier attempts died without reporting (crash, expired lease).
            fail(run, attempt, row.attempts(), false, "ATTEMPTS_EXHAUSTED", "The run was abandoned too many times");
            return true;
        }
        try {
            WorkflowRunResponse response = ai.runWorkflow(new WorkflowRunRequest(run.runId().toString(),
                    run.workflowType(), run.analysisId().toString(), capability, row.publishComment()),
                    properties.runTimeout());
            handle(run, attempt, response);
        } catch (AiServiceException e) {
            fail(run, attempt, row.attempts(), e.retryable(), "AI_SERVICE_ERROR", e.getMessage());
        } catch (RuntimeException e) {
            log.error("Workflow run {} failed unexpectedly", run.runId(), e);
            fail(run, attempt, row.attempts(), true, "INTERNAL_ERROR", e.getClass().getSimpleName());
        }
        return true;
    }

    private void handle(Scope run, String attempt, WorkflowRunResponse response) {
        if (response == null || !run.runId().toString().equals(response.runId())) {
            fail(run, attempt, Integer.MAX_VALUE, false, "AI_SERVICE_CONTRACT", "Response did not match the run");
            return;
        }
        switch (String.valueOf(response.status())) {
            case "COMPLETED" -> {
                Map<String, Object> result = validator.validate(run, response.result());
                runs.finish(run.runId(), attempt, "COMPLETED", write(result), response.provider(), response.model(),
                        response.promptVersion(), null, null);
                log.info("Workflow run {} completed", run.runId());
            }
            case "AWAITING_APPROVAL" -> {
                runs.finish(run.runId(), attempt, "AWAITING_APPROVAL", write(validator.validate(run, response.result())),
                        response.provider(), response.model(), response.promptVersion(), null, null);
                // A decision made while the run was still RUNNING could not resume it: do it now.
                approvals.forRun(run.runId(), "POST_PR_COMMENT")
                        .filter(a -> !"PENDING".equals(a.status()))
                        .ifPresent(a -> runs.resume(run.runId()));
            }
            case "FAILED" -> {
                if (runs.finish(run.runId(), attempt, "FAILED", null, response.provider(), response.model(),
                        response.promptVersion(), safe(response.errorCode()), response.errorMessage())) {
                    approvals.expireForRun(run.runId());
                }
            }
            default -> fail(run, attempt, Integer.MAX_VALUE, false, "AI_SERVICE_CONTRACT", "Unknown workflow status");
        }
    }

    private void fail(Scope run, String attempt, int attempts, boolean retryable, String code, String message) {
        if (retryable && attempts < properties.worker().maxAttempts()) {
            long factor = 1L << Math.min(6, Math.max(0, attempts - 1));
            Instant next = Instant.now().plus(properties.worker().retryBaseDelay().multipliedBy(factor));
            runs.retry(run.runId(), attempt, next, code, message);
            log.warn("Workflow run {} attempt {} failed ({}); retrying at {}", run.runId(), attempts, code, next);
        } else {
            if (runs.finish(run.runId(), attempt, "FAILED", null, null, null, null, code, message)) {
                approvals.expireForRun(run.runId());
            }
            log.warn("Workflow run {} failed ({})", run.runId(), code);
        }
    }

    private String write(Map<String, Object> result) {
        try {
            String text = json.writeValueAsString(result);
            if (text.length() > MAX_RESULT_BYTES) {
                return json.writeValueAsString(Map.of("truncated", true, "testPlan", result.get("testPlan")));
            }
            return text;
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String safe(String code) {
        return code == null || !code.matches("[A-Z0-9_]{1,64}") ? "WORKFLOW_FAILED" : code;
    }
}
