import { describe, expect, it } from 'vitest';
import type { OptionalHolidayOptions } from '../api/holidays';
import {
  allowanceLine, approvalNote, choiceLabel, firstAvailable, isOptionalHolidayType, leaveTypeLabel, relevantYears, yearUseLine,
} from './optionalHolidays';

const options: OptionalHolidayOptions = {
  locationId: 'l1', locationName: 'Hyderabad', perYear: 2, needsApproval: true,
  years: [
    { year: 2026, allowed: 2, taken: 1, pending: 1, left: 0 },
    { year: 2027, allowed: 2, taken: 0, pending: 0, left: 2 },
  ],
  holidays: [
    { holidayId: 'h1', name: 'Onam', date: '2026-08-26', status: 'TAKEN', requestId: 'r1' },
    { holidayId: 'h2', name: 'Diwali', date: '2026-11-08', status: 'ALLOWANCE_USED', requestId: null },
  ],
};

describe('optional holidays', () => {
  it('recognises the built-in type', () => {
    expect(isOptionalHolidayType('OPTIONAL_HOLIDAY')).toBe(true);
    expect(isOptionalHolidayType('PAID')).toBe(false);
  });

  it('labels a choice, saying why it cannot be chosen', () => {
    expect(choiceLabel(options.holidays[1])).toMatch(/^Diwali · .*2026 \(allowance used\)$/);
    expect(choiceLabel({ ...options.holidays[1], status: 'AVAILABLE' })).not.toContain('(');
  });

  it('describes the allowance for the years that have holidays', () => {
    expect(yearUseLine(options.years[0])).toBe('2026: 1 of 2 used, 1 requested');
    expect(relevantYears(options).map(y => y.year)).toEqual([2026]);
    expect(allowanceLine(options)).toBe('Up to 2 optional holidays a year · 2026: 1 of 2 used, 1 requested');
  });

  it('says whether the manager approves', () => {
    expect(approvalNote(options)).toBe('Your manager approves optional holidays.');
    expect(approvalNote({ ...options, needsApproval: false })).toContain('No approval needed at Hyderabad');
  });

  it('finds the first holiday still available', () => {
    expect(firstAvailable(options)).toBeNull();
    const open = { ...options, holidays: [...options.holidays, { holidayId: 'h3', name: 'Pongal', date: '2027-01-14', status: 'AVAILABLE' as const, requestId: null }] };
    expect(firstAvailable(open)?.holidayId).toBe('h3');
  });

  it('names the holiday on a request', () => {
    expect(leaveTypeLabel('Optional Holiday', 'Diwali')).toBe('Optional Holiday · Diwali');
    expect(leaveTypeLabel('Paid Leave', null)).toBe('Paid Leave');
  });
});
