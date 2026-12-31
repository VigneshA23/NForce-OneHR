-- LV-15: negative balance (advance leave beyond the year's entitlement).
--
-- 1. leave_plan_type_rules.negative_balance_limit_days: per leave type in a plan, how far below zero the balance may
--    go once the year's whole entitlement (credits still to come this year included, as since V314) is used.
--    0 = not allowed (the default; nothing changes for existing plans). Regular paid (annual) quota types only.
-- 2. Year end: a balance still negative when the year closes is carried into the next year as days already used
--    (the next year's credits pay it off first). The wizard line and the transfer record how much was carried
--    (advance_days / advance_carried_days); a rollback puts it back.
-- 3. At exit the negative balance is the recovery already flagged to payroll since LV-04 (leave_exit_settlements).

ALTER TABLE leave_plan_type_rules ADD COLUMN negative_balance_limit_days NUMERIC(5,2) NOT NULL DEFAULT 0;
ALTER TABLE leave_plan_type_rules ADD CONSTRAINT chk_leave_plan_type_rules_negative_limit
    CHECK (negative_balance_limit_days BETWEEN 0 AND 365);

ALTER TABLE leave_year_end_run_lines ADD COLUMN advance_days NUMERIC(6,2) NOT NULL DEFAULT 0 CHECK (advance_days >= 0);
ALTER TABLE leave_carry_forward_transfers ADD COLUMN advance_carried_days NUMERIC(6,2) NOT NULL DEFAULT 0
    CHECK (advance_carried_days >= 0);
