-- Generated contract tests and their runs. See docs/adr/0011-contract-tests-and-isolated-runner.md.

-- Where tests may be sent. Registered by an ADMIN; holds no credentials.
CREATE TABLE test_target (
    id                UUID          PRIMARY KEY,
    organization_id   UUID          NOT NULL REFERENCES organization (id),
    repository_id     UUID          NOT NULL REFERENCES code_repository (id) ON DELETE CASCADE,
    name              VARCHAR(100)  NOT NULL,
    base_url          VARCHAR(500)  NOT NULL,
    -- Requests other than GET and HEAD are skipped unless this is true.
    allow_mutations   BOOLEAN       NOT NULL DEFAULT false,
    parameter_values  JSONB         NOT NULL DEFAULT '{}'::jsonb,
    created_by        VARCHAR(100)  NOT NULL,
    created_at        TIMESTAMPTZ   NOT NULL DEFAULT now(),
    CONSTRAINT uq_test_target_name UNIQUE (repository_id, name)
);
CREATE INDEX ix_test_target_org ON test_target (organization_id, repository_id);

-- Immutable: generated deterministically and identified by the hash of its content.
CREATE TABLE test_suite (
    id                UUID          PRIMARY KEY,
    organization_id   UUID          NOT NULL REFERENCES organization (id),
    analysis_id       UUID          NOT NULL REFERENCES analysis (id) ON DELETE CASCADE,
    generator         VARCHAR(64)   NOT NULL,
    content           TEXT          NOT NULL,
    content_sha256    CHAR(64)      NOT NULL,
    test_count        INT           NOT NULL,
    created_by        VARCHAR(100)  NOT NULL,
    created_at        TIMESTAMPTZ   NOT NULL DEFAULT now(),
    CONSTRAINT uq_test_suite_content UNIQUE (analysis_id, content_sha256)
);

CREATE TABLE test_run (
    id                UUID          PRIMARY KEY,
    organization_id   UUID          NOT NULL REFERENCES organization (id),
    analysis_id       UUID          NOT NULL REFERENCES analysis (id) ON DELETE CASCADE,
    test_suite_id     UUID          NOT NULL REFERENCES test_suite (id) ON DELETE CASCADE,
    target_id         UUID          REFERENCES test_target (id) ON DELETE SET NULL,
    -- Copied from the target when the run is requested, so later edits cannot change it.
    target_name       VARCHAR(100)  NOT NULL,
    base_url          VARCHAR(500)  NOT NULL,
    status            VARCHAR(16)   NOT NULL,
    requested_by      VARCHAR(100)  NOT NULL,
    runner_id         VARCHAR(100),
    runner_version    VARCHAR(32),
    isolation         VARCHAR(16),
    -- SHA-256 of the lease; only its holder may report results.
    lease_sha256      CHAR(64),
    lease_expires_at  TIMESTAMPTZ,
    total_tests       INT           NOT NULL,
    passed_tests      INT           NOT NULL DEFAULT 0,
    failed_tests      INT           NOT NULL DEFAULT 0,
    errored_tests     INT           NOT NULL DEFAULT 0,
    skipped_tests     INT           NOT NULL DEFAULT 0,
    duration_ms       BIGINT,
    report_uri        VARCHAR(500),
    error_code        VARCHAR(64),
    created_at        TIMESTAMPTZ   NOT NULL DEFAULT now(),
    started_at        TIMESTAMPTZ,
    completed_at      TIMESTAMPTZ,
    CONSTRAINT ck_test_run_status CHECK (status IN ('QUEUED', 'RUNNING', 'PASSED', 'FAILED', 'ERROR',
                                                    'INCONCLUSIVE', 'CANCELLED')),
    -- A pass needs a runner and at least one passed test, whatever the application code does.
    CONSTRAINT ck_test_run_passed CHECK (status <> 'PASSED' OR (runner_id IS NOT NULL AND passed_tests > 0
                                                                AND failed_tests = 0 AND errored_tests = 0))
);
CREATE INDEX ix_test_run_analysis ON test_run (analysis_id, created_at DESC);
CREATE INDEX ix_test_run_queue ON test_run (created_at) WHERE status IN ('QUEUED', 'RUNNING');
-- One active run per analysis: re-requests return it.
CREATE UNIQUE INDEX uq_test_run_active ON test_run (analysis_id) WHERE status IN ('QUEUED', 'RUNNING');

-- One row per test of the suite. Rows of skipped tests are written when the run is requested.
CREATE TABLE test_case_result (
    test_run_id       UUID          NOT NULL REFERENCES test_run (id) ON DELETE CASCADE,
    test_id           VARCHAR(16)   NOT NULL,
    position          INT           NOT NULL,
    request_line      VARCHAR(2000),
    status            VARCHAR(16)   NOT NULL,
    reason            VARCHAR(32),
    message           VARCHAR(500),
    http_status       INT,
    content_type      VARCHAR(200),
    body_excerpt      VARCHAR(2000),
    assertions        JSONB         NOT NULL DEFAULT '[]'::jsonb,
    duration_ms       BIGINT,
    PRIMARY KEY (test_run_id, test_id),
    CONSTRAINT ck_test_case_status CHECK (status IN ('PASSED', 'FAILED', 'ERROR', 'SKIPPED'))
);
