import type { AttendancePenaltyStatus } from '../api/attendance';

/**
 * One name per penalty state, shared by My Penalties, Regularize & Cancel Penalties and Penalty Analytics.
 * A penalty is deducted when it is created and stays PENDING_REVIEW until it is cancelled or reversed, so
 * to a reader that state is "Applied".
 */
export const PENALTY_STATUS_LABEL: Record<AttendancePenaltyStatus, string> = {
  PENDING_REVIEW: 'Applied', APPLIED: 'Applied', CANCELLED: 'Cancelled', REVERSED: 'Reversed', NOT_PENALIZED: 'Not Penalized',
};

/** What the status filter offers: the states a row can really have. */
export const PENALTY_STATUS_OPTIONS: AttendancePenaltyStatus[] = ['PENDING_REVIEW', 'CANCELLED', 'REVERSED', 'NOT_PENALIZED'];

export function countPenalties(rows: { status: AttendancePenaltyStatus }[]) {
  const by = (...s: AttendancePenaltyStatus[]) => rows.filter(r => s.includes(r.status)).length;
  return { applied: by('PENDING_REVIEW', 'APPLIED'), waived: by('CANCELLED', 'REVERSED'), notPenalized: by('NOT_PENALIZED') };
}
