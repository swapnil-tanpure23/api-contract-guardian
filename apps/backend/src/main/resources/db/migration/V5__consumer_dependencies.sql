-- Consumer registry and API dependencies. See docs/adr/0008-consumer-impact-analysis.md.

CREATE TABLE consumer (
    id                  UUID          PRIMARY KEY,
    organization_id     UUID          NOT NULL REFERENCES organization (id),
    name                VARCHAR(200)  NOT NULL,
    service_identifier  VARCHAR(200)  NOT NULL,
    -- The consumer's own repository, if registered: used to follow transitive impact.
    repository_id       UUID          REFERENCES code_repository (id),
    description         VARCHAR(2000),
    metadata            JSONB         NOT NULL DEFAULT '{}'::jsonb,
    created_at          TIMESTAMPTZ   NOT NULL DEFAULT now(),
    updated_at          TIMESTAMPTZ   NOT NULL DEFAULT now(),
    CONSTRAINT uq_consumer_service UNIQUE (organization_id, service_identifier)
);
CREATE INDEX ix_consumer_repository ON consumer (organization_id, repository_id);

-- A consumer's own copy of a provider API, imported as evidence. The document itself is not kept.
CREATE TABLE consumer_spec_import (
    id                         UUID          PRIMARY KEY,
    organization_id            UUID          NOT NULL REFERENCES organization (id),
    consumer_id                UUID          NOT NULL REFERENCES consumer (id) ON DELETE CASCADE,
    provider_specification_id  UUID          NOT NULL REFERENCES api_specification (id),
    content_sha256             CHAR(64)      NOT NULL,
    revision                   VARCHAR(200),
    operation_count            INT           NOT NULL,
    unmatched_operations       JSONB         NOT NULL DEFAULT '[]'::jsonb,
    imported_at                TIMESTAMPTZ   NOT NULL DEFAULT now()
);
CREATE INDEX ix_spec_import_consumer ON consumer_spec_import (consumer_id, provider_specification_id, imported_at DESC);

CREATE TABLE api_dependency (
    id                         UUID          PRIMARY KEY,
    organization_id            UUID          NOT NULL REFERENCES organization (id),
    consumer_id                UUID          NOT NULL REFERENCES consumer (id) ON DELETE CASCADE,
    provider_specification_id  UUID          NOT NULL REFERENCES api_specification (id),
    scope                      VARCHAR(16)   NOT NULL,
    -- Normalized operation identity ("GET /payments/{p0}") and the display form it was registered with.
    operation_key              VARCHAR(600),
    operation_display          VARCHAR(600),
    -- Response field locations in the diff engine's syntax; empty = the whole operation.
    fields                     JSONB         NOT NULL DEFAULT '[]'::jsonb,
    open_fields                JSONB         NOT NULL DEFAULT '[]'::jsonb,
    schema_pointer             VARCHAR(1000),
    verification_status        VARCHAR(16)   NOT NULL,
    evidence_source            VARCHAR(16)   NOT NULL,
    evidence_reference         VARCHAR(1000) NOT NULL,
    spec_import_id             UUID          REFERENCES consumer_spec_import (id) ON DELETE CASCADE,
    last_observed_at           TIMESTAMPTZ   NOT NULL DEFAULT now(),
    last_observed_revision     VARCHAR(200),
    created_by                 VARCHAR(100)  NOT NULL,
    created_at                 TIMESTAMPTZ   NOT NULL DEFAULT now(),
    CONSTRAINT ck_dependency_scope CHECK (scope IN ('API', 'OPERATION', 'SCHEMA')),
    CONSTRAINT ck_dependency_scope_fields CHECK (
        (scope = 'API' AND operation_key IS NULL AND schema_pointer IS NULL)
        OR (scope = 'OPERATION' AND operation_key IS NOT NULL AND schema_pointer IS NULL)
        OR (scope = 'SCHEMA' AND schema_pointer IS NOT NULL AND operation_key IS NULL)),
    CONSTRAINT ck_dependency_verification CHECK (verification_status IN ('CONFIRMED', 'INFERRED')),
    CONSTRAINT ck_dependency_source CHECK (evidence_source IN ('MANUAL', 'CONSUMER_SPEC')),
    -- Imported dependencies are inferred and belong to their import; manual ones are confirmed.
    CONSTRAINT ck_dependency_provenance CHECK (
        (evidence_source = 'MANUAL' AND verification_status = 'CONFIRMED' AND spec_import_id IS NULL)
        OR (evidence_source = 'CONSUMER_SPEC' AND verification_status = 'INFERRED' AND spec_import_id IS NOT NULL))
);
CREATE INDEX ix_dependency_provider ON api_dependency (organization_id, provider_specification_id);
CREATE INDEX ix_dependency_consumer ON api_dependency (consumer_id);
CREATE UNIQUE INDEX uq_dependency_manual ON api_dependency (
    consumer_id, provider_specification_id, scope, COALESCE(operation_key, ''), COALESCE(schema_pointer, ''))
    WHERE evidence_source = 'MANUAL';
