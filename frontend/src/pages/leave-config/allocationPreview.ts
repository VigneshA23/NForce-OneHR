/**
 * Text for the leave plan assignment preview (LeavePlanAssignment's Assign dialog): what assigning a plan from a past
 * date does to balances. A month is credited under the plan in effect on its 1st, so a mid-month "From" leaves that
 * month on the current plan and the new plan starts with the next one.
 */
import type { AllocationPreview, BalanceChangeLine } from '../../api/leave';

const MONTH_NAMES = ['Jan', 'Feb', 'Mar', 'Apr', 'May', 'Jun', 'Jul', 'Aug', 'Sep', 'Oct', 'Nov', 'Dec'];

/** Up to 2 decimals, no trailing zeros. */
function n(v: number): string {
  return String(Math.round(Number(v) * 100) / 100);
}

/** "12 → 6 (−6)", "4 → 4"; a minus sign (U+2212) for decreases. */
export function changeText(before: number | null | undefined, after: number | null | undefined): string {
  const b = Number(before ?? 0), a = Number(after ?? 0);
  const d = Math.round((a - b) * 100) / 100;
  if (d === 0) return `${n(b)} → ${n(a)}`;
  return `${n(b)} → ${n(a)} (${d > 0 ? '+' : '−'}${n(Math.abs(d))})`;
}

/** "Jul–Dec 2026", "Nov 2026 – Feb 2027", "Mar 2026, May 2026": month labels ("MMM yyyy") with runs collapsed. */
export function monthsSummary(labels: string[]): string {
  const parsed = labels.map(l => {
    const [m, y] = l.split(' ');
    return { label: l, m: MONTH_NAMES.indexOf(m), y: Number(y) };
  });
  if (parsed.some(p => p.m < 0 || Number.isNaN(p.y))) return labels.join(', ');
  const abs = parsed.map(p => ({ ...p, k: p.y * 12 + p.m })).sort((a, b) => a.k - b.k);
  const runs: (typeof abs)[] = [];
  for (const p of abs) {
    const last = runs[runs.length - 1];
    if (last && p.k === last[last.length - 1].k + 1) last.push(p);
    else runs.push([p]);
  }
  return runs.map(r => {
    const first = r[0], last = r[r.length - 1];
    if (r.length === 1) return first.label;
    return first.y === last.y ? `${MONTH_NAMES[first.m]}–${MONTH_NAMES[last.m]} ${last.y}` : `${first.label} – ${last.label}`;
  }).join(', ');
}

/**
 * The sentence under the past-date warning: which month stays on the current plan, and from when months already
 * credited are re-credited under the new one.
 */
export function monthRuleText(p: AllocationPreview): string {
  const kept = p.keptMonth ? `${p.keptMonth} stays on the current plan (a month goes by the plan on its 1st). ` : '';
  return `${kept}From ${p.firstMonth}, months already credited are re-credited under "${p.planName}" as soon as you assign.`;
}

/** A row's change, in words: re-credited now, or what the next crediting run adds. */
export function lineDetail(l: BalanceChangeLine): string {
  if (l.kind === 'NEXT_RUN') {
    return `Next crediting run: ${changeText(l.nextRunBefore, l.nextRunAfter)} day(s) (not credited yet)`;
  }
  return l.months.length ? `Re-credited: ${monthsSummary(l.months.map(m => m.month))}` : 'Re-credited';
}

/** A left balance below zero: leave already used is more than the new credits. */
export function goesNegative(l: BalanceChangeLine): boolean {
  return l.kind === 'RECREDIT' && l.leftAfter != null && Number(l.leftAfter) < 0;
}
