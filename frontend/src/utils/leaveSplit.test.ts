import { describe, expect, it } from 'vitest';
import type { LeaveSplitOption, LeaveSplitPart } from '../api/leave';
import { daysText, defaultSplitOption, shortDate, splitOptionLabel, splitPartLabel, unpaidBlockedMessage } from './leaveSplit';

const part = (p: Partial<LeaveSplitPart>): LeaveSplitPart => ({
  startDate: '2026-12-11', endDate: '2026-12-11', halfDay: false, halfDaySession: null,
  startSession: null, endSession: null, days: null, problem: null, ...p,
});
const option = (code: string, problem: string | null = null, days: number | null = 2.5): LeaveSplitOption => ({
  leaveTypeCode: code, leaveTypeName: code === 'UNPAID' ? 'Unpaid Leave' : 'Study Leave',
  classification: code === 'UNPAID' ? 'UNPAID' : 'PAID', days, problem,
});

describe('leaveSplit', () => {
  it('formats a calendar date without a time-zone shift', () => {
    expect(shortDate('2026-12-11')).toBe('Fri 11 Dec');
    expect(shortDate('2027-01-01')).toBe('Fri 1 Jan');
  });

  it('labels half days, half-day edges and whole ranges', () => {
    expect(splitPartLabel(part({ halfDay: true, halfDaySession: 'FIRST_HALF' }))).toBe('Fri 11 Dec (first half)');
    expect(splitPartLabel(part({ halfDay: true, halfDaySession: 'SECOND_HALF' }))).toBe('Fri 11 Dec (second half)');
    expect(splitPartLabel(part({ endDate: '2026-12-15', startSession: 'SECOND_HALF' })))
      .toBe('Fri 11 Dec (from the second half) – Tue 15 Dec');
    expect(splitPartLabel(part({ endDate: '2026-12-14', endSession: 'FIRST_HALF' })))
      .toBe('Fri 11 Dec – Mon 14 Dec (until the first half)');
    expect(splitPartLabel(part({}))).toBe('Fri 11 Dec');
  });

  it('starts on the first type that can take the days', () => {
    expect(defaultSplitOption([option('UNPAID'), option('STUDY')])).toBe('UNPAID');
    expect(defaultSplitOption([option('UNPAID', 'Use your remaining paid leave first: 3 days of Study Leave.'), option('STUDY')])).toBe('STUDY');
    expect(defaultSplitOption([option('UNPAID', 'x'), option('STUDY', 'y')])).toBeNull();
  });

  it('shows days, or the reason a type is refused', () => {
    expect(daysText(1)).toBe('1 day');
    expect(daysText(2.5)).toBe('2.5 days');
    expect(splitOptionLabel(option('UNPAID'))).toBe('Unpaid Leave · 2.5 days');
    expect(splitOptionLabel(option('STUDY', 'Not enough 2026 Study Leave: 0 days available, 2.5 requested.')))
      .toBe('Study Leave - Not enough 2026 Study Leave: 0 days available, 2.5 requested.');
  });
});

describe('unpaidBlockedMessage', () => {
  it('names each paid type that still has days left', () => {
    expect(unpaidBlockedMessage([{ leaveTypeName: 'Casual Leave', days: 1.25 }, { leaveTypeName: 'Sick Leave', days: 1 }]))
      .toBe('You cannot apply for unpaid leave because you still have paid leave available: 1.25 days of Casual Leave, 1 day of Sick Leave. Use your paid leave first.');
  });
});
