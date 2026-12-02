-- The router0 model every AI feature uses, editable from the Ops Dashboard (AI provider).
-- Append-only: each Save (or "Use server default") adds a row, so the table is also the audit log
-- of who changed the model and when. The newest row is the current setting; model NULL means
-- "use the ROUTER0_MODEL env var". With no rows at all, ROUTER0_MODEL is used.
-- Safe to re-run; Hibernate (ddl-auto: update) creates the same table where Flyway is off.

CREATE TABLE IF NOT EXISTS ai_model_settings (
    id             BIGSERIAL    PRIMARY KEY,
    model          VARCHAR(200),
    previous_model VARCHAR(200),
    changed_by     BIGINT       NOT NULL,
    changed_at     TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP
);
