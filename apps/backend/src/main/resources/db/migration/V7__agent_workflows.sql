-- Agent workflows, the tool gateway's execution log and approval requests. See docs/adr/0010-agent-workflows-and-mcp.md.

CREATE TABLE workflow_run (
    id                      UUID          PRIMARY KEY,
    organization_id         UUID          NOT NULL REFERENCES organization (id),
    analysis_id             UUID          NOT NULL REFERENCES analysis (id) ON DELETE CASCADE,
    workflow_type           VARCHAR(32)   NOT NULL,
    status                  VARCHAR(24)   NOT NULL,
    publish_comment         BOOLEAN       NOT NULL DEFAULT false,
    requested_by            VARCHAR(100)  NOT NULL,
    -- SHA-256 of the current capability; the secret itself is never stored.
    capability_sha256       CHAR(64),
    capability_expires_at   TIMESTAMPTZ,
    attempts                INT           NOT NULL DEFAULT 0,
    next_attempt_at         TIMESTAMPTZ   NOT NULL DEFAULT now(),
    lease_expires_at        TIMESTAMPTZ,
    -- LangGraph checkpoints (JSON with base64 blobs), written only through the internal API.
    checkpoint              TEXT,
    checkpoint_version      INT           NOT NULL DEFAULT 0,
    result                  JSONB,
    provider                VARCHAR(64),
    model                   VARCHAR(100),
    prompt_version          VARCHAR(64),
    error_code              VARCHAR(64),
    error_message           VARCHAR(1000),
    created_at              TIMESTAMPTZ   NOT NULL DEFAULT now(),
    started_at              TIMESTAMPTZ,
    completed_at            TIMESTAMPTZ,
    updated_at              TIMESTAMPTZ   NOT NULL DEFAULT now(),
    CONSTRAINT ck_workflow_type CHECK (workflow_type IN ('CONTRACT_REVIEW')),
    CONSTRAINT ck_workflow_status CHECK (status IN ('QUEUED', 'RUNNING', 'AWAITING_APPROVAL', 'COMPLETED',
                                                    'FAILED', 'CANCELLED')),
    CONSTRAINT ck_workflow_checkpoint_size CHECK (checkpoint IS NULL OR length(checkpoint) <= 4194304)
);
CREATE INDEX ix_workflow_queue ON workflow_run (next_attempt_at) WHERE status IN ('QUEUED', 'RUNNING');
CREATE INDEX ix_workflow_analysis ON workflow_run (analysis_id, created_at DESC);
CREATE UNIQUE INDEX uq_workflow_capability ON workflow_run (capability_sha256) WHERE capability_sha256 IS NOT NULL;
-- One active run per analysis and type: re-requests return the active run.
CREATE UNIQUE INDEX uq_workflow_active ON workflow_run (analysis_id, workflow_type)
    WHERE status IN ('QUEUED', 'RUNNING', 'AWAITING_APPROVAL');

CREATE TABLE approval_request (
    id                 UUID          PRIMARY KEY,
    organization_id    UUID          NOT NULL REFERENCES organization (id),
    workflow_run_id    UUID          NOT NULL REFERENCES workflow_run (id) ON DELETE CASCADE,
    analysis_id        UUID          NOT NULL REFERENCES analysis (id) ON DELETE CASCADE,
    action             VARCHAR(48)   NOT NULL,
    -- What the action touches, e.g. {"repository": "acme/pay", "pullRequestNumber": 42}.
    scope              JSONB         NOT NULL,
    -- The exact content that will be used if approved; the executing tool takes no content.
    payload            TEXT          NOT NULL,
    payload_sha256     CHAR(64)      NOT NULL,
    status             VARCHAR(16)   NOT NULL,
    requested_at       TIMESTAMPTZ   NOT NULL DEFAULT now(),
    decided_by         VARCHAR(100),
    decided_at         TIMESTAMPTZ,
    decision_note      VARCHAR(500),
    executed_at        TIMESTAMPTZ,
    execution_result   JSONB,
    CONSTRAINT ck_approval_action CHECK (action IN ('POST_PR_COMMENT')),
    -- EXECUTING: claimed for execution; if it stays there the outcome is in doubt and is never retried blindly.
    CONSTRAINT ck_approval_status CHECK (status IN ('PENDING', 'APPROVED', 'REJECTED', 'EXECUTING', 'EXECUTED', 'EXPIRED')),
    CONSTRAINT ck_approval_payload_size CHECK (length(payload) <= 65000),
    CONSTRAINT uq_approval_run_action UNIQUE (workflow_run_id, action)
);
CREATE INDEX ix_approval_org_status ON approval_request (organization_id, status, requested_at DESC);

CREATE TABLE tool_execution (
    id                UUID          PRIMARY KEY,
    organization_id   UUID          REFERENCES organization (id),
    workflow_run_id   UUID          REFERENCES workflow_run (id),
    tool_name         VARCHAR(64)   NOT NULL,
    server_name       VARCHAR(64)   NOT NULL,
    -- SHA-256 of the canonical JSON arguments; arguments themselves are not stored.
    input_hash        CHAR(64)      NOT NULL,
    status            VARCHAR(16)   NOT NULL,
    duration_ms       INT           NOT NULL,
    approval_status   VARCHAR(16)   NOT NULL DEFAULT 'NOT_REQUIRED',
    approval_id       UUID,
    output_bytes      INT,
    truncated         BOOLEAN       NOT NULL DEFAULT false,
    error_code        VARCHAR(64),
    created_at        TIMESTAMPTZ   NOT NULL DEFAULT now(),
    CONSTRAINT ck_tool_status CHECK (status IN ('SUCCEEDED', 'FAILED', 'DENIED', 'TIMED_OUT')),
    CONSTRAINT ck_tool_approval CHECK (approval_status IN ('NOT_REQUIRED', 'PENDING', 'APPROVED', 'REJECTED',
                                                           'MISSING', 'EXECUTING', 'EXECUTED', 'EXPIRED'))
);
CREATE INDEX ix_tool_execution_run ON tool_execution (workflow_run_id, created_at);
CREATE INDEX ix_tool_execution_org ON tool_execution (organization_id, created_at DESC);

-- Append-only, like audit_event: tool calls are evidence.
CREATE FUNCTION reject_tool_execution_change() RETURNS trigger AS $$
BEGIN
    RAISE EXCEPTION 'tool_execution is append-only';
END;
$$ LANGUAGE plpgsql;
CREATE TRIGGER tool_execution_append_only BEFORE UPDATE OR DELETE ON tool_execution
    FOR EACH ROW EXECUTE FUNCTION reject_tool_execution_change();
