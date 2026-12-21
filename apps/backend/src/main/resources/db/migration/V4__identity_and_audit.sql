-- Users, organization memberships, append-only audit log and server-side sessions.
-- See docs/adr/0007-authentication-and-authorization.md.

CREATE TABLE app_user (
    id                UUID         PRIMARY KEY,
    provider          VARCHAR(32)  NOT NULL,
    -- Immutable provider user ID (GitHub numeric ID). Logins can be renamed and re-registered.
    external_user_id  VARCHAR(64)  NOT NULL,
    login             VARCHAR(100) NOT NULL,
    display_name      VARCHAR(255),
    avatar_url        VARCHAR(512),
    status            VARCHAR(16)  NOT NULL DEFAULT 'ACTIVE',
    created_at        TIMESTAMPTZ  NOT NULL DEFAULT now(),
    last_login_at     TIMESTAMPTZ,
    CONSTRAINT uq_app_user_identity UNIQUE (provider, external_user_id),
    CONSTRAINT ck_app_user_status CHECK (status IN ('ACTIVE', 'DISABLED'))
);
CREATE INDEX ix_app_user_login ON app_user (provider, lower(login));

CREATE TABLE organization_membership (
    organization_id  UUID        NOT NULL REFERENCES organization (id),
    user_id          UUID        NOT NULL REFERENCES app_user (id),
    role             VARCHAR(16) NOT NULL,
    created_at       TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at       TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (organization_id, user_id),
    CONSTRAINT ck_membership_role CHECK (role IN ('VIEWER', 'MEMBER', 'ADMIN'))
);
CREATE INDEX ix_membership_user ON organization_membership (user_id);

CREATE TABLE audit_event (
    id               UUID         PRIMARY KEY,
    -- Null for events not attributable to one organization (sign-in, denied access to a foreign org).
    organization_id  UUID         REFERENCES organization (id),
    actor_type       VARCHAR(16)  NOT NULL,
    actor_id         UUID,
    actor_label      VARCHAR(100) NOT NULL,
    action           VARCHAR(64)  NOT NULL,
    target_type      VARCHAR(32),
    target_id        VARCHAR(100),
    outcome          VARCHAR(16)  NOT NULL,
    details          JSONB        NOT NULL DEFAULT '{}'::jsonb,
    correlation_id   VARCHAR(100),
    created_at       TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT ck_audit_actor CHECK (actor_type IN ('USER', 'DEV', 'SYSTEM')),
    CONSTRAINT ck_audit_outcome CHECK (outcome IN ('SUCCESS', 'DENIED', 'FAILURE'))
);
CREATE INDEX ix_audit_org_time ON audit_event (organization_id, created_at DESC);

-- Append-only: rows can be inserted, never changed or deleted by the application.
CREATE FUNCTION audit_event_immutable() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'audit_event is append-only';
END;
$$;
CREATE TRIGGER tr_audit_event_immutable
    BEFORE UPDATE OR DELETE ON audit_event
    FOR EACH ROW EXECUTE FUNCTION audit_event_immutable();

-- Spring Session JDBC (schema-postgresql.sql of spring-session-jdbc 3.5), managed by Flyway.
CREATE TABLE spring_session (
    primary_id             CHAR(36)     NOT NULL,
    session_id             CHAR(36)     NOT NULL,
    creation_time          BIGINT       NOT NULL,
    last_access_time       BIGINT       NOT NULL,
    max_inactive_interval  INT          NOT NULL,
    expiry_time            BIGINT       NOT NULL,
    principal_name         VARCHAR(100),
    CONSTRAINT spring_session_pk PRIMARY KEY (primary_id)
);
CREATE UNIQUE INDEX spring_session_ix1 ON spring_session (session_id);
CREATE INDEX spring_session_ix2 ON spring_session (expiry_time);
CREATE INDEX spring_session_ix3 ON spring_session (principal_name);

CREATE TABLE spring_session_attributes (
    session_primary_id  CHAR(36)     NOT NULL,
    attribute_name      VARCHAR(200) NOT NULL,
    attribute_bytes     BYTEA        NOT NULL,
    CONSTRAINT spring_session_attributes_pk PRIMARY KEY (session_primary_id, attribute_name),
    CONSTRAINT spring_session_attributes_fk FOREIGN KEY (session_primary_id)
        REFERENCES spring_session (primary_id) ON DELETE CASCADE
);
