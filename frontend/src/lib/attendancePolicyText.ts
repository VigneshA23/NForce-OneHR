import type { PartialDayMode, WfhDayMode, WfhPolicy } from '../api/attendanceRequests';
import type { RegularizationBalance } from '../api/attendance';
import type { PenalizationPolicy } from '../api/penalizationPolicy';

/** Plain-language wording of an employee's attendance rules, built only from the rules the server returns. */
export type PolicyBlock =
  | { type: 'heading'; text: string }
  | { type: 'text'; text: string }
  | { type: 'callout'; text: string }
  | { type: 'bullets'; items: string[] };

const plural = (n: number, one: string) => `${n} ${one}${n === 1 ? '' : 's'}`;

function minutesText(minutes: number): string {
  const h = Math.floor(minutes / 60);
  const m = minutes % 60;
  return [h > 0 && plural(h, 'hour'), (m > 0 || h === 0) && plural(m, 'minute')].filter(Boolean).join(' ');
}

const NOT_ENABLED: PolicyBlock = { type: 'text', text: 'Not currently enabled under your policy.' };

function bufferCallout(policy: PenalizationPolicy): PolicyBlock[] {
  const days = policy.basicInfo.bufferPeriodDays;
  return days ? [{ type: 'callout', text: `You have a buffer period of ${days} day(s) to regularize your attendance before the penalization applies.` }] : [];
}

export function earlyGoingBlocks(policy: PenalizationPolicy): PolicyBlock[] {
  const heading: PolicyBlock = { type: 'heading', text: 'Early Going' };
  const eg = policy.earlyGoing;
  if (!eg?.enabled) return [heading, NOT_ENABLED];
  const every = eg.deductionPerShifts && eg.deductionPerShifts > 1 ? `every ${eg.deductionPerShifts} incident(s)` : 'every incident';
  return [
    heading,
    ...(eg.gracePeriodMinutes ? [{ type: 'callout', text: `Leaving up to ${eg.gracePeriodMinutes} minute(s) before your shift ends is not counted.` } as PolicyBlock] : []),
    { type: 'text', text: `You can leave early ${eg.exemptCount ?? 0} time(s) per ${eg.exemptPeriod.toLowerCase()} without penalty, then you will be penalized ${eg.deductionDays ?? '-'} day(s) for ${every} beyond that.` },
    { type: 'text', text: 'A day covered by an approved Partial Day request for leaving early is not counted.' },
    ...bufferCallout(policy),
  ];
}

export function excessBreakBlocks(policy: PenalizationPolicy): PolicyBlock[] {
  const heading: PolicyBlock = { type: 'heading', text: 'Excess Break' };
  const eb = policy.excessBreak;
  if (!eb?.enabled) return [heading, NOT_ENABLED];
  return [
    heading,
    { type: 'text', text: `Your breaks in a day can add up to ${minutesText(eb.maxBreakMinutes ?? 0)}. You can go over that ${eb.exemptCount ?? 0} time(s) per ${eb.exemptPeriod.toLowerCase()} without penalty, then you will be penalized ${eb.deductionDays ?? '-'} day(s) for every day beyond that.` },
    ...bufferCallout(policy),
  ];
}

const WFH_MODE: Record<WfhDayMode, string> = { FULL_DAY: 'full day', FIRST_HALF: 'first half', SECOND_HALF: 'second half' };
const PARTIAL_MODE: Record<PartialDayMode, string> = {
  LATE_ARRIVE: 'arriving late', INTERVENING_TIMEOFF: 'time off during the shift', LEAVING_EARLY: 'leaving early',
};
const dayName = (d: string) => d.charAt(0) + d.slice(1).toLowerCase() + 's';
const list = (items: string[]) => items.length < 2 ? items.join('') : `${items.slice(0, -1).join(', ')} and ${items[items.length - 1]}`;

