import { describe, expect, it } from 'vitest';
import { benchStartError } from './benchStart';

describe('benchStartError', () => {
  it('refuses a date before the employee joined and names the joining date', () => {
    expect(benchStartError('2026-12-23', '2026-12-24')).toBe("Bench cannot start before the employee's date of joining (24 Dec 2026).");
  });

  it('accepts the joining date and any later date', () => {
    expect(benchStartError('2026-12-24', '2026-12-24')).toBeNull();
    expect(benchStartError('2027-01-01', '2026-12-24')).toBeNull();
  });

  it('asks for a date when it is empty, and allows any date when no employee is chosen', () => {
    expect(benchStartError('', '2026-12-24')).toBe('Choose a start date.');
    expect(benchStartError('2020-01-01', null)).toBeNull();
  });
});
