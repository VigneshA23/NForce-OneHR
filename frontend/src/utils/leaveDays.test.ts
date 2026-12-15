import { afterEach, describe, expect, it } from 'vitest';
import { roundDays, daysByYear, viewableBalanceYears, yearlyQuota, yearBreakdownLabel, backdateEarliest, partialDayLabel, quarterDayHours, daysAsHours, advanceImpact, withHalfDayEdges, halfDayEdgesLabel, setLeaveYearStartMonth, getLeaveYearStartMonth, leaveYearOf, leaveYearLabel } from './leaveDays';

describe('roundDays', () => {
  it('strips IEEE-754 noise from a subtraction of two exact 2-decimal values', () => {
    expect(roundDays(15 - 13.7)).toBe(1.3);
  });

  it('strips IEEE-754 noise from summing several 2-decimal values', () => {
    expect(roundDays(13.75 + 0.5 + 0)).toBe(14.25);
  });

  it('leaves an already-exact value unchanged', () => {
    expect(roundDays(14.75)).toBe(14.75);
    expect(roundDays(0)).toBe(0);
  });
});

describe('daysByYear (YE-03/YE-04)', () => {
  it('keeps a request inside one year whole', () => {
    expect([...daysByYear('2026-12-01', '2026-12-04', false)]).toEqual([[2026, 4]]);
  });
  it('splits a request over New Year by date', () => {
    expect([...daysByYear('2026-12-30', '2027-01-02', false)]).toEqual([[2026, 2], [2027, 2]]);
  });
  it('charges a half day to the year of its single date', () => {
    expect([...daysByYear('2027-01-01', '2027-01-01', true)]).toEqual([[2027, 0.5]]);
  });
  it('returns nothing for an incomplete or reversed range', () => {
    expect(daysByYear('', '2027-01-01', false).size).toBe(0);
    expect(daysByYear('2027-01-05', '2027-01-01', false).size).toBe(0);
  });
});

describe('viewableBalanceYears', () => {
  it('is only the current year before November', () => {
    expect(viewableBalanceYears(new Date(2026, 9, 31))).toEqual([2026]);
  });
  it('adds the next year from 1 November', () => {
    expect(viewableBalanceYears(new Date(2026, 10, 1))).toEqual([2026, 2027]);
    expect(viewableBalanceYears(new Date(2026, 11, 31))).toEqual([2026, 2027]);
  });
});

describe('yearlyQuota of an expected (not yet started) year', () => {
  it('is the expected quota, not the 0 credited so far', () => {
    expect(yearlyQuota({ leaveTypeCode: 'PAID', leaveTypeName: 'Paid Leave', year: 2027, expected: true,
      totalDays: 0, usedDays: 0, remainingDays: 0, annualQuotaDays: 15 })).toBe(15);
  });
});

describe('yearBreakdownLabel', () => {
  it('labels each year of a cross-year request from the days actually charged', () => {
    expect(yearBreakdownLabel({ '2026': 3, '2027': 1 })).toBe('2026: 3d · 2027: 1d');
  });
  it('shows working days, not calendar days, when weekly offs fall in the range', () => {
    // 24-Dec-2026 .. 02-Jan-2027: 8 + 2 calendar days, but Dec 26-27 and Jan 2 are weekly offs -> 6 + 1 = 7 charged
    expect(yearBreakdownLabel({ '2026': 6, '2027': 1 })).toBe('2026: 6d · 2027: 1d');
  });
  it('orders the years ascending and keeps quarter days', () => {
    expect(yearBreakdownLabel({ '2027': 1.5, '2026': 2.25 })).toBe('2026: 2.25d · 2027: 1.5d');
  });
  it('is null for a single-year request or no split', () => {
    expect(yearBreakdownLabel({ '2026': 4 })).toBeNull();
    expect(yearBreakdownLabel(null)).toBeNull();
    expect(yearBreakdownLabel(undefined)).toBeNull();
  });
});

describe('backdateEarliest (LV-09)', () => {
  it('is today with no window', () => {
    expect(backdateEarliest('2026-12-01', 0)).toBe('2026-12-01');
  });
  it('goes back the window, across month and year ends', () => {
    expect(backdateEarliest('2026-12-01', 7)).toBe('2026-11-24');
    expect(backdateEarliest('2027-01-03', 7)).toBe('2026-12-27');
  });
});

describe('hours and day equivalents (LV-13)', () => {
  it('labels hourly and quarter-day requests with both', () => {
    expect(partialDayLabel('HOURLY', 3, 0.38)).toBe('3 h = 0.38 days');
    expect(partialDayLabel('QUARTER_DAY', 2.25, 0.25)).toBe('Quarter day: 2.25 h = 0.25 days');
    expect(partialDayLabel('FULL_DAY', null, 1)).toBeNull();
    expect(partialDayLabel('HALF_DAY', null, 0.5)).toBeNull();
  });

  it('works out a quarter of the shift and a balance in hours', () => {
    expect(quarterDayHours(9)).toBe(2.25);
    expect(quarterDayHours(8)).toBe(2);
    expect(daysAsHours(12.5, 9)).toBe(112.5);
  });
});

