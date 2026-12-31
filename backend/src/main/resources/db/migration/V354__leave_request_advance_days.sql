-- Advance leave marker on a leave request: how many of its days were not covered by days already credited
-- (and carried-forward days), i.e. were taken in advance of credits still to come (V314) or beyond them into a
-- negative balance (LV-15). Set when the request is submitted or edited and again when it is approved, so
-- Leave History can show "Paid Leave (Advance)". 0 = a normal request. Existing requests stay 0: what was
-- credited when they were made isn't recorded.
ALTER TABLE leave_requests ADD COLUMN advance_days NUMERIC(5,2) NOT NULL DEFAULT 0;
ALTER TABLE leave_requests ADD CONSTRAINT chk_leave_requests_advance_days CHECK (advance_days >= 0);
