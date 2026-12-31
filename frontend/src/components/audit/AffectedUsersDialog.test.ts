import { describe, expect, it } from 'vitest';
import { employeesLabel, filterAffected } from './AffectedUsersDialog';

const users = [
  { userId: '1', fullName: 'Asha Rao', employeeCode: 'NF-00001' },
  { userId: '2', fullName: 'Ben Thomas', employeeCode: 'NF-00012' },
  { userId: '3', fullName: null, employeeCode: null },
];

describe('affected employees', () => {
  it('labels the count', () => {
    expect(employeesLabel(1)).toBe('1 employee');
    expect(employeesLabel(12)).toBe('12 employees');
    expect(employeesLabel(0)).toBe('0 employees');
  });

  it('filters by name or employee number, case ignored', () => {
    expect(filterAffected(users, '').length).toBe(3);
    expect(filterAffected(users, 'asha').map(u => u.userId)).toEqual(['1']);
    expect(filterAffected(users, 'nf-0001').map(u => u.userId)).toEqual(['2']);
    expect(filterAffected(users, '  THOMAS ').map(u => u.userId)).toEqual(['2']);
    expect(filterAffected(users, 'zzz')).toEqual([]);
  });
});
