import { describe, expect, it } from 'vitest';
import { buildStatutorySlab, parseSlab, toPercent, type StatutorySlabForm } from './statutorySlab';

const form = (over: Partial<StatutorySlabForm>): StatutorySlabForm => ({ employeeRatePct: '', employerRatePct: '', wageCeiling: '', amount: '', ...over });

describe('buildStatutorySlab', () => {
  it('saves the employer ESI rate typed on screen', () => {
    expect(buildStatutorySlab('ESI', form({ employeeRatePct: '0.75', employerRatePct: '3.25', wageCeiling: '21000' })))
      .toEqual({ employeeRate: 0.0075, employerRate: 0.0325, wageCeiling: 21000 });
  });

  it('revising only the ESI ceiling keeps the employer rate already saved', () => {
    const existing = parseSlab('{"employeeRate":0.0075,"employerRate":0.0325,"wageCeiling":21000}');
    const typed = form({ employeeRatePct: toPercent(existing.employeeRate), employerRatePct: toPercent(existing.employerRate), wageCeiling: '25000' });
    expect(buildStatutorySlab('ESI', typed, existing)).toEqual({ employeeRate: 0.0075, employerRate: 0.0325, wageCeiling: 25000 });
  });

  it('keeps values the form does not show', () => {
    expect(buildStatutorySlab('PROFESSIONAL_TAX', form({ amount: '250' }), { amount: 200, note: 'KA' })).toEqual({ amount: 250, note: 'KA' });
  });

  it('removes an employer rate the user cleared', () => {
    expect(buildStatutorySlab('PF', form({ employeeRatePct: '12', wageCeiling: '15000' }), { employeeRate: 0.12, employerRate: 0.12, wageCeiling: 15000 }))
      .toEqual({ employeeRate: 0.12, wageCeiling: 15000 });
  });

  it('is not ready while a required value is missing', () => {
    expect(buildStatutorySlab('ESI', form({ employeeRatePct: '0.75' }))).toBeNull();
    expect(buildStatutorySlab('PROFESSIONAL_TAX', form({}))).toBeNull();
  });
});

describe('percentages', () => {
  it('shows a saved rate without rounding noise', () => {
    expect(toPercent(0.07)).toBe('7');
    expect(toPercent(0.0325)).toBe('3.25');
    expect(toPercent(undefined)).toBe('');
  });
});

describe('parseSlab', () => {
  it('reads anything that is not an object as empty', () => {
    expect(parseSlab('[1]')).toEqual({});
    expect(parseSlab('nope')).toEqual({});
    expect(parseSlab(undefined)).toEqual({});
  });
});
