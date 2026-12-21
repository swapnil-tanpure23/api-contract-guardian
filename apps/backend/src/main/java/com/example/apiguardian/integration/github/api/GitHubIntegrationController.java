package com.example.apiguardian.integration.github.api;

import com.example.apiguardian.audit.application.AuditLog;
import com.example.apiguardian.shared.tenant.RequireRole;
import com.example.apiguardian.shared.tenant.Role;
import java.util.Map;
import com.example.apiguardian.integration.github.infrastructure.PullRequestCheckStore;
import com.example.apiguardian.integration.github.infrastructure.WebhookDeliveryStore;
import com.example.apiguardian.shared.error.ConflictException;
import com.example.apiguardian.shared.tenant.TenantId;
import com.example.apiguardian.shared.web.PageResponse;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Tenant-scoped visibility into the GitHub integration: deliveries (including dead letters) and
 * PR checks, plus manual recovery (runbook: docs/runbooks/github-integration.md).
 */
@RestController
@RequestMapping("/api/v1/integrations/github")
public class GitHubIntegrationController {

    private static final int MAX_PAGE_SIZE = 200;

    public record DeliveryResponse(UUID id, String deliveryId, String event, String action, String repository,
                                   Integer pullRequestNumber, String headSha, String status, String outcome,
                                   int attempts, String errorCode, String errorMessage, Instant receivedAt,
                                   Instant processedAt) {
        static DeliveryResponse from(WebhookDeliveryStore.Delivery d) {
            return new DeliveryResponse(d.id(), d.deliveryId(), d.event(), d.action(), d.repositoryFullName(),
                    d.pullRequestNumber(), d.headSha(), d.status().name(), d.outcome(), d.attempts(), d.errorCode(),
                    d.errorMessage(), d.receivedAt(), d.processedAt());
        }
    }

    public record CheckResponse(UUID id, UUID repositoryId, UUID specificationId, UUID analysisId,
                                int pullRequestNumber, String baseSha, String headSha, String outcome,
                                String outcomeDetail, Long checkRunId, String conclusion, String title,
                                String summary, String publication, int attempts, String errorCode,
                                String errorMessage, Instant createdAt, Instant updatedAt) {
        static CheckResponse from(PullRequestCheckStore.Check c) {
            String publication = c.deadLetteredAt() != null ? "DEAD_LETTERED" : c.pending() ? "PENDING" : "PUBLISHED";
            return new CheckResponse(c.id(), c.repositoryId(), c.specificationId(), c.analysisId(),
                    c.pullRequestNumber(), c.baseSha(), c.headSha(), c.outcome(), c.outcomeDetail(), c.checkRunId(),
                    c.conclusion(), c.title(), c.summary(), publication, c.attempts(), c.errorCode(),
                    c.errorMessage(), c.createdAt(), c.updatedAt());
        }
    }

    private final WebhookDeliveryStore deliveries;
    private final PullRequestCheckStore checks;

    private final AuditLog audit;

    public GitHubIntegrationController(WebhookDeliveryStore deliveries, PullRequestCheckStore checks, AuditLog audit) {
        this.deliveries = deliveries;
        this.checks = checks;
        this.audit = audit;
    }

    @GetMapping("/deliveries")
    public PageResponse<DeliveryResponse> deliveries(TenantId tenant,
                                                     @RequestParam(required = false) WebhookDeliveryStore.Status status,
                                                     @RequestParam(defaultValue = "0") int page,
                                                     @RequestParam(defaultValue = "50") int size) {
        int s = pageSize(size);
        List<DeliveryResponse> items = deliveries.listForOrganization(tenant.value(), status, s, offset(page, s))
                .stream().map(DeliveryResponse::from).toList();
        return page(items, page, s, deliveries.countForOrganization(tenant.value(), status));
    }

    @PostMapping("/deliveries/{id}/redeliver")
    @RequireRole(Role.ADMIN)
    public ResponseEntity<Void> redeliver(TenantId tenant, @PathVariable UUID id) {
        if (!deliveries.requeueFailed(tenant.value(), id)) {
            throw new ConflictException("DELIVERY_NOT_FAILED", "Only FAILED deliveries of this organization can be redelivered");
        }
        audit.success(tenant, "webhook.redelivered", "webhook_delivery", id, Map.of());
        return ResponseEntity.accepted().build();
    }

    @GetMapping("/checks")
    public PageResponse<CheckResponse> checks(TenantId tenant,
                                              @RequestParam(required = false) UUID analysisId,
                                              @RequestParam(defaultValue = "false") boolean deadLettered,
                                              @RequestParam(defaultValue = "0") int page,
                                              @RequestParam(defaultValue = "50") int size) {
        int s = pageSize(size);
        List<CheckResponse> items = checks.list(tenant.value(), analysisId, deadLettered, s, offset(page, s))
                .stream().map(CheckResponse::from).toList();
        return page(items, page, s, checks.count(tenant.value(), analysisId, deadLettered));
    }

    @PostMapping("/checks/{id}/republish")
    @RequireRole(Role.ADMIN)
    public ResponseEntity<Void> republish(TenantId tenant, @PathVariable UUID id) {
        if (!checks.republish(tenant.value(), id)) {
            throw new com.example.apiguardian.shared.error.NotFoundException("PullRequestCheck", id);
        }
        audit.success(tenant, "check.republished", "pull_request_check", id, Map.of());
        return ResponseEntity.accepted().build();
    }

    private static int pageSize(int size) {
        if (size < 1 || size > MAX_PAGE_SIZE) {
            throw new IllegalArgumentException("size must be between 1 and " + MAX_PAGE_SIZE);
        }
        return size;
    }

    private static int offset(int page, int size) {
        if (page < 0 || page > 10_000) {
            throw new IllegalArgumentException("page must be between 0 and 10000");
        }
        return page * size;
    }

    private static <T> PageResponse<T> page(List<T> items, int page, int size, long total) {
        return new PageResponse<>(items, page, size, total, (int) ((total + size - 1) / size));
    }
}
