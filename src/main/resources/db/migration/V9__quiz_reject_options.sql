-- Two more choices for an admin rejecting a quiz:
-- 1. the reason OTHER (with a note), which V8 had removed;
-- 2. the low quality sub-reason for options that are inconsistent with each other.
-- Safe to re-run; backwards compatible (it only allows more values).

ALTER TABLE quizzes DROP CONSTRAINT IF EXISTS quizzes_rejection_reason_check;
ALTER TABLE quizzes ADD CONSTRAINT quizzes_rejection_reason_check
    CHECK (rejection_reason IS NULL OR rejection_reason IN
        ('INACCURATE', 'LOW_QUALITY', 'DUPLICATE', 'OTHER'));

ALTER TABLE quizzes DROP CONSTRAINT IF EXISTS quizzes_rejection_sub_reason_check;
ALTER TABLE quizzes ADD CONSTRAINT quizzes_rejection_sub_reason_check
    CHECK (rejection_sub_reason IS NULL OR rejection_sub_reason IN
        ('INACCURATE_ANSWER', 'INACCURATE_QUESTION', 'INACCURATE_DESCRIPTION', 'INACCURATE_LOCALITY',
         'DUPLICATE_QUIZ', 'LOW_QUALITY_GENERIC_FACT', 'LOW_QUALITY_ANSWER_IN_QUESTION',
         'LOW_QUALITY_VERY_HARD', 'LOW_QUALITY_INCONSISTENT_OPTIONS'));
