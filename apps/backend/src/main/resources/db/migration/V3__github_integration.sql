-- Phase 3: GitHub webhook intake (inbox) and pull-request check publication (outbox).
-- See docs/adr/0006-github-integration-inbox-outbox.md.

-- Every verified webhook delivery, keyed by GitHub's delivery GUID so redeliveries are idempotent.
-- Only the fields needed to process the event are kept (plus a hash of the raw payload): no full
-- payload retention, which limits stored personal data.
CREATE TABLE webhook_delivery (
    id                      UUID PRIMARY KEY,
    provider                TEXT        NOT NULL,
    delivery_id             TEXT        NOT NULL,
    event                   TEXT        NOT NULL,
    action                  TEXT,
    installation_id         TEXT,
    repository_external_id  TEXT,
    repository_full_name    TEXT,
    pull_request_number     INT,
    base_sha                TEXT,
    head_sha                TEXT,
    payload_sha256          TEXT        NOT NULL,
    -- Resolved during processing; NULL when the repository is not registered with any tenant.
    organization_id         UUID REFERENCES organization (id),
    repository_id           UUID REFERENCES code_repository (id),
    status                  TEXT        NOT NULL,
    outcome                 TEXT,
    attempts                INT         NOT NULL DEFAULT 0,
    next_attempt_at         TIMESTAMPTZ NOT NULL DEFAULT now(),
    lease_expires_at        TIMESTAMPTZ,
    error_code              TEXT,
    error_message           TEXT,
    received_at             TIMESTAMPTZ NOT NULL DEFAULT now(),
    processed_at            TIMESTAMPTZ,
    CONSTRAINT ck_webhook_status CHECK (status IN ('RECEIVED', 'PROCESSING', 'PROCESSED', 'IGNORED', 'FAILED')),
    CONSTRAINT uq_webhook_delivery UNIQUE (provider, delivery_id)
);
CREATE INDEX ix_webhook_queue ON webhook_delivery (next_attempt_at) WHERE status IN ('RECEIVED', 'PROCESSING');
CREATE INDEX ix_webhook_org ON webhook_delivery (organization_id, received_at DESC);

-- One GitHub check run per (repository, specification, head commit). Doubles as the outbox:
-- publish_requested_seq is bumped in the same transaction as the analysis state change, and the
-- publisher records the sequence it published. requested > published means "publication pending".
CREATE TABLE pull_request_check (
    id                      UUID PRIMARY KEY,
    organization_id         UUID        NOT NULL REFERENCES organization (id),
    repository_id           UUID        NOT NULL REFERENCES code_repository (id),
    specification_id        UUID        NOT NULL REFERENCES api_specification (id),
    pull_request_number     INT         NOT NULL,
    base_sha                TEXT        NOT NULL,
    head_sha                TEXT        NOT NULL,
    analysis_id             UUID REFERENCES analysis (id),
    outcome                 TEXT        NOT NULL,
    outcome_detail          TEXT,
    check_run_id            BIGINT,
    conclusion              TEXT,
    title                   TEXT,
    summary                 TEXT,
    publish_requested_seq   INT         NOT NULL DEFAULT 1,
    published_seq           INT         NOT NULL DEFAULT 0,
    attempts                INT         NOT NULL DEFAULT 0,
    next_attempt_at         TIMESTAMPTZ NOT NULL DEFAULT now(),
    lease_expires_at        TIMESTAMPTZ,
    error_code              TEXT,
    error_message           TEXT,
    dead_lettered_at        TIMESTAMPTZ,
    created_at              TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at              TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT ck_pr_check_outcome CHECK (outcome IN ('ANALYSIS', 'SPEC_ADDED', 'SPEC_REMOVED', 'SPEC_INVALID', 'BASE_INVALID')),
    CONSTRAINT uq_pr_check UNIQUE (repository_id, specification_id, head_sha)
);
CREATE INDEX ix_pr_check_pending ON pull_request_check (next_attempt_at)
    WHERE publish_requested_seq > published_seq AND dead_lettered_at IS NULL;
CREATE INDEX ix_pr_check_analysis ON pull_request_check (analysis_id);
CREATE INDEX ix_pr_check_org ON pull_request_check (organization_id, created_at DESC);
