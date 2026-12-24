import { describe, expect, it } from 'vitest';
import { assignablePayGroups, initialPayGroupId, payGroupLabel } from './payGroups';

const old = { id: 'old', name: 'Old', active: false };
const main = { id: 'main', name: 'Main', active: true };

describe('pay group selectors', () => {
  it('leaves deactivated pay groups out of new assignments, but keeps the one already in use', () => {
    expect(assignablePayGroups([old, main])).toEqual([main]);
    expect(assignablePayGroups([old, main], 'old')).toEqual([old, main]);
  });

  it('starts on an active pay group and marks inactive ones', () => {
    expect(initialPayGroupId([old, main])).toBe('main');
    expect(initialPayGroupId([old])).toBe('old');
    expect(initialPayGroupId([])).toBe('');
    expect(payGroupLabel(old)).toBe('Old (Inactive)');
    expect(payGroupLabel(main)).toBe('Main');
  });
});
