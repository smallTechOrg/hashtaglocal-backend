-- In-app banners: short messages Ops shows at the top of the mobile app's main tabs ("update to
-- the new version", "feature coming soon", "server trouble", "maintenance tonight"), and what
-- users did with them (seen, closed, button tapped).
-- Safe to re-run; Hibernate (ddl-auto: update) creates the same tables where Flyway is off.
-- Flyway runs before Hibernate, so the tables are created here too, with their check constraints.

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

CREATE TABLE IF NOT EXISTS app_banner_events (
    id         BIGSERIAL    PRIMARY KEY,
    banner_id  BIGINT       NOT NULL,
    user_id    BIGINT,
    event      VARCHAR(20)  NOT NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP
);

ALTER TABLE app_banner_events DROP CONSTRAINT IF EXISTS app_banner_events_event_check;
ALTER TABLE app_banner_events ADD CONSTRAINT app_banner_events_event_check
    CHECK (event IN ('SEEN', 'DISMISSED', 'CLICKED'));

-- A banner's events go with it when a draft is deleted.
ALTER TABLE app_banner_events DROP CONSTRAINT IF EXISTS fk_app_banner_events_banner;
ALTER TABLE app_banner_events ADD CONSTRAINT fk_app_banner_events_banner
    FOREIGN KEY (banner_id) REFERENCES app_banners (id) ON DELETE CASCADE;

CREATE INDEX IF NOT EXISTS idx_app_banner_events_banner ON app_banner_events (banner_id, event);
