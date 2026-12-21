-- Changing the leave-year start month after balances exist (the guided conversion YE-06 left for later).
-- A change makes leave year from_year and later start in start_month; the year before it (reshaped_year) is stretched
-- or shrunk to end the day before (old_end -> new_end), so it has 1 to 23 months. leave_settings.leave_year_start_month
-- stays the month of the years before the first applied change. Leave years keep being identified by their start year.
-- Approved leave dated in the moved window is moved between the two years' balances (ledger type YEAR_CHANGE) and
-- credits are re-worked month by month; an UNDONE change no longer counts.

CREATE TABLE IF NOT EXISTS leave_year_changes (
    id                   UUID        PRIMARY KEY,
    from_year            INTEGER     NOT NULL,
    start_month          SMALLINT    NOT NULL CHECK (start_month BETWEEN 1 AND 12),
    previous_start_month SMALLINT    NOT NULL CHECK (previous_start_month BETWEEN 1 AND 12),
    reshaped_year        INTEGER     NOT NULL,
    old_end              DATE        NOT NULL,
    new_end              DATE        NOT NULL,
    status               VARCHAR(10) NOT NULL DEFAULT 'APPLIED',
    reason               TEXT,
    summary              JSONB,
    created_by           UUID,
    created_at           TIMESTAMP   NOT NULL DEFAULT now(),
    undone_by            UUID,
    undone_at            TIMESTAMP,
    CONSTRAINT chk_leave_year_change_status CHECK (status IN ('APPLIED', 'UNDONE')),
    CONSTRAINT chk_leave_year_change_reshaped CHECK (reshaped_year = from_year - 1)
);
-- Only one applied change per leave year (an undone one may be followed by another).
CREATE UNIQUE INDEX IF NOT EXISTS uq_leave_year_changes_applied ON leave_year_changes (from_year) WHERE status = 'APPLIED';

-- A stretched year has up to 23 months, numbered by position.
ALTER TABLE leave_accrual_credits DROP CONSTRAINT IF EXISTS leave_accrual_credits_month_check;
ALTER TABLE leave_accrual_credits ADD CONSTRAINT leave_accrual_credits_month_check CHECK (month BETWEEN 1 AND 23);

ALTER TABLE leave_ledger_entries DROP CONSTRAINT chk_leave_ledger_type;
ALTER TABLE leave_ledger_entries ADD CONSTRAINT chk_leave_ledger_type CHECK (entry_type IN ('OPENING','ACCRUAL','AVAILED',
    'CANCELLED','PENALTY','CARRY_FORWARD','LAPSE','ENCASHMENT','ADJUSTMENT','DEBT_SETTLED','YEAR_CHANGE'));
