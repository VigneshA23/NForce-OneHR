-- ONEHR-1182: an opportunity can need several people.
ALTER TABLE internal_opportunities
    ADD COLUMN positions INT NOT NULL DEFAULT 1 CHECK (positions >= 1);

CREATE TABLE opportunity_assignments (
    opportunity_id   UUID NOT NULL REFERENCES internal_opportunities(id) ON DELETE CASCADE,
    employee_user_id UUID NOT NULL REFERENCES employees(user_id),
    PRIMARY KEY (opportunity_id, employee_user_id)
);

-- internal_opportunities.assigned_employee_user_id is no longer read; it is kept, not dropped.
INSERT INTO opportunity_assignments (opportunity_id, employee_user_id)
SELECT id, assigned_employee_user_id FROM internal_opportunities WHERE assigned_employee_user_id IS NOT NULL;
