import { describe, expect, it } from 'vitest';
import { canRegularizeMissingDay, isAbsentDay, type DayFacts } from './attendanceDays';

const past: DayFacts = { isFuture: false, isToday: false, isBeforeJoining: false, isWeekend: false };

describe('absent days', () => {
  it('a past working day with nothing recorded is an absence', () => {
    expect(isAbsentDay(past)).toBe(true);
    // The row the server adds only to carry a "No attendance" penalty has no check-in and no status.
    expect(isAbsentDay({ ...past, record: { checkInAt: null, status: null } })).toBe(true);
  });

  it('today, the future, days off, leave and recorded days are not', () => {
    const not: Partial<DayFacts>[] = [
      { isToday: true }, { isFuture: true }, { isBeforeJoining: true }, { isWeekend: true }, { holidayName: 'Diwali' },
      { leaveTypeName: 'Casual Leave' }, { regularization: {} },
      { record: { checkInAt: '2026-12-01T09:00:00', status: 'PRESENT' } }, { record: { checkInAt: null, status: 'ON_LEAVE' } },
    ];
    for (const n of not) expect(isAbsentDay({ ...past, ...n })).toBe(false);
  });
});

it('Regularize is offered on a day with no record that the employee was expected to work', () => {
  expect(canRegularizeMissingDay(past)).toBe(true);
  expect(canRegularizeMissingDay({ ...past, isWeekend: true })).toBe(false);
  expect(canRegularizeMissingDay({ ...past, holidayName: 'Diwali' })).toBe(false);
  expect(canRegularizeMissingDay({ ...past, isFuture: true })).toBe(false);
});
