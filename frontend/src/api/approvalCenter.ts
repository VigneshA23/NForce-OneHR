import { API_ORIGIN } from './config';
import type { LeaveApprovalStep } from './leave';
const BASE = `${API_ORIGIN}/api/approvals`;

function authHeaders(token: string) {
  return { 'Content-Type': 'application/json', Authorization: `Bearer ${token}` };
}

async function handle<T>(res: Response): Promise<T> {
  let body: { message?: string } = {};
  try { body = await res.json(); } catch { /* non-json */ }
  if (!res.ok) throw new Error((body as any).message ?? `Request failed (${res.status})`);
  return body as T;
}

// WEB_CLOCK_IN is deliberately absent — Web Clock-In needs no approval at all anymore (see
// WebClockInService's own class Javadoc) and can never appear in this queue.
export type RequestType =
  | 'LEAVE' | 'REGULARIZATION' | 'EXPENSE' | 'ASSET_REQUEST'
  | 'WFH' | 'PARTIAL_DAY' | 'OVERTIME' | 'HELP_CONTENT' | 'PROFILE_CHANGE' | 'COMP_OFF_CREDIT';

/** One changed field of an employee's bank / government-ID edit. Identifier-like values arrive masked
 *  (XXXX-1234); the full values come from the audited detail call in profileChangeRequests.ts. */
export interface ProfileChangeField {
  field: string;
  label: string;
  oldValue: string | null;
  newValue: string | null;
}

export interface ApprovalItem {
  id: string;
  requestType: RequestType;
  employeeUserId: string;
  employeeName: string;
  createdAt: string;
  /** LEAVE only: when the employee last changed the request while it was pending; null = never edited. */
  editedAt?: string | null;

  // Leave
  leaveTypeCode?: string;
  leaveTypeName?: string;
  leaveStartDate?: string;
  leaveEndDate?: string;
  leaveTotalDays?: number;
  /** Days charged per leave year for a cross-year request (they add up to leaveTotalDays); null for a single-year one. */
  leaveDaysByYear?: Record<string, number> | null;
  leaveHalfDay?: boolean;
  /** Which half a single-day half-day leave covers. */
  leaveHalfDaySession?: 'FIRST_HALF' | 'SECOND_HALF' | null;
  /** A multi-day leave that starts in the afternoon (SECOND_HALF) / ends at midday (FIRST_HALF). */
  leaveStartSession?: 'SECOND_HALF' | null;
  leaveEndSession?: 'FIRST_HALF' | null;
  leaveReason?: string;
  /** LV-02: hours of an hourly leave request. */
  leaveHours?: number | null;
  /** LV-02: the leave request's attachment name; download with leaveApi.downloadAttachment. */
  leaveAttachmentName?: string | null;
  /** LV-08: a request to cancel approved leave — `id` is the cancellation's; the leave fields show the leave as it stands. */
  leaveCancellation?: boolean | null;
  leaveRequestId?: string | null;
  leaveCancelFrom?: string | null;
  leaveCancelTo?: string | null;
  leaveCancelDays?: number | null;
  leaveCancelReason?: string | null;
  /** LV-09: applied for after it started. */
  leaveBackdated?: boolean | null;
  /** LV-09: its days are in a payroll cycle already processed — only HR can approve it. */
  leavePayrollLockNote?: string | null;
  /** LV-13: FULL_DAY / HALF_DAY / HOURLY / QUARTER_DAY. */
  leaveDurationType?: string | null;
  /** LV-14: the optional holiday an Optional Holiday request is for. */
  leaveHolidayName?: string | null;
  /** LV-12: the levels of a multi-level leave request (empty for a single-level one). */
  leaveApprovalSteps?: LeaveApprovalStep[] | null;
  /** LV-12: whose approval the viewer gives here as their delegate (null = their own). */
  leaveApprovingFor?: string | null;

  // Comp-Off credit waiting to be added to the employee's balance
  compOffWorkDate?: string | null;
  compOffDays?: number | null;
  compOffReason?: string | null;

  // Regularization / WFH / Partial Day / Overtime (shared — see backend ApprovalItemDto)
  attendanceDate?: string;
  requestedCheckIn?: string;
  requestedCheckOut?: string;
  regularizationReason?: string;
  /** PARTIAL_DAY only. */
  partialDayHours?: number;
  /** WFH only (WFH-01): the requested duration, and an over-limit request's flag and reason, flagged to HR. */
  wfhDayMode?: string | null;
  wfhOverLimit?: boolean | null;
  wfhOverLimitJustification?: string | null;
  /** WFH-05: asked for on an office (anchor) day, with the exception reason. */
  wfhAnchorDay?: boolean | null;
  wfhAnchorReason?: string | null;
  /** WFH-03: a multi-day request. {@code id} is then the group id and {@code wfhDays} are its days, each with its own request id. */
  wfhGroupId?: string | null;
  wfhDays?: { id: string; date: string; mode: string | null; fraction: number | null }[] | null;

  // Expense
  expenseCategoryName?: string;
  expenseAmount?: number;
  expenseDate?: string;
  businessPurpose?: string;
  receiptUrl?: string;
  approvalStage?: 'MANAGER' | 'FINAL';

  // Asset Request
  requestedCategoryName?: string;
  assetRequestReason?: string;
  requiredByDate?: string | null;
  assetRequestStatus?: string; // 'PENDING' | 'APPROVED'

  // Help Content (FAQ/Guide) — `id` above is the *approval attempt* id (what Approve/Reject
  // act on via helpContentApprovalApi), not the content id.
  helpContentId?: string;
  helpContentType?: 'FAQ' | 'QUICK_HELP' | 'GUIDE' | 'DOCUMENT';
  helpContentTitle?: string;
  helpContentDescription?: string;
  helpContentBody?: string;
  helpContentCategory?: string;
  helpContentAttemptNumber?: number;
  helpContentModifiedSincePrevious?: boolean;

  // Profile change (employee bank / government-ID edit) — `id` is the change-request id.
  profileChangeFields?: ProfileChangeField[];
}

export const approvalCenterApi = {
  listPending: (token: string) =>
    fetch(`${BASE}`, { headers: authHeaders(token) }).then(handle<ApprovalItem[]>),
};
