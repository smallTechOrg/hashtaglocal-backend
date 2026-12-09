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
