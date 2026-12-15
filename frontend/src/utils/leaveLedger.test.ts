import { describe, expect, it } from 'vitest';
import type { LedgerView } from '../api/leave';
import { ledgerSheetRows, parseAdjustmentRows, signedDays } from './leaveLedger';

describe('signedDays', () => {
  it('shows a sign on credits only', () => {
    expect(signedDays(1.5)).toBe('+1.5');
    expect(signedDays(-2)).toBe('-2');
    expect(signedDays(0)).toBe('0');
  });
});

describe('ledgerSheetRows', () => {
  it('has one row per entry with readable labels', () => {
    const view: LedgerView = {
      employeeUserId: 'u', employeeName: 'Asha', employeeCode: 'E1', year: 2026,
      types: [{
        leaveTypeId: 't', leaveTypeName: 'Paid Leave', balanceId: 'b', ledgerTotal: 13, balanceTotal: 13, reconciled: true,
        entries: [
          { id: '1', date: '2026-01-01', type: 'OPENING', bucket: 'CURRENT', days: 15, balanceAfter: 15, note: null, byName: 'System', recordedAt: '' },
          { id: '2', date: '2026-03-02', type: 'AVAILED', bucket: 'CARRIED_FORWARD', days: -2, balanceAfter: 13, note: 'Leave', byName: 'Ravi', recordedAt: '' },
        ],
      }],
    };
    const rows = ledgerSheetRows(view);
    expect(rows).toHaveLength(2);
    expect(rows[1]).toEqual({ 'Leave Type': 'Paid Leave', Date: '2026-03-02', Entry: 'Availed', Bucket: 'Carried forward', Days: -2, Balance: 13, Note: 'Leave', By: 'Ravi' });
  });
});

describe('parseAdjustmentRows', () => {
  it('reads the template columns, numbering rows as in Excel and skipping blank rows', () => {
    const rows = parseAdjustmentRows([
      { 'Employee Code': ' E1 ', 'Leave Type': 'Paid Leave', Year: 2026, Days: -1.5, Bucket: '', Reason: 'Correction' },
      { 'Employee Code': '', 'Leave Type': '', Year: '', Days: '', Bucket: '', Reason: '' },
    ]);
    expect(rows).toEqual([{ rowNumber: 2, employeeCode: 'E1', leaveType: 'Paid Leave', year: '2026', days: '-1.5', bucket: '', reason: 'Correction' }]);
  });

  it('refuses a sheet whose columns do not match', () => {
    expect(parseAdjustmentRows([{ Code: 'E1' }])).toBeNull();
  });
});