function wfhBlocks(p: WfhPolicy): PolicyBlock[] {
  const limits = [
    p.limitPerWeek != null && `${plural(p.limitPerWeek, 'day')} a week`,
    p.limitPerMonth != null && `${plural(p.limitPerMonth, 'day')} a month`,
    p.limitPerYear != null && `${plural(p.limitPerYear, 'day')} a year`,
  ].filter(Boolean) as string[];
  const rules = [
    limits.length ? `You can work from home up to ${list(limits)}. A half day counts as 0.5.` : 'There is no limit on the number of days.',
    `You can ask for: ${list(p.allowedModes.map((m) => WFH_MODE[m]))}.`,
    p.noticeDays > 0 ? `Ask at least ${plural(p.noticeDays, p.noticeDayType === 'WORKING' ? 'working day' : 'calendar day')} ahead.` : 'No advance notice is needed.',
    p.backDatedDays > 0 ? `You can ask for a past date up to ${plural(p.backDatedDays, 'day')} back.` : 'Past dates cannot be requested.',
  ];
  const restricted = [
    p.restrictedWeekdays.length > 0 && `on ${list(p.restrictedWeekdays.map(dayName))}`,
    p.restrictDayBeforeHoliday && 'the day before a holiday',
    p.restrictDayAfterHoliday && 'the day after a holiday',
  ].filter(Boolean) as string[];
  if (restricted.length) rules.push(`Not allowed ${list(restricted)}.`);
  rules.push(p.overLimitBehaviour === 'BLOCK' ? 'A request over a limit is blocked.' : 'A request over a limit needs a reason and is flagged to HR.');
  const approval = p.approvalMode === 'AUTO_APPROVE' ? 'Requests are approved automatically.'
    : p.approvalMode === 'AUTO_APPROVE_WITHIN_LIMITS' ? 'Requests inside the limits are approved automatically. Others need approval.'
    : 'Every request needs approval.';
  return [
    { type: 'bullets', items: rules },
    { type: 'text', text: 'Clock in and out as usual when you work from home. The same penalisation rules apply.' },
    { type: 'callout', text: approval },
  ];
}

function partialDayBlocks(p: WfhPolicy): PolicyBlock[] {
  return [
    { type: 'bullets', items: [
      p.partialDayMonthlyMinutes == null ? 'There is no monthly limit.' : `You can use up to ${minutesText(p.partialDayMonthlyMinutes)} in a month, across all requests.`,
      `You can use it for: ${list(p.partialDayAllowedModes.map((m) => PARTIAL_MODE[m]))}.`,
      p.partialDayNoticeDays > 0 ? `Ask at least ${plural(p.partialDayNoticeDays, 'day')} ahead.` : 'No advance notice is needed.',
    ] },
    { type: 'callout', text: 'Every Partial Day request needs approval.' },
  ];
}

function regularizationBlocks(b: RegularizationBalance): PolicyBlock[] {
  const limits = b.unlimited
    ? ['You can send any number of requests, for any past day.']
    : [
      `You can send ${plural(b.limitCount, 'request')} in a calendar month. A rejected request does not count.`,
      ...(b.lookbackDays ? [`You can correct today and the ${plural(b.lookbackDays - 1, 'day')} before it.`] : []),
    ];
  return [{ type: 'bullets', items: limits }, { type: 'callout', text: 'Every regularization request needs approval.' }];
}

/**
 * The Time Tracking tab. `undefined` means still loading; `null` means it could not be read, and that part
 * says so rather than showing a rule that may be wrong.
 */
export function timeTrackingBlocks(wfh: WfhPolicy | null | undefined, regularization: RegularizationBalance | null | undefined): PolicyBlock[] {
  const missing = (value: null | undefined): PolicyBlock[] =>
    [{ type: 'text', text: value === undefined ? 'Loading…' : 'Could not load these rules right now. Please try again later.' }];
  return [
    { type: 'heading', text: 'Check-in' },
    { type: 'text', text: 'Your attendance is tracked by checking in and out on this page. When you work remotely, use Web Clock In: it needs no approval.' },
    { type: 'heading', text: 'Work from Home (WFH)' },
    ...(wfh ? wfhBlocks(wfh) : missing(wfh)),
    { type: 'heading', text: 'Partial Day' },
    ...(wfh ? partialDayBlocks(wfh) : missing(wfh)),
    { type: 'heading', text: 'Regularization' },
    ...(regularization ? regularizationBlocks(regularization) : missing(regularization)),
  ];
}
