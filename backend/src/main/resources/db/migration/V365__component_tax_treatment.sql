-- TX-01 / TX-02: per-component tax treatment.
--   exempt_new_regime    - a tax-exempt component (taxable = false) that is also exempt under the new regime (Rule 2BB(3)).
--   paid_outside_annual  - paid outside the annual salary (bonus, one-time payouts): counted in the month it is paid, never projected.
--   include_in_tax       - for a paid-outside-annual component: whether it counts in the tax computation.
ALTER TABLE salary_component_catalog ADD COLUMN exempt_new_regime boolean NOT NULL DEFAULT false;
ALTER TABLE salary_component_catalog ADD COLUMN paid_outside_annual boolean NOT NULL DEFAULT false;
ALTER TABLE salary_component_catalog ADD COLUMN include_in_tax boolean NOT NULL DEFAULT true;

-- Ad-hoc earnings are always paid outside the annual salary.
UPDATE salary_component_catalog SET paid_outside_annual = true WHERE type = 'AD_HOC_EARNING';
