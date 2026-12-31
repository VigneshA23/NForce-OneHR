-- PRK-01: a payroll run is now OPEN (inputs editable, nothing calculated) -> PROCESSED (Process Payroll
-- has run; can be re-run) -> LOCKED (final; only Unlock reopens it). Replaces DRAFT/SUBMITTED/APPROVED/DISBURSED.

-- Payslips of runs that were already approved/disbursed are published to the employee portal; keep them visible.
UPDATE payslips p
SET released = true
FROM payroll_runs r
WHERE p.payroll_run_id = r.id
  AND r.status IN ('APPROVED', 'DISBURSED');

ALTER TABLE payroll_runs DROP CONSTRAINT IF EXISTS chk_payroll_runs_status;

ALTER TABLE payroll_runs
    ADD COLUMN processed_at timestamptz,
    ADD COLUMN processed_by uuid,
    ADD COLUMN locked_at timestamptz,
    ADD COLUMN locked_by uuid;

-- DRAFT -> PROCESSED. SUBMITTED / APPROVED / DISBURSED -> LOCKED.
UPDATE payroll_runs SET status = 'PROCESSED' WHERE status = 'DRAFT';
UPDATE payroll_runs
SET status = 'LOCKED',
    locked_at = COALESCE(disbursed_at, approved_at, submitted_at, created_at)
WHERE status IN ('SUBMITTED', 'APPROVED', 'DISBURSED');
UPDATE payroll_runs SET processed_at = created_at WHERE status IN ('PROCESSED', 'LOCKED');

ALTER TABLE payroll_runs ALTER COLUMN status SET DEFAULT 'OPEN';
ALTER TABLE payroll_runs
    ADD CONSTRAINT chk_payroll_runs_status CHECK (status IN ('OPEN', 'PROCESSED', 'LOCKED'));

-- Activity panel + unlock history: one row per open / process / step-complete / lock / unlock.
CREATE TABLE payroll_run_events (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    payroll_run_id uuid NOT NULL REFERENCES payroll_runs(id),
    event_type varchar(20) NOT NULL,
    actor_id uuid,
    note text,
    created_at timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT chk_payroll_run_events_type CHECK (event_type IN ('OPENED', 'PROCESSED', 'STEP_COMPLETED', 'LOCKED', 'UNLOCKED'))
);
CREATE INDEX idx_payroll_run_events_run ON payroll_run_events(payroll_run_id, created_at);

-- Carry the existing rollback history over as unlock events ("Unlocks are listed in the run's history, replacing rollback history").
INSERT INTO payroll_run_events (payroll_run_id, event_type, actor_id, note, created_at)
SELECT payroll_run_id, 'UNLOCKED', rolled_back_by, reason, rolled_back_at FROM payroll_run_rollbacks;
