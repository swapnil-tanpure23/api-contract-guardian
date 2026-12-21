-- Knowledge index, retrieval and grounded AI explanations. See docs/adr/0009-rag-and-grounded-explanations.md.

-- Governance policies, migration guides, architecture notes (Markdown), organization-wide or per repository.
CREATE TABLE knowledge_document (
    id               UUID          PRIMARY KEY,
    organization_id  UUID          NOT NULL REFERENCES organization (id),
    repository_id    UUID          REFERENCES code_repository (id) ON DELETE CASCADE,
    kind             VARCHAR(32)   NOT NULL,
    title            VARCHAR(300)  NOT NULL,
    content          TEXT          NOT NULL,
    content_sha256   CHAR(64)      NOT NULL,
    created_by       VARCHAR(100)  NOT NULL,
    created_at       TIMESTAMPTZ   NOT NULL DEFAULT now(),
    CONSTRAINT ck_knowledge_document_kind CHECK (kind IN ('POLICY', 'MIGRATION_GUIDE', 'ARCHITECTURE')),
    CONSTRAINT ck_knowledge_document_size CHECK (length(content) <= 200000)
);
CREATE INDEX ix_knowledge_document_org ON knowledge_document (organization_id, created_at DESC);

CREATE TABLE knowledge_chunk (
    id                 UUID          PRIMARY KEY,
    organization_id    UUID          NOT NULL REFERENCES organization (id),
    source_type        VARCHAR(16)   NOT NULL,
    snapshot_id        UUID          REFERENCES specification_snapshot (id) ON DELETE CASCADE,
    document_id        UUID          REFERENCES knowledge_document (id) ON DELETE CASCADE,
    repository_id      UUID,
    specification_id   UUID,
    commit_sha         VARCHAR(64),
    openapi_version    VARCHAR(16),
    source_path        VARCHAR(512),
    kind               VARCHAR(16)   NOT NULL,
    chunk_key          VARCHAR(1200) NOT NULL,
    pointer            VARCHAR(1000),
    http_method        VARCHAR(8),
    operation_path     VARCHAR(600),
    operation_key      VARCHAR(620),
    operation_id       VARCHAR(300),
    schema_name        VARCHAR(300),
    section            VARCHAR(600),
    line               INT,
    text               TEXT          NOT NULL,
    content_sha256     CHAR(64)      NOT NULL,
    index_version      VARCHAR(16)   NOT NULL,
    embedding_model    VARCHAR(100)  NOT NULL,
    embedding          REAL[]        NOT NULL,
    search_text        TEXT          NOT NULL,
    search             TSVECTOR      GENERATED ALWAYS AS (to_tsvector('simple', search_text)) STORED,
    created_at         TIMESTAMPTZ   NOT NULL DEFAULT now(),
    CONSTRAINT ck_chunk_source CHECK (
        (source_type = 'SNAPSHOT' AND snapshot_id IS NOT NULL AND document_id IS NULL)
        OR (source_type = 'DOCUMENT' AND document_id IS NOT NULL AND snapshot_id IS NULL)),
    CONSTRAINT ck_chunk_kind CHECK (kind IN ('OPERATION', 'SCHEMA', 'DOCUMENT'))
);
CREATE UNIQUE INDEX uq_chunk_snapshot ON knowledge_chunk (snapshot_id, index_version, embedding_model, chunk_key)
    WHERE snapshot_id IS NOT NULL;
CREATE UNIQUE INDEX uq_chunk_document ON knowledge_chunk (document_id, index_version, embedding_model, chunk_key)
    WHERE document_id IS NOT NULL;
CREATE INDEX ix_chunk_org_docs ON knowledge_chunk (organization_id, source_type, repository_id);
-- Incremental indexing: an identical chunk already embedded with the same model is reused.
CREATE INDEX ix_chunk_reuse ON knowledge_chunk (organization_id, embedding_model, content_sha256);
CREATE INDEX ix_chunk_search ON knowledge_chunk USING gin (search);

-- A snapshot indexed with a given index version and model (also when it yielded no chunks).
CREATE TABLE knowledge_index_state (
    snapshot_id      UUID          NOT NULL REFERENCES specification_snapshot (id) ON DELETE CASCADE,
    organization_id  UUID          NOT NULL REFERENCES organization (id),
    index_version    VARCHAR(16)   NOT NULL,
    embedding_model  VARCHAR(100)  NOT NULL,
    chunk_count      INT           NOT NULL,
    reused_vectors   INT           NOT NULL,
    indexed_at       TIMESTAMPTZ   NOT NULL DEFAULT now(),
    PRIMARY KEY (snapshot_id, index_version, embedding_model)
);

-- AI stage of an analysis. It never changes the analysis status, counts or findings.
ALTER TABLE analysis
    ADD COLUMN ai_attempts         INT          NOT NULL DEFAULT 0,
    ADD COLUMN ai_next_attempt_at  TIMESTAMPTZ,
    ADD COLUMN ai_lease_expires_at TIMESTAMPTZ,
    ADD COLUMN ai_error_code       VARCHAR(64),
    ADD COLUMN ai_error_message    VARCHAR(1000),
    ADD COLUMN ai_provider         VARCHAR(64),
    ADD COLUMN ai_model            VARCHAR(100),
    ADD COLUMN ai_prompt_version   VARCHAR(64),
    ADD COLUMN ai_completed_at     TIMESTAMPTZ,
    ADD CONSTRAINT ck_analysis_ai_status
        CHECK (ai_status IN ('NOT_REQUESTED', 'PENDING', 'RUNNING', 'COMPLETED', 'FALLBACK', 'FAILED'));
CREATE INDEX ix_analysis_ai_queue ON analysis (ai_status, ai_next_attempt_at) WHERE ai_status IN ('PENDING', 'RUNNING');

CREATE TABLE finding_explanation (
    id               UUID          PRIMARY KEY,
    organization_id  UUID          NOT NULL REFERENCES organization (id),
    analysis_id      UUID          NOT NULL REFERENCES analysis (id) ON DELETE CASCADE,
    finding_id       UUID          NOT NULL REFERENCES contract_finding (id) ON DELETE CASCADE,
    root_cause_key   TEXT,
    summary          VARCHAR(800)  NOT NULL,
    consumer_impact  VARCHAR(1500) NOT NULL,
    suggested_tests  JSONB         NOT NULL DEFAULT '[]'::jsonb,
    evidence_status  VARCHAR(16)   NOT NULL,
    citations        JSONB         NOT NULL DEFAULT '[]'::jsonb,
    generated_by     VARCHAR(16)   NOT NULL,
    created_at       TIMESTAMPTZ   NOT NULL DEFAULT now(),
    CONSTRAINT uq_explanation_finding UNIQUE (finding_id),
    CONSTRAINT ck_explanation_evidence CHECK (evidence_status IN ('GROUNDED', 'INSUFFICIENT')),
    CONSTRAINT ck_explanation_generated_by CHECK (generated_by IN ('MODEL', 'TEMPLATE'))
);
CREATE INDEX ix_explanation_analysis ON finding_explanation (analysis_id);
