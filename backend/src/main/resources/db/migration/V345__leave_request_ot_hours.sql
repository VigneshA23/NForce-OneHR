-- Comp-Off leave requests declare the overtime hours the employee worked (validated against their comp-off claims).
ALTER TABLE leave_requests ADD COLUMN IF NOT EXISTS ot_hours NUMERIC(5,2);
