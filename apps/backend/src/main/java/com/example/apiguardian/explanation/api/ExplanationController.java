package com.example.apiguardian.explanation.api;

import com.example.apiguardian.audit.application.AuditLog;
import com.example.apiguardian.explanation.application.AiProperties;
import com.example.apiguardian.explanation.infrastructure.ExplanationQueue;
import com.example.apiguardian.explanation.infrastructure.ExplanationStore;
import com.example.apiguardian.shared.error.ConflictException;
import com.example.apiguardian.shared.error.NotFoundException;
import com.example.apiguardian.shared.tenant.TenantId;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Grounded explanations of an analysis's findings (ADR 0009). Advisory: they never change the
 * deterministic result, and {@code aiStatus} reports honestly when they are missing or a fallback.
 */
@RestController
public class ExplanationController {

    public record ExplanationsResponse(String aiStatus, boolean aiEnabled, int attempts, String provider, String model,
                                       String promptVersion, String errorCode, Instant completedAt,
                                       List<ExplanationStore.Row> explanations) {
    }

    private final ExplanationQueue queue;
    private final ExplanationStore store;
    private final AiProperties properties;
    private final AuditLog audit;

    public ExplanationController(ExplanationQueue queue, ExplanationStore store, AiProperties properties,
                                 AuditLog audit) {
        this.queue = queue;
        this.store = store;
        this.properties = properties;
        this.audit = audit;
    }

    @GetMapping("/api/v1/analyses/{analysisId}/explanations")
    public ExplanationsResponse get(TenantId tenant, @PathVariable UUID analysisId) {
        ExplanationQueue.State s = queue.state(tenant.value(), analysisId)
                .orElseThrow(() -> new NotFoundException("Analysis", analysisId));
        return new ExplanationsResponse(s.status(), properties.enabled(), s.attempts(), s.provider(), s.model(),
                s.promptVersion(), s.errorCode(), s.completedAt(), store.forAnalysis(tenant.value(), analysisId));
    }

    /** Re-runs the AI stage (e.g. after adding a policy document). MEMBER, as for any write. */
    @PostMapping("/api/v1/analyses/{analysisId}/explanations")
    public ResponseEntity<Map<String, String>> request(TenantId tenant, @PathVariable UUID analysisId) {
        queue.state(tenant.value(), analysisId).orElseThrow(() -> new NotFoundException("Analysis", analysisId));
        if (!properties.enabled()) {
            throw new ConflictException("AI_DISABLED", "AI explanations are not enabled for this installation");
        }
        if (!queue.request(analysisId)) {
            throw new ConflictException("ANALYSIS_NOT_COMPLETED", "Only completed analyses can be explained");
        }
        audit.success(tenant, "analysis.explanations_requested", "analysis", analysisId, Map.of());
        return ResponseEntity.accepted().body(Map.of("aiStatus", "PENDING"));
    }
}
