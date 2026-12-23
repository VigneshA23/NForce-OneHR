-- Exit management (resignation, manager review, HR approval, withdrawal): cases, timeline, clearance, settings.
-- New permission node exit_management (VIEW / APPROVE / CONFIGURE, ALL) for HR Admin and Super Admin only.
-- Employee self-service and manager (team) views are scoped by identity / reporting line, not by permission.
-- Additive and idempotent.

INSERT INTO modules (code, display_name, custom_role_ready) VALUES
    ('mod.exit', 'Exit Management', FALSE),
    ('exit_management', 'Exit Cases', TRUE)
ON CONFLICT (code) DO NOTHING;

INSERT INTO permissions (module_id, action)
SELECT m.id, v.action
FROM (VALUES
    ('exit_management', 'VIEW'),
    ('exit_management', 'APPROVE'),
    ('exit_management', 'CONFIGURE')
) AS v(module_code, action)
JOIN modules m ON m.code = v.module_code
ON CONFLICT (module_id, action) DO NOTHING;

INSERT INTO role_permissions (role_id, permission_id, scope)
SELECT r.id, p.id, v.scope
FROM (VALUES
    ('HR_ADMIN',    'exit_management', 'VIEW',      'ALL'),
    ('HR_ADMIN',    'exit_management', 'APPROVE',   'ALL'),
    ('HR_ADMIN',    'exit_management', 'CONFIGURE', 'ALL'),
    ('SUPER_ADMIN', 'exit_management', 'VIEW',      'ALL'),
    ('SUPER_ADMIN', 'exit_management', 'APPROVE',   'ALL'),
    ('SUPER_ADMIN', 'exit_management', 'CONFIGURE', 'ALL')
) AS v(role_code, module_code, action, scope)
JOIN roles r ON r.code = v.role_code
JOIN modules m ON m.code = v.module_code
JOIN permissions p ON p.module_id = m.id AND p.action = v.action
ON CONFLICT (role_id, permission_id) DO NOTHING;

UPDATE modules m SET parent_id = p.id, node_type = v.node_type, sort_order = v.sort_order, sensitivity = v.sensitivity
FROM (VALUES
    ('mod.exit', '', 'MODULE', 107, 'NORMAL'),
    ('exit_management', 'mod.exit', 'SUBMODULE', 10, 'NORMAL')
) AS v(code, parent_code, node_type, sort_order, sensitivity)
LEFT JOIN modules p ON p.code = NULLIF(v.parent_code, '')
WHERE m.code = v.code;

UPDATE modules SET description = 'Employee exits: resignations, approvals, clearance and offboarding.' WHERE code = 'mod.exit';
UPDATE modules SET description = 'Every exit case in the organisation: view, approve and confirm last working day, initiate exits and configure notice periods and SLAs.'
WHERE code = 'exit_management';

UPDATE permissions p SET min_scope = v.min_scope, max_scope = v.max_scope
FROM (VALUES
    ('exit_management', 'VIEW',      'ALL', 'ALL'),
    ('exit_management', 'APPROVE',   'ALL', 'ALL'),
    ('exit_management', 'CONFIGURE', 'ALL', 'ALL')
) AS v(module_code, action, min_scope, max_scope)
JOIN modules mo ON mo.code = v.module_code
WHERE p.module_id = mo.id AND p.action = v.action;

-- A never-committed V313__create_exit_module.sql was applied to the shared staging DB on 2026-11-24,
-- leaving older, differently-shaped exit_cases / exit_clearance_items / exit_settings tables (no exit
-- cases recorded). CREATE TABLE IF NOT EXISTS below would silently keep those, and the first index on
-- a new column then fails the migration and the app's startup (ONEHR-946). Drop them first; on any
-- database without that stray migration this is a no-op.
DROP TABLE IF EXISTS exit_clearance_items CASCADE;
DROP TABLE IF EXISTS exit_cases CASCADE;
DROP TABLE IF EXISTS exit_settings CASCADE;

-- Singleton settings row (id 1): notice periods and the manager SLA before escalation.
CREATE TABLE IF NOT EXISTS exit_settings (
    id                       SMALLINT PRIMARY KEY CHECK (id = 1),
    notice_days_confirmed    INT       NOT NULL DEFAULT 60 CHECK (notice_days_confirmed BETWEEN 0 AND 365),
    notice_days_probation    INT       NOT NULL DEFAULT 30 CHECK (notice_days_probation BETWEEN 0 AND 365),
    manager_sla_days         INT       NOT NULL DEFAULT 3  CHECK (manager_sla_days BETWEEN 1 AND 60),
    updated_by               UUID,
    updated_at               TIMESTAMP NOT NULL DEFAULT NOW()
);
INSERT INTO exit_settings (id) VALUES (1) ON CONFLICT (id) DO NOTHING;

