package com.example.apiguardian.integration.github.api;

import com.example.apiguardian.integration.github.application.GitHubProperties;
import com.example.apiguardian.integration.github.application.WebhookIntakeService;
import com.example.apiguardian.shared.error.ApiExceptionHandler;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.io.InputStream;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * GitHub webhook receiver. Not tenant-scoped by header: the HMAC signature authenticates GitHub
 * and the tenant is derived later from the registered repository. Responds 202 after persisting.
 */
@RestController
@RequestMapping("/api/v1/webhooks/github")
public class GitHubWebhookController {

    static class PayloadTooLargeException extends RuntimeException {
    }

    private final WebhookIntakeService intake;
    private final GitHubProperties properties;

    public GitHubWebhookController(WebhookIntakeService intake, GitHubProperties properties) {
        this.intake = intake;
        this.properties = properties;
    }

    @PostMapping
    public ResponseEntity<Map<String, String>> receive(
            @RequestHeader(value = "X-GitHub-Delivery", required = false) String deliveryId,
            @RequestHeader(value = "X-GitHub-Event", required = false) String event,
            @RequestHeader(value = "X-Hub-Signature-256", required = false) String signature,
            HttpServletRequest request) throws IOException {
        byte[] body = readBounded(request, properties.maxWebhookBytes());
        WebhookIntakeService.Result result = intake.receive(deliveryId, event, signature, body);
        return ResponseEntity.accepted().body(Map.of("result", result.name()));
    }

    private static byte[] readBounded(HttpServletRequest request, int max) throws IOException {
        if (request.getContentLengthLong() > max) {
            throw new PayloadTooLargeException();
        }
        try (InputStream in = request.getInputStream()) {
            byte[] body = in.readNBytes(max + 1);
            if (body.length > max) {
                throw new PayloadTooLargeException();
            }
            return body;
        }
    }

    @ExceptionHandler(WebhookIntakeService.WebhookSignatureException.class)
    ProblemDetail badSignature() {
        return ApiExceptionHandler.problem(HttpStatus.UNAUTHORIZED, "WEBHOOK_SIGNATURE_INVALID",
                "Webhook signature verification failed");
    }

    @ExceptionHandler(WebhookIntakeService.InvalidWebhookException.class)
    ProblemDetail invalid(WebhookIntakeService.InvalidWebhookException e) {
        return ApiExceptionHandler.problem(HttpStatus.BAD_REQUEST, e.code(), e.getMessage());
    }

    @ExceptionHandler(WebhookIntakeService.WebhooksDisabledException.class)
    ProblemDetail disabled(WebhookIntakeService.WebhooksDisabledException e) {
        return ApiExceptionHandler.problem(HttpStatus.SERVICE_UNAVAILABLE, "WEBHOOKS_DISABLED", e.getMessage());
    }

    @ExceptionHandler(PayloadTooLargeException.class)
    ProblemDetail tooLarge() {
        return ApiExceptionHandler.problem(HttpStatus.PAYLOAD_TOO_LARGE, "WEBHOOK_TOO_LARGE", "Webhook payload is too large");
    }
}
