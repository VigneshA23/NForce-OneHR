import { describe, expect, it } from 'vitest';
import { deductibleLeaveTypes } from './payrollLeave';

const type = (code: string, over: object = {}) => ({ code, classification: 'PAID' as const, entitlementBasis: 'ANNUAL' as const, active: true, ...over });

describe('deductibleLeaveTypes', () => {
  it('offers only active paid types with a yearly balance', () => {
    const types = [type('CASUAL'), type('OLD', { active: false }), type('LOP', { classification: 'UNPAID' }),
      type('MATERNITY', { entitlementBasis: 'PER_OCCURRENCE' }), type('COMP_OFF'), type('OPTIONAL_HOLIDAY')];
    expect(deductibleLeaveTypes(types).map(t => t.code)).toEqual(['CASUAL']);
  });
});
