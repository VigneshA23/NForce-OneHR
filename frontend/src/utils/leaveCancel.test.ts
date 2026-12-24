import { describe, expect, it } from 'vitest';
import type { LeaveCancellation } from '../api/leave';
import { cancellationLine, cancelledBy, checkCancelRange, hrCanCancel, ownActions, shownStatus } from './leaveCancel';

const base = {
  status: 'APPROVED' as const, startDate: '2026-12-07', endDate: '2026-12-11', halfDay: false, hours: null,
  cancellations: [] as LeaveCancellation[], displayStatus: null,
};

const cancellation = (over: Partial<LeaveCancellation> = {}): LeaveCancellation => ({
  id: 'c1', leaveRequestId: 'r1', cancelFrom: '2026-12-10', cancelTo: '2026-12-11', days: 2, status: 'PENDING',
  autoApproved: false, byHr: false, reason: 'Plans changed', requestedByName: 'Asha', requestedAt: '2026-12-01T10:00:00',
  decidedByName: null, decidedAt: null, decisionReason: null, payrollFlag: null, payrollNote: null, ...over,
});

describe('ownActions', () => {
  it('lets a pending request be withdrawn', () => {
    expect(ownActions({ ...base, status: 'PENDING' }, '2026-12-01')).toEqual({ withdraw: true, cancel: false, keep: false });
  });

  it('lets future approved leave be cancelled', () => {
    expect(ownActions(base, '2026-12-01').cancel).toBe(true);
  });

  it('does not let started leave be cancelled by the employee', () => {
    expect(ownActions(base, '2026-12-07').cancel).toBe(false);
  });

  it('offers to keep the leave while a cancellation waits', () => {
    const r = { ...base, cancellations: [cancellation()] };
    expect(ownActions(r, '2026-12-01')).toEqual({ withdraw: false, cancel: false, keep: true });
    expect(hrCanCancel(r)).toBe(false);
  });
});

describe('shownStatus', () => {
  it('shows CANCEL_REQUESTED while a cancellation waits', () => {
    expect(shownStatus({ ...base, cancellations: [cancellation()] })).toBe('CANCEL_REQUESTED');
    expect(shownStatus({ ...base, cancellations: [cancellation({ status: 'REJECTED' })] })).toBe('APPROVED');
  });
});

describe('checkCancelRange', () => {
  it('accepts the whole leave, its first days or its last days', () => {
    expect(checkCancelRange(base, '2026-12-07', '2026-12-11')).toBeNull();
    expect(checkCancelRange(base, '2026-12-07', '2026-12-08')).toBeNull();
    expect(checkCancelRange(base, '2026-12-10', '2026-12-11')).toBeNull();
  });

  it('refuses days in the middle, outside the leave, or reversed', () => {
    expect(checkCancelRange(base, '2026-12-08', '2026-12-09')).toMatch(/start or the end/);
    expect(checkCancelRange(base, '2026-12-06', '2026-12-11')).toMatch(/within the leave/);
    expect(checkCancelRange(base, '2026-12-11', '2026-12-10')).toMatch(/before the first/);
  });

  it('cancels a half day only as a whole', () => {
    const half = { ...base, startDate: '2026-12-07', endDate: '2026-12-07', halfDay: true };
    expect(checkCancelRange(half, '2026-12-07', '2026-12-07')).toBeNull();
  });
});

describe('cancelledBy', () => {
  const cancelled = (...c: ReturnType<typeof cancellation>[]) => ({ status: 'CANCELLED' as const, cancellations: c });

  it('names who approved the cancellation, not who once approved the leave', () => {
    expect(cancelledBy(cancelled(cancellation({ status: 'APPROVED', decidedByName: 'Priya', decidedAt: '2026-12-03T10:00:00Z', decisionReason: 'Fine' }))))
      .toEqual({ label: 'Cancellation approved by', name: 'Priya', at: '2026-12-03T10:00:00Z', comment: 'Fine' });
  });

  it('names HR for a cancellation HR made, and the employee for an automatic one', () => {
    expect(cancelledBy(cancelled(cancellation({ status: 'APPROVED', byHr: true, decidedByName: 'Hari', reason: 'Project need' }))))
      .toMatchObject({ label: 'Cancelled by', name: 'Hari', comment: 'Project need' });
    expect(cancelledBy(cancelled(cancellation({ status: 'APPROVED', autoApproved: true, requestedByName: 'Asha' }))))
      .toMatchObject({ label: 'Cancelled by', name: 'Asha' });
  });

  it('uses the last approved cancellation and leaves other statuses alone', () => {
    const early = cancellation({ status: 'APPROVED', decidedByName: 'Priya', decidedAt: '2026-12-01T10:00:00Z' });
    const late = cancellation({ status: 'APPROVED', decidedByName: 'Ravi', decidedAt: '2026-12-02T10:00:00Z' });
    expect(cancelledBy(cancelled(late, early))?.name).toBe('Ravi');
    expect(cancelledBy({ status: 'APPROVED', cancellations: [early] })).toBeNull();
    expect(cancelledBy(cancelled(cancellation({ status: 'REJECTED' })))).toBeNull();
  });
});

describe('cancellationLine', () => {
  it('describes each outcome', () => {
    expect(cancellationLine(cancellation())).toBe('2 days (2026-12-10 to 2026-12-11): waiting for approval');
    expect(cancellationLine(cancellation({ status: 'APPROVED', byHr: true, decidedByName: 'Priya', payrollFlag: 'ARREARS' })))
      .toBe('2 days (2026-12-10 to 2026-12-11): cancelled by Priya · paid back in the next payroll');
    expect(cancellationLine(cancellation({ status: 'REJECTED', decisionReason: 'Release week', days: 1, cancelTo: '2026-12-10' })))
      .toBe('1 day (2026-12-10): not approved: Release week');
  });
});
