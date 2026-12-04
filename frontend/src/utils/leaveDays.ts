/**
 * Leave-balance day counts come from the backend as `BigDecimal` (Postgres `NUMERIC(5,2)` as of
 * V197 — see `db/migration/V197__widen_leave_day_precision_to_quarter_day.sql`), so any single
 * value handed to a component (`remainingDays`, `totalDays`, `usedDays`) is already exact and
 * safe to render as-is via `Number(...)`.
 *
 * The moment a component *derives* a new day count client-side — summing several balances'
 * `remainingDays`, or subtracting `available` from `total` to get "Consumed/Reserved" — plain
 * IEEE-754 arithmetic can reintroduce the exact visual noise the backend fix just eliminated
 * (e.g. `15 - 13.7` rendering as `1.3000000000000007`). `roundDays` strips that noise back out:
 * every real value here has at most 2 decimal digits of meaning, so rounding to 2 decimals after
 * the arithmetic recovers the exact mathematical result with no loss.
 */
import type { LeaveBalance } from '../api/leave';

export function roundDays(days: number): number {
  return Math.round(days * 100) / 100;
}

/**
 * A regular paid, per-leave-year balance with a quota — what "days left" totals add up. Unpaid
 * (unlimited) and per-occurrence (Maternity) rows are not a yearly allowance and are left out (V310).
 */
export function hasYearlyQuota(b: LeaveBalance): boolean {
  return !b.unlimited && (b.entitlementBasis ?? 'ANNUAL') === 'ANNUAL' && yearlyQuota(b) > 0;
}

/**
 * This year's entitlement plus any days carried forward from last year. For a year that hasn't
 * started (`expected`), nothing is credited yet, so it is the year's expected quota.
 */
export function yearlyQuota(b: LeaveBalance): number {
  if (b.expected) return Number(b.annualQuotaDays ?? 0) + Number(b.carriedForwardDays ?? 0);
  return Number(b.totalDays ?? 0) + Number(b.carriedForwardDays ?? 0);
}

/**
 * YE-06: the month (1-12) the organisation's leave year starts in, from `GET /api/leave/leave-year`
 * (see `useLeaveYear`). January, the default, makes the leave year the calendar year. A leave year is
 * identified by its start year, as on the backend: April 2026 - March 2027 is 2026, "FY 2026-27".
 */
let leaveYearStartMonth = 1;

export function setLeaveYearStartMonth(month: number): void {
  if (Number.isInteger(month) && month >= 1 && month <= 12) leaveYearStartMonth = month;
}

export function getLeaveYearStartMonth(): number {
  return leaveYearStartMonth;
}

/** The leave year (its start year) of a calendar year + 0-based month. */
function leaveYearOfMonth(year: number, month0: number): number {
  return month0 + 1 >= leaveYearStartMonth ? year : year - 1;
}

/** The leave year a yyyy-mm-dd date falls in. */
export function leaveYearOf(iso: string): number {
  return leaveYearOfMonth(Number(iso.slice(0, 4)), Number(iso.slice(5, 7)) - 1);
}

/** The first day (yyyy-mm-dd) of leave year `year`. */
export function leaveYearStartIso(year: number): string {
  return `${year}-${String(leaveYearStartMonth).padStart(2, '0')}-01`;
}

/** "2026" for a January leave year; "FY 2026-27" otherwise (the backend's FiscalYear label). */
export function leaveYearLabel(year: number): string {
  if (leaveYearStartMonth === 1) return String(year);
  return `FY ${year}-${String((year + 1) % 100).padStart(2, '0')}`;
}

/**
 * The leave years whose balances can be viewed (YE-04): the current one, plus the next from the last two
 * months of the current one (1 November for a calendar leave year) so employees can plan across the year end.
 * Pages prefer the server's list (`useLeaveYear().viewable`); this is the same rule.
 */
export function viewableBalanceYears(today: Date = new Date()): number[] {
  const year = leaveYearOfMonth(today.getFullYear(), today.getMonth());
  const position = (today.getMonth() - (leaveYearStartMonth - 1) + 12) % 12; // 0 = the leave year's first month
  return position >= 10 ? [year, year + 1] : [year];
}

/**
 * The days of an inclusive ISO date range in each leave year — the same split the backend charges a
 * cross-year request by (LeaveBalanceService#daysByYear). A half day is always one date.
 */
export function daysByYear(startIso: string, endIso: string, halfDay: boolean): Map<number, number> {
  const out = new Map<number, number>();
  if (!startIso || !endIso) return out;
  const startYear = leaveYearOf(startIso);
  if (halfDay) {
    out.set(startYear, 0.5);
    return out;
  }
  const endYear = leaveYearOf(endIso);
  const dayMs = 86400000;
  const utc = (iso: string) => Date.UTC(Number(iso.slice(0, 4)), Number(iso.slice(5, 7)) - 1, Number(iso.slice(8, 10)));
  const start = utc(startIso);
  const end = utc(endIso);
  if (!Number.isFinite(start) || !Number.isFinite(end) || end < start) return out;
  const m0 = leaveYearStartMonth - 1;
  for (let y = startYear; y <= endYear; y++) {
    const from = Math.max(start, Date.UTC(y, m0, 1));
    const to = Math.min(end, Date.UTC(y + 1, m0, 1) - dayMs);
    if (to >= from) out.set(y, Math.round((to - from) / dayMs) + 1);
  }
  return out;
}

