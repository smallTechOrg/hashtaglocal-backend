-- Complaint channels: where a locality's civic body takes complaints (a WhatsApp number today; an
-- X handle or an email later). The issue page offers "Escalate on WhatsApp" for the issue's
-- #locality. Rows are never deleted: is_active = false switches one off (soft delete).
-- Ops edits them on the Ops Dashboard (Complaint channels).
-- Safe to re-run; Hibernate (ddl-auto: update) creates the same table where Flyway is off.
-- Flyway runs before Hibernate, so the table is created here too, with its constraints.

CREATE TABLE IF NOT EXISTS complaint_channels (
    id           BIGSERIAL    PRIMARY KEY,
    -- The #locality it covers.
    locality_id  BIGINT       NOT NULL REFERENCES localities (id),
    -- The civic body as people know it: 'PMC', 'BMC'.
    authority    VARCHAR(80)  NOT NULL,
    platform     VARCHAR(20)  NOT NULL,
    -- WhatsApp: digits with the country code (919689900002). X: the handle without '@'.
    -- Email: the address.
    address      VARCHAR(255) NOT NULL,
    -- Issue types it takes, as a JSON list (["WASTE", "HYGIENE"]); NULL = every type.
    issue_types  JSONB,
    -- false: switched off; the app doesn't offer it (soft delete).
    is_active    BOOLEAN      NOT NULL DEFAULT true,
    created_at   TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at   TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP
);

ALTER TABLE complaint_channels DROP CONSTRAINT IF EXISTS complaint_channels_platform_check;
ALTER TABLE complaint_channels ADD CONSTRAINT complaint_channels_platform_check
    CHECK (platform IN ('WHATSAPP', 'TWITTER', 'EMAIL'));

CREATE UNIQUE INDEX IF NOT EXISTS uq_complaint_channels_locality_platform_address
    ON complaint_channels (locality_id, platform, address);

-- The WhatsApp numbers checked on 2026-12-28 (sources in the civic portals research sheet).
-- A city whose locality is missing (e.g. on a fresh database) is skipped.
-- Mumbai's garbage line is off until someone confirms it still answers; Bengaluru's pothole line
-- (9480685700) is left out because it was unresponsive. Hyderabad issues often resolve to
-- #secunderabad, which is also GHMC, so the number is on both.
INSERT INTO complaint_channels (locality_id, authority, platform, address, issue_types, is_active)
SELECT l.id, v.authority, 'WHATSAPP', v.address, v.issue_types, v.active
FROM (VALUES
    ('#bengaluru',    'BBMP',                        '919448197197', '["WASTE", "HYGIENE"]'::JSONB, true),
    ('#hyderabad',    'GHMC',                        '918125966586', '["WASTE"]'::JSONB,            true),
    ('#secunderabad', 'GHMC',                        '918125966586', '["WASTE"]'::JSONB,            true),
    ('#mumbai',       'BMC',                         '918999228999', NULL::JSONB,                   true),
    ('#mumbai',       'BMC',                         '918169681697', '["WASTE"]'::JSONB,            false),
    ('#noida',        'Noida Authority',             '919205559204', NULL::JSONB,                   true),
    ('#greaternoida', 'Greater Noida Authority',     '918800203912', NULL::JSONB,                   true),
    ('#patna',        'Patna Municipal Corporation', '919264447449', NULL::JSONB,                   true),
    ('#chennai',      'Greater Chennai Corporation', '919445061913', NULL::JSONB,                   true),
    ('#kolkata',      'KMC',                         '918335999111', NULL::JSONB,                   true),
    ('#ahmedabad',    'AMC',                         '917567855303', NULL::JSONB,                   true),
    ('#pune',         'PMC',                         '919689900002', NULL::JSONB,                   true),
    ('#indore',       'IMC',                         '917440311311', NULL::JSONB,                   true)
) AS v (hashtag, authority, address, issue_types, active)
JOIN localities l ON l.hashtag = v.hashtag
ON CONFLICT (locality_id, platform, address) DO NOTHING;
