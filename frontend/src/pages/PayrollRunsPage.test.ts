import { describe, expect, it } from 'vitest';
import { buildMonthStrip, currentFyStart } from './PayrollRunsPage';
import type { PayGroupResponse, PayrollRunResponse, PayrollRunStatus } from '../api/payroll';

const payGroup: PayGroupResponse = {
  id: 'pg-1', name: 'Default', legalEntity: 'NForce', frequency: 'MONTHLY', currency: 'INR',
  cycleStartDay: 26, cycleEndDay: 25, processingDay: 28, active: true,
};

function run(cycleStart: string, cycleEnd: string, status: PayrollRunStatus): PayrollRunResponse {
  return {
    id: `${cycleEnd}-${status}`, payGroupId: 'pg-1', cycleStart, cycleEnd, status,
    employeeCount: 2, totalGross: 100000, totalDeductions: 10000, totalNet: 90000,
    processedAt: null, processedBy: null, lockedAt: null, lockedBy: null, lastRolledBackAt: null,
    lastRollbackReason: null, lastRolledBackBy: null, approvalStages: null, pendingApprovalStage: null, createdAt: '2026-01-01T00:00:00',
  };
}

// Today (Nov 10, 2026) is inside the Oct 26 – Nov 25 cycle, which ends in November: FY 2026-27 (Apr 2026 - Mar 2027).
const today = new Date(2026, 10, 10);

describe('currentFyStart', () => {
  it('resolves the financial year of the current cycle', () => {
    expect(currentFyStart(payGroup, today)).toBe(2026);
    expect(currentFyStart(payGroup, new Date(2027, 0, 10))).toBe(2026);
    expect(currentFyStart(payGroup, new Date(2027, 2, 28))).toBe(2027); // past the 25th: the cycle ends in April 2027
  });
});

describe('buildMonthStrip', () => {
  it('spans the 12 months of the financial year, Apr to Mar', () => {
    const tiles = buildMonthStrip(payGroup, [], today);
    expect(tiles).toHaveLength(12);
    expect(tiles[0].label).toBe('Apr 2026');
    expect(tiles[11].label).toBe('Mar 2027');
  });

  it('shows the cycle range on each tile', () => {
    const tiles = buildMonthStrip(payGroup, [], today);
    expect(tiles.find(t => t.label === 'Dec 2026')!.range).toBe('26 NOV – 25 DEC');
  });

  it('marks the current cycle and unopened past cycles as CURRENT', () => {
    const tiles = buildMonthStrip(payGroup, [], today);
    expect(tiles.find(t => t.label === 'Nov 2026')!.status).toBe('CURRENT');
    expect(tiles.find(t => t.label === 'Aug 2026')!.status).toBe('CURRENT');
    expect(tiles.find(t => t.label === 'Aug 2026')!.run).toBeNull();
  });

  it('marks cycles that start after today as UPCOMING', () => {
    const tiles = buildMonthStrip(payGroup, [], today);
    expect(tiles.find(t => t.label === 'Dec 2026')!.status).toBe('UPCOMING');
    expect(tiles.find(t => t.label === 'Mar 2027')!.status).toBe('UPCOMING');
  });

  it('marks OPEN and PROCESSED runs as CURRENT', () => {
    const open = run('2026-07-26', '2026-08-25', 'OPEN');
    const processed = run('2026-08-26', '2026-09-25', 'PROCESSED');
    const tiles = buildMonthStrip(payGroup, [open, processed], today);
    expect(tiles.find(t => t.label === 'Aug 2026')!.status).toBe('CURRENT');
    expect(tiles.find(t => t.label === 'Aug 2026')!.run).toBe(open);
    expect(tiles.find(t => t.label === 'Sept 2026')!.status).toBe('CURRENT');
  });

  it('marks LOCKED runs as COMPLETED', () => {
    const locked = run('2026-08-26', '2026-09-25', 'LOCKED');
    const tiles = buildMonthStrip(payGroup, [locked], today);
    expect(tiles.find(t => t.label === 'Sept 2026')!.status).toBe('COMPLETED');
  });

  it('builds another financial year when asked', () => {
    const tiles = buildMonthStrip(payGroup, [], today, 2025);
    expect(tiles[0].label).toBe('Apr 2025');
    expect(tiles.every(t => t.status === 'CURRENT')).toBe(true);
  });
});