describe('advanceImpact (LV-15)', () => {
  it('says nothing while the credited balance stays at or above zero', () => {
    expect(advanceImpact(3, 10, 0, 3)).toBeNull();
  });
  it('covers an advance from credits still to come this year', () => {
    expect(advanceImpact(1, 10, 0, 2.5)).toBe('You will go -1.5 days into advance leave, covered by your credits still to come this year.');
  });
  it("names the part beyond the year's entitlement", () => {
    // 0 credited left, nothing still to come, 2 days allowed below zero: a 1.5-day request goes beyond the year.
    expect(advanceImpact(0, 2, 2, 1.5)).toBe("You will go -1.5 days into advance leave, 1.5 days of it beyond this year's entitlement: recovered from next year's credits first (or from your final settlement if you leave).");
    expect(advanceImpact(-1, 2, 2, 1)).toContain('-2 days into advance leave, 1 day of it beyond');
  });
});

describe('half-day start / end of a multi-day request (YE-03 enhancement)', () => {
  it('takes half a day off the first and/or last date', () => {
    const split = daysByYear('2027-03-08', '2027-03-09', false);
    expect(withHalfDayEdges(split, '2027-03-08', '2027-03-09', true, true).get(2027)).toBe(1);
    expect(withHalfDayEdges(split, '2027-03-08', '2027-03-09', true, false).get(2027)).toBe(1.5);
    expect(withHalfDayEdges(split, '2027-03-08', '2027-03-09', false, false).get(2027)).toBe(2);
  });

  it('charges each half to its own leave year across New Year', () => {
    const split = daysByYear('2026-12-31', '2027-01-01', false);
    const out = withHalfDayEdges(split, '2026-12-31', '2027-01-01', true, true);
    expect(out.get(2026)).toBe(0.5);
    expect(out.get(2027)).toBe(0.5);
  });

  it('labels the half-day ends', () => {
    expect(halfDayEdgesLabel('SECOND_HALF', 'FIRST_HALF')).toBe('starts second half, ends first half');
    expect(halfDayEdgesLabel('SECOND_HALF', null)).toBe('starts second half');
    expect(halfDayEdgesLabel(null, 'FIRST_HALF')).toBe('ends first half');
    expect(halfDayEdgesLabel(undefined, undefined)).toBeNull();
  });
});

describe('YE-06 leave year start month', () => {
  afterEach(() => setLeaveYearStartMonth(1));

  it('defaults to January: the calendar year, labelled plainly', () => {
    expect(getLeaveYearStartMonth()).toBe(1);
    expect(leaveYearOf('2026-12-31')).toBe(2026);
    expect(leaveYearLabel(2026)).toBe('2026');
  });

  it('April: named by its start year and labelled like the fiscal year', () => {
    setLeaveYearStartMonth(4);
    expect(leaveYearOf('2026-03-31')).toBe(2025);
    expect(leaveYearOf('2026-04-01')).toBe(2026);
    expect(leaveYearLabel(2026)).toBe('FY 2026-27');
    expect(leaveYearLabel(2099)).toBe('FY 2099-00');
  });

  it('April: splits a request at 31 March, not 31 December', () => {
    setLeaveYearStartMonth(4);
    expect([...daysByYear('2026-03-30', '2026-04-02', false)]).toEqual([[2025, 2], [2026, 2]]);
    expect([...daysByYear('2026-12-30', '2027-01-02', false)]).toEqual([[2026, 4]]);
    expect([...withHalfDayEdges(daysByYear('2026-03-30', '2026-04-02', false), '2026-03-30', '2026-04-02', true, true)])
      .toEqual([[2025, 1.5], [2026, 1.5]]);
    expect(yearBreakdownLabel({ 2025: 2, 2026: 2 })).toBe('FY 2025-26: 2d · FY 2026-27: 2d');
  });

  it('April: next year becomes viewable from 1 February', () => {
    setLeaveYearStartMonth(4);
    expect(viewableBalanceYears(new Date(2026, 11, 3))).toEqual([2026]);
    expect(viewableBalanceYears(new Date(2027, 0, 31))).toEqual([2026]);
    expect(viewableBalanceYears(new Date(2027, 1, 1))).toEqual([2026, 2027]);
  });

  it('ignores an invalid month', () => {
    setLeaveYearStartMonth(13);
    expect(getLeaveYearStartMonth()).toBe(1);
  });
});
