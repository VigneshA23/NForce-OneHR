-- NForce OneHR - Flyway Migration V340
-- WFH-06: HR blocks Work From Home on a date range (audit week, a client visit), for the whole organisation,
-- a location or a department. WFH requests on those dates are refused; requests that were already approved
-- before the blackout existed are flagged to the manager, never cancelled automatically.

CREATE TABLE IF NOT EXISTS wfh_blackouts (
    id          UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    start_date  DATE         NOT NULL,
    end_date    DATE         NOT NULL,
    reason      VARCHAR(500) NOT NULL,
    scope_type  VARCHAR(12)  NOT NULL CHECK (scope_type IN ('ORGANISATION', 'LOCATION', 'DEPARTMENT')),
    -- NULL for the whole organisation; the location or department id otherwise
    scope_id    UUID,
    created_by  UUID         NOT NULL REFERENCES users(id),
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_by  UUID         REFERENCES users(id),
    updated_at  TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT chk_wfh_blackout_dates CHECK (end_date >= start_date),
    CONSTRAINT chk_wfh_blackout_scope CHECK ((scope_type = 'ORGANISATION' AND scope_id IS NULL)
                                           OR (scope_type <> 'ORGANISATION' AND scope_id IS NOT NULL))
);

CREATE INDEX IF NOT EXISTS idx_wfh_blackouts_dates ON wfh_blackouts (start_date, end_date);
