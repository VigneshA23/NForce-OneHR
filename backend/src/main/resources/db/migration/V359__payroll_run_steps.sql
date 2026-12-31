-- PRK-02: the six guided input steps of a payroll run, with completion tracking, and a separate Bonus list.

CREATE TABLE payroll_run_steps (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    payroll_run_id uuid NOT NULL REFERENCES payroll_runs(id),
    step_key varchar(30) NOT NULL,
    status varchar(15) NOT NULL DEFAULT 'NOT_STARTED',
    last_changed_at timestamptz,
    last_changed_by uuid,
    completed_at timestamptz,
    completed_by uuid,
    CONSTRAINT chk_payroll_run_steps_key CHECK (step_key IN
        ('LEAVE_ATTENDANCE', 'JOINERS_EXITS', 'BONUS_REVISIONS_OT', 'REIMBURSEMENT_ADHOC', 'HOLDS_ARREARS', 'OVERRIDE')),
    CONSTRAINT chk_payroll_run_steps_status CHECK (status IN ('NOT_STARTED', 'IN_PROGRESS', 'COMPLETED')),
    CONSTRAINT uq_payroll_run_steps UNIQUE (payroll_run_id, step_key)
);

-- Bonus has its own list instead of sharing the Adhoc Payments screen; everything added so far stays an ad-hoc payment.
ALTER TABLE ad_hoc_payments
    ADD COLUMN payment_kind varchar(10) NOT NULL DEFAULT 'ADHOC',
    ADD CONSTRAINT chk_ad_hoc_payments_kind CHECK (payment_kind IN ('ADHOC', 'BONUS'));
