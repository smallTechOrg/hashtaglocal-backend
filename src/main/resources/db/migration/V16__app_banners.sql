-- In-app banners: short messages Ops shows at the top of the mobile app's main tabs ("update to
-- the new version", "feature coming soon", "server trouble", "maintenance tonight").
-- Safe to re-run; Hibernate (ddl-auto: update) creates the same table where Flyway is off.
-- Flyway runs before Hibernate, so the table is created here too, with its check constraints.

CREATE TABLE IF NOT EXISTS app_banners (
    id                  BIGSERIAL    PRIMARY KEY,
    kind                VARCHAR(20)  NOT NULL,
    title               VARCHAR(80)  NOT NULL,
    message             VARCHAR(300) NOT NULL,
    -- Whether the banner shows an Update button (it opens the store page), and its text
    -- (empty = "Update now").
    show_update_button  BOOLEAN      NOT NULL DEFAULT false,
    button_label        VARCHAR(30),
    dismissible         BOOLEAN      NOT NULL DEFAULT true,
    min_version         VARCHAR(50),
    max_version         VARCHAR(50),
    platform            VARCHAR(20)  NOT NULL DEFAULT 'ALL',
    starts_at           TIMESTAMP(6) WITH TIME ZONE,
    ends_at             TIMESTAMP(6) WITH TIME ZONE,
    -- Only one banner can be active at a time (see the unique index below). The app shows the
    -- active banner while now is between starts_at and ends_at.
    is_active           BOOLEAN      NOT NULL DEFAULT false,
    -- Waiting for starts_at while another banner stays active; it takes over at that time.
    is_scheduled        BOOLEAN      NOT NULL DEFAULT false,
    created_by          BIGINT,
    created_at          TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at          TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP
);

ALTER TABLE app_banners DROP CONSTRAINT IF EXISTS app_banners_kind_check;
ALTER TABLE app_banners ADD CONSTRAINT app_banners_kind_check
    CHECK (kind IN ('UPDATE', 'INFO', 'WARNING', 'ALERT'));

ALTER TABLE app_banners DROP CONSTRAINT IF EXISTS app_banners_platform_check;
ALTER TABLE app_banners ADD CONSTRAINT app_banners_platform_check
    CHECK (platform IN ('ALL', 'ANDROID', 'IOS'));

-- At most one row can have is_active = true, even when two admins turn banners on at once.
CREATE UNIQUE INDEX IF NOT EXISTS uq_app_banners_one_active ON app_banners (is_active)
    WHERE is_active;

-- At most one banner can be waiting for its start time.
CREATE UNIQUE INDEX IF NOT EXISTS uq_app_banners_one_scheduled ON app_banners (is_scheduled)
    WHERE is_scheduled;
