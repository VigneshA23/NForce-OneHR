-- US-E06: notice served, shortfall and buyout / recovery calculation for an exit.
-- Additive and idempotent. exit_settings gains the pay component used for the per-day rate and the leave-adjustment
-- policy; exit_cases stores the calculation (so it is reproducible and auditable); exit_settlement_lines is the
-- hand-off to Final Settlement: one DEDUCTION line per case when there is an amount to recover.

ALTER TABLE exit_settings
    ADD COLUMN IF NOT EXISTS buyout_basis            VARCHAR(10) NOT NULL DEFAULT 'BASIC',
    ADD COLUMN IF NOT EXISTS allow_leave_adjustment  BOOLEAN     NOT NULL DEFAULT FALSE,
    ADD COLUMN IF NOT EXISTS leave_adjust_type_id    UUID;

ALTER TABLE exit_cases
    ADD COLUMN IF NOT EXISTS notice_served_days   INT,
    ADD COLUMN IF NOT EXISTS shortfall_days       INT,
    ADD COLUMN IF NOT EXISTS leave_adjusted_days  NUMERIC(6,1) NOT NULL DEFAULT 0,
    ADD COLUMN IF NOT EXISTS leave_adjust_type_id UUID,
    ADD COLUMN IF NOT EXISTS leave_adjust_year    INT,
    ADD COLUMN IF NOT EXISTS net_shortfall_days   NUMERIC(6,1),
    ADD COLUMN IF NOT EXISTS buyout_basis         VARCHAR(10),
    ADD COLUMN IF NOT EXISTS per_day_pay          NUMERIC(14,2),
    ADD COLUMN IF NOT EXISTS recovery_amount      NUMERIC(14,2) NOT NULL DEFAULT 0,
    ADD COLUMN IF NOT EXISTS shortfall_waived     BOOLEAN       NOT NULL DEFAULT FALSE,
    ADD COLUMN IF NOT EXISTS waiver_reason        TEXT,
    ADD COLUMN IF NOT EXISTS waived_by            UUID,
    ADD COLUMN IF NOT EXISTS waived_at            TIMESTAMP,
    ADD COLUMN IF NOT EXISTS pay_missing          BOOLEAN       NOT NULL DEFAULT FALSE,
    ADD COLUMN IF NOT EXISTS notice_calculated_at TIMESTAMP;

DO $$ BEGIN
    ALTER TABLE exit_settings ADD CONSTRAINT chk_exit_buyout_basis CHECK (buyout_basis IN ('BASIC','GROSS'));
EXCEPTION WHEN duplicate_object THEN NULL; END $$;

CREATE TABLE IF NOT EXISTS exit_settlement_lines (
    id          UUID PRIMARY KEY,
    case_id     UUID          NOT NULL REFERENCES exit_cases(id) ON DELETE CASCADE,
    line_type   VARCHAR(30)   NOT NULL,
    direction   VARCHAR(10)   NOT NULL DEFAULT 'DEDUCTION',
    description VARCHAR(300)  NOT NULL,
    amount      NUMERIC(14,2) NOT NULL,
    created_at  TIMESTAMP     NOT NULL DEFAULT NOW(),
    updated_at  TIMESTAMP     NOT NULL DEFAULT NOW(),
    CONSTRAINT chk_exit_settlement_direction CHECK (direction IN ('DEDUCTION','EARNING')),
    CONSTRAINT uq_exit_settlement_line UNIQUE (case_id, line_type)
);
CREATE INDEX IF NOT EXISTS idx_exit_settlement_case ON exit_settlement_lines (case_id);
