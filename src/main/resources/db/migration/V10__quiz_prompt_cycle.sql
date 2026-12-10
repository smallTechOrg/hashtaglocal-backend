-- Generator prompts are picked at random, each once per cycle.
ALTER TABLE quiz_prompts
    ADD COLUMN IF NOT EXISTS used_in_cycle BOOLEAN NOT NULL DEFAULT FALSE;
