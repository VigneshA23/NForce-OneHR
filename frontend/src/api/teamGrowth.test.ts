import { describe, expect, it } from 'vitest';
import { teamSkillChips } from './teamGrowth';
import type { SkillEntry } from './profile';

const profile = (id: string, skillName: string, proficiencyLevel: string) =>
  ({ id, skillName, proficiencyLevel }) as SkillEntry;
const rated = (skillId: string, skill: string, selfRating: number, managerRating: number | null = null) =>
  ({ skillId, skill, category: 'Eng', selfRating, managerRating });

// ONEHR-733: skills an employee adds on My Skills → Skill ratings must reach the manager's roster.
describe('teamSkillChips', () => {
  it('shows a self-rated skill even when the employee has no Skills & Expertise entries', () => {
    expect(teamSkillChips([], [rated('r1', 'React', 4)])).toEqual([
      { key: 'r-r1', name: 'React', label: '4/5', kind: 'rated' },
    ]);
  });

  it('lists profile skills first, then rated ones, without repeating a name in both', () => {
    const chips = teamSkillChips(
      [profile('p1', 'Java', 'Advanced')],
      [rated('r1', ' java ', 5), rated('r2', 'AWS', 2, 3)],
    );
    expect(chips.map(c => [c.name, c.label, c.kind])).toEqual([
      ['Java', 'Advanced', 'profile'],
      ['AWS', '2/5', 'rated'],
    ]);
  });

  it('tolerates a response without skillRatings (older backend)', () => {
    expect(teamSkillChips([profile('p1', 'SQL', 'Beginner')], undefined)).toHaveLength(1);
  });
});
