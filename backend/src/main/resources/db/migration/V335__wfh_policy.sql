-- NForce OneHR - Flyway Migration V335
-- WFH-01: Work From Home rules configured by HR instead of fixed in code. Until now
-- AttendanceRequestService carried WFH_MONTHLY_LIMIT_DAYS = 2 and WFH_PRIOR_NOTICE_DAYS = 2.
-- Those constants become the seeded default policy below, so nothing changes on release: month
-- limit 2, 2 calendar days' notice, no back-dating, all three durations, manager approval, no
-- restricted days, and an over-limit request is blocked.
--
-- A policy row has a name and an is_default flag so that WFH-02 can add more policies and assign
-- them by rule later. Exactly one row may be the default.

CREATE TABLE IF NOT EXISTS wfh_policies (
    id                          UUID          PRIMARY KEY DEFAULT gen_random_uuid(),
    name                        VARCHAR(150)  NOT NULL,
    is_default                  BOOLEAN       NOT NULL DEFAULT FALSE,

    -- Limits in days (a half day counts 0.5). NULL means unlimited.
    limit_per_week              NUMERIC(5,2)  CHECK (limit_per_week  IS NULL OR limit_per_week  >= 0),
    limit_per_month             NUMERIC(5,2)  CHECK (limit_per_month IS NULL OR limit_per_month >= 0),
    limit_per_year              NUMERIC(6,2)  CHECK (limit_per_year  IS NULL OR limit_per_year  >= 0),

    -- Minimum notice before the WFH date, and how far back a request may be dated (0 = none).
    notice_days                 INTEGER       NOT NULL DEFAULT 0 CHECK (notice_days >= 0),
    notice_day_type             VARCHAR(10)   NOT NULL DEFAULT 'CALENDAR' CHECK (notice_day_type IN ('CALENDAR', 'WORKING')),
    back_dated_days             INTEGER       NOT NULL DEFAULT 0 CHECK (back_dated_days >= 0),

    -- Which durations an employee may request.
    allow_full_day              BOOLEAN       NOT NULL DEFAULT TRUE,
    allow_first_half            BOOLEAN       NOT NULL DEFAULT TRUE,
    allow_second_half           BOOLEAN       NOT NULL DEFAULT TRUE,

    approval_mode               VARCHAR(30)   NOT NULL DEFAULT 'MANAGER_APPROVAL'
        CHECK (approval_mode IN ('MANAGER_APPROVAL', 'AUTO_APPROVE', 'AUTO_APPROVE_WITHIN_LIMITS')),

    -- Comma separated day names (MONDAY,FRIDAY), and the anti-sandwich rules around holidays.
    restricted_weekdays         VARCHAR(80)   NOT NULL DEFAULT '',
    restrict_day_before_holiday BOOLEAN       NOT NULL DEFAULT FALSE,
    restrict_day_after_holiday  BOOLEAN       NOT NULL DEFAULT FALSE,

    over_limit_behaviour        VARCHAR(30)   NOT NULL DEFAULT 'BLOCK'
        CHECK (over_limit_behaviour IN ('BLOCK', 'ALLOW_WITH_JUSTIFICATION')),

    created_at                  TIMESTAMP     NOT NULL DEFAULT now(),
    updated_at                  TIMESTAMP     NOT NULL DEFAULT now(),
    updated_by                  UUID
);

CREATE UNIQUE INDEX IF NOT EXISTS uq_wfh_policies_single_default ON wfh_policies (is_default) WHERE is_default;

INSERT INTO wfh_policies (name, is_default, limit_per_month, notice_days, notice_day_type, back_dated_days)
SELECT 'Default WFH policy', TRUE, 2, 2, 'CALENDAR', 0
WHERE NOT EXISTS (SELECT 1 FROM wfh_policies WHERE is_default);

-- What a request records about the policy decision made when it was submitted.
ALTER TABLE attendance_requests
    ADD COLUMN IF NOT EXISTS wfh_over_limit               BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN IF NOT EXISTS wfh_over_limit_justification TEXT,
    ADD COLUMN IF NOT EXISTS auto_approved                BOOLEAN NOT NULL DEFAULT FALSE;
