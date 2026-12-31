-- LV-08: withdraw a pending leave request, cancel an approved one (all of it or the first / last days).
--
-- leave_requests.status gains two values (no CHECK constraint exists on it):
--   WITHDRAWN  the employee withdrew the request while it was still pending.
--   CANCELLED  every day of an approved request was cancelled.
-- An approved request whose cancellation is waiting for the manager stays APPROVED (it still counts as leave
-- everywhere until the cancellation is approved); the API shows it as CANCEL_REQUESTED.
--
-- leave_cancellations: one row per cancellation of an approved request.
--   cancel_from / cancel_to   the dates cancelled (the whole range, or days at its start or end).
--   days                      the days given back (filled when applied; the requested figure before that).
--   status                    PENDING (waiting for the manager), APPROVED, REJECTED or WITHDRAWN (the employee
--                             changed their mind before the manager decided).
--   auto_approved             applied at once because the employee's leave plan approves cancellations itself.
--   by_hr                     cancelled by HR (leave already started or in the past; a reason is required).
--   payroll_flag              when the cancelled dates fall in a payroll cycle that is no longer a draft:
--                             ARREARS (unpaid leave in an approved / disbursed run: arrears_id owed to the
--                             employee in the next run), REVIEW (the run is submitted: roll it back and
--                             regenerate), NO_PAY_CHANGE (paid leave: pay was not affected). Null = no locked run.
-- At most one PENDING cancellation per request.
--
-- leave_plans.cancellation_auto_approve: the plan's employees' cancellations of future approved leave are
-- approved at once instead of going to their manager. Off for every existing plan.
--
-- arrears.source_type gains LEAVE_CANCEL (no CHECK constraint exists on it).
--
-- Rollback: UPDATE leave_requests SET status = 'APPROVED' WHERE status = 'CANCELLED' (balances stay restored);
-- UPDATE leave_requests SET status = 'PENDING' WHERE status = 'WITHDRAWN'; drop leave_cancellations and
-- leave_plans.cancellation_auto_approve.

ALTER TABLE leave_plans ADD COLUMN cancellation_auto_approve BOOLEAN NOT NULL DEFAULT FALSE;

CREATE TABLE leave_cancellations (
    id               UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    leave_request_id UUID          NOT NULL REFERENCES leave_requests(id) ON DELETE CASCADE,
    cancel_from      DATE          NOT NULL,
    cancel_to        DATE          NOT NULL,
    days             NUMERIC(6, 2) NOT NULL DEFAULT 0,
    status           VARCHAR(10)   NOT NULL DEFAULT 'PENDING',
    auto_approved    BOOLEAN       NOT NULL DEFAULT FALSE,
    by_hr            BOOLEAN       NOT NULL DEFAULT FALSE,
    reason           TEXT          NOT NULL,
    requested_by     UUID          NOT NULL,
    requested_at     TIMESTAMP     NOT NULL DEFAULT now(),
    decided_by       UUID,
    decided_at       TIMESTAMP,
    decision_reason  TEXT,
    payroll_flag     VARCHAR(14),
    payroll_note     TEXT,
    arrears_id       UUID REFERENCES arrears(id),
    CONSTRAINT chk_leave_cancellations_status CHECK (status IN ('PENDING', 'APPROVED', 'REJECTED', 'WITHDRAWN')),
    CONSTRAINT chk_leave_cancellations_range CHECK (cancel_to >= cancel_from),
    CONSTRAINT chk_leave_cancellations_payroll CHECK (payroll_flag IS NULL OR payroll_flag IN ('ARREARS', 'REVIEW', 'NO_PAY_CHANGE'))
);

CREATE INDEX idx_leave_cancellations_request ON leave_cancellations(leave_request_id);
CREATE INDEX idx_leave_cancellations_status ON leave_cancellations(status);
CREATE UNIQUE INDEX uq_leave_cancellations_one_pending ON leave_cancellations(leave_request_id) WHERE status = 'PENDING';
