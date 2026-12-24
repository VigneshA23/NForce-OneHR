-- PRK-05: employer-side override amounts, and manual TDS / LWF entries (rule_type 'TDS' / 'LWF').
-- A row may now override only the employer side, so the employee amount is optional (at least one side is required).
ALTER TABLE statutory_deduction_overrides ALTER COLUMN override_amount DROP NOT NULL;
ALTER TABLE statutory_deduction_overrides ADD COLUMN employer_override_amount numeric(14, 2);
ALTER TABLE statutory_deduction_overrides
    ADD CONSTRAINT chk_statutory_override_has_amount CHECK (override_amount IS NOT NULL OR employer_override_amount IS NOT NULL);

-- Catalog components the manually entered amounts are posted under on the payslip.
INSERT INTO salary_component_catalog (name, type, prorate_on_lop) VALUES
    ('TDS', 'DEDUCTION', FALSE),
    ('Labour Welfare Fund', 'DEDUCTION', FALSE),
    ('Employer LWF', 'CONTRIBUTION', FALSE),
    ('Employer ESI', 'CONTRIBUTION', FALSE)
ON CONFLICT (name) DO NOTHING;
