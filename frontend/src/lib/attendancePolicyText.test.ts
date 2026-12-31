import { describe, expect, it } from 'vitest';
import type { WfhPolicy } from '../api/attendanceRequests';
import type { PenalizationPolicy } from '../api/penalizationPolicy';
import { earlyGoingBlocks, excessBreakBlocks, timeTrackingBlocks, type PolicyBlock } from './attendancePolicyText';

const text = (blocks: PolicyBlock[]) => blocks.map((b) => (b.type === 'bullets' ? b.items.join('\n') : b.text)).join('\n');

const wfh: WfhPolicy = {
  name: 'P', limitPerWeek: 1, limitPerMonth: 4, limitPerYear: null, noticeDays: 3, noticeDayType: 'WORKING', backDatedDays: 0,
  allowedModes: ['FULL_DAY'], approvalMode: 'AUTO_APPROVE_WITHIN_LIMITS', restrictedWeekdays: ['MONDAY'],
  restrictDayBeforeHoliday: false, restrictDayAfterHoliday: true, overLimitBehaviour: 'BLOCK',
  partialDayMonthlyMinutes: 90, partialDayAllowedModes: ['LEAVING_EARLY'], partialDayNoticeDays: 0,
};
const balance = { usedCount: 0, limitCount: 3, remainingCount: 3, unlimited: false, lookbackDays: 7 };

describe('Time Tracking Policy', () => {
  it("shows the employee's own limits, not fixed ones", () => {
    const t = text(timeTrackingBlocks(wfh, balance));
    expect(t).toContain('up to 1 day a week and 4 days a month');
    expect(t).toContain('at least 3 working days ahead');
    expect(t).toContain('Not allowed on Mondays and the day after a holiday');
    expect(t).toContain('Requests inside the limits are approved automatically');
    expect(t).toContain('1 hour 30 minutes in a month');
    expect(t).toContain('leaving early');
    expect(t).not.toContain('arriving late');
    expect(t).toContain('3 requests in a calendar month');
    expect(t).toContain('today and the 6 days before it');
  });

  it('says web check-in needs no approval', () => {
    expect(text(timeTrackingBlocks(wfh, balance))).toContain('Web Clock In: it needs no approval');
  });

  it('has no limits to show someone who is exempt, and never guesses when a rule cannot be read', () => {
    expect(text(timeTrackingBlocks(wfh, { ...balance, unlimited: true }))).toContain('any number of requests, for any past day');
    const failed = text(timeTrackingBlocks(null, null));
    expect(failed).toContain('Could not load these rules');
    expect(failed).not.toMatch(/\d/);
  });
});

describe('Early Going and Excess Break', () => {
  const policy = (extra: Partial<PenalizationPolicy>) => ({ basicInfo: { bufferPeriodDays: 2 }, ...extra }) as PenalizationPolicy;

  it('states the configured rule', () => {
    const early = text(earlyGoingBlocks(policy({ earlyGoing: { enabled: true, gracePeriodMinutes: 15, exemptCount: 2, exemptPeriod: 'MONTH', deductionDays: 0.5, deductionPerShifts: 1 } })));
    expect(early).toContain('up to 15 minute(s) before your shift ends');
    expect(early).toContain('2 time(s) per month');
    expect(early).toContain('0.5 day(s) for every incident');
    expect(early).toContain('buffer period of 2 day(s)');
    const breaks = text(excessBreakBlocks(policy({ excessBreak: { enabled: true, maxBreakMinutes: 60, exemptCount: 1, exemptPeriod: 'WEEK', deductionDays: 1 } })));
    expect(breaks).toContain('add up to 1 hour.');
    expect(breaks).toContain('1 time(s) per week');
  });

  it('a rule that is off, or missing, says so', () => {
    expect(text(earlyGoingBlocks(policy({})))).toContain('Not currently enabled');
    expect(text(excessBreakBlocks(policy({})))).toContain('Not currently enabled');
  });
});
