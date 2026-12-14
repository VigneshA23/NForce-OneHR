/**
 * Balances tab > Crediting > Preview: the dry run lists one line per employee, leave type and leave year. The table
 * shows one row per employee and leave year with the totals; clicking it opens the leave types that add up to them.
 */
import type { AccrualPreviewLine } from '../../api/leave';

export interface CreditingGroup {
  /** employeeUserId + year: a total never mixes two leave years. */
  key: string;
  employeeUserId: string;
  employeeName: string | null;
  employeeCode: string | null;
  year: number;
  /** In the dry run's order. */
  lines: AccrualPreviewLine[];
  /** Days to be credited, over every type. */
  days: number;
  /** Totals over the types that have a balance; null when none has one. */
  balanceNow: number | null;
  balanceAfter: number | null;
  /** Earliest first credit date and latest credit date over the types. */
  firstCreditDate: string;
  lastCreditDate: string;
  /** CREDIT: every type credits in full; PAUSED: every type paused; PARTLY_PAUSED: anything in between. */
  status: AccrualPreviewLine['status'];
  /** The types' periods, without repeats, e.g. ["Jan – Mar 2027", "Jan 2027"]. */
  periods: string[];
}

const round2 = (v: number) => Math.round(v * 100) / 100;

function sumOrNull(values: (number | null | undefined)[]): number | null {
  const present = values.filter((v): v is number => v != null);
  return present.length ? round2(present.reduce((a, v) => a + Number(v), 0)) : null;
}

function groupStatus(lines: AccrualPreviewLine[]): AccrualPreviewLine['status'] {
  if (lines.every(l => l.status === 'CREDIT')) return 'CREDIT';
  if (lines.every(l => l.status === 'PAUSED')) return 'PAUSED';
  return 'PARTLY_PAUSED';
}

/** Groups the dry-run lines per employee and leave year, keeping the order the employees first appear in. */
export function groupCreditingLines(lines: AccrualPreviewLine[], periodOf: (l: AccrualPreviewLine) => string): CreditingGroup[] {
  const byKey = new Map<string, AccrualPreviewLine[]>();
  for (const l of lines) {
    const key = `${l.employeeUserId}|${l.year}`;
    const list = byKey.get(key);
    if (list) list.push(l); else byKey.set(key, [l]);
  }
  return [...byKey.entries()].map(([key, ls]) => {
    const first = ls[0];
    const starts = ls.map(l => l.firstCreditDate || l.creditDate).sort();
    const ends = ls.map(l => l.creditDate).sort();
    return {
      key,
      employeeUserId: first.employeeUserId,
      employeeName: first.employeeName,
      employeeCode: first.employeeCode,
      year: first.year,
      lines: ls,
      days: round2(ls.reduce((a, l) => a + Number(l.days), 0)),
      balanceNow: sumOrNull(ls.map(l => l.balanceNow)),
      balanceAfter: sumOrNull(ls.map(l => l.balanceAfter)),
      firstCreditDate: starts[0],
      lastCreditDate: ends[ends.length - 1],
      status: groupStatus(ls),
      periods: [...new Set(ls.map(periodOf))],
    };
  });
}
