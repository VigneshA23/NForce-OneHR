import { describe, expect, it } from 'vitest';
import { asOption } from './HrPersonalDetailsModal';
import { GENDERS, MARITAL_STATUSES } from './shared';

describe('HR personal details: stored values to form options', () => {
  it('shows an older spelling as the listed option', () => {
    expect(asOption('MALE', GENDERS)).toBe('Male');
    expect(asOption(' married', MARITAL_STATUSES)).toBe('Married');
  });
  it('keeps a value no option matches, and blank as blank', () => {
    expect(asOption('M', GENDERS)).toBe('M');
    expect(asOption(null, GENDERS)).toBe('');
  });
});
