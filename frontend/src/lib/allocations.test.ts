import { describe, expect, it } from 'vitest';
import { allocationState, effectiveEnd, openAllocationRows } from './allocations';

const row = (id: string, startDate: string, endDate: string, actualEndDate: string | null = null) =>
  ({ id, projectId: 'p', projectName: 'Phoenix', capacityPercent: 50, startDate, endDate, actualEndDate, editable: true });
const TODAY = '2026-12-24';

describe('allocation state', () => {
  it('counts both the first and the last day as current', () => {
    expect(allocationState(row('a', TODAY, '2027-01-31'), TODAY)).toBe('CURRENT');
    expect(allocationState(row('a', '2026-12-01', TODAY), TODAY)).toBe('CURRENT');
  });

  it('treats an early release as the real end', () => {
    const released = row('a', '2026-12-01', '2027-01-31', '2026-12-23');
    expect(effectiveEnd(released)).toBe('2026-12-23');
    expect(allocationState(released, TODAY)).toBe('ENDED');
  });

  it('is upcoming until the start date', () => {
    expect(allocationState(row('a', '2026-12-25', '2027-01-31'), TODAY)).toBe('UPCOMING');
  });
});

describe('openAllocationRows', () => {
  it('lists every allocation that has not ended, by employee then start date', () => {
    const people = [
      { employeeId: '2', employeeName: 'Zed', departmentId: null, departmentName: null, totalCapacityPercent: 50, allocations: [row('z', '2026-12-01', '2027-01-31')] },
      {
        employeeId: '1', employeeName: 'Asha', departmentId: null, departmentName: null, totalCapacityPercent: 50,
        allocations: [row('late', '2027-02-01', '2027-03-31'), row('old', '2026-01-01', '2026-02-01'), row('now', '2026-12-01', '2027-01-31')],
      },
    ];
    expect(openAllocationRows(people, TODAY).map(r => [r.employeeName, r.id, r.state])).toEqual([
      ['Asha', 'now', 'CURRENT'], ['Asha', 'late', 'UPCOMING'], ['Zed', 'z', 'CURRENT'],
    ]);
  });
});
