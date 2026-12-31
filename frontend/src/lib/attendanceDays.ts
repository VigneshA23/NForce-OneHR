/** The facts about one day of the attendance month that decide whether it was an absence. */
export interface DayFacts {
  isFuture: boolean;
  isToday: boolean;
  isBeforeJoining: boolean;
  isWeekend: boolean;
  holidayName?: string;
  leaveTypeName?: string;
  /** Approved requests only. */
  regularization?: unknown;
  record?: { checkInAt: string | null; status?: string | null } | null;
}

/**
 * A past working day with nothing recorded and no approved leave: the day the calendar shows as having no record.
 * A day carrying only a "No attendance" penalty has a record with no check-in, and is an absence too.
 */
export function isAbsentDay(day: DayFacts): boolean {
  if (day.isFuture || day.isToday || day.isBeforeJoining || day.isWeekend) return false;
  if (day.holidayName || day.leaveTypeName || day.regularization) return false;
  if (!day.record) return true;
  return day.record.status === 'ABSENT' || (!day.record.checkInAt && !day.record.status);
}

/** Whether the day details should offer Regularize: a past or current day the employee was expected to work. */
export function canRegularizeMissingDay(day: DayFacts): boolean {
  return !day.isFuture && !day.isBeforeJoining && !day.isWeekend && !day.holidayName && !day.leaveTypeName && !day.record;
}
