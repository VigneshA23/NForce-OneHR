-- Defect: the same skill could be added several times with different proficiency levels.
-- Keep one row per employee and skill (the most recently changed one, which holds the level the employee last chose)
-- and make that a rule the database enforces. Rows not yet matched to the skill master (skill_id NULL) are left alone.
DELETE FROM employee_skills es
USING (
    SELECT id,
           ROW_NUMBER() OVER (PARTITION BY employee_user_id, skill_id ORDER BY updated_at DESC, created_at DESC, id) AS rn
    FROM employee_skills
    WHERE skill_id IS NOT NULL
) d
WHERE es.id = d.id AND d.rn > 1;

CREATE UNIQUE INDEX IF NOT EXISTS uq_employee_skills_employee_skill
    ON employee_skills (employee_user_id, skill_id)
    WHERE skill_id IS NOT NULL;
