import type { LeaveSplitOption, LeaveSplitPart } from '../api/leave';
import { roundDays } from './leaveDays';

const MONTHS = ['Jan', 'Feb', 'Mar', 'Apr', 'May', 'Jun', 'Jul', 'Aug', 'Sep', 'Oct', 'Nov', 'Dec'];
const WEEKDAYS = ['Sun', 'Mon', 'Tue', 'Wed', 'Thu', 'Fri', 'Sat'];

/** "Fri 11 Dec" for an ISO date (read as a calendar date, never shifted by the time zone). */
export function shortDate(iso: string): string {
  const [y, m, d] = iso.split('-').map(Number);
  const wd = new Date(Date.UTC(y, m - 1, d)).getUTCDay();
  return `${WEEKDAYS[wd]} ${d} ${MONTHS[m - 1]}`;
}

/** "1 day", "2.5 days". */
export function daysText(days: number): string {
  const n = roundDays(Number(days));
  return `${n} day${n === 1 ? '' : 's'}`;
}

/**
 * The dates of one request of a split, as the employee chose them on the form: "Fri 11 Dec (first half)",
 * "Fri 11 Dec (from the second half) – Tue 15 Dec", "Fri 11 Dec – Mon 14 Dec (until the first half)".
 */
export function splitPartLabel(p: LeaveSplitPart): string {
  if (p.startDate === p.endDate) {
    if (p.halfDay) return `${shortDate(p.startDate)} (${p.halfDaySession === 'SECOND_HALF' ? 'second half' : 'first half'})`;
    return shortDate(p.startDate);
  }
  const from = `${shortDate(p.startDate)}${p.startSession === 'SECOND_HALF' ? ' (from the second half)' : ''}`;
  const to = `${shortDate(p.endDate)}${p.endSession === 'FIRST_HALF' ? ' (until the first half)' : ''}`;
  return `${from} – ${to}`;
}

/** The type the second request starts on: the first one that can take the days (Unpaid Leave unless it is refused). */
export function defaultSplitOption(options: LeaveSplitOption[]): string | null {
  return options.find(o => !o.problem)?.leaveTypeCode ?? null;
}

/** The option's line in the picker: "Unpaid Leave · 2.5 days" or "Casual Leave · Not enough 2026 Casual Leave: …". */
export function splitOptionLabel(o: LeaveSplitOption): string {
  if (o.problem) return `${o.leaveTypeName} - ${o.problem}`;
  return o.days != null ? `${o.leaveTypeName} · ${daysText(o.days)}` : o.leaveTypeName;
}
