package com.example.apiguardian.explanation.application;

import com.example.apiguardian.analysis.application.AnalysisStateChanged;
import com.example.apiguardian.explanation.application.AiServiceClient.AiServiceException;
import com.example.apiguardian.explanation.infrastructure.ExplanationQueue;
import com.example.apiguardian.explanation.infrastructure.ExplanationQueue.Claimed;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.ThreadLocalRandom;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Runs the AI stage (ADR 0009). A failure here only ever changes {@code ai_*} columns: the analysis's
 * status, counts and findings stay exactly as the deterministic engine left them. Each terminal state
 * re-publishes the PR check so it gains (or reports the absence of) explanations.
 */
@Component
@ConditionalOnExpression("${guardian.ai.enabled:false} and ${guardian.ai.worker.enabled:true}")
public class AiExplanationWorker {

    private static final Logger log = LoggerFactory.getLogger(AiExplanationWorker.class);
    private static final int MAX_JOBS_PER_TICK = 5;

    private final ExplanationQueue queue;
    private final ExplanationService service;
    private final AiProperties properties;
    private final TransactionTemplate tx;
    private final ApplicationEventPublisher events;

    public AiExplanationWorker(ExplanationQueue queue, ExplanationService service, AiProperties properties,
                               TransactionTemplate tx, ApplicationEventPublisher events) {
        this.queue = queue;
        this.service = service;
        this.properties = properties;
        this.tx = tx;
        this.events = events;
    }

    @Scheduled(fixedDelayString = "${guardian.ai.worker.poll-interval:2s}")
    public void poll() {
        for (int i = 0; i < MAX_JOBS_PER_TICK; i++) {
            Optional<Claimed> claimed = queue.claimNext(properties.worker().lease());
            if (claimed.isEmpty()) {
                return;
            }
            runOne(claimed.get());
        }
    }

    public void runOne(Claimed job) {
        MDC.put("analysisId", job.analysisId().toString());
        try {
            ExplanationService.Outcome outcome = service.explain(job.organizationId(), job.analysisId());
            finish(job, () -> queue.complete(job.analysisId(), outcome.status(), outcome.provider(), outcome.model(),
                    outcome.promptVersion()), outcome.status());
            log.info("ai stage finished status={} explained={} grounded={}", outcome.status(), outcome.explained(),
                    outcome.grounded());
        } catch (AiServiceException e) {
            log.warn("ai stage attempt failed retryable={} message={}", e.retryable(), e.getMessage());
            retryOrFail(job, e.retryable(), "AI_SERVICE_ERROR", e.getMessage());
        } catch (RuntimeException e) {
            // Boundary catch: e.g. a missing artifact. Bounded retries, then FAILED with a stable code.
            log.error("ai stage attempt failed", e);
            retryOrFail(job, true, "AI_STAGE_ERROR", e.getClass().getSimpleName());
        } finally {
            MDC.remove("analysisId");
        }
    }

    private void retryOrFail(Claimed job, boolean retryable, String code, String message) {
        if (retryable && job.attempts() < properties.worker().maxAttempts()) {
            queue.retry(job.analysisId(), Instant.now().plus(backoff(job.attempts())), code, message);
            return;
        }
        finish(job, () -> queue.fail(job.analysisId(), code, message), "FAILED");
    }

    private void finish(Claimed job, java.util.function.BooleanSupplier transition, String status) {
        tx.executeWithoutResult(s -> {
            if (transition.getAsBoolean()) {
                events.publishEvent(new AnalysisStateChanged(job.analysisId(), job.organizationId(), "AI_" + status));
            }
        });
    }

    Duration backoff(int attempt) {
        long base = properties.worker().retryBaseDelay().toMillis();
        long cap = base * (1L << Math.min(attempt, 10));
        return Duration.ofMillis(base + ThreadLocalRandom.current().nextLong(Math.max(1, cap)));
    }
}
