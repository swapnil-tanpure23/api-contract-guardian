package com.example.apiguardian.explanation.application;

import java.time.Duration;
import java.util.List;
import java.util.Map;

/**
 * Port to the AI service. Wire records mirror the service's v2 contract (apps/ai-service/app/schemas.py).
 * Implementations throw {@link AiServiceException}; the caller decides whether to retry.
 */
public interface AiServiceClient {

    ExplanationResponse explain(ExplanationRequest request);

    EmbeddingResponse embed(List<String> texts);

    record ExplanationRequest(String analysisId, String repository, String headCommit, List<FindingInput> findings,
                              List<ContextItem> context) {
    }

    record FindingInput(String fingerprint, String ruleId, String compatibility, String severity, String title,
                        String description, String operation, String location, String basePointer,
                        String headPointer, String baseValue, String headValue, String clientImpact,
                        String remediation, List<String> contextIds) {
    }

    record ContextItem(String id, String kind, String text, ContextSource source) {
    }

    record ContextSource(String repository, String commitSha, String path, String pointer, Integer line,
                         String documentTitle, String section) {
    }

    record ExplanationResponse(String analysisId, String status, String provider, String model, String promptVersion,
                               String fallbackReason, int unsupportedCitations, int droppedExplanations,
                               List<Explanation> explanations) {
    }

    record Explanation(String fingerprint, String summary, String consumerImpact, List<String> suggestedTests,
                       String evidenceStatus, String generatedBy, List<Citation> citations) {
    }

    record Citation(String kind, String id, String ruleId, String pointer, ContextSource source) {
    }

    /**
     * Runs (or resumes, from its checkpoint) an agent workflow until it completes, fails or waits for
     * approval (ADR 0010). {@code capability} authorizes the run's tool calls and checkpoint writes.
     */
    default WorkflowRunResponse runWorkflow(WorkflowRunRequest request, Duration timeout) {
        throw new AiServiceException("Workflows are not supported by this client", false, null);
    }

    record WorkflowRunRequest(String runId, String workflowType, String analysisId, String capability,
                              boolean publishComment) {
        @Override
        public String toString() {
            return "WorkflowRunRequest[runId=" + runId + ", workflowType=" + workflowType + "]";
        }
    }

    /** {@code status}: COMPLETED, AWAITING_APPROVAL or FAILED. */
    record WorkflowRunResponse(String runId, String status, String provider, String model, String promptVersion,
                               Map<String, Object> result, String errorCode, String errorMessage) {
    }

    record EmbeddingResponse(String model, int dimensions, List<List<Float>> vectors) {
    }

    /** {@code retryable}: timeouts, connection failures, 429 and 5xx. */
    class AiServiceException extends RuntimeException {
        private final boolean retryable;

        public AiServiceException(String message, boolean retryable, Throwable cause) {
            super(message, cause);
            this.retryable = retryable;
        }

        public boolean retryable() {
            return retryable;
        }
    }
}
