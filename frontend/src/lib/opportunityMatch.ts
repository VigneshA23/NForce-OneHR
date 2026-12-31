import type { Opportunity } from '../api/opportunities';

/**
 * Whether an opportunity asks for a skill the employee has. Skills linked to the employee skill list are
 * compared by id, so a different spelling still matches; one with no link is compared by name.
 */
export function needsMySkill(
  o: Pick<Opportunity, 'requiredSkills' | 'requiredSkillMasterIds'>,
  mine: { skillId: string | null; skillName: string }[],
): boolean {
  const ids = new Set(mine.map(s => s.skillId).filter(Boolean));
  const names = new Set(mine.map(s => s.skillName.trim().toLowerCase()));
  return (o.requiredSkillMasterIds ?? []).some(id => ids.has(id))
    || o.requiredSkills.some(s => names.has(s.trim().toLowerCase()));
}
