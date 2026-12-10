-- A quiz records which prompt wrote it by the prompt's key, which stays the same across its
-- versions, instead of the id of one version. This keeps a prompt's quizzes together when its text
-- is edited, and makes "all quizzes of prompt X" a plain lookup on one column.
ALTER TABLE quizzes ADD COLUMN IF NOT EXISTS quiz_prompt_key VARCHAR(30);

UPDATE quizzes q
SET quiz_prompt_key = p.key
FROM quiz_prompts p
WHERE q.quiz_prompt_id = p.id
  AND q.quiz_prompt_key IS NULL;

-- Dropping the column also drops its foreign key and idx_quizzes_quiz_prompt.
ALTER TABLE quizzes DROP COLUMN IF EXISTS quiz_prompt_id;

CREATE INDEX IF NOT EXISTS idx_quizzes_quiz_prompt_key ON quizzes (quiz_prompt_key);

-- The columns V10, V11 and V12 added are no longer used: prompts take turns per locality, cannot be
-- deleted and are not removed automatically. V10 to V12 stay because they have run on staging, and
-- every database goes through the same files.
ALTER TABLE quiz_prompts
    DROP COLUMN IF EXISTS used_in_cycle,
    DROP COLUMN IF EXISTS deleted_at,
    DROP COLUMN IF EXISTS unreadable_replies,
    DROP COLUMN IF EXISTS unreadable_in_a_row,
    DROP COLUMN IF EXISTS auto_removed;
