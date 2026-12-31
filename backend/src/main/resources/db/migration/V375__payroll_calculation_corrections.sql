-- Payroll calculation corrections. Additive only: existing payslips, arrears and review items keep their values.

-- The review decision that was in effect when the employee's payslip was last calculated. A later change that alters
-- loss of pay is refused at lock until the payroll is processed again. NULL = recorded before this column existed.
ALTER TABLE payroll_run_review_items ADD COLUMN IF NOT EXISTS applied_decision varchar(20);

-- Arrears: the loss of pay reversal request they pay back (one row per request) and the days they give back.
ALTER TABLE arrears ADD COLUMN IF NOT EXISTS source_id uuid;
ALTER TABLE arrears ADD COLUMN IF NOT EXISTS days numeric(6,2);
CREATE UNIQUE INDEX IF NOT EXISTS uq_arrears_source_id ON arrears (source_id) WHERE source_id IS NOT NULL;
CREATE INDEX IF NOT EXISTS idx_arrears_source_cycle ON arrears (source_cycle_start, source_cycle_end);

-- Payslips: how the figures were reached (salary per part of the month, unpaid leave days per request, dated loss of
-- pay). NULL = calculated before this column existed: the whole month at one salary, and unpaid leave charged in full
-- in the cycle it started in.
ALTER TABLE payslips ADD COLUMN IF NOT EXISTS calculation_details text;
-- The amount that was paid when the payslip was marked as paid, so a later recalculation shows the difference.
ALTER TABLE payslips ADD COLUMN IF NOT EXISTS paid_amount numeric(14,2);

ALTER TABLE payroll_run_events DROP CONSTRAINT IF EXISTS chk_payroll_run_events_type;
ALTER TABLE payroll_run_events ADD CONSTRAINT chk_payroll_run_events_type
    CHECK (event_type IN ('OPENED', 'PROCESSED', 'STEP_COMPLETED', 'LOCKED', 'UNLOCKED', 'PAYSLIP_RECALCULATED'));
