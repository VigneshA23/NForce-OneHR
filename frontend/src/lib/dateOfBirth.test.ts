import { describe, expect, it } from 'vitest';
import { changedDateOfBirthError, dateOfBirthError } from './dateOfBirth';

const TODAY = '2026-12-24';

describe('date of birth', () => {
  it('refuses the future and under 18, accepts exactly 18 and blank', () => {
    expect(dateOfBirthError('2026-12-25', TODAY)).toMatch(/future/);
    expect(dateOfBirthError('2008-12-25', TODAY)).toMatch(/at least 18/);
    expect(dateOfBirthError('2008-12-24', TODAY)).toBeNull();
    expect(dateOfBirthError('', TODAY)).toBeNull();
  });
  it('checks only a changed date', () => {
    expect(changedDateOfBirthError('2015-01-01', '2015-01-01', TODAY)).toBeNull();
    expect(changedDateOfBirthError('2015-01-02', '2015-01-01', TODAY)).toMatch(/at least 18/);
    expect(changedDateOfBirthError('2015-01-01', null, TODAY)).toMatch(/at least 18/);
  });
});
