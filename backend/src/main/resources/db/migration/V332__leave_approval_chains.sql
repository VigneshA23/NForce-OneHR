-- LV-12: multi-level leave approval with SLA escalation and delegation.
--
-- 1. Workflow Studio rules (approval_rules) gain request type LEAVE. A LEAVE rule matches on the number of days
--    (condition_field DAYS) and, optionally, one leave type; several LEAVE rules may be active at once and the
--    first match by priority wins (the one-active-rule-per-type index now applies to the other types only).
-- 2. A LEAVE rule's levels (approval_rule_levels): reporting manager, skip-level manager, HR or a named user, each
--    with an optional SLA in hours. When a level isn't acted on in time the request moves to the next level (the
--    last level escalates to HR).
-- 3. Each chained leave request keeps its own copy of the levels it was routed through (leave_request_approvals),
--    so a later rule edit never changes a request in flight. Requests with no row here keep the single-level
--    routing (reporting manager; Super Admin routing for a Super Admin's own leave), exactly as before.
-- 4. An approver can hand their leave approvals to a named user for a date range (approval_delegations).

ALTER TABLE approval_rules ADD COLUMN leave_type_id UUID REFERENCES leave_types(id) ON DELETE CASCADE;
ALTER TABLE approval_rules ADD COLUMN priority INTEGER;

DROP INDEX IF EXISTS idx_approval_rules_one_active_per_type;
CREATE UNIQUE INDEX idx_approval_rules_one_active_per_type
    ON approval_rules (request_type)
    WHERE active = true AND request_type <> 'LEAVE';

CREATE TABLE approval_rule_levels (
    id               UUID        PRIMARY KEY DEFAULT gen_random_uuid(),
    rule_id          UUID        NOT NULL REFERENCES approval_rules(id) ON DELETE CASCADE,
    level_no         INTEGER     NOT NULL CHECK (level_no BETWEEN 1 AND 5),
    approver_type    VARCHAR(20) NOT NULL
        CHECK (approver_type IN ('REPORTING_MANAGER', 'SKIP_LEVEL_MANAGER', 'HR', 'USER')),
    approver_user_id UUID        REFERENCES users(id),
    sla_hours        INTEGER     CHECK (sla_hours BETWEEN 1 AND 720),
    CONSTRAINT chk_approval_rule_level_user CHECK ((approver_type = 'USER') = (approver_user_id IS NOT NULL)),
    CONSTRAINT uq_approval_rule_level UNIQUE (rule_id, level_no)
);

ALTER TABLE leave_requests ADD COLUMN approval_rule_id UUID REFERENCES approval_rules(id) ON DELETE SET NULL;

CREATE TABLE leave_request_approvals (
    id               UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    leave_request_id UUID         NOT NULL REFERENCES leave_requests(id) ON DELETE CASCADE,
    level_no         INTEGER      NOT NULL,
    approver_type    VARCHAR(20)  NOT NULL
        CHECK (approver_type IN ('REPORTING_MANAGER', 'SKIP_LEVEL_MANAGER', 'HR', 'USER')),
    -- Resolved when the request is routed; null for HR (anyone holding leave:APPROVE:ALL) or when nobody fits.
    approver_user_id UUID         REFERENCES users(id),
    sla_hours        INTEGER,
    status           VARCHAR(20)  NOT NULL
        CHECK (status IN ('WAITING', 'PENDING', 'APPROVED', 'REJECTED', 'ESCALATED', 'SKIPPED', 'CLOSED')),
    activated_at     TIMESTAMPTZ,
    due_at           TIMESTAMPTZ,
    acted_by         UUID         REFERENCES users(id),
    acted_at         TIMESTAMPTZ,
    -- Set when a delegate acted: whose approval it was.
    on_behalf_of     UUID         REFERENCES users(id),
    note             VARCHAR(300),
    CONSTRAINT uq_leave_request_approval_level UNIQUE (leave_request_id, level_no)
);
CREATE INDEX idx_leave_request_approvals_due ON leave_request_approvals (status, due_at);
CREATE INDEX idx_leave_request_approvals_approver ON leave_request_approvals (approver_user_id, status);

CREATE TABLE approval_delegations (
    id                UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    delegator_user_id UUID         NOT NULL REFERENCES users(id),
    delegate_user_id  UUID         NOT NULL REFERENCES users(id),
    request_type      VARCHAR(30)  NOT NULL DEFAULT 'LEAVE' CHECK (request_type IN ('LEAVE')),
    start_date        DATE         NOT NULL,
    end_date          DATE         NOT NULL,
    reason            VARCHAR(300),
    created_by        UUID         NOT NULL REFERENCES users(id),
    created_at        TIMESTAMPTZ  NOT NULL DEFAULT now(),
    revoked_by        UUID         REFERENCES users(id),
    revoked_at        TIMESTAMPTZ,
    CONSTRAINT chk_approval_delegation_dates CHECK (end_date >= start_date),
    CONSTRAINT chk_approval_delegation_self CHECK (delegator_user_id <> delegate_user_id)
);
CREATE INDEX idx_approval_delegations_delegator ON approval_delegations (delegator_user_id) WHERE revoked_at IS NULL;
CREATE INDEX idx_approval_delegations_delegate ON approval_delegations (delegate_user_id) WHERE revoked_at IS NULL;
