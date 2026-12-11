-- Penalties held back by a policy's buffer period were never applied: the policy is evaluated once,
-- when an exception is first detected, and the nightly job finds each exception the night after it
-- happens - inside a 2-day buffer. Nothing came back to it once the buffer ended (missing from 24 Nov 2026).

-- 1. Remember which occurrences were held back, and from when the penalty is due.
ALTER TABLE attendance_exceptions ADD COLUMN IF NOT EXISTS penalty_due_on DATE;
CREATE INDEX IF NOT EXISTS idx_attendance_exceptions_penalty_due
    ON attendance_exceptions (employee_user_id, penalty_due_on) WHERE penalty_due_on IS NOT NULL;

-- 2. Penalty emails move to a paced nightly queue. Every existing penalty was already emailed
--    (or attempted) when it was created, so it is marked as notified: nobody gets an old email again.
ALTER TABLE attendance_penalties ADD COLUMN IF NOT EXISTS notified_at TIMESTAMPTZ;
UPDATE attendance_penalties SET notified_at = created_at WHERE notified_at IS NULL;
CREATE INDEX IF NOT EXISTS idx_attendance_penalties_unnotified
    ON attendance_penalties (created_at) WHERE notified_at IS NULL;

-- 3. Back-fill: an occurrence with no penalty that was first detected while still inside the longest
--    configured buffer may have been held back. Queue it for one re-evaluation within the 60-day
--    lookback. The re-check applies the policy as it stands: ones the policy does not penalise
--    (exempt, disabled section, not an employee, ...) simply come out with no penalty again.
UPDATE attendance_exceptions e
SET penalty_due_on = e.exception_date
WHERE e.exception_date >= CURRENT_DATE - 60
  AND (e.created_at AT TIME ZONE 'Asia/Kolkata')::date
        < e.exception_date + (SELECT COALESCE(MAX(buffer_period_days), 0) FROM penalization_policy_versions)
  AND NOT EXISTS (SELECT 1 FROM attendance_penalties p
                  WHERE p.employee_user_id = e.employee_user_id
                    AND p.incident_date = e.exception_date
                    AND p.discrepancy_type = e.exception_type);
