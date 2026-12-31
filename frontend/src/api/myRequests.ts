import { API_ORIGIN } from './config';
import type { LeaveApprovalStep, LeaveCancellation } from './leave';
const BASE = `${API_ORIGIN}/api/my-requests`;

function authHeaders(token: string) {
  return { 'Content-Type': 'application/json', Authorization: `Bearer ${token}` };
}

async function handle<T>(res: Response): Promise<T> {
  let body: { message?: string } = {};
  try { body = await res.json(); } catch { /* non-json */ }
  if (!res.ok) throw new Error((body as any).message ?? `Request failed (${res.status})`);
  return body as T;
}

// WEB_CLOCK_IN is deliberately absent — it needs no approval and has no decision to track (see
// WebClockInService's own class Javadoc); the employee sees it directly in the Attendance page's
// punch history instead.
export type RequestType = 'LEAVE' | 'REGULARIZATION' | 'WFH' | 'PARTIAL_DAY' | 'OVERTIME';

export interface MyRequestItem {
  id: string;
  requestType: RequestType;
  employeeUserId: string;
  employeeName: string;
  createdAt: string;
  /** LEAVE only: when the employee last changed the request while it was pending; null = never edited. */
  editedAt?: string | null;
  status: string;
  decisionReason?: string;
  decidedByName?: string;
  decidedAt?: string;

  // Leave
  leaveTypeCode?: string;
  leaveTypeName?: string;
  leaveStartDate?: string;
  leaveEndDate?: string;
  leaveTotalDays?: number;
  /** Days charged per leave year for a cross-year request (they add up to leaveTotalDays); null for a single-year one. */
  leaveDaysByYear?: Record<string, number> | null;
  leaveHalfDay?: boolean;
  /** A multi-day leave that starts in the afternoon (SECOND_HALF) / ends at midday (FIRST_HALF). */
  leaveStartSession?: 'SECOND_HALF' | null;
  leaveEndSession?: 'FIRST_HALF' | null;
  leaveReason?: string;
  /** LV-08: cancellations of this leave, oldest first; status is CANCEL_REQUESTED while one waits for the manager. */
  leaveCancellations?: LeaveCancellation[] | null;
  /** LV-13: hours of an hourly or quarter-day request (leaveTotalDays is the day equivalent), and its duration type. */
  leaveHours?: number | null;
  leaveDurationType?: string | null;
  /** LV-14: the optional holiday an Optional Holiday request is for. */
  leaveHolidayName?: string | null;
  /** LV-12: the levels of a multi-level leave request (empty for a single-level one). */
  leaveApprovalSteps?: LeaveApprovalStep[] | null;

  // Regularization / WFH / Partial Day / Overtime (shared — see backend MyRequestItemDto)
  attendanceDate?: string;
  requestedCheckIn?: string;
  requestedCheckOut?: string;
  regularizationReason?: string;
  /** PARTIAL_DAY only. */
  partialDayHours?: number;
  /** WFH-04: WFH / Partial Day only. WITHDRAW (pending), CANCEL (approved, date not passed), HR_ONLY (date passed), or absent. */
  cancelAction?: 'WITHDRAW' | 'CANCEL' | 'HR_ONLY' | null;
  statusBeforeCancel?: 'PENDING' | 'APPROVED' | null;
}

export const myRequestsApi = {
  list: (token: string) =>
    fetch(`${BASE}`, { headers: authHeaders(token) }).then(handle<MyRequestItem[]>),
};
