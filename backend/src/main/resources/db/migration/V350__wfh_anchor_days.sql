-- NForce OneHR - Flyway Migration V339
-- WFH-05: hybrid roster. HR or a manager sets the anchor days (the days a group is expected in the office) for a
-- team (a manager's direct reports), a department or a location. A WFH request on an anchor day needs an
-- exception reason and is flagged to the approver; REMOTE work-mode employees are exempt.

CREATE TABLE IF NOT EXISTS wfh_anchor_rules (
    id           UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    scope_type   VARCHAR(12)  NOT NULL CHECK (scope_type IN ('TEAM', 'DEPARTMENT', 'LOCATION')),
    -- TEAM: the manager's user id; DEPARTMENT / LOCATION: that record's id
    scope_id     UUID         NOT NULL,
    -- comma separated java.time.DayOfWeek names, e.g. TUESDAY,THURSDAY
    anchor_days  VARCHAR(80)  NOT NULL,
    created_by   UUID         NOT NULL REFERENCES users(id),
    created_at   TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_by   UUID         REFERENCES users(id),
    updated_at   TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT uq_wfh_anchor_scope UNIQUE (scope_type, scope_id)
);

ALTER TABLE attendance_requests
    ADD COLUMN IF NOT EXISTS anchor_day              BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN IF NOT EXISTS anchor_exception_reason TEXT;
