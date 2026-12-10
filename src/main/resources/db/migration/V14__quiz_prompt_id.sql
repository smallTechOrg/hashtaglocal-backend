-- A quiz points at the exact prompt version that wrote it again (quizzes.quiz_prompt_id, a foreign
-- key), instead of the prompt's key (V13). A prompt's quizzes across all its versions are found by
-- joining quiz_prompts on the id and grouping by quiz_prompts.key.
--
-- quiz_prompt_key is dropped at the end, once quiz_prompt_id is filled in from it. Production's
-- previous revision never used it. On staging, the previous revision writes it while this one
-- starts, so a quiz it saves in that minute can fail; a retry works.
--
-- Safe to re-run.

ALTER TABLE quizzes ADD COLUMN IF NOT EXISTS quiz_prompt_id BIGINT;

ALTER TABLE quizzes DROP CONSTRAINT IF EXISTS fk_quizzes_quiz_prompt;
ALTER TABLE quizzes ADD CONSTRAINT fk_quizzes_quiz_prompt
    FOREIGN KEY (quiz_prompt_id) REFERENCES quiz_prompts (id);

CREATE INDEX IF NOT EXISTS idx_quizzes_quiz_prompt ON quizzes (quiz_prompt_id);

-- V13 dropped which version wrote a quiz, so each quiz gets the newest version of its key that
-- existed when the quiz was written. A quiz older than every version of its key (prompts made
-- before V8 all have V8's run time as created_at) gets the first version.
DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM information_schema.columns
               WHERE table_name = 'quizzes' AND column_name = 'quiz_prompt_key') THEN
        UPDATE quizzes q
        SET quiz_prompt_id = (
            SELECT p.id
            FROM quiz_prompts p
            WHERE p.key = q.quiz_prompt_key
            ORDER BY CASE WHEN p.created_at <= q.created_at THEN 0 ELSE 1 END,
                     CASE WHEN p.created_at <= q.created_at THEN -p.version ELSE p.version END
            LIMIT 1)
        WHERE q.quiz_prompt_id IS NULL
          AND q.quiz_prompt_key IS NOT NULL;
    END IF;
END $$;

-- Dropping the column also drops idx_quizzes_quiz_prompt_key.
ALTER TABLE quizzes DROP COLUMN IF EXISTS quiz_prompt_key;
