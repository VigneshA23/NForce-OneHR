-- The bench/opportunity skill list (skill_taxonomy) and the employee skill list (skill_master) were kept
-- separately, so an opportunity could only be matched to a person by spelling. This links each taxonomy skill
-- to its master skill where one exists. Nullable on purpose: a skill with no counterpart keeps matching by name.
ALTER TABLE skill_taxonomy
    ADD COLUMN IF NOT EXISTS skill_master_id UUID REFERENCES skill_master(id) ON DELETE SET NULL;

CREATE INDEX IF NOT EXISTS idx_skill_taxonomy_skill_master ON skill_taxonomy(skill_master_id);

-- 1. Same name (ignoring case and surrounding spaces) as an active master skill.
UPDATE skill_taxonomy t
SET skill_master_id = m.id
FROM skill_master m
WHERE t.skill_master_id IS NULL
  AND m.is_active
  AND lower(trim(m.name::text)) = lower(trim(t.skill));

-- 2. Otherwise a known alternate spelling. Same normalisation as SkillTextNormalizer.
UPDATE skill_taxonomy t
SET skill_master_id = a.skill_id
FROM skill_alias a
JOIN skill_master m ON m.id = a.skill_id AND m.is_active
WHERE t.skill_master_id IS NULL
  AND a.normalized_alias = trim(regexp_replace(regexp_replace(lower(trim(t.skill)), '[^a-z0-9+#. ]', '', 'g'), '\s+', ' ', 'g'));
