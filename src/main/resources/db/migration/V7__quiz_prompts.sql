-- Quiz prompt tracking (#local Quiz Automation, Dec 2026 redesign).
--
-- 1. quiz_prompts: every prompt that writes or checks quizzes. Rows with the same key are versions
--    of one prompt: editing the text adds a row, so each quiz keeps pointing at the text that wrote
--    it. Several generator prompts are rotated and compared by how their quizzes do. topics is the
--    list a prompt with {topicBank} picks from.
-- 2. quizzes.quiz_prompt_id: which prompt version wrote the quiz. The evaluator's rejections are
--    saved as REJECTED with no reviewed_by, which is how they are told apart from admin rejections.
-- 3. quizzes.rejection_sub_reason: the detail an admin picks behind a rejection reason.
-- 4. The evaluator rejects as INACCURATE or LOW_QUALITY (relevance and guessability are quality).
-- 5. created_at and updated_at on quiz_prompts, and updated_at on quizzes.
-- 6. quizzes.generated_by_model: the old generated_by (the AI model, not a person) under a clearer
--    name. The old column is left in place so the previous revision keeps working; drop it later.
-- 7. Foreign keys to users: quizzes.reviewed_by and quiz_prompts.created_by. NOT VALID checks every
--    new or changed row without blocking the deploy on an old row that points at a missing user.
-- 8. The starting prompts.
--
-- Safe to re-run; Hibernate (ddl-auto: update) creates the same table and columns where Flyway is
-- off, but not the seed rows, indexes or check constraints below. Backwards compatible: the
-- previous revision ignores the new table and columns. No back-fill: quizzes made before this have
-- no quiz_prompt_id.

CREATE TABLE IF NOT EXISTS quiz_prompts (
    id          BIGSERIAL   PRIMARY KEY,
    key         VARCHAR(30) NOT NULL,
    version     INT         NOT NULL,
    name        VARCHAR(40) NOT NULL,
    type        VARCHAR(20) NOT NULL,
    prompt_text TEXT        NOT NULL,
    topics      TEXT,
    is_active   BOOLEAN     NOT NULL DEFAULT TRUE,
    created_by  BIGINT,
    created_at  TIMESTAMP   NOT NULL DEFAULT now(),
    updated_at  TIMESTAMP   NOT NULL DEFAULT now()
);

-- topics is one comma-separated list. A table created with it as JSONB (an earlier version of this
-- migration) is converted: the old array becomes "a, b, c".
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

-- For a table Hibernate created before these columns existed.
ALTER TABLE quiz_prompts ADD COLUMN IF NOT EXISTS created_at TIMESTAMP NOT NULL DEFAULT now();
ALTER TABLE quiz_prompts ADD COLUMN IF NOT EXISTS updated_at TIMESTAMP NOT NULL DEFAULT now();

ALTER TABLE quiz_prompts DROP CONSTRAINT IF EXISTS quiz_prompts_key_version_key;
ALTER TABLE quiz_prompts ADD CONSTRAINT quiz_prompts_key_version_key UNIQUE (key, version);

ALTER TABLE quiz_prompts DROP CONSTRAINT IF EXISTS quiz_prompts_type_check;
ALTER TABLE quiz_prompts ADD CONSTRAINT quiz_prompts_type_check
    CHECK (type IN ('GENERATOR', 'EVALUATOR'));

-- Only one version of a prompt is switched on at a time.
CREATE UNIQUE INDEX IF NOT EXISTS uq_quiz_prompts_active_key ON quiz_prompts (key) WHERE is_active;

ALTER TABLE quizzes ADD COLUMN IF NOT EXISTS quiz_prompt_id BIGINT REFERENCES quiz_prompts (id);

ALTER TABLE quizzes DROP CONSTRAINT IF EXISTS fk_quizzes_reviewed_by;
ALTER TABLE quizzes ADD CONSTRAINT fk_quizzes_reviewed_by
    FOREIGN KEY (reviewed_by) REFERENCES users (id) NOT VALID;

ALTER TABLE quiz_prompts DROP CONSTRAINT IF EXISTS fk_quiz_prompts_created_by;
ALTER TABLE quiz_prompts ADD CONSTRAINT fk_quiz_prompts_created_by
    FOREIGN KEY (created_by) REFERENCES users (id) NOT VALID;
ALTER TABLE quizzes ADD COLUMN IF NOT EXISTS rejection_sub_reason VARCHAR(40);

ALTER TABLE quizzes ADD COLUMN IF NOT EXISTS generated_by_model VARCHAR(100);
DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM information_schema.columns
               WHERE table_name = 'quizzes' AND column_name = 'generated_by') THEN
        UPDATE quizzes SET generated_by_model = generated_by
        WHERE generated_by_model IS NULL AND generated_by IS NOT NULL;
    END IF;
