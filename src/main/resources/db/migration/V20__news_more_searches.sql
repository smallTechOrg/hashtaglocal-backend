-- Topics no search looked at. Comparing a run with other news of that week showed what was missed:
-- 288 trains disrupted for 51 days, a day to report errors in the voter list, a new online service
-- for property records.
INSERT INTO news_searches (channel_id, query)
SELECT c.id, q.query
FROM news_channels c
CROSS JOIN (VALUES
    ('Bengaluru trains cancelled diverted railway work'),
    ('Bengaluru election voter list last date'),
    ('Bengaluru property tax e-khata notice last date'),
    ('Bengaluru health alert warning residents')
) AS q (query)
WHERE c.hashtag = '#bengaluru'
ON CONFLICT (channel_id, query) DO NOTHING;

UPDATE news_channels
SET brief = replace(brief, '- Festivals, pilgrimages',
'- Elections: the voting day once it is fixed, and what voters must do by when. Not parties, candidates or campaigns.
- Festivals, pilgrimages')
WHERE hashtag = '#bengaluru' AND brief NOT LIKE '%- Elections:%';
