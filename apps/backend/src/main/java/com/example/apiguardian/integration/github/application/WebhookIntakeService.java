package com.example.apiguardian.integration.github.application;

import com.example.apiguardian.integration.github.domain.WebhookSignature;
import com.example.apiguardian.integration.github.infrastructure.WebhookDeliveryStore;
import com.example.apiguardian.integration.github.infrastructure.WebhookDeliveryStore.NewDelivery;
import com.example.apiguardian.integration.github.infrastructure.WebhookDeliveryStore.Status;
import com.example.apiguardian.specification.application.SpecificationService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.MeterRegistry;
import java.io.IOException;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Webhook front door: verify, extract the minimum needed, persist, acknowledge. It never calls
 * GitHub, parses specifications or runs analysis (spec §2.5 / §5: acknowledge in under 500 ms).
 */
@Service
public class WebhookIntakeService {

    private static final Logger log = LoggerFactory.getLogger(WebhookIntakeService.class);

    /** Pull request actions that change what would be merged. */
    static final Set<String> ANALYZED_ACTIONS = Set.of("opened", "synchronize", "reopened", "ready_for_review");
    private static final Pattern SHA = Pattern.compile("[0-9a-f]{40}|[0-9a-f]{64}");
    private static final Pattern DELIVERY_ID = Pattern.compile("[A-Za-z0-9-]{1,100}");
    private static final Pattern EVENT = Pattern.compile("[a-z_]{1,50}");

    public enum Result { ACCEPTED, DUPLICATE, IGNORED, REDELIVERED }

    public static class InvalidWebhookException extends RuntimeException {
        private final String code;

        public InvalidWebhookException(String code, String message) {
            super(message);
            this.code = code;
        }

        public String code() {
            return code;
        }
    }

    public static class WebhookSignatureException extends RuntimeException {
        public WebhookSignatureException() {
            super("Webhook signature verification failed");
        }
    }

    public static class WebhooksDisabledException extends RuntimeException {
        public WebhooksDisabledException() {
            super("GitHub webhooks are not configured on this server");
        }
    }

    private final GitHubProperties properties;
    private final WebhookDeliveryStore deliveries;
    private final ObjectMapper json;
    private final MeterRegistry metrics;

    public WebhookIntakeService(GitHubProperties properties, WebhookDeliveryStore deliveries, ObjectMapper json,
                                MeterRegistry metrics) {
        this.properties = properties;
        this.deliveries = deliveries;
        this.json = json;
        this.metrics = metrics;
    }

    public Result receive(String deliveryId, String event, String signature, byte[] body) {
        if (!properties.webhooksEnabled()) {
            throw new WebhooksDisabledException();
        }
        // Authenticate before looking at anything else in the request.
        if (!WebhookSignature.isValid(properties.webhookSecret(), body, signature)) {
            metrics.counter("guardian.webhook.rejected", "reason", "signature").increment();
            log.warn("webhook rejected: invalid signature deliveryId={}", sanitize(deliveryId));
            throw new WebhookSignatureException();
        }
        if (deliveryId == null || !DELIVERY_ID.matcher(deliveryId).matches()) {
            throw new InvalidWebhookException("WEBHOOK_INVALID_DELIVERY_ID", "Missing or invalid X-GitHub-Delivery header");
        }
        if (event == null || !EVENT.matcher(event).matches()) {
            throw new InvalidWebhookException("WEBHOOK_INVALID_EVENT", "Missing or invalid X-GitHub-Event header");
        }
        JsonNode payload;
        try {
            payload = json.readTree(body);
        } catch (IOException e) {
            throw new InvalidWebhookException("WEBHOOK_INVALID_JSON", "Payload is not valid JSON");
        }
        if (payload == null || !payload.isObject()) {
            throw new InvalidWebhookException("WEBHOOK_INVALID_JSON", "Payload is not a JSON object");
        }

        NewDelivery delivery = classify(deliveryId, event, payload, SpecificationService.sha256(body));
        Optional<WebhookDeliveryStore.StoreResult> stored = deliveries.store(delivery);
        Result result = stored.isEmpty() ? Result.DUPLICATE
                : !stored.get().inserted() ? Result.REDELIVERED
                : delivery.status() == Status.RECEIVED ? Result.ACCEPTED : Result.IGNORED;
        metrics.counter("guardian.webhook.received", "event", event, "result", result.name()).increment();
        log.info("webhook {} deliveryId={} event={} action={} repository={}", result, deliveryId, event,
                delivery.action(), delivery.repositoryFullName());
        return result;
    }

    private NewDelivery classify(String deliveryId, String event, JsonNode p, String payloadHash) {
        String action = text(p, "action");
        String installationId = id(p.path("installation").path("id"));
        String repositoryId = id(p.path("repository").path("id"));
        String repositoryName = text(p.path("repository"), "full_name");

        return switch (event) {
            case "ping" -> new NewDelivery(deliveryId, event, null, installationId, repositoryId, repositoryName,
                    null, null, null, payloadHash, Status.PROCESSED, "PING");
            case "pull_request" -> pullRequest(deliveryId, event, action, installationId, repositoryId, repositoryName,
                    p.path("pull_request"), payloadHash);
            case "installation" -> "deleted".equals(action) || "suspend".equals(action)
                    ? new NewDelivery(deliveryId, event, action, installationId, null, null, null, null, null,
                            payloadHash, Status.RECEIVED, null)
                    : ignored(deliveryId, event, action, installationId, payloadHash, "ACTION_NOT_HANDLED");
            default -> ignored(deliveryId, event, action, installationId, payloadHash, "EVENT_NOT_HANDLED");
        };
    }

    private NewDelivery pullRequest(String deliveryId, String event, String action, String installationId,
                                    String repositoryId, String repositoryName, JsonNode pr, String payloadHash) {
        if (!ANALYZED_ACTIONS.contains(action)) {
            return ignored(deliveryId, event, action, installationId, payloadHash, "ACTION_NOT_HANDLED");
        }
        int number = pr.path("number").asInt(0);
        String baseSha = text(pr.path("base"), "sha");
        String headSha = text(pr.path("head"), "sha");
        if (number <= 0 || repositoryId == null || baseSha == null || headSha == null
                || !SHA.matcher(baseSha).matches() || !SHA.matcher(headSha).matches()) {
            throw new InvalidWebhookException("WEBHOOK_INVALID_PAYLOAD",
                    "pull_request payload is missing repository, number or commit SHAs");
        }
        return new NewDelivery(deliveryId, event, action, installationId, repositoryId, repositoryName, number,
                baseSha, headSha, payloadHash, Status.RECEIVED, null);
    }

    private static NewDelivery ignored(String deliveryId, String event, String action, String installationId,
                                       String payloadHash, String outcome) {
        return new NewDelivery(deliveryId, event, action, installationId, null, null, null, null, null, payloadHash,
                Status.IGNORED, outcome);
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.path(field);
        return value.isTextual() && value.asText().length() <= 300 ? value.asText() : null;
    }

    private static String id(JsonNode node) {
        return node.isIntegralNumber() && node.asLong() > 0 ? Long.toString(node.asLong()) : null;
    }

    private static String sanitize(String value) {
        return value == null ? null : value.replaceAll("[^A-Za-z0-9-]", "?").substring(0, Math.min(value.length(), 100));
    }
}
