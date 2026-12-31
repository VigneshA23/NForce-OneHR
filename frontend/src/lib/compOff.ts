/** Comp-Off rules the screens share, kept free of React so they can be unit tested. */
import type { CompOffClaim, CompOffPolicy, CompOffSettings, CreditStatus, MyCompOff } from '../api/compOff';

/** The longest range the server detects in one go (CompOffService#MAX_RANGE_DAYS). */
export const MAX_DETECT_DAYS = 62;

/** YYYY-MM-DD of the local day; toISOString would give the UTC day, one earlier before 05:30 in India. */
export function localIso(d: Date): string {
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`;
}

/** From the 1st of the month two months back, moved forward when that is more days than one detection allows. */
export function defaultDetectRange(today: Date): { from: string; to: string } {
  const monthStart = new Date(today.getFullYear(), today.getMonth() - 2, 1);
  const earliest = new Date(today.getFullYear(), today.getMonth(), today.getDate() - MAX_DETECT_DAYS);
  return { from: localIso(monthStart > earliest ? monthStart : earliest), to: localIso(today) };
}

/** Why this range can't be searched for eligible days, or null when it can. */
export function detectRangeProblem(from: string, to: string): string | null {
  if (!from || !to) return 'Choose both dates to detect eligible days.';
  if (to < from) return "The last day can't be before the first.";
  const days = Math.round((Date.parse(`${to}T00:00:00Z`) - Date.parse(`${from}T00:00:00Z`)) / 86_400_000);
  return days > MAX_DETECT_DAYS ? `Eligible days are detected for up to ${MAX_DETECT_DAYS} days at a time.` : null;
}

const hours = (minutes: number) => `${Number((minutes / 60).toFixed(2))} h`;

/** The credit formula in words, with the configured hours (mirrors CompOffService#creditFor). */
export function creditFormula(s: Pick<CompOffSettings, 'minMinutesFullDay' | 'minMinutesHalfDay'>): string {
  const { minMinutesFullDay: full, minMinutesHalfDay: half } = s;
  const example = half < full ? ` For example ${hours(full + half)} earns 1.5 days and ${hours(full * 2)} earns 2 days.` : '';
  return `Every full ${hours(full)} of eligible work earns 1 day, and a remainder of ${hours(half)} or more earns another half day.${example} `
    + `Less than ${hours(Math.min(half, full))} earns nothing.`;
}

export const CREDIT_STATUS_LABEL: Record<CreditStatus, string> = {
  PENDING_APPROVAL: 'Waiting for approval', AVAILABLE: 'Available', REJECTED: 'Not approved', EXPIRED: 'Expired',
};

/** The employee's days still waiting for "overtime or Comp-Off" (the choice only exists while Comp-Off is on). */
export function undecidedDays(d: Pick<MyCompOff, 'policy' | 'claims'>): CompOffClaim[] {
  return d.policy.compOffEnabled ? d.claims.filter(c => c.choice === 'PENDING') : [];
}

/** What the employee can take for an undecided day; a blocked option carries the reason. */
export function dayOptions(policy: CompOffPolicy, c: Pick<CompOffClaim, 'overtimeBlocked' | 'compOffBlocked'>):
    { choice: 'COMP_OFF' | 'OT'; label: string; blocked: string | null }[] {
  return [
    ...(policy.compOffEnabled ? [{ choice: 'COMP_OFF' as const, label: 'Take Comp-Off', blocked: c.compOffBlocked ?? null }] : []),
    ...(policy.overtimeEnabled ? [{ choice: 'OT' as const, label: 'Take overtime pay', blocked: c.overtimeBlocked ?? null }] : []),
  ];
}

/** Show the section to people it concerns: Comp-Off is in use, or they have some from when it was. */
export function showsCompOff(d: MyCompOff): boolean {
  return d.policy.compOffEnabled || d.credits.length > 0 || d.history.length > 0;
}
