-- NForce OneHR — Flyway Migration V347
-- HR Revert / Undo permissions.
--
--   * Eight new <module>:REVERT permissions, each ALL..ALL (reverts are organisation-wide HR corrections):
--     leave, attendance (regularization reversals), penalization, expenses, employees, documents,
--     policies, and the new leaf `approvals` (recall a decided request to Pending), under mod.requests.
--   * REVERT is a separate permission: EDIT / DELETE never imply it, and no role is seeded with it.
--     V233's trigger gives Super Admin the rows (keeping the "SA holds everything" invariant), but every
--     REVERT permission goes into the HR_REVERSALS fence with sa_max_scope = NULL, so a Super Admin cannot
--     exercise it until an Account Owner opens the fence or exempts them. HR gets it only through a role an
--     authorised delegation holder configures.
--
-- Additive and idempotent.
--
-- Rollback: DELETE FROM governance_fence_rules WHERE permission_id IN
--               (SELECT p.id FROM permissions p WHERE p.action = 'REVERT');
--           DELETE FROM permissions WHERE action = 'REVERT';     -- cascades role_permissions
--           DELETE FROM modules WHERE code = 'approvals';

INSERT INTO modules (code, display_name, custom_role_ready) VALUES
    ('approvals', 'Approval Recall', TRUE)
ON CONFLICT (code) DO NOTHING;

INSERT INTO permissions (module_id, action)
SELECT m.id, v.action
FROM (VALUES
    ('leave', 'REVERT'),
    ('attendance', 'REVERT'),
    ('penalization', 'REVERT'),
    ('expenses', 'REVERT'),
    ('employees', 'REVERT'),
    ('documents', 'REVERT'),
    ('policies', 'REVERT'),
    ('approvals', 'REVERT')
) AS v(module_code, action)
JOIN modules m ON m.code = v.module_code
ON CONFLICT (module_id, action) DO NOTHING;

UPDATE modules m SET parent_id = p.id, node_type = v.node_type, sort_order = v.sort_order, sensitivity = v.sensitivity
FROM (VALUES
    ('approvals', 'mod.requests', 'SUBMODULE', 40, 'NORMAL')
) AS v(code, parent_code, node_type, sort_order, sensitivity)
LEFT JOIN modules p ON p.code = NULLIF(v.parent_code, '')
WHERE m.code = v.code;

UPDATE modules SET description = 'Recall an already-decided request (leave, WFH, partial day, overtime, rejected regularization) to Pending so its approval workflow runs again. HR only.'
WHERE code = 'approvals';

UPDATE permissions p SET min_scope = v.min_scope, max_scope = v.max_scope
FROM (VALUES
    ('leave', 'REVERT', 'ALL', 'ALL'),
    ('attendance', 'REVERT', 'ALL', 'ALL'),
    ('penalization', 'REVERT', 'ALL', 'ALL'),
    ('expenses', 'REVERT', 'ALL', 'ALL'),
    ('employees', 'REVERT', 'ALL', 'ALL'),
    ('documents', 'REVERT', 'ALL', 'ALL'),
    ('policies', 'REVERT', 'ALL', 'ALL'),
    ('approvals', 'REVERT', 'ALL', 'ALL')
) AS v(module_code, action, min_scope, max_scope)
JOIN modules mo ON mo.code = v.module_code
WHERE p.module_id = mo.id AND p.action = v.action;

UPDATE modules SET custom_role_ready = TRUE
WHERE code IN ('leave', 'attendance', 'penalization', 'expenses', 'employees', 'documents', 'policies', 'approvals');

-- Every REVERT permission is fenced; Super Admins are denied by default (sa_max_scope NULL).
INSERT INTO governance_fence_rules (fence_id, permission_id, sa_max_scope)
SELECT f.id, p.id, NULL
FROM governance_fences f
JOIN permissions p ON p.action = 'REVERT'
JOIN modules m ON m.id = p.module_id
WHERE f.code = 'HR_REVERSALS'
  AND m.code IN ('leave', 'attendance', 'penalization', 'expenses', 'employees', 'documents', 'policies', 'approvals')
ON CONFLICT (permission_id) DO NOTHING;