END $$;

-- An existing quiz starts with its last review time, or its creation time.
ALTER TABLE quizzes ADD COLUMN IF NOT EXISTS updated_at TIMESTAMP;
UPDATE quizzes SET updated_at = COALESCE(reviewed_at, created_at, now()) WHERE updated_at IS NULL;
ALTER TABLE quizzes ALTER COLUMN updated_at SET DEFAULT now();
ALTER TABLE quizzes ALTER COLUMN updated_at SET NOT NULL;

CREATE INDEX IF NOT EXISTS idx_quizzes_quiz_prompt ON quizzes (quiz_prompt_id);
CREATE INDEX IF NOT EXISTS idx_quizzes_locality_created ON quizzes (locality_id, created_at);
CREATE INDEX IF NOT EXISTS idx_quizzes_status ON quizzes (status);

-- The old check has to go before the rows are moved off the removed reasons.
ALTER TABLE quizzes DROP CONSTRAINT IF EXISTS quizzes_rejection_reason_check;

UPDATE quizzes SET rejection_reason = 'LOW_QUALITY'
WHERE rejection_reason IN ('NOT_RELEVANT', 'GUESSABLE');

UPDATE quizzes SET rejection_reason = 'INACCURATE', rejection_sub_reason = 'INACCURATE_LOCALITY'
WHERE rejection_reason = 'NOT_LOCAL';

ALTER TABLE quizzes ADD CONSTRAINT quizzes_rejection_reason_check
    CHECK (rejection_reason IS NULL OR rejection_reason IN
        ('INACCURATE', 'LOW_QUALITY', 'DUPLICATE', 'OTHER'));

ALTER TABLE quizzes DROP CONSTRAINT IF EXISTS quizzes_rejection_sub_reason_check;
ALTER TABLE quizzes ADD CONSTRAINT quizzes_rejection_sub_reason_check
    CHECK (rejection_sub_reason IS NULL OR rejection_sub_reason IN
        ('INACCURATE_ANSWER', 'INACCURATE_QUESTION', 'INACCURATE_DESCRIPTION', 'INACCURATE_LOCALITY',
         'DUPLICATE_QUIZ', 'LOW_QUALITY_GENERIC_FACT', 'LOW_QUALITY_ANSWER_IN_QUESTION',
         'LOW_QUALITY_VERY_HARD'));

-- Starting prompts. Placeholders: {locality}, {existingQuizzes}, {rejectedQuizzes}, {topicBank},
-- {requestId} for generators; {locality}, {quiz} for the evaluator.
INSERT INTO quiz_prompts (key, version, name, type, prompt_text, topics)
VALUES ('promptv1', 1, 'Promptv1', 'GENERATOR', $prompt$Be a quizmaster and write one multiple-choice quiz for the community of {locality} in India.

Rules:
- Ask about this place: its history, geography, culture, landmarks, or civic life, or any other topic which is interesting but related to the locality.
- Exactly four options, all distinct, exactly one correct.
- answer_index is the 1-based position of the correct option.
- explanation should be 1-2 highly interesting short sentences about the question and answer.

{existingQuizzes}

Reply with ONLY a JSON object, no other text, in this shape:
{"question": "...", "options": ["...", "...", "...", "..."],
"answer_index": 1, "explanation": "..."}
$prompt$, NULL)
ON CONFLICT (key, version) DO NOTHING;

