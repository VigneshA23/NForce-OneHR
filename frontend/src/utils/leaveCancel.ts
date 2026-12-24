/**
 * LV-08: withdraw / cancel rules for a leave request, kept free of React so they can be unit tested.
 * The server enforces the same rules; these only decide which buttons to show and catch mistakes early.
 */
import type { LeaveCancellation, LeaveDisplayStatus, LeaveRequestRecord } from '../api/leave';

type Req = Pick<LeaveRequestRecord, 'status' | 'startDate' | 'endDate' | 'halfDay' | 'hours' | 'cancellations' | 'displayStatus'>;

/** The cancellation waiting for the manager, if any. */
export function pendingCancellation(r: Pick<LeaveRequestRecord, 'cancellations'>): LeaveCancellation | null {
  return r.cancellations?.find(c => c.status === 'PENDING') ?? null;
}

/** The status to show: CANCEL_REQUESTED while a cancellation waits, else the request's own status. */
export function shownStatus(r: Pick<LeaveRequestRecord, 'status' | 'displayStatus' | 'cancellations'>): LeaveDisplayStatus {
  if (pendingCancellation(r)) return 'CANCEL_REQUESTED';
  return r.displayStatus ?? r.status;
}

/**
 * Who ended a CANCELLED leave, when and why: the cancellation, not the approval the leave once had. Null when no
 * cancellation is on record.
 */
export function cancelledBy(r: Pick<LeaveRequestRecord, 'status' | 'cancellations'>):
    { label: string; name: string; at: string | null; comment: string | null } | null {
  if (r.status !== 'CANCELLED') return null;
  const approved = (r.cancellations ?? []).filter(c => c.status === 'APPROVED');
  if (approved.length === 0) return null;
  const c = approved.reduce((a, b) => ((b.decidedAt ?? b.requestedAt) > (a.decidedAt ?? a.requestedAt) ? b : a));
  if (c.byHr) return { label: 'Cancelled by', name: c.decidedByName ?? c.requestedByName ?? 'HR', at: c.decidedAt, comment: c.reason };
  if (c.autoApproved) return { label: 'Cancelled by', name: c.requestedByName, at: c.decidedAt, comment: 'Approved automatically' };
  return { label: 'Cancellation approved by', name: c.decidedByName ?? 'The manager', at: c.decidedAt, comment: c.decisionReason };
}

/** What the employee may do with their own request today (ISO date). */
export function ownActions(r: Req, todayIso: string): { withdraw: boolean; cancel: boolean; keep: boolean } {
  const pending = pendingCancellation(r);
  return {
    withdraw: r.status === 'PENDING',
    cancel: r.status === 'APPROVED' && !pending && r.startDate > todayIso,
    keep: !!pending,
  };
}

/** HR may cancel any approved leave without a cancellation already waiting. */
export function hrCanCancel(r: Req): boolean {
  return r.status === 'APPROVED' && !pendingCancellation(r);
}

/**
 * Why [from, to] can't be cancelled, or null when it can: inside the leave, from <= to, and starting on its first
 * day or ending on its last (so one leave remains). A half-day or hourly leave is cancelled whole.
 */
export function checkCancelRange(r: Req, from: string, to: string): string | null {
  if (!from || !to) return 'Choose the days to cancel.';
  if (to < from) return "The last day can't be before the first.";
  if (from < r.startDate || to > r.endDate) return `The days must be within the leave (${r.startDate} to ${r.endDate}).`;
  const whole = from === r.startDate && to === r.endDate;
  if (!whole && from !== r.startDate && to !== r.endDate) {
    return 'Cancel days at the start or the end of the leave.';
  }
  if (!whole && (r.halfDay || r.hours != null)) return 'A half-day or hourly leave can only be cancelled as a whole.';
  return null;
}

/** "2 days (4 Dec to 5 Dec) — by HR · paid back in the next payroll", for history lists. */
export function cancellationLine(c: LeaveCancellation): string {
  const days = `${Number(c.days)} day${Number(c.days) === 1 ? '' : 's'}`;
  const range = c.cancelFrom === c.cancelTo ? c.cancelFrom : `${c.cancelFrom} to ${c.cancelTo}`;
  const status = c.status === 'PENDING' ? 'waiting for approval'
    : c.status === 'REJECTED' ? `not approved${c.decisionReason ? `: ${c.decisionReason}` : ''}`
    : c.status === 'WITHDRAWN' ? 'request taken back'
    : c.byHr ? `cancelled by ${c.decidedByName ?? 'HR'}`
    : c.autoApproved ? 'cancelled (approved automatically)'
    : `cancelled, approved by ${c.decidedByName ?? 'the manager'}`;
  const payroll = c.payrollFlag === 'ARREARS' ? ' · paid back in the next payroll'
    : c.payrollFlag === 'REVIEW' ? ' · payroll to regenerate'
    : '';
  return `${days} (${range}): ${status}${payroll}`;
}
