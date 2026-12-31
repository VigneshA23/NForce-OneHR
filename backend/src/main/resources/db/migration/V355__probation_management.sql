-- Probation management (QA: there was no way to put an employee on probation).
--
-- employees.probation_end_date / confirmation_date already exist (V196) and are read by leave
-- eligibility (LV-06) and exit notice periods; this migration adds what's needed to manage them:
--   probation_settings   singleton (id 1): the default probation length, per employment type
--                        overrides, reminder lead time, extension cap and auto-confirmation.
--   probation_events     append-only history: set / revised / extended / confirmed.
--   employees.probation_extension_count, probation_reminder_sent_for, probation_due_notified_for
--                        (the last two keep the daily reminder job idempotent per end date).
--
-- Nothing changes for existing employees on release day: no dates are back-filled.

CREATE TABLE IF NOT EXISTS probation_settings (
    id                      SMALLINT  PRIMARY KEY CHECK (id = 1),
    enabled                 BOOLEAN   NOT NULL DEFAULT TRUE,
    default_months          INT       NOT NULL DEFAULT 6 CHECK (default_months BETWEEN 0 AND 24),
    full_time_months        INT       CHECK (full_time_months BETWEEN 0 AND 24),
    part_time_months        INT       CHECK (part_time_months BETWEEN 0 AND 24),
    contract_months         INT       CHECK (contract_months BETWEEN 0 AND 24),
    intern_months           INT       CHECK (intern_months BETWEEN 0 AND 24),
    reminder_days_before    INT       NOT NULL DEFAULT 15 CHECK (reminder_days_before BETWEEN 0 AND 90),
    max_extensions          INT       NOT NULL DEFAULT 2 CHECK (max_extensions BETWEEN 0 AND 10),
    auto_confirm            BOOLEAN   NOT NULL DEFAULT FALSE,
    updated_by              UUID,
    updated_at              TIMESTAMP NOT NULL DEFAULT NOW()
);
INSERT INTO probation_settings (id) VALUES (1) ON CONFLICT (id) DO NOTHING;

CREATE TABLE IF NOT EXISTS probation_events (
    id                UUID         PRIMARY KEY,
    employee_user_id  UUID         NOT NULL,
    event             VARCHAR(30)  NOT NULL,
    old_end_date      DATE,
    new_end_date      DATE,
    confirmation_date DATE,
    note              TEXT,
    actor_id          UUID,
    created_at        TIMESTAMP    NOT NULL DEFAULT NOW()
);
CREATE INDEX IF NOT EXISTS idx_probation_events_employee ON probation_events (employee_user_id, created_at);

ALTER TABLE employees
    ADD COLUMN IF NOT EXISTS probation_extension_count  INT  NOT NULL DEFAULT 0,
    ADD COLUMN IF NOT EXISTS probation_reminder_sent_for DATE,
    ADD COLUMN IF NOT EXISTS probation_due_notified_for  DATE;
