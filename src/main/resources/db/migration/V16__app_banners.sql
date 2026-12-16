-- In-app banners: short messages Ops shows at the top of the mobile app's main tabs ("update to
-- the new version", "feature coming soon", "server trouble", "maintenance tonight"), with running
-- counts of what users did with them (seen, closed, button tapped).
-- Safe to re-run; Hibernate (ddl-auto: update) creates the same table where Flyway is off.
-- Flyway runs before Hibernate, so the table is created here too, with its check constraints.

CREATE TABLE IF NOT EXISTS app_banners (
    id                  BIGSERIAL    PRIMARY KEY,
    kind                VARCHAR(20)  NOT NULL,
    title               VARCHAR(80)  NOT NULL,
    message             VARCHAR(300) NOT NULL,
    button_label        VARCHAR(30),
    button_url          VARCHAR(500),
    dismissible         BOOLEAN      NOT NULL DEFAULT true,
    min_version         VARCHAR(50),
    max_version         VARCHAR(50),
    platform            VARCHAR(20)  NOT NULL DEFAULT 'ALL',
    starts_at           TIMESTAMP(6) WITH TIME ZONE,
    ends_at             TIMESTAMP(6) WITH TIME ZONE,
    display_order       INTEGER      NOT NULL DEFAULT 0,
    status              VARCHAR(20)  NOT NULL DEFAULT 'DRAFT',
    created_by_admin_id BIGINT,
    -- Running totals from the app: phones that saw it (the app reports once per phone), closes and
    -- button taps (each one counts).
    seen_count          BIGINT       NOT NULL DEFAULT 0,
    dismissed_count     BIGINT       NOT NULL DEFAULT 0,
    clicked_count       BIGINT       NOT NULL DEFAULT 0,
    created_at          TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at          TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP
);

ALTER TABLE app_banners DROP CONSTRAINT IF EXISTS app_banners_kind_check;
ALTER TABLE app_banners ADD CONSTRAINT app_banners_kind_check
    CHECK (kind IN ('UPDATE', 'INFO', 'WARNING', 'ALERT'));

ALTER TABLE app_banners DROP CONSTRAINT IF EXISTS app_banners_platform_check;
ALTER TABLE app_banners ADD CONSTRAINT app_banners_platform_check
    CHECK (platform IN ('ALL', 'ANDROID', 'IOS'));

ALTER TABLE app_banners DROP CONSTRAINT IF EXISTS app_banners_status_check;
ALTER TABLE app_banners ADD CONSTRAINT app_banners_status_check
    CHECK (status IN ('DRAFT', 'PUBLISHED', 'ENDED'));

-- The app asks for the published banners on every launch.
CREATE INDEX IF NOT EXISTS idx_app_banners_status_starts ON app_banners (status, starts_at);
