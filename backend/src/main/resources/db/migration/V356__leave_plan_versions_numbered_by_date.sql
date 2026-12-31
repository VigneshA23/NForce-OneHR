-- Leave plan versions are numbered 1, 2, 3 ... in date order (effective_from) within each plan.
--
-- Until now a version inserted between two others took the next free number (v3 between v1 and v2). From now on
-- LeavePlanService renumbers a plan's versions after every save and delete; this renumbers the existing ones once.
-- Two steps, as (plan_id, version) is unique: first every number out of the way, then the final numbers.
--
-- Rollback: none needed — the numbers are labels; nothing references them (audit entries also record the dates).

UPDATE leave_plan_versions SET version = version + 100000;

UPDATE leave_plan_versions v
   SET version = (SELECT COUNT(*) FROM leave_plan_versions w
                   WHERE w.plan_id = v.plan_id AND w.effective_from <= v.effective_from);
