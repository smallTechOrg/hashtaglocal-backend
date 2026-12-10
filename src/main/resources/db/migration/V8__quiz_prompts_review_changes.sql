-- Review changes to quiz prompt tracking. V7 had already run on staging, so they are made here.
--
-- 1. quiz_prompts.topics becomes one comma-separated list: the old JSONB array becomes "a, b, c".
-- 2. created_at and updated_at on quiz_prompts, and updated_at on quizzes.
-- 3. Foreign keys to users: quizzes.reviewed_by and quiz_prompts.created_by. NOT VALID checks every
--    new or changed row without blocking the deploy on an old row that points at a missing user.
-- 4. quizzes.generated_by_model: the old generated_by (the AI model, not a person) under a clearer
--    name. The old column is left in place so the previous revision keeps working; drop it later.
-- 5. Rejection reasons are INACCURATE, LOW_QUALITY and DUPLICATE. NOT_RELEVANT, GUESSABLE, OTHER
--    and NOT_LOCAL are moved onto them, keeping any note.
-- 6. The evaluator prompt asks for these reasons, and now checks for duplicates against the
--    existing questions ({existingQuizzes}).
--
-- Safe to re-run.

DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM information_schema.columns
               WHERE table_name = 'quiz_prompts' AND column_name = 'topics'
                 AND data_type = 'jsonb') THEN
        ALTER TABLE quiz_prompts ADD COLUMN topics_text TEXT;
        UPDATE quiz_prompts
        SET topics_text = (SELECT string_agg(t, ', ') FROM jsonb_array_elements_text(topics) AS t)
        WHERE topics IS NOT NULL;
        ALTER TABLE quiz_prompts DROP COLUMN topics;
        ALTER TABLE quiz_prompts RENAME COLUMN topics_text TO topics;
    END IF;
END $$;

ALTER TABLE quiz_prompts ADD COLUMN IF NOT EXISTS created_at TIMESTAMP NOT NULL DEFAULT now();
ALTER TABLE quiz_prompts ADD COLUMN IF NOT EXISTS updated_at TIMESTAMP NOT NULL DEFAULT now();

-- An existing quiz starts with its last review time, or its creation time.
ALTER TABLE quizzes ADD COLUMN IF NOT EXISTS updated_at TIMESTAMP;
UPDATE quizzes SET updated_at = COALESCE(reviewed_at, created_at, now()) WHERE updated_at IS NULL;
ALTER TABLE quizzes ALTER COLUMN updated_at SET DEFAULT now();
ALTER TABLE quizzes ALTER COLUMN updated_at SET NOT NULL;

ALTER TABLE quizzes DROP CONSTRAINT IF EXISTS fk_quizzes_reviewed_by;
ALTER TABLE quizzes ADD CONSTRAINT fk_quizzes_reviewed_by
    FOREIGN KEY (reviewed_by) REFERENCES users (id) NOT VALID;

ALTER TABLE quiz_prompts DROP CONSTRAINT IF EXISTS fk_quiz_prompts_created_by;
ALTER TABLE quiz_prompts ADD CONSTRAINT fk_quiz_prompts_created_by
    FOREIGN KEY (created_by) REFERENCES users (id) NOT VALID;

ALTER TABLE quizzes ADD COLUMN IF NOT EXISTS generated_by_model VARCHAR(100);
DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM information_schema.columns
               WHERE table_name = 'quizzes' AND column_name = 'generated_by') THEN
        UPDATE quizzes SET generated_by_model = generated_by
        WHERE generated_by_model IS NULL AND generated_by IS NOT NULL;
    END IF;
END $$;

-- The old check has to go before the rows are moved off the removed reasons.
ALTER TABLE quizzes DROP CONSTRAINT IF EXISTS quizzes_rejection_reason_check;

UPDATE quizzes SET rejection_reason = 'LOW_QUALITY'
WHERE rejection_reason IN ('NOT_RELEVANT', 'GUESSABLE', 'OTHER');

UPDATE quizzes SET rejection_reason = 'INACCURATE', rejection_sub_reason = 'INACCURATE_LOCALITY'
WHERE rejection_reason = 'NOT_LOCAL';

ALTER TABLE quizzes ADD CONSTRAINT quizzes_rejection_reason_check
    CHECK (rejection_reason IS NULL OR rejection_reason IN
        ('INACCURATE', 'LOW_QUALITY', 'DUPLICATE'));

-- Changed in place: quizzes only point at generator prompts, so no quiz loses its history. A prompt
-- whose lines an admin has already rewritten is left alone.
UPDATE quiz_prompts
SET prompt_text = replace(replace(
        prompt_text,
        'When it fails, rejection_reason is one of: INACCURATE, NOT_RELEVANT, LOW_QUALITY, GUESSABLE.',
        'When it fails, rejection_reason is INACCURATE, DUPLICATE, or LOW_QUALITY for anything else (not
relevant, not interesting, or guessable).'),
        'or because the other options are obviously wrong.',
        'or because the other options are obviously wrong.
- Not a duplicate. It should not repeat or closely paraphrase any existing question.

{existingQuizzes}'),
    updated_at = now()
WHERE type = 'EVALUATOR'
  AND prompt_text LIKE '%one of: INACCURATE, NOT_RELEVANT, LOW_QUALITY, GUESSABLE.%'
  AND prompt_text NOT LIKE '%{existingQuizzes}%';
