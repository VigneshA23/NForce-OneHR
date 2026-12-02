-- NForce OneHR - Flyway Migration V330
-- WFH-02: more than one Work From Home policy, assigned to employee groups.
--  * wfh_policies (V329) can now hold several policies; exactly one is the org default.
--  * wfh_policy_allocations: an explicit, effective-dated assignment of one employee to one policy.
--    Same shape and rules as penalization allocations and leave plan allocations (LV-01): never
--    overlapping per employee (database exclusion constraint), history never edited, and an
--    allocation always outranks an assignment rule and the default.
--  * Assignment by rule reuses the shared engine (assignment_rules, domain WFH_POLICY, PN-04);
--    nothing is added for it here.

-- Policy names are unique, ignoring case, so the pickers are unambiguous.
CREATE UNIQUE INDEX IF NOT EXISTS uq_wfh_policies_name ON wfh_policies (lower(name));

CREATE TABLE IF NOT EXISTS wfh_policy_allocations (
    id                UUID        PRIMARY KEY DEFAULT gen_random_uuid(),
    employee_user_id  UUID        NOT NULL REFERENCES employees(user_id) ON DELETE CASCADE,
    policy_id         UUID        NOT NULL REFERENCES wfh_policies(id),
    effective_from    DATE        NOT NULL,
    effective_to      DATE,
    created_by        UUID        NOT NULL,
    created_at        TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_by        UUID,
    updated_at        TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT wfh_policy_allocations_range_check CHECK (effective_to IS NULL OR effective_to >= effective_from)
);
CREATE INDEX IF NOT EXISTS idx_wpa_employee ON wfh_policy_allocations (employee_user_id, effective_from);
CREATE INDEX IF NOT EXISTS idx_wpa_policy ON wfh_policy_allocations (policy_id);

CREATE EXTENSION IF NOT EXISTS btree_gist;
DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'wfh_policy_allocations_no_overlap') THEN
        ALTER TABLE wfh_policy_allocations
            ADD CONSTRAINT wfh_policy_allocations_no_overlap
            EXCLUDE USING gist (employee_user_id WITH =, daterange(effective_from, effective_to, '[]') WITH &&);
    END IF;
END $$;
