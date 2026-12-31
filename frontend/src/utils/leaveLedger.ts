/**
 * LV-11: leave ledger helpers kept free of React so they can be unit tested — labels, the Excel export rows and
 * reading a bulk adjustment file.
 */
import type { LedgerEntryType, LedgerUploadRow, LedgerView } from '../api/leave';

export const ENTRY_LABEL: Record<LedgerEntryType, string> = {
  OPENING: 'Opening',
  ACCRUAL: 'Accrual',
  AVAILED: 'Availed',
  CANCELLED: 'Cancelled (reversal)',
  PENALTY: 'Penalty deduction',
  CARRY_FORWARD: 'Carry-forward',
  LAPSE: 'Lapse',
  ENCASHMENT: 'Encashment',
  ADJUSTMENT: 'Manual adjustment',
  DEBT_SETTLED: 'Leave debt settled in payroll',
};

/** "+1.5", "-2", "0". */
export function signedDays(n: number): string {
  const v = Math.round(Number(n) * 100) / 100;
  return v > 0 ? `+${v}` : String(v);
}

export const LEDGER_HEADERS = ['Leave Type', 'Date', 'Entry', 'Bucket', 'Days', 'Balance', 'Note', 'By'] as const;

/** The rows of the ledger export, one per entry, every leave type in turn. */
export function ledgerSheetRows(view: LedgerView): Record<string, string | number>[] {
  const rows: Record<string, string | number>[] = [];
  for (const t of view.types) {
    for (const e of t.entries) {
      rows.push({
        'Leave Type': t.leaveTypeName,
        Date: e.date,
        Entry: ENTRY_LABEL[e.type] ?? e.type,
        Bucket: e.bucket === 'CARRIED_FORWARD' ? 'Carried forward' : 'Current',
        Days: Number(e.days),
        Balance: Number(e.balanceAfter),
        Note: e.note ?? '',
        By: e.byName,
      });
    }
  }
  return rows;
}

export const ADJUSTMENT_SHEET = 'Adjustments';
export const ADJUSTMENT_HEADERS = ['Employee Code', 'Leave Type', 'Year', 'Days', 'Bucket', 'Reason'] as const;
export const ADJUSTMENT_INSTRUCTIONS: string[][] = [
  ['Bulk leave balance adjustments'],
  ['One row per adjustment. Days: positive to credit, negative to debit, in steps of 0.5.'],
  ['Bucket: Current (this year\'s credit, the default when blank) or Carried forward.'],
  ['Reason is required and is shown in the employee\'s leave ledger. Every row is checked before anything is saved.'],
];

/** Rows of the adjustment sheet as the server expects them; null when the columns don't match the template. */
export function parseAdjustmentRows(sheet: Record<string, unknown>[]): LedgerUploadRow[] | null {
  if (sheet.length > 0 && !ADJUSTMENT_HEADERS.every(h => h in sheet[0])) return null;
  const text = (v: unknown) => (v == null ? '' : String(v).trim());
  return sheet
    .map((r, i) => ({
      rowNumber: i + 2,
      employeeCode: text(r['Employee Code']),
      leaveType: text(r['Leave Type']),
      year: text(r['Year']),
      days: text(r['Days']),
      bucket: text(r['Bucket']),
      reason: text(r['Reason']),
    }))
    .filter(r => r.employeeCode || r.leaveType || r.days || r.reason);
}
