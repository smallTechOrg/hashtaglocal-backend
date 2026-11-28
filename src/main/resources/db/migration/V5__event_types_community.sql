-- events.type gained community/cultural values (OPEN_MIC, MEETUP, CULTURAL, TALK, HERITAGE_WALK,
-- RUN_CLUB). Hibernate created events_type_check from the old EventTypeModel, so inserts with the
-- new values would be rejected. Rebuild it from the current enum values. Safe to re-run.
ALTER TABLE events DROP CONSTRAINT IF EXISTS events_type_check;
ALTER TABLE events ADD CONSTRAINT events_type_check
    CHECK (type IS NULL OR type IN ('CLEANLINESS_DRIVE', 'BEACH_CLEANUP', 'ROAD_CLEANUP',
                                    'FOREST_CLEANUP', 'TREEPLANTATION', 'TREKANDPLOG',
                                    'VOLUNTEERING', 'WORKSHOP', 'OTHER', 'OPEN_MIC', 'MEETUP',
                                    'CULTURAL', 'TALK', 'HERITAGE_WALK', 'RUN_CLUB'));
