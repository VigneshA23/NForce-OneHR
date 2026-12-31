-- YE-03 enhancement: a multi-day leave request may start in the second half of its first day and/or end after
-- the first half of its last day (e.g. leave the afternoon of day 1, return the morning of the last day).
-- start_session = 'SECOND_HALF' -> the first date counts 0.5; end_session = 'FIRST_HALF' -> the last date counts 0.5.
-- Null = that date is a full day (every existing row). Single-date half days keep using is_half_day /
-- half_day_session (V204). The per-date days themselves are in day_counts (V323), which every balance,
-- year split and cancellation already reads.

ALTER TABLE leave_requests
    ADD COLUMN IF NOT EXISTS start_session VARCHAR(20),
    ADD COLUMN IF NOT EXISTS end_session VARCHAR(20);

DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'chk_leave_requests_start_session') THEN
        ALTER TABLE leave_requests
            ADD CONSTRAINT chk_leave_requests_start_session CHECK (start_session IS NULL OR start_session = 'SECOND_HALF');
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'chk_leave_requests_end_session') THEN
        ALTER TABLE leave_requests
            ADD CONSTRAINT chk_leave_requests_end_session CHECK (end_session IS NULL OR end_session = 'FIRST_HALF');
    END IF;
END $$;
