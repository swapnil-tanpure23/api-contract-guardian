package com.example.apiguardian.agent.application;

import com.example.apiguardian.agent.domain.WorkflowType;
import com.example.apiguardian.agent.infrastructure.ApprovalStore;
import com.example.apiguardian.agent.infrastructure.ApprovalStore.Approval;
import com.example.apiguardian.agent.infrastructure.ToolExecutionStore;
import com.example.apiguardian.agent.infrastructure.WorkflowRunStore;
import com.example.apiguardian.analysis.infrastructure.AnalysisEntity;
import com.example.apiguardian.analysis.infrastructure.AnalysisJpaRepository;
import com.example.apiguardian.audit.application.AuditLog;
import com.example.apiguardian.identity.application.CurrentActor;
import com.example.apiguardian.shared.error.ConflictException;
import com.example.apiguardian.shared.error.NotFoundException;
import com.example.apiguardian.shared.tenant.TenantId;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** User-facing workflow operations: start, inspect, cancel, and decide approvals (ADR 0010). */
@Service
public class WorkflowService {

    private final WorkflowRunStore runs;
    private final ApprovalStore approvals;
    private final ToolExecutionStore executions;
    private final AnalysisJpaRepository analyses;
    private final AuditLog audit;
    private final AgentProperties properties;

    public WorkflowService(WorkflowRunStore runs, ApprovalStore approvals, ToolExecutionStore executions,
                           AnalysisJpaRepository analyses, AuditLog audit, AgentProperties properties) {
        this.runs = runs;
        this.approvals = approvals;
        this.executions = executions;
        this.analyses = analyses;
        this.audit = audit;
        this.properties = properties;
    }

    public boolean enabled() {
        return properties.enabled();
    }

    public record Started(WorkflowRunStore.Run run, boolean created) {
    }

    /** Starts a workflow, or returns the run already active for this analysis and type. */
    public Started start(TenantId tenant, UUID analysisId, WorkflowType type, boolean publishComment) {
        if (!properties.enabled()) {
            throw new ConflictException("WORKFLOWS_DISABLED", "Agent workflows are not enabled on this deployment");
        }
        AnalysisEntity analysis = analyses.findByIdAndOrganizationId(analysisId, tenant.value())
                .orElseThrow(() -> new NotFoundException("Analysis", analysisId));
        if (analysis.getStatus() != AnalysisEntity.Status.COMPLETED) {
            throw new ConflictException("ANALYSIS_NOT_COMPLETED", "Workflows run on completed analyses only");
        }
        if (publishComment && analysis.getPullRequestNumber() == null) {
            throw new ConflictException("NO_PULL_REQUEST", "This analysis is not attached to a pull request");
        }
        var active = runs.active(tenant.value(), analysisId, type.name());
        if (active.isPresent()) {
            return new Started(active.get(), false);
        }
        UUID id = UUID.randomUUID();
        try {
            runs.insert(id, tenant.value(), analysisId, type.name(), publishComment, CurrentActor.get().label());
        } catch (DuplicateKeyException e) {
            return new Started(runs.active(tenant.value(), analysisId, type.name()).orElseThrow(), false);
        }
        audit.record(tenant.value(), CurrentActor.get(), "workflow.started", "workflow_run", id,
                AuditLog.Outcome.SUCCESS, Map.of("workflowType", type.name(), "analysisId", analysisId.toString(),
                        "publishComment", publishComment));
        return new Started(runs.find(tenant.value(), id).orElseThrow(), true);
    }

    public List<WorkflowRunStore.Run> forAnalysis(TenantId tenant, UUID analysisId) {
        analyses.findByIdAndOrganizationId(analysisId, tenant.value())
                .orElseThrow(() -> new NotFoundException("Analysis", analysisId));
        return runs.forAnalysis(tenant.value(), analysisId);
    }

    public WorkflowRunStore.Run get(TenantId tenant, UUID runId) {
        return runs.find(tenant.value(), runId).orElseThrow(() -> new NotFoundException("WorkflowRun", runId));
    }

    public List<ToolExecutionStore.Execution> toolCalls(TenantId tenant, UUID runId) {
        get(tenant, runId);
        return executions.forRun(tenant.value(), runId);
    }

    public List<Approval> approvalsForRun(TenantId tenant, UUID runId) {
        get(tenant, runId);
        return approvals.forRun(runId, "POST_PR_COMMENT").stream().toList();
    }

    @Transactional
    public WorkflowRunStore.Run cancel(TenantId tenant, UUID runId) {
        get(tenant, runId);
        if (!runs.cancel(tenant.value(), runId)) {
            throw new ConflictException("WORKFLOW_NOT_ACTIVE", "The run has already finished");
        }
        approvals.expireForRun(runId);
        audit.record(tenant.value(), CurrentActor.get(), "workflow.cancelled", "workflow_run", runId,
                AuditLog.Outcome.SUCCESS, Map.of());
        return get(tenant, runId);
    }

    public List<Approval> approvals(TenantId tenant, String status) {
        if (status != null && !List.of("PENDING", "APPROVED", "REJECTED", "EXECUTING", "EXECUTED", "EXPIRED")
                .contains(status)) {
            throw new IllegalArgumentException("Unknown approval status");
        }
        return approvals.list(tenant.value(), status);
    }

    public Approval approval(TenantId tenant, UUID id) {
        return approvals.find(tenant.value(), id).orElseThrow(() -> new NotFoundException("Approval", id));
    }

    /**
     * Records a human decision and resumes the waiting run. {@code expectedPayloadSha256} must match:
     * the reviewer approves the exact content they saw, never content changed after they loaded it.
     */
    @Transactional
    public Approval decide(TenantId tenant, UUID id, boolean approve, String expectedPayloadSha256, String note) {
        Approval approval = approval(tenant, id);
        if (!approval.payloadSha256().equals(expectedPayloadSha256)) {
            throw new ConflictException("PAYLOAD_CHANGED", "The content differs from what was reviewed");
        }
        if (!approvals.decide(tenant.value(), id, approve, CurrentActor.get().label(), note)) {
            throw new ConflictException("APPROVAL_DECIDED", "This request has already been decided");
        }
        audit.record(tenant.value(), CurrentActor.get(), approve ? "approval.approved" : "approval.rejected",
                "approval_request", id, AuditLog.Outcome.SUCCESS,
                Map.of("action", approval.action(), "workflowRunId", approval.workflowRunId().toString(),
                        "payloadSha256", approval.payloadSha256()));
        runs.resume(approval.workflowRunId());
        return approval(tenant, id);
    }
}
