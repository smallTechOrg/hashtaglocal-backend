-- A generator prompt whose replies cannot be read as a quiz used to fail without a trace and keep
-- its turn in every cycle. Each version now counts those replies, and one that gives
-- QuizPromptService.MAX_UNREADABLE_IN_A_ROW of them in a row is taken out of the rotation, marked
-- auto_removed so the ops portal can say why.
ALTER TABLE quiz_prompts
    ADD COLUMN IF NOT EXISTS unreadable_replies INTEGER NOT NULL DEFAULT 0,
    ADD COLUMN IF NOT EXISTS unreadable_in_a_row INTEGER NOT NULL DEFAULT 0,
    ADD COLUMN IF NOT EXISTS auto_removed BOOLEAN NOT NULL DEFAULT FALSE;
