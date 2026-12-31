import { expect, it } from 'vitest';
import { countPenalties, PENALTY_STATUS_LABEL } from './penaltyStatus';

it('a penalty in force counts as Applied and is called Applied', () => {
  const counts = countPenalties([
    { status: 'PENDING_REVIEW' }, { status: 'PENDING_REVIEW' }, { status: 'CANCELLED' }, { status: 'REVERSED' }, { status: 'NOT_PENALIZED' },
  ]);
  expect(counts).toEqual({ applied: 2, waived: 2, notPenalized: 1 });
  expect(PENALTY_STATUS_LABEL.PENDING_REVIEW).toBe('Applied');
});
