package com.example.apiguardian.agent.api;

import com.example.apiguardian.agent.application.WorkflowService;
import com.example.apiguardian.agent.domain.WorkflowType;
import com.example.apiguardian.agent.infrastructure.ApprovalStore.Approval;
import com.example.apiguardian.agent.infrastructure.ToolExecutionStore.Execution;
import com.example.apiguardian.agent.infrastructure.WorkflowRunStore.Run;
import com.example.apiguardian.shared.tenant.RequireRole;
import com.example.apiguardian.shared.tenant.Role;
import com.example.apiguardian.shared.tenant.TenantId;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Agent workflow runs and approval requests (ADR 0010). Deciding approvals requires ADMIN. */
@RestController
public class WorkflowController {

    public record StartRequest(@NotNull WorkflowType workflowType, boolean publishComment) {
    }

    public record DecisionRequest(@NotBlank @Pattern(regexp = "[0-9a-f]{64}") String payloadSha256,
                                  @Size(max = 500) String note) {
    }

    /** {@code enabled}: whether this deployment accepts new runs. */
    public record RunList(boolean enabled, List<Run> runs) {
    }

    private final WorkflowService service;

    public WorkflowController(WorkflowService service) {
        this.service = service;
    }

    @PostMapping("/api/v1/analyses/{analysisId}/workflows")
    public ResponseEntity<Run> start(TenantId tenant, @PathVariable UUID analysisId,
                                     @Valid @RequestBody StartRequest body) {
        WorkflowService.Started started = service.start(tenant, analysisId, body.workflowType(), body.publishComment());
        return ResponseEntity.status(started.created() ? HttpStatus.ACCEPTED : HttpStatus.OK).body(started.run());
    }

    @GetMapping("/api/v1/analyses/{analysisId}/workflows")
    public RunList list(TenantId tenant, @PathVariable UUID analysisId) {
        return new RunList(service.enabled(), service.forAnalysis(tenant, analysisId));
    }

    @GetMapping("/api/v1/workflows/{runId}")
    public Run get(TenantId tenant, @PathVariable UUID runId) {
        return service.get(tenant, runId);
    }

    @GetMapping("/api/v1/workflows/{runId}/tool-calls")
    public List<Execution> toolCalls(TenantId tenant, @PathVariable UUID runId) {
        return service.toolCalls(tenant, runId);
    }

    @PostMapping("/api/v1/workflows/{runId}/cancel")
    public Run cancel(TenantId tenant, @PathVariable UUID runId) {
        return service.cancel(tenant, runId);
    }

    @GetMapping("/api/v1/approvals")
    public List<Approval> approvals(TenantId tenant, @RequestParam(required = false) String status) {
        return service.approvals(tenant, status);
    }

    @GetMapping("/api/v1/approvals/{id}")
    public Approval approval(TenantId tenant, @PathVariable UUID id) {
        return service.approval(tenant, id);
    }

    @RequireRole(Role.ADMIN)
    @PostMapping("/api/v1/approvals/{id}/approve")
    public Approval approve(TenantId tenant, @PathVariable UUID id, @Valid @RequestBody DecisionRequest body) {
        return service.decide(tenant, id, true, body.payloadSha256(), body.note());
    }

    @RequireRole(Role.ADMIN)
    @PostMapping("/api/v1/approvals/{id}/reject")
    public Approval reject(TenantId tenant, @PathVariable UUID id, @Valid @RequestBody DecisionRequest body) {
        return service.decide(tenant, id, false, body.payloadSha256(), body.note());
    }
}
