package com.example.apiguardian.integration.github.application;

import com.example.apiguardian.integration.github.infrastructure.PullRequestCheckStore;
import com.example.apiguardian.integration.github.infrastructure.WebhookDeliveryStore;
import com.example.apiguardian.integration.github.infrastructure.WebhookDeliveryStore.Delivery;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Background workers for the GitHub integration: webhook inbox processing and check-run
 * publication. Both are at-least-once with bounded retries; exhausted or permanent failures
 * are dead-lettered (status FAILED / dead_lettered_at) and visible through the API and metrics.
 */
@Component
@ConditionalOnProperty(prefix = "guardian.github.worker", name = "enabled", havingValue = "true", matchIfMissing = true)
public class GitHubWorkers {

    private static final Logger log = LoggerFactory.getLogger(GitHubWorkers.class);
    private static final int MAX_PER_TICK = 20;

    private final WebhookDeliveryStore deliveries;
    private final PullRequestCheckStore checks;
    private final WebhookProcessor processor;
    private final CheckRunPublisher publisher;
    private final GitHubProperties properties;
    private final MeterRegistry metrics;

    public GitHubWorkers(WebhookDeliveryStore deliveries, PullRequestCheckStore checks, WebhookProcessor processor,
                         CheckRunPublisher publisher, GitHubProperties properties, MeterRegistry metrics) {
        this.deliveries = deliveries;
        this.checks = checks;
        this.processor = processor;
        this.publisher = publisher;
        this.properties = properties;
        this.metrics = metrics;
    }

    @Scheduled(fixedDelayString = "${guardian.github.worker.poll-interval:1s}")
    public void pollDeliveries() {
        for (int i = 0; i < MAX_PER_TICK; i++) {
            Optional<UUID> claimed = deliveries.claimNext(properties.worker().lease());
            if (claimed.isEmpty()) {
                return;
            }
            deliveries.find(claimed.get()).ifPresent(this::processDelivery);
        }
    }

    @Scheduled(fixedDelayString = "${guardian.github.worker.poll-interval:1s}")
    public void pollChecks() {
        for (int i = 0; i < MAX_PER_TICK; i++) {
            Optional<PullRequestCheckStore.Claimed> claimed = checks.claimNext(properties.worker().lease());
            if (claimed.isEmpty()) {
                return;
            }
            publishCheck(claimed.get());
        }
    }

    void processDelivery(Delivery d) {
        MDC.put("deliveryId", d.deliveryId());
        try {
            WebhookProcessor.Result result = processor.process(d);
            deliveries.finish(d.id(), result.status(), result.outcome(), null, null);
            log.info("webhook processed outcome={}", result.outcome());
        } catch (RuntimeException e) {
            Failure f = Failure.of(e);
            if (f.permanent() || d.attempts() >= properties.worker().maxAttempts()) {
                log.warn("webhook dead-lettered code={} attempts={} message={}", f.code(), d.attempts(), e.getMessage());
                deliveries.fail(d.id(), f.code(), e.getMessage());
                metrics.counter("guardian.webhook.dead_lettered", "code", f.code()).increment();
            } else {
                log.warn("webhook attempt {} failed code={}, retrying", d.attempts(), f.code(), e);
                deliveries.retryLater(d.id(), Instant.now().plus(backoff(d.attempts())), f.code(), e.getMessage());
            }
        } finally {
            MDC.remove("deliveryId");
        }
    }

    void publishCheck(PullRequestCheckStore.Claimed claimed) {
        MDC.put("checkId", claimed.id().toString());
        try {
            publisher.publish(claimed);
        } catch (RuntimeException e) {
            Failure f = Failure.of(e);
            int attempts = checks.find(claimed.id()).map(PullRequestCheckStore.Check::attempts).orElse(1);
            if (f.permanent() || attempts >= properties.worker().maxAttempts()) {
                log.warn("check publication dead-lettered code={} attempts={} message={}", f.code(), attempts, e.getMessage());
                checks.deadLetter(claimed.id(), f.code(), e.getMessage());
                metrics.counter("guardian.checkrun.dead_lettered", "code", f.code()).increment();
            } else {
                log.warn("check publication attempt {} failed code={}, retrying", attempts, f.code(), e);
                checks.retryLater(claimed.id(), Instant.now().plus(backoff(attempts)), f.code(), e.getMessage());
            }
        } finally {
            MDC.remove("checkId");
        }
    }

    /** Exponential backoff with full jitter, capped at ~1 hour. */
    Duration backoff(int attempt) {
        long base = properties.worker().retryBaseDelay().toMillis();
        long cap = Math.min(base * (1L << Math.min(attempt, 12)), Duration.ofHours(1).toMillis());
        return Duration.ofMillis(base + ThreadLocalRandom.current().nextLong(Math.max(1, cap)));
    }

    private record Failure(String code, boolean permanent) {
        static Failure of(RuntimeException e) {
            if (e instanceof GitHubApiException g) {
                return new Failure(g.code(), g.permanent());
            }
            return new Failure("UNEXPECTED_" + e.getClass().getSimpleName(), false);
        }
    }
}
