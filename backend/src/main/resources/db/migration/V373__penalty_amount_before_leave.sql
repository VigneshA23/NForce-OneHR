-- A penalty that approved leave reduced (half day, hours) or reversed (full day) remembers the amount it had before,
-- so cancelling that leave can put it back. NULL = leave never changed it, or it has been put back in full, or
-- something other than leave (manager cancel, regularization, dispute, HR waive) reversed it since.
ALTER TABLE attendance_penalties ADD COLUMN IF NOT EXISTS deduction_days_before_leave NUMERIC(4,2);

-- Penalties reversed by a leave approval before this column existed: their last change was that reversal, so the
-- amount they had is still their deduction_days. Lets cancelling that leave restore them too.
UPDATE attendance_penalties
SET deduction_days_before_leave = deduction_days
WHERE status = 'REVERSED'
  AND deduction_days_before_leave IS NULL
  AND deduction_days IS NOT NULL
  AND (cancellation_reason LIKE 'Leave approved for %' OR cancellation_reason LIKE 'Leave cancellation recalled for %');
