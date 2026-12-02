-- NForce OneHR - Flyway Migration V331
-- WFH-03: one Work From Home request can cover a date range (a whole week). Each date stays its own
-- attendance_requests row, so the team calendar, the "WFH / On duty" card and everything else that
-- reads WFH by date keep working unchanged. request_group_id ties the days of one submission
-- together, so the employee submitted one request and the manager can approve all of its days or
-- only some of them. NULL for every request made before this, and for Partial Day.

ALTER TABLE attendance_requests
    ADD COLUMN IF NOT EXISTS request_group_id UUID;

CREATE INDEX IF NOT EXISTS idx_attendance_requests_group
    ON attendance_requests (request_group_id)
    WHERE request_group_id IS NOT NULL;
