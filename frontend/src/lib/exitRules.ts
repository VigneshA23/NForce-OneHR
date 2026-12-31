import type { ExitStatus } from '../api/exit';

/** Small rules the exit screens share; the server applies the same ones. */

const DAY = 86400000;
const at = (d: string) => new Date(`${d}T00:00:00Z`).getTime();

/** Today in the user's own time zone (toISOString would give yesterday before 05:30 in India). */
export function localToday(now: Date = new Date()): string {
  const p = (n: number) => String(n).padStart(2, '0');
  return `${now.getFullYear()}-${p(now.getMonth() + 1)}-${p(now.getDate())}`;
}

/** Notice days missing for a last working day. Both the resignation day and the last day count, as in the settlement. */
export function noticeShortfall(resignationDate: string, lastWorkingDay: string, noticeDays: number): number {
  const served = Math.max(0, Math.round((at(lastWorkingDay) - at(resignationDate)) / DAY) + 1);
  return Math.max(0, noticeDays - served);
}

/** Once HR has approved the exit, a withdrawal goes to the manager and HR instead of taking effect at once. */
export function withdrawalNeedsApproval(status: ExitStatus): boolean {
  return status === 'APPROVED' || status === 'CLEARANCE_COMPLETED';
}

/** The codes to offer: the configured list, plus the code already on the case when it is no longer on the list. */
export function reasonCodeOptions(configured: string[], current: string | null | undefined): string[] {
  return current && !configured.includes(current) ? [...configured, current] : configured;
}

/** The comma-separated reason codes typed in Settings, as a list. */
export function splitReasonCodes(text: string): string[] {
  return [...new Set(text.split(',').map((x) => x.trim()).filter(Boolean))];
}