/**
 * A multi-day request that starts and/or ends with a half day: takes the half off the first / last date's leave
 * year in a {@link daysByYear} split (the form's estimate until the server's day count arrives).
 */
export function withHalfDayEdges(split: Map<number, number>, startIso: string, endIso: string,
  startHalf: boolean, endHalf: boolean): Map<number, number> {
  const out = new Map(split);
  const take = (iso: string) => {
    const y = leaveYearOf(iso);
    if (out.has(y)) out.set(y, Math.max(0, (out.get(y) ?? 0) - 0.5));
  };
  if (startHalf && startIso) take(startIso);
  if (endHalf && endIso) take(endIso);
  return out;
}

/**
 * "starts second half, ends first half" for a multi-day request whose first date is only the afternoon and/or
 * whose last date is only the morning; null when both ends are full days.
 */
export function halfDayEdgesLabel(startSession?: string | null, endSession?: string | null): string | null {
  const parts: string[] = [];
  if (startSession === 'SECOND_HALF') parts.push('starts second half');
  if (endSession === 'FIRST_HALF') parts.push('ends first half');
  return parts.length ? parts.join(', ') : null;
}

/**
 * "2026: 6d · 2027: 1d" for a request spanning two leave years (each portion is charged to its own
 * year's balance — YE-03), or null for the usual single-year request.
 *
 * Takes the backend's own split (`daysByYear` on a leave request, `leaveDaysByYear` on a My Requests /
 * Approval Center item), which counts the days actually charged — weekly offs and holidays inside the
 * range are not, unless the sandwich rule charges them — so the parts always add up to the request's
 * total. Do NOT rebuild it from the date range with `daysByYear` above: that counts calendar days.
 */
export function yearBreakdownLabel(byYear?: Record<string, number> | null): string | null {
  if (!byYear) return null;
  const parts = Object.entries(byYear).map(([y, d]) => [Number(y), Number(d)] as const).sort((a, b) => a[0] - b[0]);
  if (parts.length < 2) return null;
  return parts.map(([y, d]) => `${leaveYearLabel(y)}: ${roundDays(d)}d`).join(' · ');
}

/** LV-09: the yyyy-mm-dd date `days` before `todayIso` — the earliest start of a back-dated request (`todayIso` when 0). */
export function backdateEarliest(todayIso: string, days: number): string {
  if (!days || days <= 0) return todayIso;
  const d = new Date(todayIso + 'T00:00:00');
  d.setDate(d.getDate() - days);
  const p = (n: number) => String(n).padStart(2, '0');
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())}`;
}

/** LV-13: hours with up to 2 decimals and no trailing zeros ("2.25", "3"). */
export function fmtHours(h: number): string {
  return String(Math.round(h * 100) / 100);
}

/** LV-13: a quarter of the day's hours. */
export function quarterDayHours(hoursPerDay: number): number {
  return Math.round((hoursPerDay / 4) * 100) / 100;
}

/** LV-13: days as hours at the employee's shift length ("12 days" = 96 h at 8 h), 1 decimal. */
export function daysAsHours(days: number, hoursPerDay: number): number {
  return Math.round(days * hoursPerDay * 10) / 10;
}

/**
 * LV-13: hours and day-equivalent of a partial-day request — "3 h = 0.38 day" (hourly), "Quarter day: 2.25 h =
 * 0.25 day"; null for a full or half day.
 */
export function partialDayLabel(durationType: string | null | undefined, hours: number | null | undefined,
  days: number | null | undefined): string | null {
  if (hours == null || (durationType !== 'HOURLY' && durationType !== 'QUARTER_DAY')) return null;
  const dayText = days == null ? '' : ` = ${roundDays(Number(days))} day${Number(days) === 1 ? '' : 's'}`;
  return `${durationType === 'QUARTER_DAY' ? 'Quarter day: ' : ''}${fmtHours(Number(hours))} h${dayText}`;
}

/**
 * LV-15: what a request does to the credited balance. {@code remaining}: credited days left now (may already be
 * negative); {@code applyLimit}: what can be applied for in total (credits still to come this year and the plan's
 * allowance below zero included); {@code negativeLimit}: that allowance. Null when the balance stays at or above zero.
 */
export function advanceImpact(remaining: number, applyLimit: number, negativeLimit: number, days: number): string | null {
  const after = roundDays(remaining - days);
  if (after >= 0) return null;
  const beyond = roundDays(days - (applyLimit - negativeLimit));
  const plural = (n: number) => `${n} day${n === 1 ? '' : 's'}`;
  const head = `You will go ${after} day${after === -1 ? '' : 's'} into advance leave`;
  if (beyond > 0) {
    return `${head}, ${plural(beyond)} of it beyond this year's entitlement: recovered from next year's credits first (or from your final settlement if you leave).`;
  }
  return `${head}, covered by your credits still to come this year.`;
}
