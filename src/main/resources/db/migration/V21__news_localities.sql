-- News for any locality, without setting each one up: one list of searches, grouped by category and
-- written with {locality} in place of the name, and one brief. A locality only has to be turned on.
-- V19 and V20 had searches and a brief per hashtag. They only ever ran on staging.

CREATE TABLE IF NOT EXISTS news_localities (
    -- A country, a region, a city or an area inside one: whatever the app has a hashtag for.
    locality_id    BIGINT       PRIMARY KEY REFERENCES localities (id),
    enabled        BOOLEAN      NOT NULL DEFAULT true,
    last_run_at    TIMESTAMP(6) WITH TIME ZONE,
    last_status    VARCHAR(20),
    last_note      TEXT,
    last_new_count INTEGER,
    created_at     TIMESTAMP(6) WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at     TIMESTAMP(6) WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP
);

INSERT INTO news_localities (locality_id, enabled, last_run_at, last_status, last_note, last_new_count)
SELECT l.id, c.enabled, c.last_run_at, c.last_status, c.last_note, c.last_new_count
FROM news_channels c
JOIN localities l ON l.hashtag = c.hashtag
ON CONFLICT (locality_id) DO NOTHING;

-- The locality whose searches found the story.
ALTER TABLE news_stories ADD COLUMN locality_id BIGINT REFERENCES localities (id);
UPDATE news_stories s SET locality_id = l.id
FROM news_channels c
JOIN localities l ON l.hashtag = c.hashtag
WHERE c.id = s.channel_id;
ALTER TABLE news_stories ALTER COLUMN locality_id SET NOT NULL;
-- A page dropped as "Only about Gandhinagar" had a guessed hashtag, which another city may have.
UPDATE news_stories SET hashtag = '' WHERE status = 'DROPPED' AND hashtag <> '#bengaluru';
ALTER TABLE news_stories DROP COLUMN channel_id;
ALTER TABLE news_stories ADD CONSTRAINT news_stories_locality_url_key UNIQUE (locality_id, url);

CREATE TABLE IF NOT EXISTS news_settings (
    -- One row.
    id         SMALLINT PRIMARY KEY CHECK (id = 1),
    -- What belongs in the news, in plain words; part of the filter's instructions.
    brief      TEXT     NOT NULL,
    updated_at TIMESTAMP(6) WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP
);

-- What Ops made of the brief stays; the text below is the one that V19 and V20 wrote.
INSERT INTO news_settings (id, brief) SELECT 1, brief FROM news_channels ORDER BY id LIMIT 1;
INSERT INTO news_settings (id, brief) VALUES (1,
'Keep, when it is happening now or is planned:
- Roads: closures, diversions, new one-ways, parking bans, long roadworks on main roads.
- Public transport: metro, buses, trains, airport access: new lines, changed timings, stoppages, strikes, fares.
- Power and water: planned cuts, large outages, supply changes.
- Big works: a flyover, underpass, metro line or main road upgrade that is starting, opening, delayed, or has made real progress.
- Government services and rules: a new service residents can use, a new rule, fee or deadline they must act on.
- Elections: the voting day once it is fixed, and what voters must do by when. Not parties, candidates or campaigns.
- Festivals, pilgrimages, processions, rallies and large events that bring crowds or change traffic.
- Weather, health and safety warnings that ask people to do something.

Leave out:
- Crime, accidents, court cases and politics, unless a road or service is affected now.
- Opinion, interviews, business results, property and job ads, celebrity and sports news.
- Promises and demands with no decision, date or work behind them.
- Things that are already over.')
ON CONFLICT (id) DO NOTHING;

DROP TABLE news_searches;
DROP TABLE news_channels;

CREATE TABLE news_searches (
    id                BIGSERIAL    PRIMARY KEY,
    -- What it looks for, as in news_stories.category; OTHER for one that looks for several.
    category          VARCHAR(20)  NOT NULL,
    -- {locality} becomes the locality's name.
    query             VARCHAR(300) NOT NULL,
    -- Only these sites, separated by commas; empty = the whole web.
    sites             TEXT,
    -- How far back it looks: DAY for what is only useful at once (tomorrow's power cuts), else WEEK.
    period            VARCHAR(10)  NOT NULL DEFAULT 'WEEK',
    enabled           BOOLEAN      NOT NULL DEFAULT true,
    last_run_at       TIMESTAMP(6) WITH TIME ZONE,
    last_result_count INTEGER,
    last_error        TEXT,
    created_at        TIMESTAMP(6) WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT news_searches_query_key UNIQUE (query),
    CONSTRAINT news_searches_period_check CHECK (period IN ('DAY', 'WEEK'))
);

-- The papers first: they carry most of what matters. The others find what the papers do not have
-- (yet). Checked 2026-12-30: "water supply disruption" finds as much as the same with the name of the
-- local water board, and a search in the local language finds nothing the English ones do not.
INSERT INTO news_searches (category, query, period, sites) VALUES
    ('OTHER', '{locality} news traffic, metro, power cut, water, civic works', 'WEEK',
     'thehindu.com,timesofindia.indiatimes.com,indianexpress.com,newindianexpress.com,hindustantimes.com,'
     || 'deccanherald.com,deccanchronicle.com,telegraphindia.com,tribuneindia.com,thenewsminute.com,'
     || 'citizenmatters.in'),
    ('OTHER', '{locality} road closed, traffic diversion, metro timings, bus service', 'WEEK',
     'thehindu.com,timesofindia.indiatimes.com,indianexpress.com,newindianexpress.com,hindustantimes.com,'
     || 'deccanherald.com,deccanchronicle.com,telegraphindia.com,tribuneindia.com,thenewsminute.com,'
     || 'citizenmatters.in'),
    ('TRAFFIC', '{locality} traffic police advisory', 'DAY', NULL),
    ('TRAFFIC', '{locality} road closed traffic diversion', 'WEEK', NULL),
    ('TRANSPORT', '{locality} metro timings service change new line', 'WEEK', NULL),
    ('TRANSPORT', '{locality} bus auto taxi fare change strike', 'WEEK', NULL),
    ('TRANSPORT', '{locality} trains cancelled diverted railway work', 'WEEK', NULL),
    ('TRANSPORT', '{locality} airport road travel advisory', 'WEEK', NULL),
    ('POWER', '{locality} power cut tomorrow areas affected', 'DAY', NULL),
    ('WATER', '{locality} water supply disruption', 'WEEK', NULL),
    ('WORKS', '{locality} flyover underpass road work start opening', 'WEEK', NULL),
    ('SERVICE', '{locality} new rule fee deadline online service residents', 'WEEK', NULL),
    ('SERVICE', '{locality} election voter list last date', 'WEEK', NULL),
    ('SERVICE', '{locality} property tax property records last date', 'WEEK', NULL),
    ('FESTIVAL', '{locality} festival procession crowd arrangements', 'WEEK', NULL),
    ('WEATHER', '{locality} heavy rain heat wave weather warning', 'DAY', NULL),
    ('SAFETY', '{locality} health alert warning residents', 'WEEK', NULL);
