-- Generator prompts can be deleted from the ops portal. Quizzes keep pointing at the prompt version
-- that wrote them, so a deleted prompt keeps its rows: it is switched off and hidden, not removed.
ALTER TABLE quiz_prompts
    ADD COLUMN IF NOT EXISTS deleted_at TIMESTAMP;
