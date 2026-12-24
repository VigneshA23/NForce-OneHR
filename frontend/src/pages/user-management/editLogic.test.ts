import { describe, expect, it } from 'vitest';
import { clearedFields, isLockedOut, organisationError } from './editLogic';

const manager = { userId: 'm1', fullName: 'Asha Rao', email: 'asha@x.com' } as never;

describe('fields emptied in Edit User', () => {
  it('names an emptied business unit, and nothing when it is kept, changed or was never set', () => {
    const user = { businessUnitId: 'b1', currentManager: null };
    expect(clearedFields(user, { role: 'EMPLOYEE' })).toEqual(['BUSINESS_UNIT']);
    expect(clearedFields(user, { role: 'EMPLOYEE', businessUnitId: 'b2' })).toEqual([]);
    expect(clearedFields({ ...user, businessUnitId: null }, { role: 'EMPLOYEE' })).toEqual([]);
  });
  it('removes the reporting manager of a Super Admin only', () => {
    const user = { businessUnitId: null, currentManager: manager };
    expect(clearedFields(user, { role: 'SUPER_ADMIN' })).toEqual(['REPORTING_MANAGER']);
    expect(clearedFields(user, { role: 'MANAGER' })).toEqual([]);
    expect(clearedFields(user, { role: 'SUPER_ADMIN', managerId: 'm2' })).toEqual([]);
  });
  it('asks for a designation after the department changed, but not from someone who never had one', () => {
    const user = { departmentId: 'd1', designationId: 'g1' };
    expect(organisationError(user, { departmentId: 'd2' })).toMatch(/Designation/);
    expect(organisationError(user, { departmentId: 'd2', designationId: 'g2' })).toBeNull();
    expect(organisationError({ departmentId: null, designationId: null }, {})).toBeNull();
  });
});

it('a lockout ends when its time is up', () => {
  const now = Date.parse('2026-12-24T10:00:00Z');
  expect(isLockedOut({ lockedUntil: '2026-12-24T10:00:01Z' }, now)).toBe(true);
  expect(isLockedOut({ lockedUntil: '2026-12-24T10:00:00Z' }, now)).toBe(false);
  expect(isLockedOut({ lockedUntil: null }, now)).toBe(false);
});
