import { describe, expect, it } from 'vitest';
import { rulesOfType, sortedRules } from './statutoryRules';

const rules = [
  { country: 'USA', ruleType: 'PF' }, { country: 'India', ruleType: 'PF' }, { country: 'India', ruleType: 'ESI' },
];

describe('statutory rules', () => {
  it('shows the rule of every country, not only the latest one of a type', () => {
    expect(sortedRules(rules).map(r => `${r.ruleType} ${r.country}`)).toEqual(['ESI India', 'PF India', 'PF USA']);
    expect(rulesOfType(rules, 'PF').map(r => r.country)).toEqual(['India', 'USA']);
    expect(rulesOfType(rules, 'PROFESSIONAL_TAX')).toEqual([]);
  });
});
