-- LV-14: optional (restricted) holidays.
--
-- 1. A holiday can be marked optional. An optional holiday is NOT a non-working day for everyone at its location:
--    attendance, penalization, overtime, comp-off and leave day counts skip it, except for employees who took it.
-- 2. Each location allows up to N optional holidays per employee per calendar year, and says whether taking one
--    needs manager approval (no row = none allowed, approval needed).
-- 3. Employees take an optional holiday through the leave flow, with the built-in "Optional Holiday" leave type
--    (paid, no balance, outside leave plans). The request records which holiday it is for. Once approved it is
--    approved leave, which attendance and penalization already treat as a day off.

ALTER TABLE holidays ADD COLUMN IF NOT EXISTS is_optional BOOLEAN NOT NULL DEFAULT FALSE;

CREATE TABLE location_optional_holiday_settings (
    location_id    UUID        PRIMARY KEY REFERENCES locations(id) ON DELETE CASCADE,
    per_year       INTEGER     NOT NULL DEFAULT 0 CHECK (per_year BETWEEN 0 AND 366),
    needs_approval BOOLEAN     NOT NULL DEFAULT TRUE,
    updated_by     UUID        REFERENCES users(id),
    updated_at     TIMESTAMPTZ NOT NULL DEFAULT now()
);

ALTER TABLE leave_requests ADD COLUMN IF NOT EXISTS holiday_id UUID REFERENCES holidays(id) ON DELETE SET NULL;
CREATE INDEX IF NOT EXISTS idx_leave_requests_holiday ON leave_requests (holiday_id) WHERE holiday_id IS NOT NULL;

INSERT INTO leave_types (code, name, classification, system_key)
SELECT 'OPTIONAL_HOLIDAY', 'Optional Holiday', 'PAID', 'OPT_HOL'
WHERE NOT EXISTS (SELECT 1 FROM leave_types WHERE code = 'OPTIONAL_HOLIDAY' OR system_key = 'OPT_HOL');
