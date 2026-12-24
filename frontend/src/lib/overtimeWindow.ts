import type { OvertimeWindow } from '../api/overtimeRequests';

/**
 * Why overtime cannot be requested yet for one of these days, or null when they are all open. Mirrors
 * OvertimeWindowService, which is the actual boundary; an unknown window (still loading, or it failed) blocks nothing.
 */
export function overtimeNotOpenReason(
  dates: string[],
  window: OvertimeWindow | null,
  formatTime: (iso: string) => string | null,
  formatDay: (iso: string) => string,
): string | null {
  if (!window) return null;
  if (dates.some((d) => d > window.today)) return 'Overtime cannot be requested for a future date.';
  const wait = window.waiting.find((w) => dates.includes(w.workDate));
  if (!wait) return null;
  const endDay = wait.shiftEndAt.slice(0, 10);
  const day = wait.workDate === window.today ? 'today' : formatDay(wait.workDate);
  return `You can request overtime for ${day} after your shift ends at ${formatTime(wait.shiftEndAt) ?? '-'}`
    + `${endDay === window.today ? '' : ` on ${formatDay(endDay)}`}.`;
}
