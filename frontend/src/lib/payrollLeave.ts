import type { LeaveType } from '../api/leave';

type TypeLike = Pick<LeaveType, 'code' | 'classification' | 'entitlementBasis' | 'active'>;

/** Leave types a day without attendance can be deducted from: active, paid and with a yearly balance (as the server checks). */
export function deductibleLeaveTypes<T extends TypeLike>(types: T[]): T[] {
  return types.filter(t => t.active && t.classification === 'PAID' && t.entitlementBasis === 'ANNUAL'
    && t.code !== 'COMP_OFF' && t.code !== 'OPTIONAL_HOLIDAY');
}
