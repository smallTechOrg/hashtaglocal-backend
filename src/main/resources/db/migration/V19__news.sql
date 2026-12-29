-- News: the few things happening in a place that change what residents do. See NEWS_DESIGN.md.
-- A channel is a hashtag we collect news for; its searches run once a day through router0. Every page
-- read becomes one news_stories row, also the ones the filter dropped, so no page is read twice and
-- Ops can see what was left out.
-- Safe to re-run; Hibernate (ddl-auto: update) creates the same tables where Flyway is off.
-- V18 is taken by an open pull request (#183); out-of-order migrations are on, so either can go first.

CREATE TABLE IF NOT EXISTS news_channels (
    id             BIGSERIAL    PRIMARY KEY,
    -- With the '#', lower case, like localities.hashtag.
    hashtag        VARCHAR(100) NOT NULL,
    -- ISO country code sent with every search.
    country        VARCHAR(2)   NOT NULL DEFAULT 'IN',
    -- What belongs in this channel, in plain words; part of the filter's instructions.
    brief          TEXT         NOT NULL,
    enabled        BOOLEAN      NOT NULL DEFAULT true,
    last_run_at    TIMESTAMP(6) WITH TIME ZONE,
    last_status    VARCHAR(20),
    last_note      TEXT,
    last_new_count INTEGER,
    created_at     TIMESTAMP(6) WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at     TIMESTAMP(6) WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP
);

ALTER TABLE news_channels DROP CONSTRAINT IF EXISTS news_channels_hashtag_key;
ALTER TABLE news_channels ADD CONSTRAINT news_channels_hashtag_key UNIQUE (hashtag);

CREATE TABLE IF NOT EXISTS news_searches (
    id                BIGSERIAL    PRIMARY KEY,
    channel_id        BIGINT       NOT NULL REFERENCES news_channels (id) ON DELETE CASCADE,
    query             VARCHAR(300) NOT NULL,
    -- Only these sites, separated by commas; empty = the whole web.
    sites             TEXT,
    -- How far back it looks: DAY for what is only useful at once (tomorrow's power cuts), else WEEK.
    period            VARCHAR(10)  NOT NULL DEFAULT 'WEEK',
    enabled           BOOLEAN      NOT NULL DEFAULT true,
    last_run_at       TIMESTAMP(6) WITH TIME ZONE,
    last_result_count INTEGER,
    last_error        TEXT,
    created_at        TIMESTAMP(6) WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP
);

ALTER TABLE news_searches DROP CONSTRAINT IF EXISTS news_searches_channel_query_key;
ALTER TABLE news_searches ADD CONSTRAINT news_searches_channel_query_key UNIQUE (channel_id, query);

ALTER TABLE news_searches DROP CONSTRAINT IF EXISTS news_searches_period_check;
ALTER TABLE news_searches ADD CONSTRAINT news_searches_period_check CHECK (period IN ('DAY', 'WEEK'));

CREATE TABLE IF NOT EXISTS news_sources (
    id          BIGSERIAL    PRIMARY KEY,
    -- A website ("thehindu.com") or a social media account ("x.com/blrcitytraffic").
    source_key  VARCHAR(255) NOT NULL,
    name        VARCHAR(200) NOT NULL,
    -- The organisation that decides the thing itself: the traffic police, the power company, …
    official    BOOLEAN      NOT NULL DEFAULT false,
    -- Off = none of its stories are public.
    show_in_app BOOLEAN      NOT NULL DEFAULT true,
    created_at  TIMESTAMP(6) WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP
);

ALTER TABLE news_sources DROP CONSTRAINT IF EXISTS news_sources_source_key_key;
ALTER TABLE news_sources ADD CONSTRAINT news_sources_source_key_key UNIQUE (source_key);

CREATE TABLE IF NOT EXISTS news_stories (
    id              BIGSERIAL     PRIMARY KEY,
    channel_id      BIGINT        NOT NULL REFERENCES news_channels (id),
    source_id       BIGINT        NOT NULL REFERENCES news_sources (id),
    url             VARCHAR(2000) NOT NULL,
    source_title    VARCHAR(500),
    published_on    DATE,
    -- The hashtag the story is about; the only one it is listed under (besides #india).
    hashtag         VARCHAR(100)  NOT NULL,
    category        VARCHAR(20)   NOT NULL,
    headline        VARCHAR(160)  NOT NULL,
    summary         VARCHAR(500)  NOT NULL,
    place           VARCHAR(200),
    starts_on       DATE,
    ends_on         DATE,
    show_until      DATE          NOT NULL,
    -- What the filter decided, why, and which checks failed. Empty when Ops added the story.
    verdict         VARCHAR(10),
    reason          VARCHAR(500),
    checks          TEXT,
    proof           TEXT,
    judged_by       VARCHAR(100),
    status          VARCHAR(20)   NOT NULL,
    duplicate_of_id BIGINT        REFERENCES news_stories (id),
    -- The story this one updates; it leaves the app when this one is approved.
    replaces_id     BIGINT        REFERENCES news_stories (id),
    review_note     VARCHAR(500),
    reviewed_at     TIMESTAMP(6) WITH TIME ZONE,
    reviewed_by     BIGINT,
    -- When the story was last searched again for changes.
    followed_up_at  TIMESTAMP(6) WITH TIME ZONE,
    created_at      TIMESTAMP(6) WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at      TIMESTAMP(6) WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP
);

ALTER TABLE news_stories DROP CONSTRAINT IF EXISTS news_stories_channel_url_key;
ALTER TABLE news_stories ADD CONSTRAINT news_stories_channel_url_key UNIQUE (channel_id, url);

ALTER TABLE news_stories DROP CONSTRAINT IF EXISTS news_stories_status_check;
ALTER TABLE news_stories ADD CONSTRAINT news_stories_status_check
    CHECK (status IN ('PENDING', 'APPROVED', 'REJECTED', 'DROPPED', 'DUPLICATE', 'REPLACED'));

CREATE INDEX IF NOT EXISTS news_stories_status_idx ON news_stories (status, show_until);
CREATE INDEX IF NOT EXISTS news_stories_duplicate_idx ON news_stories (duplicate_of_id)
    WHERE duplicate_of_id IS NOT NULL;

-- ---------------------------------------------------------------------------------------------------
-- The first channel. Ops can change all of this later; re-running keeps their changes.

INSERT INTO news_channels (hashtag, brief) VALUES ('#bengaluru',
'Keep, when it is happening now or is planned:
- Roads: closures, diversions, new one-ways, parking bans, long roadworks on main roads.
- Public transport: metro, buses, trains, airport access: new lines, changed timings, stoppages, strikes, fares.
- Power and water: planned cuts, large outages, supply changes.
- Big works: a flyover, underpass, metro line or main road upgrade that is starting, opening, delayed, or has made real progress.
- Government services and rules: a new service residents can use, a new rule, fee or deadline they must act on.
- Festivals, pilgrimages, processions, rallies and large events that bring crowds or change traffic.
- Weather, health and safety warnings that ask people to do something.

Leave out:
- Crime, accidents, court cases and politics, unless a road or service is affected now.
- Opinion, interviews, business results, property and job ads, celebrity and sports news.
- Promises and demands with no decision, date or work behind them.
- Things that are already over.')
ON CONFLICT (hashtag) DO NOTHING;

-- The city's main papers first: they carry most of what matters. The other searches find what the
-- papers do not have (yet).
INSERT INTO news_searches (channel_id, query, period, sites)
SELECT c.id, q.query, q.period, q.sites
FROM news_channels c
CROSS JOIN (VALUES
    ('Bengaluru city news traffic, metro, power cut, water, civic works', 'WEEK',
     'thehindu.com,deccanherald.com,timesofindia.indiatimes.com,'
     || 'newindianexpress.com,indianexpress.com,bangaloremirror.indiatimes.com,citizenmatters.in,thenewsminute.com'),
    ('Bengaluru road closed, traffic diversion, metro timings, bus service', 'WEEK',
     'thehindu.com,deccanherald.com,timesofindia.indiatimes.com,'
     || 'newindianexpress.com,indianexpress.com,bangaloremirror.indiatimes.com,citizenmatters.in,thenewsminute.com'),
    ('Bengaluru power cut tomorrow areas affected', 'DAY', NULL),
    ('ಬೆಂಗಳೂರು ನೀರು ಪೂರೈಕೆ ವಿದ್ಯುತ್ ವ್ಯತ್ಯಯ', 'DAY', NULL),
    ('Bengaluru traffic police advisory', 'DAY', NULL),
    ('Bengaluru road closed traffic diversion', 'WEEK', NULL),
    ('Bengaluru water supply disruption BWSSB', 'WEEK', NULL),
    ('Namma Metro timings service change new line', 'WEEK', NULL),
    ('BMTC bus auto taxi fare change strike Bengaluru', 'WEEK', NULL),
    ('Bengaluru flyover underpass road work start opening', 'WEEK', NULL),
    ('Bengaluru airport road travel advisory', 'WEEK', NULL),
    ('Bengaluru festival procession crowd arrangements', 'WEEK', NULL),
    ('Bengaluru new rule fee deadline online service residents', 'WEEK', NULL)
) AS q (query, period, sites)
WHERE c.hashtag = '#bengaluru'
ON CONFLICT (channel_id, query) DO NOTHING;

-- Official accounts: linked from the organisation's own website or posting under its full name
-- (checked 2026-12-29).
INSERT INTO news_sources (source_key, name, official) VALUES
    ('btp.karnataka.gov.in', 'Bengaluru Traffic Police', true),
    ('x.com/blrcitytraffic', 'Bengaluru Traffic Police', true),
    ('facebook.com/bangaloretrafficpolice', 'Bengaluru Traffic Police', true),
    ('bcp.karnataka.gov.in', 'Bengaluru City Police', true),
    ('x.com/blrcitypolice', 'Bengaluru City Police', true),
    ('facebook.com/blrcitypolice', 'Bengaluru City Police', true),
    ('bescom.karnataka.gov.in', 'BESCOM', true),
    ('x.com/nammabescom', 'BESCOM', true),
    ('bwssb.karnataka.gov.in', 'BWSSB', true),
    ('x.com/chairmanbwssb', 'BWSSB', true),
    ('facebook.com/officialbwssb', 'BWSSB', true),
    ('english.bmrc.co.in', 'Namma Metro', true),
    ('x.com/officialbmrcl', 'Namma Metro', true),
    ('facebook.com/bmrcl', 'Namma Metro', true),
    ('mybmtc.karnataka.gov.in', 'BMTC', true),
    ('x.com/bmtc_bengaluru', 'BMTC', true),
    ('bengaluruairport.com', 'Bengaluru Airport', true),
    ('x.com/blrairport', 'Bengaluru Airport', true),
    ('facebook.com/blrairport', 'Bengaluru Airport', true),
    ('thehindu.com', 'The Hindu', false),
    ('deccanherald.com', 'Deccan Herald', false),
    ('timesofindia.indiatimes.com', 'The Times of India', false),
    ('indianexpress.com', 'The Indian Express', false),
    ('newindianexpress.com', 'The New Indian Express', false),
    ('hindustantimes.com', 'Hindustan Times', false),
    ('thenewsminute.com', 'The News Minute', false),
    ('bangaloremirror.indiatimes.com', 'Bangalore Mirror', false),
    ('ndtv.com', 'NDTV', false),
    ('news18.com', 'News18', false),
    ('citizenmatters.in', 'Citizen Matters', false),
    ('prajavani.net', 'Prajavani', false),
    ('kannadaprabha.com', 'Kannada Prabha', false),
    ('indiatoday.in', 'India Today', false),
    ('moneycontrol.com', 'Moneycontrol', false),
    ('livemint.com', 'Mint', false),
    ('oneindia.com', 'Oneindia', false)
ON CONFLICT (source_key) DO NOTHING;
