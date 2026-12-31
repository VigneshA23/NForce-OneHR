-- A leave year can never give more than its quota (replaces LV-15's "below zero beyond the whole year").
--
-- 1. "Below zero up to" (leave_plan_type_rules.negative_balance_limit_days) now caps advance leave: how much of the
--    year's credits still to come may be taken before they are credited. It is never more than the type's days, and 0
--    when the type is credited all at once (YEARLY at the START of the year: nothing is left to come). Until now every
--    monthly / quarterly / half-yearly type could take ALL the year's remaining credits in advance, plus this limit on
--    top. Existing rules keep that advance room: their limit becomes the type's days (the cap does the rest).
-- 2. Days taken in advance whose credits will never arrive (a paused credit, a smaller plan, a removed type, an exit)
--    are a leave debt. Payroll shows it as a review item; HR marks it loss of pay or waives it. The decision is stored
--    here, per run, because review items are rebuilt on every Process Payroll; it is applied to the balance when the
--    run is locked (applied_at) and undone when it is unlocked.
-- 3. A debt is no longer moved into next year at year end (the wizard keeps rolling back older moves).
-- 4. leave_balances.uncovered_notified_days: what the employee was last told is uncovered on approved future leave,
--    so the nightly check notifies once per increase.

UPDATE leave_plan_type_rules r
SET negative_balance_limit_days = CASE
        WHEN r.credit_frequency = 'YEARLY' AND r.credit_timing = 'START' THEN 0
        ELSE LEAST(COALESCE(r.days, 0), 365)
    END
FROM leave_types t
WHERE t.id = r.leave_type_id
  AND t.classification = 'PAID'
  AND t.entitlement_basis = 'ANNUAL'
  AND t.code NOT IN ('COMP_OFF', 'OPTIONAL_HOLIDAY')
  AND r.entitlement_mode = 'QUOTA';

CREATE TABLE leave_debt_settlements (
    id               UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    payroll_run_id   UUID          NOT NULL REFERENCES payroll_runs(id) ON DELETE CASCADE,
    employee_user_id UUID          NOT NULL,
    leave_type_id    UUID          NOT NULL REFERENCES leave_types(id),
    year             INTEGER       NOT NULL,
    days             NUMERIC(6, 2) NOT NULL CHECK (days > 0),
    decision         VARCHAR(10)   NOT NULL CHECK (decision IN ('MARK_LOP', 'WAIVE')),
    comment          TEXT,
    decided_by       UUID,
    decided_at       TIMESTAMP     NOT NULL DEFAULT now(),
    applied_at       TIMESTAMP,
    CONSTRAINT uq_leave_debt_settlement UNIQUE (payroll_run_id, employee_user_id, leave_type_id, year)
);
CREATE INDEX idx_leave_debt_settlement_employee ON leave_debt_settlements(employee_user_id, leave_type_id, year);

ALTER TABLE leave_balances ADD COLUMN uncovered_notified_days NUMERIC(6, 2) NOT NULL DEFAULT 0;

-- The loss of pay a run charges for leave debts is part of computed_lop_days (it is paid less), but it isn't an
-- absence in that cycle, so the accrual pause rule leaves it out (otherwise it could pause the next credit and so
-- create a new debt).
ALTER TABLE payroll_lop_calculations ADD COLUMN leave_debt_lop_days NUMERIC(6, 2) NOT NULL DEFAULT 0;

ALTER TABLE payroll_run_review_items DROP CONSTRAINT chk_payroll_review_step_type;
ALTER TABLE payroll_run_review_items ADD CONSTRAINT chk_payroll_review_step_type
    CHECK (step_type IN ('LEAVE_APPLIED', 'NO_ATTENDANCE', 'LEAVE_DEBT'));
ALTER TABLE payroll_run_review_items DROP CONSTRAINT chk_payroll_review_source_type;
ALTER TABLE payroll_run_review_items ADD CONSTRAINT chk_payroll_review_source_type
    CHECK (source_type IN ('LEAVE_UNPAID', 'PENALTY', 'NO_ATTENDANCE', 'LEAVE_DEBT'));

ALTER TABLE leave_ledger_entries DROP CONSTRAINT chk_leave_ledger_type;
ALTER TABLE leave_ledger_entries ADD CONSTRAINT chk_leave_ledger_type CHECK (entry_type IN ('OPENING','ACCRUAL','AVAILED',
    'CANCELLED','PENALTY','CARRY_FORWARD','LAPSE','ENCASHMENT','ADJUSTMENT','DEBT_SETTLED'));
