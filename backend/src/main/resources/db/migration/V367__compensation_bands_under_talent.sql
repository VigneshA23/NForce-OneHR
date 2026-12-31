-- NForce OneHR — Flyway Migration V367
-- Compensation Bands (permission code 'compensation') moves from "Payroll & Compensation" to "Talent & Performance",
-- next to Bench Management. Bands are average-CTC lookups used only by the bench cost view; payroll never reads them.
--
-- Grouping and metadata only: no permission, grant, fence or fence rule changes. Effect on fences: a fence covering
-- "Payroll & Compensation" (the seeded Payroll fence, V366) no longer covers Compensation Bands, and no seeded fence
-- rule uses it. Kept in step with permission-catalogue.yml by PermissionCatalogueParityTest.
--
-- Rollback: UPDATE modules m SET parent_id = p.id, sort_order = 20 FROM modules p
--               WHERE p.code = 'mod.payroll' AND m.code = 'compensation';
--           and restore the three descriptions below from V278.

UPDATE modules m SET parent_id = p.id, node_type = v.node_type, sort_order = v.sort_order, sensitivity = v.sensitivity
FROM (VALUES
    ('compensation', 'mod.talent', 'SUBMODULE', 35, 'HIGH')
) AS v(code, parent_code, node_type, sort_order, sensitivity)
LEFT JOIN modules p ON p.code = NULLIF(v.parent_code, '')
WHERE m.code = v.code;

UPDATE modules SET description = 'Skills, bench and compensation bands, internal opportunities, projects and allocations.'
WHERE code = 'mod.talent';
UPDATE modules SET description = 'Payroll processing. Backend only — there is no payroll page yet.'
WHERE code = 'mod.payroll';
UPDATE modules SET description = 'Average-CTC salary bands and each employee''s band, for the bench cost view. Never an individual''s actual salary.'
WHERE code = 'compensation';