INSERT INTO quiz_prompts (key, version, name, type, prompt_text, topics)
VALUES ('promptv1-rejected', 1, 'Promptv1 + Rejected', 'GENERATOR', $prompt$Be a quizmaster and write one multiple-choice quiz for the community of {locality} in India.

Rules:
- Ask about this place: its history, geography, culture, landmarks, or civic life, or any other topic which is interesting but related to the locality.
- Exactly four options, all distinct, exactly one correct.
- answer_index is the 1-based position of the correct option.
- explanation should be 1-2 highly interesting short sentences about the question and answer.

{existingQuizzes}

{rejectedQuizzes}

Reply with ONLY a JSON object, no other text, in this shape:
{"question": "...", "options": ["...", "...", "...", "..."],
"answer_index": 1, "explanation": "..."}
$prompt$, NULL)
ON CONFLICT (key, version) DO NOTHING;

INSERT INTO quiz_prompts (key, version, name, type, prompt_text, topics)
VALUES ('promptv1-uuid', 1, 'Promptv1 + UUID', 'GENERATOR', $prompt$Be a quizmaster and write one multiple-choice quiz for the community of {locality} in India.

Rules:
- Ask about this place: its history, geography, culture, landmarks, or civic life, or any other topic which is interesting but related to the locality.
- Exactly four options, all distinct, exactly one correct.
- answer_index is the 1-based position of the correct option.
- explanation should be 1-2 highly interesting short sentences about the question and answer.

{existingQuizzes}

Reply with ONLY a JSON object, no other text, in this shape:
{"question": "...", "options": ["...", "...", "...", "..."],
"answer_index": 1, "explanation": "..."}
Request ID: {requestId}
$prompt$, NULL)
ON CONFLICT (key, version) DO NOTHING;

INSERT INTO quiz_prompts (key, version, name, type, prompt_text, topics)
VALUES ('promptv1-topic-bank', 1, 'Promptv1 + Topic Bank', 'GENERATOR', $prompt$Be a quizmaster and write one multiple-choice quiz for the community of {locality} in India.

Rules:
- Ask about this place: its history, geography, culture, landmarks, or civic life, or any other topic which is interesting but related to the locality.
- Exactly four options, all distinct, exactly one correct.
- answer_index is the 1-based position of the correct option.
- explanation should be 1-2 highly interesting short sentences about the question and answer.

{existingQuizzes}

Pick one topic from this bank:
{topicBank}

Reply with ONLY a JSON object, no other text, in this shape:
{"question": "...", "options": ["...", "...", "...", "..."],
"answer_index": 1, "explanation": "..."}
$prompt$, 'History, Geography, Food, Festivals, Landmarks, Civic life, Famous people')
ON CONFLICT (key, version) DO NOTHING;

INSERT INTO quiz_prompts (key, version, name, type, prompt_text, topics)
VALUES ('promptv1-1', 1, 'Promptv1.1', 'GENERATOR', $prompt$Be a quizmaster and write one multiple-choice quiz for the community of {locality} in India.

Rules:
- Ask about this place: its history, geography, culture, landmarks, or civic life, or any other topic which is interesting but related to the locality.
- Exactly four options, all distinct, exactly one correct.
- answer_index is the 1-based position of the correct option.
- explanation should be 1-2 highly interesting short sentences about the question and answer.

{existingQuizzes}

{rejectedQuizzes}

Pick one topic from this bank:
{topicBank}

Reply with ONLY a JSON object, no other text, in this shape:
{"question": "...", "options": ["...", "...", "...", "..."],
"answer_index": 1, "explanation": "..."}
Request ID: {requestId}
$prompt$, 'History, Geography, Food, Festivals, Landmarks, Civic life, Famous people')
ON CONFLICT (key, version) DO NOTHING;

INSERT INTO quiz_prompts (key, version, name, type, prompt_text, topics)
VALUES ('evaluation', 1, 'Quiz Evaluation', 'EVALUATOR', $prompt$Be a quiz evaluator and evaluate the quiz on these following criteria:
- Relevant & High Quality. Should be related to the locality {locality} and should be interesting.
- Accuracy. The question and answer should be 100% accurate.
- Not guessable. The correct answer should not be guessable from the question alone, for example because the question contains or hints at the answer, or because the other options are obviously wrong.

This is the quiz:
{quiz}

Reply with ONLY a JSON object, no other text, in this shape:
{"is_evaluation_passed": true, "rejection_reason": null}
When it fails, rejection_reason is INACCURATE, or LOW_QUALITY for anything else (not relevant,
not interesting, or guessable).
$prompt$, NULL)
ON CONFLICT (key, version) DO NOTHING;
