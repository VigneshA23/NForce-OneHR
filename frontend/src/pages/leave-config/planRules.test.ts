import { describe, expect, it } from 'vitest';
import { EMPTY_ELIGIBILITY, appliesToSummary, sameEligibility } from './AppliesTo';
import type { LeavePreview, LeaveRuleSummary, LeaveType, PlanTypeRule } from '../../api/leave';
import {
  advanceCeiling,
  DEFAULT_ACCRUAL, DEFAULT_YEAR_END, EMPTY_LIMITS, EMPTY_RULE_ELIGIBILITY, NO_LEAVE_TYPES, accrualSummary, attachmentProblem, creditedAllAtOnce, extensionsOf, fileTypesOf, firstOfNextMonth, formsFor, hourlyDays, isHalfHourStep, limitsPayload, modeFor, previewNotes, prorationExample, ruleLines, summaryOf, toPayload, yearEndPayload, yearEndSummary,
} from './planRules';

const paid: LeaveType = { id: 'p', code: 'PAID', name: 'Paid Leave', classification: 'PAID', entitlementBasis: 'ANNUAL', active: true };
const unpaid: LeaveType = { id: 'u', code: 'UNPAID', name: 'Unpaid Leave', classification: 'UNPAID', entitlementBasis: 'UNLIMITED', active: true };
const maternity: LeaveType = { id: 'm', code: 'MAT', name: 'Maternity', classification: 'PAID', entitlementBasis: 'PER_OCCURRENCE', active: true };
const retired: LeaveType = { id: 'r', code: 'OLD', name: 'Old Leave', classification: 'PAID', entitlementBasis: 'ANNUAL', active: false };
const types = [paid, unpaid, maternity, retired];

const paidRule: PlanTypeRule = {
  leaveTypeId: 'p', leaveTypeCode: 'PAID', leaveTypeName: 'Paid Leave', classification: 'PAID', entitlementBasis: 'ANNUAL',
  leaveTypeActive: true, days: 15, creditFrequency: 'MONTHLY', carryForwardEnabled: true, carryForwardMaxDays: 5,
  carryForwardExpiryMonths: 3, carryForwardPriority: 'CURRENT_FIRST', eligibility: EMPTY_RULE_ELIGIBILITY,
};

describe('plan rule forms (LV-01)', () => {
  it('lists every active type, marking those the plan includes, and hides inactive types it does not include', () => {
    const forms = formsFor(types, [paidRule]);
    expect(forms.map(f => [f.leaveTypeId, f.included])).toEqual([['p', true], ['u', false], ['m', false]]);
    expect(forms[0]).toMatchObject({ days: '15', creditFrequency: 'MONTHLY', carryForwardMaxDays: '5', carryForwardExpiryMonths: '3' });
    expect(forms.find(f => f.leaveTypeId === 'm')?.days).toBe('182'); // prefill only
  });

  it('builds the payload: days only for paid types, carry-forward only for regular paid leave', () => {
    const forms = formsFor(types, [paidRule]).map(f => ({ ...f, included: true, carryForwardEnabled: true, carryForwardMaxDays: '4' }));
    const { rules, error } = toPayload(forms, types);
    expect(error).toBeUndefined();
    expect(rules.find(r => r.leaveTypeId === 'u')).toMatchObject({ days: null, creditFrequency: null, carryForwardEnabled: false });
    expect(rules.find(r => r.leaveTypeId === 'm')).toMatchObject({ days: 182, creditFrequency: null, carryForwardEnabled: false });
    expect(rules.find(r => r.leaveTypeId === 'p')).toMatchObject({ days: 15, carryForwardMaxDays: 4, carryForwardExpiryMonths: 3 });
  });

  it('names the leave type in validation errors', () => {
    const forms = formsFor(types, [paidRule]);
    expect(toPayload([{ ...forms[0], days: '' }], types).error).toBe('Paid Leave: days must be between 0 and 999');
    expect(toPayload([{ ...forms[0], carryForwardExpiryMonths: '30' }], types).error).toMatch(/^Paid Leave: carried-forward days/);
  });

  it('refuses a plan with no leave type ticked', () => {
    const none = formsFor(types, [paidRule]).map(f => ({ ...f, included: false }));
    expect(toPayload(none, types)).toEqual({ rules: [], error: NO_LEAVE_TYPES });
    expect(toPayload([], types).error).toBe('Select at least one leave type for this plan.');
  });

  it('defaults a change to the 1st of next month, across a year end', () => {
    expect(firstOfNextMonth(new Date(2026, 10, 27))).toBe('2026-12-01');
    expect(firstOfNextMonth(new Date(2026, 11, 5))).toBe('2027-01-01');
  });
});

