-- karma_transactions.type gained QUIZ_CORRECT (karma for a correct daily-quiz answer). Hibernate
-- created karma_transactions_type_check from the old KarmaTransactionType, so inserts with the new
-- value would be rejected (and the whole quiz attempt rolled back). Rebuild it from the current
-- enum values. Safe to re-run.
ALTER TABLE karma_transactions DROP CONSTRAINT IF EXISTS karma_transactions_type_check;
ALTER TABLE karma_transactions ADD CONSTRAINT karma_transactions_type_check
    CHECK (type IN ('REPORT', 'VERIFY', 'REPORTED_ISSUE_VERIFIED', 'RESOLVE', 'DAILY_LOGIN',
                    'QUIZ_CORRECT'));
