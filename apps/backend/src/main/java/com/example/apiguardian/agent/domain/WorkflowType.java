package com.example.apiguardian.agent.domain;

import java.util.Set;

/**
 * Workflow types and the tools each may call (ADR 0010). The allowlist is enforced by the tool
 * gateway, never by the agent: a tool not listed here is denied and the denial recorded.
 */
public enum WorkflowType {

    CONTRACT_REVIEW(Set.of(
            ToolName.GET_ANALYSIS, ToolName.GET_FINDINGS, ToolName.GET_CONSUMER_IMPACT, ToolName.GET_EXPLANATIONS,
            ToolName.GET_EXPLANATION_CONTEXT, ToolName.EXPLAIN_RULE, ToolName.VALIDATE_OPENAPI,
            ToolName.SEARCH_DOCUMENTATION, ToolName.GENERATE_TEST_PLAN, ToolName.GET_PULL_REQUEST,
            ToolName.GET_CHECK_STATUS, ToolName.READ_FILE_AT_COMMIT, ToolName.REQUEST_PR_COMMENT_APPROVAL,
            ToolName.POST_PR_COMMENT));

    private final Set<ToolName> allowedTools;

    WorkflowType(Set<ToolName> allowedTools) {
        this.allowedTools = allowedTools;
    }

    public boolean allows(ToolName tool) {
        return allowedTools.contains(tool);
    }

    public Set<ToolName> allowedTools() {
        return allowedTools;
    }
}
