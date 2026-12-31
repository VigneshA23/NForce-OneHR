-- YE-06: the leave year follows a configurable start month (FiscalYear.containing), like payroll's fiscal year.
-- 1 = January-December, the behaviour before this migration; 4 = April-March. leave_balances.year keeps storing
-- the leave year's START year (a 2026-27 leave year is year 2026), and leave_accrual_credits.month the month's
-- position within the leave year (1 = its first month), so with the default (January) nothing changes.
-- Changing it is refused while balances exist for the current or a later leave year (a conversion is LV-05's job).

CREATE TABLE IF NOT EXISTS leave_settings (
    id                     SMALLINT PRIMARY KEY CHECK (id = 1),
    leave_year_start_month SMALLINT NOT NULL DEFAULT 1 CHECK (leave_year_start_month BETWEEN 1 AND 12),
    updated_by             UUID,
    updated_at             TIMESTAMP NOT NULL DEFAULT now()
);

INSERT INTO leave_settings (id, leave_year_start_month) VALUES (1, 1) ON CONFLICT (id) DO NOTHING;
