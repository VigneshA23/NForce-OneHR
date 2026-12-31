-- PRK-04: how each joiner / leaver of a payroll run is paid, and Full & Final settlements brought into the run.

-- One row per run and employee that is NOT paid the default way (Pay this month = no row).
CREATE TABLE payroll_run_pay_actions (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    payroll_run_id uuid NOT NULL REFERENCES payroll_runs(id),
    employee_id uuid NOT NULL,
    pay_action varchar(20) NOT NULL,
    comment text,
    -- the PAYOUT hold the HOLD action created at Process Payroll, so it can be released if the action changes
    salary_hold_id uuid,
    updated_by uuid,
    updated_at timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT chk_payroll_run_pay_actions_action CHECK (pay_action IN ('PAY', 'HOLD', 'ARREARS_NEXT')),
    CONSTRAINT uq_payroll_run_pay_actions UNIQUE (payroll_run_id, employee_id)
);
CREATE INDEX idx_payroll_run_pay_actions_run ON payroll_run_pay_actions(payroll_run_id);

-- The run a finalised F&F settlement was added to (null until a Process Payroll picks it up).
ALTER TABLE exit_fnf ADD COLUMN payroll_run_id uuid;

-- Catalog components the settlement lines are posted under on the payslip.
INSERT INTO salary_component_catalog (name, type, prorate_on_lop) VALUES
    ('Full & Final Settlement', 'AD_HOC_EARNING', FALSE),
    ('Full & Final Recovery', 'AD_HOC_DEDUCTION', FALSE)
ON CONFLICT (name) DO NOTHING;
