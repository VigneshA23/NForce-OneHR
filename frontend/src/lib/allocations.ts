import type { EmployeeCapacity } from '../api/projectAllocations';

export type AllocationSummary = EmployeeCapacity['allocations'][number];
export type AllocationState = 'CURRENT' | 'UPCOMING' | 'ENDED';

export const ALLOCATION_STATE_LABEL: Record<AllocationState, string> = { CURRENT: 'Current', UPCOMING: 'Upcoming', ENDED: 'Ended' };

/** The day the allocation really ends: the release date when it was released early, else the planned end. */
export function effectiveEnd(a: Pick<AllocationSummary, 'endDate' | 'actualEndDate'>): string | null {
  return a.actualEndDate ?? a.endDate; // null = ongoing
}

/** Only CURRENT allocations count towards today's total capacity, matching the server. Dates are YYYY-MM-DD. */
export function allocationState(a: Pick<AllocationSummary, 'startDate' | 'endDate' | 'actualEndDate'>, today: string): AllocationState {
  const end = effectiveEnd(a);
  if (end && end < today) return 'ENDED';
  return a.startDate > today ? 'UPCOMING' : 'CURRENT';
}

export interface AllocationRow extends AllocationSummary {
  employeeId: string;
  employeeName: string;
  state: AllocationState;
}

/** One row per allocation that has not ended yet, current ones first within each employee. */
export function openAllocationRows(people: EmployeeCapacity[], today: string): AllocationRow[] {
  return people
    .flatMap(p => p.allocations.map(a => ({ ...a, employeeId: p.employeeId, employeeName: p.employeeName, state: allocationState(a, today) })))
    .filter(r => r.state !== 'ENDED')
    .sort((a, b) => a.employeeName.localeCompare(b.employeeName) || a.startDate.localeCompare(b.startDate));
}
