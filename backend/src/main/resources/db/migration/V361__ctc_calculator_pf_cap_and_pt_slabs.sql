-- Align payroll with the "NFO - New PF Wage Code - CTC calculator" sheet.
--
-- 1. Employer PF in a salary structure is capped like the calculator's
--    IF(Basic < 25000, Basic * 12%, 3000): 3,000 a month = 36,000 a year (structure values are
--    annual). Until now the cap column existed but was never applied, so Employer PF ran
--    uncapped at 12% of Basic, and that over-stated contribution pulled Gross (and Basic, HRA, LTA,
--    Special) down for anyone with Basic above 25,000. Only rows with no cap of their own are touched.
UPDATE salary_structure_components sc
SET cap = 36000.00,
    use_lower_of_cap = TRUE
FROM salary_component_catalog c
WHERE sc.component_id = c.id
  AND c.type = 'CONTRIBUTION'
  AND (c.name ILIKE '%pf%' OR c.name ILIKE '%provident%')
  AND sc.cap IS NULL;

-- 2. Professional Tax by monthly gross, as in the calculator: up to 15,000 -> 0,
--    up to 20,000 -> 150, above -> 200. The flat "amount" stays in place as a fallback.
UPDATE statutory_rules
SET slab_config = slab_config || '{"slabs":[{"upTo":15000,"amount":0},{"upTo":20000,"amount":150},{"amount":200}]}'::jsonb
WHERE rule_type = 'PROFESSIONAL_TAX'
  AND effective_to IS NULL
  AND NOT (slab_config ? 'slabs');
