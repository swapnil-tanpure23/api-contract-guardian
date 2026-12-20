-- API Contract Guardian: core schema (Phase 0/1/2 slice)
-- All tenant-owned tables carry organization_id so every query can be tenant-scoped.

CREATE TABLE organization (
    id          UUID PRIMARY KEY,
    name        TEXT        NOT NULL,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE code_repository (
    id                      UUID PRIMARY KEY,
    organization_id         UUID        NOT NULL REFERENCES organization (id),
    provider                TEXT        NOT NULL,
    external_repository_id  TEXT,
    owner                   TEXT        NOT NULL,
    name                    TEXT        NOT NULL,
    default_branch          TEXT        NOT NULL,
    installation_id         TEXT,
    status                  TEXT        NOT NULL,
    created_at              TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at              TIMESTAMPTZ NOT NULL DEFAULT now(),
    version                 BIGINT      NOT NULL DEFAULT 0,
    CONSTRAINT uq_repository_name UNIQUE (organization_id, provider, owner, name)
);
CREATE UNIQUE INDEX uq_repository_external_id
    ON code_repository (provider, external_repository_id) WHERE external_repository_id IS NOT NULL;
CREATE INDEX ix_repository_org ON code_repository (organization_id, created_at DESC);

CREATE TABLE api_specification (
    id               UUID PRIMARY KEY,
    organization_id  UUID        NOT NULL REFERENCES organization (id),
    repository_id    UUID        NOT NULL REFERENCES code_repository (id),
    spec_path        TEXT        NOT NULL,
    created_at       TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT uq_specification_path UNIQUE (repository_id, spec_path)
);
CREATE INDEX ix_specification_org ON api_specification (organization_id);

-- Immutable, content-addressed snapshots of a specification document.
-- The document itself lives in the artifact store; only metadata and the reference are here.
CREATE TABLE specification_snapshot (
    id                UUID PRIMARY KEY,
    organization_id   UUID        NOT NULL REFERENCES organization (id),
    specification_id  UUID        NOT NULL REFERENCES api_specification (id),
    commit_sha        TEXT,
    label             TEXT,
    format            TEXT        NOT NULL,
    openapi_version   TEXT        NOT NULL,
    content_hash      TEXT        NOT NULL,
    size_bytes        BIGINT      NOT NULL,
    storage_uri       TEXT        NOT NULL,
    operation_count   INT         NOT NULL,
    created_at        TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT uq_snapshot_content UNIQUE (specification_id, content_hash)
);
CREATE INDEX ix_snapshot_spec ON specification_snapshot (specification_id, created_at DESC);
CREATE INDEX ix_snapshot_commit ON specification_snapshot (commit_sha);

CREATE TABLE analysis (
    id                    UUID PRIMARY KEY,
    organization_id       UUID        NOT NULL REFERENCES organization (id),
    repository_id         UUID        NOT NULL REFERENCES code_repository (id),
    specification_id      UUID        NOT NULL REFERENCES api_specification (id),
    base_snapshot_id      UUID        NOT NULL REFERENCES specification_snapshot (id),
    head_snapshot_id      UUID        NOT NULL REFERENCES specification_snapshot (id),
    pull_request_number   INT,
    base_commit_sha       TEXT,
    head_commit_sha       TEXT,
    status                TEXT        NOT NULL,
    ai_status             TEXT        NOT NULL DEFAULT 'NOT_REQUESTED',
    test_status           TEXT        NOT NULL DEFAULT 'NOT_RUN',
    rule_set_version      TEXT        NOT NULL,
    policy_version        TEXT        NOT NULL,
    idempotency_key       TEXT,
    breaking_count        INT         NOT NULL DEFAULT 0,
    potentially_breaking_count INT    NOT NULL DEFAULT 0,
    non_breaking_count    INT         NOT NULL DEFAULT 0,
    informational_count   INT         NOT NULL DEFAULT 0,
    unknown_count         INT         NOT NULL DEFAULT 0,
    attempts              INT         NOT NULL DEFAULT 0,
    next_attempt_at       TIMESTAMPTZ NOT NULL DEFAULT now(),
    lease_expires_at      TIMESTAMPTZ,
    error_code            TEXT,
    error_message         TEXT,
    created_at            TIMESTAMPTZ NOT NULL DEFAULT now(),
    started_at            TIMESTAMPTZ,
    completed_at          TIMESTAMPTZ,
    version               BIGINT      NOT NULL DEFAULT 0,
    CONSTRAINT ck_analysis_status CHECK (status IN ('QUEUED', 'RUNNING', 'COMPLETED', 'PARTIALLY_COMPLETED', 'FAILED')),
    -- Logical analysis identity (spec §8.3): same inputs + rule/policy version = same analysis.
    CONSTRAINT uq_analysis_identity UNIQUE (specification_id, base_snapshot_id, head_snapshot_id, rule_set_version, policy_version)
);
CREATE UNIQUE INDEX uq_analysis_idempotency ON analysis (organization_id, idempotency_key) WHERE idempotency_key IS NOT NULL;
CREATE INDEX ix_analysis_org_created ON analysis (organization_id, created_at DESC);
CREATE INDEX ix_analysis_repository ON analysis (repository_id, created_at DESC);
CREATE INDEX ix_analysis_head_commit ON analysis (head_commit_sha);
CREATE INDEX ix_analysis_queue ON analysis (status, next_attempt_at) WHERE status IN ('QUEUED', 'RUNNING');

CREATE TABLE contract_finding (
    id                UUID PRIMARY KEY,
    analysis_id       UUID        NOT NULL REFERENCES analysis (id) ON DELETE CASCADE,
    organization_id   UUID        NOT NULL REFERENCES organization (id),
    fingerprint       TEXT        NOT NULL,
    rule_id           TEXT        NOT NULL,
    change_type       TEXT        NOT NULL,
    direction         TEXT        NOT NULL,
    compatibility     TEXT        NOT NULL,
    severity          TEXT        NOT NULL,
    title             TEXT        NOT NULL,
    description       TEXT        NOT NULL,
    operation         TEXT,
    location          TEXT,
    base_pointer      TEXT,
    head_pointer      TEXT,
    base_value        TEXT,
    head_value        TEXT,
    -- Variable evidence (client impact, assumptions, remediation, classification source).
    evidence_json     JSONB       NOT NULL,
    ai_contributed    BOOLEAN     NOT NULL DEFAULT FALSE,
    position          INT         NOT NULL,
    created_at        TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT uq_finding_identity UNIQUE (analysis_id, fingerprint)
);
CREATE INDEX ix_finding_analysis ON contract_finding (analysis_id, position);
CREATE INDEX ix_finding_rule ON contract_finding (organization_id, rule_id);
