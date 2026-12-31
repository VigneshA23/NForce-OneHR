-- Onboarding tasks that will never be done (the employee is leaving) can be marked Not Applicable.
ALTER TABLE onboarding_checklist_items ADD COLUMN not_applicable BOOLEAN NOT NULL DEFAULT FALSE;

-- Company policy: every shift has a standard 1-hour break. 0 is kept: it was entered deliberately.
UPDATE shift_versions SET break_minutes = 60 WHERE break_minutes IS NULL;
