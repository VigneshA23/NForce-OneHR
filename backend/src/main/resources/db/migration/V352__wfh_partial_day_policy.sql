-- NForce OneHR - Flyway Migration V341
-- WFH-07: the Partial Day allowance moves out of Java (PARTIAL_DAY_MONTHLY_LIMIT_HOURS = 2) into the
-- same policy HR already edits for Work From Home. Every existing policy gets 120 minutes a month,
-- all three modes and no notice rule, so nothing changes on release. NULL minutes means unlimited.

ALTER TABLE wfh_policies
    ADD COLUMN IF NOT EXISTS partial_day_monthly_minutes   INTEGER CHECK (partial_day_monthly_minutes IS NULL OR partial_day_monthly_minutes >= 0),
    ADD COLUMN IF NOT EXISTS allow_late_arrive             BOOLEAN NOT NULL DEFAULT TRUE,
    ADD COLUMN IF NOT EXISTS allow_intervening_timeoff     BOOLEAN NOT NULL DEFAULT TRUE,
    ADD COLUMN IF NOT EXISTS allow_leaving_early           BOOLEAN NOT NULL DEFAULT TRUE,
    ADD COLUMN IF NOT EXISTS partial_day_notice_days       INTEGER NOT NULL DEFAULT 0 CHECK (partial_day_notice_days >= 0);

UPDATE wfh_policies SET partial_day_monthly_minutes = 120 WHERE partial_day_monthly_minutes IS NULL;
