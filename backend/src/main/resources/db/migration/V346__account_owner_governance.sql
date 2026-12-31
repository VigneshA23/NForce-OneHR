-- NForce OneHR — Flyway Migration V346
-- Account Owner governance: a layer above Super Admin that decides which high-risk capabilities
-- Super Admins may exercise ("fences") and who may hand fenced permissions to others ("delegation").
--
--   account_owners          1 or 2 active owners (slot 1/2, partial unique indexes). Not a role and not a
--                           permission, so the Roles & Permissions screens can never assign it. The first
--                           owner is created by AccountOwnerBootstrapRunner (env var, only when none exists).
--   governance_fences       named groups of fenced permissions (PAYROLL, POLICY_CONFIG, HR_REVERSALS).
--   governance_fence_rules  one row per fenced (module, action); sa_max_scope = the widest scope a Super
--                           Admin may exercise (NULL = not at all). A permission belongs to at most one fence.
--   governance_exemptions   an owner lets ONE Super Admin exercise a fenced permission up to max_scope.
--   governance_delegations  an owner lets a user assign/remove a fenced permission (up to max_scope)
--                           without that grant letting them exercise it.
--   governance_events       append-only history of every governance change and rejected attempt.
--
-- Super Admin's role_permissions rows are NOT touched (V233's invariant stays true); fences are applied
-- when permissions are resolved (EffectivePermissionService). PAYROLL and POLICY_CONFIG are seeded with
-- sa_max_scope = 'ALL', so nothing changes on deploy until an Account Owner tightens them.
-- payroll becomes custom_role_ready so that a delegation holder can put it into a custom role.
--
-- Rollback: DROP TABLE governance_events, governance_delegations, governance_exemptions,
--           governance_fence_rules, governance_fences, account_owners;
--           DROP FUNCTION governance_events_block_change();
--           UPDATE modules SET custom_role_ready = FALSE WHERE code = 'payroll';

CREATE TABLE IF NOT EXISTS account_owners (
    id                UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id           UUID         NOT NULL REFERENCES users(id),
    slot              SMALLINT     NOT NULL,
    nominated_by      UUID         REFERENCES users(id),
    nominated_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    nomination_reason VARCHAR(500),
    revoked_by        UUID         REFERENCES users(id),
    revoked_at        TIMESTAMPTZ,
    revoke_reason     VARCHAR(500),
    CONSTRAINT chk_account_owner_slot CHECK (slot IN (1, 2))
);
CREATE UNIQUE INDEX IF NOT EXISTS ux_account_owners_active_slot ON account_owners(slot) WHERE revoked_at IS NULL;
CREATE UNIQUE INDEX IF NOT EXISTS ux_account_owners_active_user ON account_owners(user_id) WHERE revoked_at IS NULL;

CREATE TABLE IF NOT EXISTS governance_fences (
    id          SERIAL PRIMARY KEY,
    code        VARCHAR(40)  NOT NULL UNIQUE,
    name        VARCHAR(100) NOT NULL,
    description VARCHAR(500),
    version     INTEGER      NOT NULL DEFAULT 0,
    updated_by  UUID,
    updated_at  TIMESTAMPTZ  NOT NULL DEFAULT now()
);

CREATE TABLE IF NOT EXISTS governance_fence_rules (
    id            SERIAL PRIMARY KEY,
    fence_id      INTEGER     NOT NULL REFERENCES governance_fences(id) ON DELETE CASCADE,
    permission_id INTEGER     NOT NULL REFERENCES permissions(id) ON DELETE CASCADE,
    sa_max_scope  VARCHAR(10),
    CONSTRAINT uq_governance_fence_rule_permission UNIQUE (permission_id),
    CONSTRAINT chk_governance_fence_rule_scope CHECK (sa_max_scope IS NULL OR sa_max_scope IN ('OWN', 'TEAM', 'ALL'))
);

CREATE TABLE IF NOT EXISTS governance_exemptions (
    id            UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id       UUID         NOT NULL REFERENCES users(id),
    permission_id INTEGER      NOT NULL REFERENCES permissions(id) ON DELETE CASCADE,
    max_scope     VARCHAR(10)  NOT NULL,
    reason        VARCHAR(500) NOT NULL,
    granted_by    UUID         NOT NULL REFERENCES users(id),
    granted_at    TIMESTAMPTZ  NOT NULL DEFAULT now(),
    revoked_by    UUID         REFERENCES users(id),
    revoked_at    TIMESTAMPTZ,
    revoke_reason VARCHAR(500),
    CONSTRAINT chk_governance_exemption_scope CHECK (max_scope IN ('OWN', 'TEAM', 'ALL'))
);
CREATE UNIQUE INDEX IF NOT EXISTS ux_governance_exemption_active
    ON governance_exemptions(user_id, permission_id) WHERE revoked_at IS NULL;

