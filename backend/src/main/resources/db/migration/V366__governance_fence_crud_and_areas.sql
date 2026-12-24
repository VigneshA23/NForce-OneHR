-- NForce OneHR — Flyway Migration V366
-- Account Owner fences become owner-defined: an owner can create, rename, re-describe and delete fences, and each
-- fence declares what it is about, so only matching permissions can be put in it.
--
--   governance_fence_areas    the catalogue nodes a fence covers (permission-catalogue.yml codes at any level:
--                             'mod.payroll', 'sub.expenses', 'payroll'). A permission is in an area when its node
--                             or one of its ancestors is listed. No rows = every area.
--   governance_fence_actions  the action types a fence covers ('REVERT', 'CONFIGURE', ...). No rows = every action.
--                             A fence may not be "every area AND every action" (enforced by the application).
--
-- The three seeded fences get the coverage their V346/V347 rules already sit in, so nothing is un-fenced and no
-- access changes on deploy. A rule an owner added outside that coverage keeps working; the Governance page flags
-- it and the fence can't be saved again until it is taken out or the areas are widened.
--
-- Rollback: DROP TABLE governance_fence_actions, governance_fence_areas;

CREATE TABLE IF NOT EXISTS governance_fence_areas (
    fence_id  INTEGER     NOT NULL REFERENCES governance_fences(id) ON DELETE CASCADE,
    node_code VARCHAR(60) NOT NULL,
    PRIMARY KEY (fence_id, node_code)
);

CREATE TABLE IF NOT EXISTS governance_fence_actions (
    fence_id INTEGER     NOT NULL REFERENCES governance_fences(id) ON DELETE CASCADE,
    action   VARCHAR(20) NOT NULL,
    PRIMARY KEY (fence_id, action)
);

INSERT INTO governance_fence_areas (fence_id, node_code)
SELECT f.id, v.node_code
FROM (VALUES
    ('PAYROLL', 'mod.payroll'),
    ('PAYROLL', 'mod.finance'),
    ('POLICY_CONFIG', 'policies'),
    ('POLICY_CONFIG', 'leave_configuration'),
    ('POLICY_CONFIG', 'leave'),
    ('POLICY_CONFIG', 'organization_shifts'),
    ('POLICY_CONFIG', 'penalization'),
    ('POLICY_CONFIG', 'regularization'),
    ('POLICY_CONFIG', 'compensation_policy'),
    ('POLICY_CONFIG', 'overtime'),
    ('POLICY_CONFIG', 'approval_rules')
) AS v(fence_code, node_code)
JOIN governance_fences f ON f.code = v.fence_code
ON CONFLICT DO NOTHING;

-- PAYROLL: any action in its areas. HR_REVERSALS: every area, Revert only.
INSERT INTO governance_fence_actions (fence_id, action)
SELECT f.id, v.action
FROM (VALUES
    ('POLICY_CONFIG', 'CREATE'),
    ('POLICY_CONFIG', 'EDIT'),
    ('POLICY_CONFIG', 'DELETE'),
    ('POLICY_CONFIG', 'CONFIGURE'),
    ('POLICY_CONFIG', 'ADJUST'),
    ('HR_REVERSALS', 'REVERT')
) AS v(fence_code, action)
JOIN governance_fences f ON f.code = v.fence_code
ON CONFLICT DO NOTHING;
