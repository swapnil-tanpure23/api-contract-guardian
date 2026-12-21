package com.example.apiguardian.analysis.application;

import com.example.apiguardian.analysis.infrastructure.AnalysisEntity;
import com.example.apiguardian.analysis.infrastructure.AnalysisJobQueue;
import com.example.apiguardian.analysis.infrastructure.AnalysisJpaRepository;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Polls the durable queue and processes analyses one at a time per instance (bounded
 * concurrency). Scale out by running more instances; SKIP LOCKED prevents double claims.
 */
@Component
@ConditionalOnProperty(prefix = "guardian.analysis.worker", name = "enabled", havingValue = "true")
public class AnalysisWorker {

    private static final Logger log = LoggerFactory.getLogger(AnalysisWorker.class);
    private static final int MAX_JOBS_PER_TICK = 20;

    private final AnalysisJobQueue queue;
    private final AnalysisProcessor processor;
    private final AnalysisJpaRepository analyses;
    private final AnalysisProperties properties;
    private final TransactionTemplate tx;
    private final ApplicationEventPublisher events;

    public AnalysisWorker(AnalysisJobQueue queue, AnalysisProcessor processor, AnalysisJpaRepository analyses,
                          AnalysisProperties properties, TransactionTemplate tx, ApplicationEventPublisher events) {
        this.queue = queue;
        this.processor = processor;
        this.analyses = analyses;
        this.properties = properties;
        this.tx = tx;
        this.events = events;
    }

    @Scheduled(fixedDelayString = "${guardian.analysis.worker.poll-interval}")
    public void poll() {
        for (int i = 0; i < MAX_JOBS_PER_TICK; i++) {
            Optional<UUID> claimed = queue.claimNext(properties.lease());
            if (claimed.isEmpty()) {
                return;
            }
            runOne(claimed.get());
        }
    }

    void runOne(UUID analysisId) {
        MDC.put("analysisId", analysisId.toString());
        long started = System.nanoTime();
        try {
            processor.process(analysisId);
            log.info("analysis completed durationMs={}", Duration.ofNanos(System.nanoTime() - started).toMillis());
        } catch (AnalysisProcessor.PermanentAnalysisFailure e) {
            log.warn("analysis failed permanently code={} message={}", e.code(), e.getMessage());
            markFailed(analysisId, e.code(), e.getMessage());
        } catch (RuntimeException e) {
            // Boundary catch: any unexpected error becomes a bounded retry, never a silent success.
            log.error("analysis attempt failed", e);
            retryOrFail(analysisId, e);
        } finally {
            MDC.remove("analysisId");
        }
    }

    private void markFailed(UUID analysisId, String code, String message) {
        tx.executeWithoutResult(s -> analyses.findById(analysisId).ifPresent(a -> {
            a.fail(code, message);
            publish(a);
        }));
    }

    private void retryOrFail(UUID analysisId, RuntimeException cause) {
        tx.executeWithoutResult(s -> analyses.findById(analysisId).ifPresent(a -> {
            if (a.getStatus() != AnalysisEntity.Status.RUNNING) {
                return;
            }
            if (a.getAttempts() >= properties.maxAttempts()) {
                a.fail("ANALYSIS_RETRIES_EXHAUSTED", "Failed after " + a.getAttempts() + " attempts: " + cause.getClass().getSimpleName());
                publish(a);
            } else {
                a.scheduleRetry(Instant.now().plus(backoff(a.getAttempts())), "ANALYSIS_ATTEMPT_FAILED",
                        cause.getClass().getSimpleName());
            }
        }));
    }

    private void publish(AnalysisEntity a) {
        events.publishEvent(new AnalysisStateChanged(a.getId(), a.getOrganizationId(), a.getStatus().name()));
    }

    /** Exponential backoff with full jitter. */
    Duration backoff(int attempt) {
        long base = properties.retryBaseDelay().toMillis();
        long cap = base * (1L << Math.min(attempt, 10));
        return Duration.ofMillis(base + ThreadLocalRandom.current().nextLong(Math.max(1, cap)));
    }
}