CREATE TABLE IF NOT EXISTS governance_delegations (
    id            UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id       UUID         NOT NULL REFERENCES users(id),
    permission_id INTEGER      NOT NULL REFERENCES permissions(id) ON DELETE CASCADE,
    max_scope     VARCHAR(10)  NOT NULL,
    reason        VARCHAR(500) NOT NULL,
    granted_by    UUID         NOT NULL REFERENCES users(id),
    granted_at    TIMESTAMPTZ  NOT NULL DEFAULT now(),
    revoked_by    UUID         REFERENCES users(id),
    revoked_at    TIMESTAMPTZ,
    revoke_reason VARCHAR(500),
    CONSTRAINT chk_governance_delegation_scope CHECK (max_scope IN ('OWN', 'TEAM', 'ALL'))
);
CREATE UNIQUE INDEX IF NOT EXISTS ux_governance_delegation_active
    ON governance_delegations(user_id, permission_id) WHERE revoked_at IS NULL;

CREATE TABLE IF NOT EXISTS governance_events (
    id             UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    event_type     VARCHAR(60)  NOT NULL,
    outcome        VARCHAR(10)  NOT NULL,
    actor_id       UUID,
    target_user_id UUID,
    target_role_id INTEGER,
    fence_code     VARCHAR(40),
    permission     VARCHAR(80),
    before_state   JSONB,
    after_state    JSONB,
    reason         VARCHAR(500),
    created_at     TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT chk_governance_event_outcome CHECK (outcome IN ('APPLIED', 'REJECTED'))
);
CREATE INDEX IF NOT EXISTS idx_governance_events_created ON governance_events(created_at DESC);
CREATE INDEX IF NOT EXISTS idx_governance_events_type ON governance_events(event_type, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_governance_events_target ON governance_events(target_user_id);

-- History is permanent: governance events can never be edited or removed.
CREATE OR REPLACE FUNCTION governance_events_block_change() RETURNS trigger AS $$
BEGIN
    RAISE EXCEPTION 'Governance history is immutable (% on %)', TG_OP, TG_TABLE_NAME;
END;
$$ LANGUAGE plpgsql;

DROP TRIGGER IF EXISTS trg_governance_events_immutable ON governance_events;
CREATE TRIGGER trg_governance_events_immutable
    BEFORE UPDATE OR DELETE ON governance_events
    FOR EACH ROW EXECUTE FUNCTION governance_events_block_change();

-- ── Seed fences ──────────────────────────────────────────────────────────────────────────────────

INSERT INTO governance_fences (code, name, description) VALUES
    ('PAYROLL', 'Payroll',
     'Payroll runs, payslips and payroll settings.'),
    ('POLICY_CONFIG', 'Policy configuration',
     'Company policies, leave configuration, attendance and penalty rules, compensation and overtime policy, approval workflows.'),
    ('HR_REVERSALS', 'HR reversals',
     'Reverting or recalling completed HR operations (leave, attendance, penalties, expenses, employee records, documents, policies, approvals).')
ON CONFLICT (code) DO NOTHING;

-- (fence code, module, action, Super Admin max scope). 'ALL' = no change on deploy.
INSERT INTO governance_fence_rules (fence_id, permission_id, sa_max_scope)
SELECT f.id, p.id, v.sa_max_scope
FROM (VALUES
    ('PAYROLL', 'payroll', 'VIEW', 'ALL'),
    ('PAYROLL', 'payroll', 'CONFIGURE', 'ALL'),
    ('POLICY_CONFIG', 'policies', 'CREATE', 'ALL'),
    ('POLICY_CONFIG', 'policies', 'EDIT', 'ALL'),
    ('POLICY_CONFIG', 'policies', 'DELETE', 'ALL'),
    ('POLICY_CONFIG', 'leave_configuration', 'EDIT', 'ALL'),
    ('POLICY_CONFIG', 'leave_configuration', 'CONFIGURE', 'ALL'),
    ('POLICY_CONFIG', 'leave', 'ADJUST', 'ALL'),
    ('POLICY_CONFIG', 'organization_shifts', 'CONFIGURE', 'ALL'),
    ('POLICY_CONFIG', 'penalization', 'CREATE', 'ALL'),
    ('POLICY_CONFIG', 'penalization', 'EDIT', 'ALL'),
    ('POLICY_CONFIG', 'penalization', 'DELETE', 'ALL'),
    ('POLICY_CONFIG', 'regularization', 'CONFIGURE', 'ALL'),
    ('POLICY_CONFIG', 'compensation_policy', 'CONFIGURE', 'ALL'),
    ('POLICY_CONFIG', 'overtime', 'CONFIGURE', 'ALL'),
    ('POLICY_CONFIG', 'approval_rules', 'CREATE', 'ALL'),
    ('POLICY_CONFIG', 'approval_rules', 'EDIT', 'ALL'),
    ('POLICY_CONFIG', 'approval_rules', 'DELETE', 'ALL'),
    ('POLICY_CONFIG', 'approval_rules', 'CONFIGURE', 'ALL')
) AS v(fence_code, module_code, action, sa_max_scope)
JOIN governance_fences f ON f.code = v.fence_code
JOIN modules m ON m.code = v.module_code
JOIN permissions p ON p.module_id = m.id AND p.action = v.action
ON CONFLICT (permission_id) DO NOTHING;

UPDATE modules SET custom_role_ready = TRUE WHERE code = 'payroll';
