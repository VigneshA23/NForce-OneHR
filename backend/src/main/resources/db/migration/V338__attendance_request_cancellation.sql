-- NForce OneHR - Flyway Migration V338
-- WFH-04: an employee can withdraw a pending WFH / Partial Day request, or cancel an approved one that is
-- still ahead of them; HR can cancel one whose date has passed. Two new statuses, neither of which counts
-- against the quota (the usage totals only skip REJECTED, WITHDRAWN and CANCELLED), and who/when/why.

ALTER TABLE attendance_requests DROP CONSTRAINT IF EXISTS attendance_requests_status_check;
ALTER TABLE attendance_requests
    ADD CONSTRAINT attendance_requests_status_check
    CHECK (status IN ('PENDING', 'APPROVED', 'REJECTED', 'WITHDRAWN', 'CANCELLED'));

ALTER TABLE attendance_requests
    ADD COLUMN IF NOT EXISTS cancelled_by     UUID REFERENCES users(id),
    ADD COLUMN IF NOT EXISTS cancelled_at     TIMESTAMPTZ,
    ADD COLUMN IF NOT EXISTS cancel_reason    TEXT,
    -- the status the request had when it was withdrawn or cancelled (PENDING or APPROVED)
    ADD COLUMN IF NOT EXISTS status_before_cancel VARCHAR(20);
