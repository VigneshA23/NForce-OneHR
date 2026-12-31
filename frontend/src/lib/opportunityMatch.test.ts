import { describe, expect, it } from 'vitest';
import { needsMySkill } from './opportunityMatch';

const mine = [{ skillId: 'js', skillName: 'JavaScript' }];

describe('needsMySkill', () => {
  it('matches a linked skill whatever it is called', () => {
    expect(needsMySkill({ requiredSkills: ['JS'], requiredSkillMasterIds: ['js'] }, mine)).toBe(true);
  });
  it('falls back to the name when the skill has no link', () => {
    expect(needsMySkill({ requiredSkills: [' javascript '], requiredSkillMasterIds: [] }, mine)).toBe(true);
    expect(needsMySkill({ requiredSkills: ['JS'], requiredSkillMasterIds: [] }, mine)).toBe(false);
  });
  it('never matches on a missing id', () => {
    expect(needsMySkill({ requiredSkills: ['Java'], requiredSkillMasterIds: ['java'] }, [{ skillId: null, skillName: 'Go' }])).toBe(false);
  });
});
