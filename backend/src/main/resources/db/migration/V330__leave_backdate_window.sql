-- LV-09: back-dated leave within a window set per leave type in the plan.
--
-- leave_plan_type_rules.backdate_window_days: leave of this type may start up to this many days before the day it
-- is applied for (e.g. Sick 7, Annual 0). Null or 0 = not back-dated at all (the behaviour before LV-09).
-- Notice rules don't apply to a back-dated request. When a back-dated request's days fall in a payroll run that is
-- past draft (submitted, approved or disbursed), only HR (leave:APPROVE:ALL) can approve it. Approval re-checks the
-- attendance penalties of those days, as for any approval, so a no-attendance penalty is reversed.
--
-- Rollback: drop the column.

ALTER TABLE leave_plan_type_rules ADD COLUMN backdate_window_days INTEGER;
ALTER TABLE leave_plan_type_rules ADD CONSTRAINT chk_leave_plan_type_rules_backdate
    CHECK (backdate_window_days IS NULL OR backdate_window_days BETWEEN 0 AND 365);
