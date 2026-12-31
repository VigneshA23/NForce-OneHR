import type { EmployeeRecord, UpdateUserPayload } from '../../api/employees';

// What Edit User (User Management) and Edit Employee (Employee Master) check and send. An id left out of the request
// means "leave unchanged" to the server, so emptying a field has to be asked for by name.

export type ClearableField = 'BUSINESS_UNIT' | 'REPORTING_MANAGER';

/** The fields the admin emptied. A reporting manager can only be removed from a Super Admin. */
export function clearedFields(
  user: Pick<EmployeeRecord, 'businessUnitId' | 'currentManager'>,
  form: Pick<UpdateUserPayload, 'businessUnitId' | 'managerId' | 'role'>,
): ClearableField[] {
  const cleared: ClearableField[] = [];
  if (user.businessUnitId && !form.businessUnitId) cleared.push('BUSINESS_UNIT');
  if (user.currentManager && !form.managerId && form.role === 'SUPER_ADMIN') cleared.push('REPORTING_MANAGER');
  return cleared;
}

/** Department and designation can be changed but not emptied. Picking another department empties the designation, so a new one is needed. */
export function organisationError(
  user: Pick<EmployeeRecord, 'departmentId' | 'designationId'>,
  form: { departmentId?: string; designationId?: string },
): string | null {
  if (user.departmentId && !form.departmentId) return 'Department is required.';
  if (user.designationId && !form.designationId) return 'Designation is required. Choose one from the selected department.';
  return null;
}

/** Locked out of signing in right now by wrong passwords. */
export function isLockedOut(user: Pick<EmployeeRecord, 'lockedUntil'>, now: number): boolean {
  return !!user.lockedUntil && Date.parse(user.lockedUntil) > now;
}
