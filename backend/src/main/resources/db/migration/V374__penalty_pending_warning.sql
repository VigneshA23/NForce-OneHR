-- A penalty held back for the buffer period now warns the employee before it applies.
ALTER TABLE penalty_early_warnings DROP CONSTRAINT IF EXISTS penalty_early_warnings_warning_type_check;
ALTER TABLE penalty_early_warnings ADD CONSTRAINT penalty_early_warnings_warning_type_check
    CHECK (warning_type IN ('LATE_ARRIVAL', 'MISSING_LOGS', 'WORK_HOURS_SHORTAGE', 'PENALTY_PENDING'));