describe('request rules (LV-02)', () => {
  const blank = formsFor(types, [paidRule])[0];

  it('sends no limits as nulls, and keeps half days allowed by default', () => {
    const { rules } = toPayload([blank], types);
    expect(rules[0].limits).toMatchObject({
      entitlementMode: 'QUOTA', maxDaysPerRequest: null, noticeDays: null, allowHalfDay: true, allowHourly: false,
      attachmentAllowedTypes: null, notNextToTypeIds: [],
    });
  });

  it('sends the ticked file types as extensions, drops minimum hours without hourly leave, and a type blocking itself', () => {
    const l = limitsPayload(paid, {
      ...EMPTY_LIMITS, attachmentFileTypes: ['IMAGE', 'PDF'], minHours: '2', notNextToTypeIds: ['p', 'u'],
    }, 'QUOTA');
    expect(l).toMatchObject({ attachmentAllowedTypes: 'pdf,jpg,jpeg,png', minHours: null, notNextToTypeIds: ['u'] });
  });

  it('requires minimum hours, in 0.5-hour steps, when leave by the hour is allowed', () => {
    expect(limitsPayload(paid, { ...EMPTY_LIMITS, allowHourly: true }, 'QUOTA'))
      .toBe('Paid Leave: set the minimum hours when leave by the hour is allowed');
    expect(limitsPayload(paid, { ...EMPTY_LIMITS, allowHourly: true, minHours: '1.25' }, 'QUOTA'))
      .toBe('Paid Leave: minimum hours must be in steps of 0.5 (e.g. 1, 1.5, 2)');
    expect(limitsPayload(paid, { ...EMPTY_LIMITS, allowHourly: true, minHours: '1.5' }, 'QUOTA'))
      .toMatchObject({ allowHourly: true, minHours: 1.5 });
  });

  it('counts hours in 0.5-hour steps', () => {
    expect([0.5, 1, 1.5, 7.5].every(isHalfHourStep)).toBe(true);
    expect([0, 0.25, 1.3, 2.75].some(isHalfHourStep)).toBe(false);
  });

  it('maps stored extensions to file-type checkboxes, dropping anything unknown', () => {
    expect(fileTypesOf(' PDF, .jpg,abc, xyz ')).toEqual(['PDF', 'IMAGE']);
    expect(fileTypesOf('docx')).toEqual(['WORD']);
    expect(fileTypesOf(null)).toEqual([]);
    expect(extensionsOf([])).toBeNull();
    expect(extensionsOf(['EXCEL', 'WORD'])).toBe('doc,docx,xls,xlsx');
  });

  it('never sends a yearly request cap or a file size: the size is always 10 MB', () => {
    const l = limitsPayload(paid, EMPTY_LIMITS, 'QUOTA');
    expect(l).toMatchObject({ maxRequestsPerYear: null, attachmentMaxMb: null });
  });

  it('rejects limits that contradict each other, naming the type', () => {
    expect(limitsPayload(paid, { ...EMPTY_LIMITS, minDaysPerRequest: '3', maxDaysPerRequest: '2' }, 'QUOTA'))
      .toBe("Paid Leave: the minimum days per request can't be more than the maximum");
    expect(limitsPayload(paid, { ...EMPTY_LIMITS, noticeAppliesOverDays: '2' }, 'QUOTA')).toMatch(/notice days/);
    expect(limitsPayload(paid, { ...EMPTY_LIMITS, maxRequestsPerMonth: '1.5' }, 'QUOTA')).toMatch(/whole number/);
    // LV-09: a back-dated window is whole days up to 365; 0 / blank means not back-dated.
    expect(limitsPayload(paid, { ...EMPTY_LIMITS, backdateWindowDays: '400' }, 'QUOTA')).toMatch(/back-dated days/);
    expect((limitsPayload(paid, { ...EMPTY_LIMITS, backdateWindowDays: '7' }, 'QUOTA') as { backdateWindowDays: number }).backdateWindowDays).toBe(7);
    expect((limitsPayload(paid, { ...EMPTY_LIMITS, backdateWindowDays: '0' }, 'QUOTA') as { backdateWindowDays: number | null }).backdateWindowDays).toBeNull();
  });

  it('allows a negative balance only on regular paid leave with days (LV-15)', () => {
    expect((limitsPayload(paid, { ...EMPTY_LIMITS, negativeBalanceLimitDays: '1.5' }, 'QUOTA') as { negativeBalanceLimitDays: number }).negativeBalanceLimitDays).toBe(1.5);
    expect((limitsPayload(paid, { ...EMPTY_LIMITS, negativeBalanceLimitDays: '' }, 'QUOTA') as { negativeBalanceLimitDays: number | null }).negativeBalanceLimitDays).toBeNull();
    expect(limitsPayload(unpaid, { ...EMPTY_LIMITS, negativeBalanceLimitDays: '2' }, 'QUOTA')).toMatch(/negative balance/);
    expect(limitsPayload(paid, { ...EMPTY_LIMITS, entitlementMode: 'UNLIMITED', negativeBalanceLimitDays: '2' }, 'UNLIMITED')).toMatch(/negative balance/);
    expect(limitsPayload(paid, { ...EMPTY_LIMITS, negativeBalanceLimitDays: '400' }, 'QUOTA')).toMatch(/days below zero/);
    // Quarter-day steps only.
    for (const bad of ['0.3', '1.1', '2.37', '0.1']) {
      expect(limitsPayload(paid, { ...EMPTY_LIMITS, negativeBalanceLimitDays: bad }, 'QUOTA'))
        .toBe('Paid Leave: "below zero" days must be in steps of 0.25 (e.g. 0.25, 0.5, 0.75, 1)');
    }
    for (const ok of ['0.25', '0.5', '0.75', '1', '2.5', '11']) {
      expect((limitsPayload(paid, { ...EMPTY_LIMITS, negativeBalanceLimitDays: ok }, 'QUOTA') as { negativeBalanceLimitDays: number }).negativeBalanceLimitDays).toBe(Number(ok));
    }
    expect(ruleLines(summaryOf({ ...(limitsPayload(paid, { ...EMPTY_LIMITS, negativeBalanceLimitDays: '2' }, 'QUOTA') as object) } as never, () => '')))
      .toContain('Up to 2 days can be taken in advance (balance below zero)');
  });

  it('"below zero" is an advance cap: never on all-at-once credits, never more than the credits still to come', () => {
    const [form] = formsFor(types, [paidRule]); // 15 days, credited monthly
    const withLimit = (limit: string, extra: object = {}) => ({ ...form, ...extra, limits: { ...form.limits, negativeBalanceLimitDays: limit } });
    const atEnd = { accrual: { ...form.accrual, timing: 'END' as const } };
    // Monthly: 1.25 is credited on day one, so 13.75 is still to come.
    expect(toPayload([withLimit('13.75')], types).error).toBeUndefined();
    expect(toPayload([withLimit('14')], types).error)
      .toBe('Paid Leave: "below zero" can\'t be more than 13.75 days (the credits still to come after the first credit)');
    expect(toPayload([withLimit('15')], types).error).toMatch(/can't be more than 13\.75 days/);
    // A ceiling between quarter steps is shown as the largest step allowed (10 monthly: 10 - 0.83 = 9.17 → 9).
    expect(toPayload([withLimit('9.25', { days: '10' })], types).error).toMatch(/can't be more than 9 days/);
    expect(toPayload([withLimit('9', { days: '10' })], types).error).toBeUndefined();
    expect(toPayload([withLimit('11.25', { creditFrequency: 'QUARTERLY' })], types).error).toBeUndefined();
    expect(toPayload([withLimit('11.5', { creditFrequency: 'QUARTERLY' })], types).error).toMatch(/can't be more than 11\.25 days/);
    expect(toPayload([withLimit('7.5', { creditFrequency: 'HALF_YEARLY' })], types).error).toBeUndefined();
    expect(toPayload([withLimit('8', { creditFrequency: 'HALF_YEARLY' })], types).error).toMatch(/can't be more than 7\.5 days/);
    // Credited at the end of each period: the whole year is still to come.
    expect(toPayload([withLimit('15', atEnd)], types).error).toBeUndefined();
    expect(toPayload([withLimit('20', atEnd)], types).error)
      .toBe('Paid Leave: "below zero" can\'t be more than 15 days (the year\'s days, all still to come)');
    expect(toPayload([withLimit('5', { creditFrequency: 'YEARLY' })], types).error)
      .toBe('Paid Leave: "below zero" isn\'t available when the leave is credited all at once');
    // Yearly but credited at the end of the year: the days still come later, so taking them in advance is allowed.
    expect(toPayload([withLimit('5', { creditFrequency: 'YEARLY', accrual: { ...form.accrual, timing: 'END' } })], types).error).toBeUndefined();
    expect(creditedAllAtOnce('YEARLY', 'START')).toBe(true);
    expect(creditedAllAtOnce('YEARLY', 'END')).toBe(false);
    expect(creditedAllAtOnce('MONTHLY', 'START')).toBe(false);
  });

  it('the "below zero" ceiling is what is still to come after the first credit (2 decimals, half up)', () => {
    expect(advanceCeiling(15, 'MONTHLY', 'START')).toBe(13.75);
    expect(advanceCeiling(12, 'MONTHLY', 'START')).toBe(11);
    expect(advanceCeiling(15, 'QUARTERLY', 'START')).toBe(11.25);
    expect(advanceCeiling(15, 'HALF_YEARLY', 'START')).toBe(7.5);
    expect(advanceCeiling(15, 'YEARLY', 'START')).toBe(0);
    expect(advanceCeiling(10, 'MONTHLY', 'START')).toBe(9.17); // 10 / 12 = 0.83 credited first
    expect(advanceCeiling(1.5, 'QUARTERLY', 'START')).toBe(1.12); // 0.375 rounds up to 0.38, as the backend
    for (const f of ['MONTHLY', 'QUARTERLY', 'HALF_YEARLY', 'YEARLY'] as const) expect(advanceCeiling(15, f, 'END')).toBe(15);
    expect(advanceCeiling(null, 'MONTHLY', 'START')).toBeNull();
    expect(advanceCeiling(NaN, 'MONTHLY', 'START')).toBeNull();
  });

  it('earned-only and unlimited paid leave need no days; unlimited leave cannot carry forward', () => {
    const earned = { ...blank, days: '', carryForwardEnabled: false, limits: { ...EMPTY_LIMITS, entitlementMode: 'EARNED_ONLY' as const } };
    expect(toPayload([earned], types).rules[0]).toMatchObject({ days: 0, limits: { entitlementMode: 'EARNED_ONLY' } });
    const unlimited = { ...blank, carryForwardEnabled: true, limits: { ...EMPTY_LIMITS, entitlementMode: 'UNLIMITED' as const } };
    expect(toPayload([unlimited], types).error).toMatch(/no balance to carry forward/);
  });

  it('reads back a saved rule into the form', () => {
    const saved: PlanTypeRule = {
      ...paidRule,
      limits: {
        entitlementMode: 'QUOTA', minDaysPerRequest: null, maxDaysPerRequest: 3, maxRequestsPerMonth: 2, maxRequestsPerYear: null,
        maxConsecutiveDays: null, noticeDays: 7, noticeAppliesOverDays: 2, allowHalfDay: false, allowHourly: true, minHours: 2,
        attachmentRequiredOverDays: 2, attachmentAllowedTypes: 'pdf', attachmentMaxMb: 5, notNextToTypeIds: ['u'],
        sandwichEnabled: false, sandwichAppliesTo: 'BOTH', sandwichMinDays: null, sandwichAcrossRequests: false,
      },
    };
    expect(formsFor(types, [saved])[0].limits).toMatchObject({
      maxDaysPerRequest: '3', maxRequestsPerMonth: '2', noticeDays: '7', allowHalfDay: false, allowHourly: true, minHours: '2',
      attachmentFileTypes: ['PDF'], notNextToTypeIds: ['u'],
    });
  });

  const summary: LeaveRuleSummary = {
    entitlementMode: 'QUOTA', minDaysPerRequest: null, maxDaysPerRequest: 3, maxRequestsPerMonth: 1, maxRequestsPerYear: null,
    maxConsecutiveDays: null, noticeDays: 7, noticeAppliesOverDays: 2, allowHalfDay: false, allowHourly: true, minHours: 2,
    attachmentRequiredOverDays: 2, attachmentAllowedTypes: ['pdf', 'jpg'], attachmentMaxMb: 5, notNextTo: ['Casual Leave'],
    hoursPerDay: 8, sandwichEnabled: false, sandwichAppliesTo: 'BOTH', sandwichMinDays: null, sandwichAcrossRequests: false,
  };

  it('describes the rules for the apply form', () => {
    expect(ruleLines(summary)).toEqual([
      'At most 3 days per request',
      'At most 1 request a month',
      'Apply 7 days ahead for more than 2 days',
      'No half days',
      'Can be taken by the hour (at least 2 hours)',
      'Attachment needed over 2 days (PDF, JPG, max 10 MB)',
      'Not next to Casual Leave',
    ]);
    expect(ruleLines({ ...summary, maxDaysPerRequest: null, maxRequestsPerMonth: null, noticeDays: null, allowHalfDay: true,
      allowHourly: false, attachmentRequiredOverDays: null, notNextTo: [] })).toEqual([]);
  });

  it('checks a file before upload and converts hours to days', () => {
    expect(attachmentProblem(summary, 'Sick Leave', 'scan.docx', 100)).toBe('Sick Leave attachments must be PDF, JPG.');
    // The size limit is always 10 MB, whatever an older plan stored.
    expect(attachmentProblem(summary, 'Sick Leave', 'scan.PDF', 6 * 1024 * 1024)).toBeNull();
    expect(attachmentProblem(summary, 'Sick Leave', 'scan.PDF', 11 * 1024 * 1024)).toBe('Sick Leave attachments can be at most 10 MB.');
    expect(attachmentProblem(summary, 'Sick Leave', 'scan.pdf', 1024)).toBeNull();
    expect(hourlyDays(2, 8)).toBe(0.25);
    expect(hourlyDays(3, 8)).toBe(0.38);
  });
});

describe('entitlement mode (LV-02)', () => {
  it('is always earned-only for Comp-Off and only selectable for regular paid leave', () => {
    const compOff: LeaveType = { id: 'c', code: 'COMP_OFF', name: 'Comp-Off', classification: 'PAID', entitlementBasis: 'ANNUAL', active: true };
    expect(modeFor(compOff, { ...EMPTY_LIMITS, entitlementMode: 'QUOTA' })).toBe('EARNED_ONLY');
    expect(modeFor(maternity, { ...EMPTY_LIMITS, entitlementMode: 'UNLIMITED' })).toBe('QUOTA');
    expect(modeFor(paid, { ...EMPTY_LIMITS, entitlementMode: 'UNLIMITED' })).toBe('UNLIMITED');
  });
});

describe('sandwich rule (LV-07)', () => {
  it('sends the sandwich options, never for per-occurrence leave', () => {
    const f = { ...EMPTY_LIMITS, sandwichEnabled: true, sandwichAppliesTo: 'WEEK_OFFS' as const, sandwichMinDays: '3', sandwichAcrossRequests: true };
    expect(limitsPayload(paid, f, 'QUOTA')).toMatchObject({
      sandwichEnabled: true, sandwichAppliesTo: 'WEEK_OFFS', sandwichMinDays: 3, sandwichAcrossRequests: true,
    });
    expect(limitsPayload(maternity, f, 'QUOTA')).toMatchObject({ sandwichEnabled: false, sandwichMinDays: null, sandwichAcrossRequests: false });
    expect(limitsPayload(paid, { ...f, sandwichMinDays: '0' }, 'QUOTA')).toMatch(/sandwich minimum days/);
  });

  it('describes it on the apply form', () => {
    const base: LeaveRuleSummary = {
      entitlementMode: 'QUOTA', minDaysPerRequest: null, maxDaysPerRequest: null, maxRequestsPerMonth: null, maxRequestsPerYear: null,
      maxConsecutiveDays: null, noticeDays: null, noticeAppliesOverDays: null, allowHalfDay: true, allowHourly: false, minHours: null,
      attachmentRequiredOverDays: null, attachmentAllowedTypes: [], attachmentMaxMb: null, notNextTo: [], hoursPerDay: 8,
      sandwichEnabled: true, sandwichAppliesTo: 'BOTH', sandwichMinDays: 3, sandwichAcrossRequests: true,
    };
    expect(ruleLines(base)).toEqual(['Weekly offs and holidays between leave days count as leave (leave of 3 days or more), also between separate requests']);
    expect(ruleLines({ ...base, sandwichAppliesTo: 'HOLIDAYS', sandwichMinDays: null, sandwichAcrossRequests: false }))
      .toEqual(['Holidays between leave days count as leave']);
  });

  it('lists sandwiched and uncounted dates from the preview', () => {
    const p: LeavePreview = {
      totalDays: 4, workingDays: 2, sandwichedDays: 2, summary: '4 days: 2 working + 2 sandwiched', daysByYear: { 2027: 4 }, problem: null,
      days: [
        { date: '2027-03-05', kind: 'WORKING', days: 1, note: null },
        { date: '2027-03-06', kind: 'SANDWICHED', days: 1, note: 'Weekly off' },
        { date: '2027-03-07', kind: 'SANDWICHED', days: 1, note: 'Weekly off' },
        { date: '2027-03-08', kind: 'WORKING', days: 1, note: null },
        { date: '2027-03-10', kind: 'HOLIDAY', days: 0, note: 'Holi' },
      ],
    };
    expect(previewNotes(p)).toEqual([
      'Counted as leave (sandwich): Sat 6 Mar (Weekly off), Sun 7 Mar (Weekly off)',
      'Not counted: Wed 10 Mar (Holi)',
    ]);
  });
});

describe('applies to: LV-06 criteria', () => {
  it('summarises marital status, grade, tenure and probation', () => {
    const e = { ...EMPTY_ELIGIBILITY, maritalStatuses: ['Married'], grades: ['G3'], minTenureMonths: 6, allowedDuringProbation: false };
    expect(appliesToSummary({ eligibility: e }, [], [])).toBe('Married · grade G3 · after 6 months of service · not during probation');
  });

  it('treats a changed tenure or probation flag as a change, and missing fields as the defaults', () => {
    const legacy = { genders: [], departmentIds: [], locationIds: [], employmentTypes: [], includeEmployeeIds: [], excludeEmployeeIds: [] };
    expect(sameEligibility(legacy, EMPTY_ELIGIBILITY)).toBe(true);
    expect(sameEligibility(EMPTY_ELIGIBILITY, { ...EMPTY_ELIGIBILITY, minTenureMonths: 3 })).toBe(false);
    expect(sameEligibility(EMPTY_ELIGIBILITY, { ...EMPTY_ELIGIBILITY, allowedDuringProbation: false })).toBe(false);
  });
});

describe('proration example (LV-04)', () => {
  it('shows the effect of each setting on a 16 October joiner, matching the server', () => {
    expect(prorationExample({ method: 'MONTHS', cutoffDay: null, rounding: 'NEAREST_HALF' }))
      .toBe('Example: 15 days a year, joined 16 Oct → 3.75 days for Oct–Dec, rounded to 4.');
    expect(prorationExample({ method: 'MONTHS', cutoffDay: 15, rounding: 'NEAREST_HALF' }))
      .toBe('Example: 15 days a year, joined 16 Oct → 2.5 days for Oct–Dec.');
    expect(prorationExample({ method: 'CALENDAR_DAYS', cutoffDay: null, rounding: 'NEAREST_HALF' }))
      .toBe('Example: 15 days a year, joined 16 Oct → 3.15 days for Oct–Dec, rounded to 3.');
    expect(prorationExample({ method: 'CALENDAR_DAYS', cutoffDay: null, rounding: 'UP_HALF' })).toContain('rounded to 3.5');
    expect(prorationExample({ method: 'MONTHS', cutoffDay: null, rounding: 'DOWN_HALF' })).toContain('rounded to 3.5');
  });
});

describe('crediting periods, timing and pauses (LV-03)', () => {
  it('reads the plan rule, defaulting to the start of the period with no pause', () => {
    expect(formsFor(types, [paidRule])[0].accrual).toEqual(DEFAULT_ACCRUAL);
    const quarterly = { ...paidRule, creditFrequency: 'QUARTERLY' as const, accrual: { timing: 'END' as const, pauseLopOverDays: 3, pauseUnpaidOverDays: null } };
    expect(formsFor(types, [quarterly])[0]).toMatchObject({
      creditFrequency: 'QUARTERLY', accrual: { timing: 'END', pauseLopOverDays: '3', pauseUnpaidOverDays: '' },
    });
  });

  it('sends the settings for regular paid leave only, and checks the pause limits', () => {
    const forms = formsFor(types, [paidRule]).map(f => ({ ...f, included: true,
      accrual: { timing: 'END' as const, pauseLopOverDays: '2.5', pauseUnpaidOverDays: '' } }));
    const { rules } = toPayload(forms, types);
    expect(rules.find(r => r.leaveTypeId === 'p')?.accrual).toEqual({ timing: 'END', pauseLopOverDays: 2.5, pauseUnpaidOverDays: null });
    expect(rules.find(r => r.leaveTypeId === 'u')?.accrual).toBeNull();
    expect(rules.find(r => r.leaveTypeId === 'm')?.accrual).toBeNull();
    const bad = [{ ...forms[0], accrual: { ...forms[0].accrual, pauseUnpaidOverDays: '-1' } }];
    expect(toPayload(bad, types).error).toBe('Paid Leave: the unpaid-leave pause limit must be between 0 and 366');
  });

  it('describes how a type is credited', () => {
    expect(accrualSummary('MONTHLY', DEFAULT_ACCRUAL)).toBe('credited monthly, at the start of each month');
    expect(accrualSummary('HALF_YEARLY', { timing: 'END', pauseLopOverDays: '3', pauseUnpaidOverDays: '5' }))
      .toBe('credited half-yearly, at the end of each half-year; withheld after more than 3 day(s) of loss of pay or more than 5 day(s) of unpaid leave');
    expect(accrualSummary('YEARLY', DEFAULT_ACCRUAL)).toBe('credited all at once, at the start of each year');
  });
});

describe('year-end settings (LV-05)', () => {
  const base = () => ({ ...formsFor(types, [paidRule])[0], carryForwardExpiryMonths: '' });

  it('reads and sends the settings, with the fixed expiry date and encashment', () => {
    expect(formsFor(types, [paidRule])[0].yearEnd).toEqual(DEFAULT_YEAR_END);
    const f = { ...base(), yearEnd: { ...DEFAULT_YEAR_END, carryForwardMaxPercent: '50', expiryMonth: '3', expiryDay: '31',
      encashEnabled: true, encashMaxDays: '5', encashBasis: 'BASIC_DA' as const, encashDivisor: '26' as const } };
    expect(yearEndPayload(paid, f, true)).toEqual({ carryForwardMaxPercent: 50, carryForwardExpiryMonth: 3, carryForwardExpiryDay: 31,
      encashEnabled: true, encashMaxDays: 5, encashBasis: 'BASIC_DA', encashDivisor: 26 });
    const { rules } = toPayload([{ ...f, included: true }], types);
    expect(rules[0].yearEnd?.encashDivisor).toBe(26);
    expect(toPayload([{ ...formsFor(types, [])[1], included: true }], types).rules[0].yearEnd).toBeNull(); // unpaid
  });

  it('refuses a date that does not exist, or a date together with months', () => {
    const bad = { ...base(), yearEnd: { ...DEFAULT_YEAR_END, expiryMonth: '2', expiryDay: '30' } };
    expect(yearEndPayload(paid, bad, true)).toBe("Paid Leave: the carry-forward expiry date isn't a valid day and month");
    const both = { ...base(), carryForwardExpiryMonths: '3', yearEnd: { ...DEFAULT_YEAR_END, expiryMonth: '3', expiryDay: '31' } };
    expect(yearEndPayload(paid, both, true)).toBe('Paid Leave: choose either an expiry after N months or a fixed date, not both');
    const pct = { ...base(), yearEnd: { ...DEFAULT_YEAR_END, carryForwardMaxPercent: '120' } };
    expect(yearEndPayload(paid, pct, true)).toBe('Paid Leave: the carry-forward percentage must be between 0 and 100');
  });

  it('describes what happens to unused days', () => {
    const f = { ...base(), carryForwardEnabled: true, carryForwardMaxDays: '10',
      yearEnd: { ...DEFAULT_YEAR_END, carryForwardMaxPercent: '50', expiryMonth: '3', expiryDay: '31', encashEnabled: true, encashMaxDays: '5' } };
    expect(yearEndSummary(f)).toBe('carries forward up to 10 day(s) or 50%, use by 31 Mar; encashes up to 5 day(s) at Basic ÷ 30; the rest lapses');
    expect(yearEndSummary({ ...base(), carryForwardEnabled: false })).toBe('unused days lapse at year end');
  });
});