CREATE TABLE IF NOT EXISTS exit_cases (
    id                         UUID PRIMARY KEY,
    employee_user_id           UUID         NOT NULL,
    approver_user_id           UUID,
    status                     VARCHAR(30)  NOT NULL,
    exit_type                  VARCHAR(30)  NOT NULL DEFAULT 'RESIGNATION',
    reason_category            VARCHAR(30)  NOT NULL,
    reason_detail              TEXT,
    reason_code                VARCHAR(60),
    resignation_date           DATE         NOT NULL,
    probation                  BOOLEAN      NOT NULL DEFAULT FALSE,
    notice_days                INT          NOT NULL,
    calculated_lwd             DATE         NOT NULL,
    requested_lwd              DATE,
    manager_lwd                DATE,
    final_lwd                  DATE,
    lwd_locked                 BOOLEAN      NOT NULL DEFAULT FALSE,
    personal_email             VARCHAR(255),
    personal_phone             VARCHAR(30),
    letter_name                VARCHAR(255),
    letter_type                VARCHAR(100),
    letter_content             BYTEA,
    manager_decision           VARCHAR(20),
    manager_comment            TEXT,
    manager_decided_at         TIMESTAMP,
    rehire_eligible            BOOLEAN,
    shortfall_recommendation   VARCHAR(20),
    hr_decided_by              UUID,
    hr_decided_at              TIMESTAMP,
    hr_comment                 TEXT,
    shortfall_decision         VARCHAR(20),
    escalated_at               TIMESTAMP,
    withdrawal_status          VARCHAR(20)  NOT NULL DEFAULT 'NONE',
    withdrawal_reason          TEXT,
    withdrawal_requested_at    TIMESTAMP,
    withdrawal_manager_comment TEXT,
    withdrawal_hr_comment      TEXT,
    closed_at                  TIMESTAMP,
    created_at                 TIMESTAMP    NOT NULL DEFAULT NOW(),
    updated_at                 TIMESTAMP    NOT NULL DEFAULT NOW(),
    version                    BIGINT       NOT NULL DEFAULT 0,
    CONSTRAINT chk_exit_case_status CHECK (status IN
        ('PENDING_MANAGER','UNDER_DISCUSSION','PENDING_HR','APPROVED','REJECTED','WITHDRAWN','COMPLETED')),
    CONSTRAINT chk_exit_case_type CHECK (exit_type IN
        ('RESIGNATION','TERMINATION','ABSCONDING','RETIREMENT','CONTRACT_END','DEATH')),
    CONSTRAINT chk_exit_case_withdrawal CHECK (withdrawal_status IN
        ('NONE','PENDING_MANAGER','PENDING_HR','REJECTED'))
);
-- At most one live exit per employee.
CREATE UNIQUE INDEX IF NOT EXISTS uq_exit_case_active ON exit_cases (employee_user_id)
    WHERE status IN ('PENDING_MANAGER','UNDER_DISCUSSION','PENDING_HR','APPROVED');
CREATE INDEX IF NOT EXISTS idx_exit_cases_employee ON exit_cases (employee_user_id, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_exit_cases_status ON exit_cases (status);
CREATE INDEX IF NOT EXISTS idx_exit_cases_approver ON exit_cases (approver_user_id);

CREATE TABLE IF NOT EXISTS exit_events (
    id          UUID PRIMARY KEY,
    case_id     UUID         NOT NULL REFERENCES exit_cases(id) ON DELETE CASCADE,
    event       VARCHAR(40)  NOT NULL,
    note        TEXT,
    actor_id    UUID,
    created_at  TIMESTAMP    NOT NULL DEFAULT NOW()
);
CREATE INDEX IF NOT EXISTS idx_exit_events_case ON exit_events (case_id, created_at);

-- Clearance checklist, created automatically when HR approves the exit.
CREATE TABLE IF NOT EXISTS exit_clearance_tasks (
    id          UUID PRIMARY KEY,
    case_id     UUID         NOT NULL REFERENCES exit_cases(id) ON DELETE CASCADE,
    department  VARCHAR(40)  NOT NULL,
    title       VARCHAR(200) NOT NULL,
    status      VARCHAR(20)  NOT NULL DEFAULT 'PENDING',
    cleared_by  UUID,
    cleared_at  TIMESTAMP,
    created_at  TIMESTAMP    NOT NULL DEFAULT NOW(),
    CONSTRAINT chk_exit_clearance_status CHECK (status IN ('PENDING','CLEARED','CANCELLED'))
);
CREATE INDEX IF NOT EXISTS idx_exit_clearance_case ON exit_clearance_tasks (case_id);
