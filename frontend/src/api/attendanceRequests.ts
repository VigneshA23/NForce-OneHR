import { API_ORIGIN } from './config';
const BASE = `${API_ORIGIN}/api/attendance/requests`;

function authHeaders(token: string) {
  return { 'Content-Type': 'application/json', Authorization: `Bearer ${token}` };
}

async function handle<T>(res: Response): Promise<T> {
  let body: { message?: string } = {};
  try { body = await res.json(); } catch { /* non-json */ }
  if (!res.ok) throw new Error(body.message ?? `Request failed (${res.status})`);
  return body as T;
}

export type AttendanceRequestType = 'WFH' | 'PARTIAL_DAY';
export type AttendanceRequestStatus = 'PENDING' | 'APPROVED' | 'REJECTED' | 'WITHDRAWN' | 'CANCELLED';
/** Only meaningful for PARTIAL_DAY (Keka reference: one radio choice within the same request). */
export type PartialDayMode = 'LATE_ARRIVE' | 'INTERVENING_TIMEOFF' | 'LEAVING_EARLY';
/** Only meaningful for WFH — which portion of that day counts toward the day quota. */
export type WfhDayMode = 'FULL_DAY' | 'FIRST_HALF' | 'SECOND_HALF';

export interface AttendanceRequestRecord {
  id: string;
  employeeUserId: string;
  employeeName: string;
  employeeEmail: string;
  departmentName: string | null;
  requestType: AttendanceRequestType;
  requestDate: string;
  /** Only meaningful for PARTIAL_DAY — null for WFH. */
  partialDayHours: number | null;
  /** PARTIAL_DAY: PartialDayMode. WFH: WfhDayMode. Null for neither. */
  partialDayMode: PartialDayMode | WfhDayMode | null;
  /** Only meaningful for WFH (1 = Full Day, 0.5 = First/Second Half) — null for Partial Day. */
  wfhDayFraction: number | null;
  reason: string;
  status: AttendanceRequestStatus;
  assignedApproverId: string | null;
  assignedApproverName: string | null;
  /** A colleague notified about this request — informational only, not an approver. */
  notifyUserId: string | null;
  notifyUserName: string | null;
  reviewedByName: string | null;
  reviewedAt: string | null;
  reviewComment: string | null;
  createdAt: string;
  /** WFH-01: went over a policy limit, allowed with a justification and flagged to HR. */
  overLimit?: boolean;
  overLimitJustification?: string | null;
  /** WFH-05: asked for on an office (anchor) day, with the employee's exception reason. */
  anchorDay?: boolean;
  anchorExceptionReason?: string | null;
  /** WFH-01: approved by the policy itself rather than by a person. */
  autoApproved?: boolean;
  /** WFH-03: the other days of the same multi-day request share this id. */
  requestGroupId?: string | null;
  /** WFH-04: who took the request back, when and why (withdrawn while pending, cancelled once approved). */
  cancelledByName?: string | null;
  cancelledAt?: string | null;
  cancelReason?: string | null;
  statusBeforeCancel?: 'PENDING' | 'APPROVED' | null;
  /** WFH-04: WITHDRAW (pending), CANCEL (approved, date not passed), HR_ONLY (date passed), or null. */
  cancelAction?: 'WITHDRAW' | 'CANCEL' | 'HR_ONLY' | null;
}

export interface WfhCancelActivity {
  cancelled: AttendanceRequestRecord[];
  /** HR only: approved requests that can still be cancelled. */
  cancellable: AttendanceRequestRecord[];
  canCancelPast: boolean;
}

export interface SubmitAttendanceRequestPayload {
  requestType: AttendanceRequestType;
  requestDate: string;
  partialDayHours?: number;
  partialDayMode?: PartialDayMode | WfhDayMode;
  reason: string;
  managerUserId?: string;
  notifyUserId?: string;
  /** WFH-01: required when the request goes over a limit and the policy allows that with a reason. */
  overLimitJustification?: string;
}

export interface PartialDayBalance {
  usedHours: number;
  /** WFH-07: null when the policy has no monthly cap. */
  limitHours: number | null;
  remainingHours: number | null;
  /** WFH-07: the modes and minimum notice of the policy that applies to the employee on that date. */
  allowedModes?: PartialDayMode[];
  noticeDays?: number;
}

export interface WfhBalance {
  usedDays: number;
  /** Null when the policy leaves the monthly limit blank (unlimited). */
  limitDays: number | null;
  remainingDays: number | null;
}

export type WfhNoticeDayType = 'CALENDAR' | 'WORKING';
export type WfhApprovalMode = 'MANAGER_APPROVAL' | 'AUTO_APPROVE' | 'AUTO_APPROVE_WITHIN_LIMITS';
export type WfhOverLimitBehaviour = 'BLOCK' | 'ALLOW_WITH_JUSTIFICATION';
export type WfhWeekday = 'MONDAY' | 'TUESDAY' | 'WEDNESDAY' | 'THURSDAY' | 'FRIDAY' | 'SATURDAY' | 'SUNDAY';

/** WFH-01: the Work From Home policy. A null limit means unlimited; limits are in days, a half day counts 0.5. */
export interface WfhPolicy {
  id?: string;
  name: string;
  limitPerWeek: number | null;
  limitPerMonth: number | null;
  limitPerYear: number | null;
  noticeDays: number;
  noticeDayType: WfhNoticeDayType;
  backDatedDays: number;
  allowedModes: WfhDayMode[];
  approvalMode: WfhApprovalMode;
  restrictedWeekdays: WfhWeekday[];
  restrictDayBeforeHoliday: boolean;
  restrictDayAfterHoliday: boolean;
  overLimitBehaviour: WfhOverLimitBehaviour;
  /** WFH-07: Partial Day minutes a month (null = unlimited), the modes allowed and the minimum notice in days. */
  partialDayMonthlyMinutes: number | null;
  partialDayAllowedModes: PartialDayMode[];
  partialDayNoticeDays: number;
  defaultPolicy?: boolean;
  updatedAt?: string;
}

/** The employee's effective policy and what they have used around a date. Null remaining = unlimited. */
export interface WfhPolicyForEmployee {
  policy: WfhPolicy;
  /** WFH-02: why this policy applies on the date: assigned to them, by a rule, or the default. */
  source?: 'ALLOCATION' | 'RULE' | 'DEFAULT';
  ruleName?: string | null;
  earliestDate: string | null;
  earliestBackDate: string | null;
  usedThisWeek: number;
  usedThisMonth: number;
  usedThisYear: number;
  remainingThisWeek: number | null;
  remainingThisMonth: number | null;
  remainingThisYear: number | null;
}

// ── WFH-03: a date range as one request ─────────────────────────────────────────────────────

/** One request for a date range. {@code mode} applies to every day; the first and last day can differ (a half day at either end). */
export interface WfhRangePayload {
  fromDate: string;
  toDate: string;
  mode?: WfhDayMode;
  firstDayMode?: WfhDayMode;
  lastDayMode?: WfhDayMode;
  reason: string;
  managerUserId?: string;
  notifyUserId?: string;
  overLimitJustification?: string;
  /** WFH-05: required when some of the days are office (anchor) days for the employee. */
  anchorExceptionReason?: string;
}

export interface WfhRangeDay { date: string; mode: WfhDayMode; fraction: number }
/** A date left out of the request: a HOLIDAY, or NON_WORKING (a week-off or leave). */
export interface WfhRangeSkipped { date: string; reason: 'HOLIDAY' | 'NON_WORKING' }

/** What a range would do without saving it. {@code error} is set when it cannot be made. */
export interface WfhRangePreview {
  days: WfhRangeDay[];
  skipped: WfhRangeSkipped[];
  totalDays: number;
  error: string | null;
  overLimit: boolean;
  overLimitReasons: string[];
  requiresJustification: boolean;
  autoApproved: boolean;
  /** WFH-05: the dates in the range that are office days for the employee, and the days in words ("Tuesday, Thursday"). */
  anchorDates?: string[];
  anchorDayNames?: string | null;
}

export interface WfhRangeResult {
  groupId: string;
  requests: AttendanceRequestRecord[];
  skipped: WfhRangeSkipped[];
  autoApproved: boolean;
}

export interface WfhRangeDecisionResult {
  groupId: string;
  approved: number;
  rejected: number;
  requests: AttendanceRequestRecord[];
}

export const attendanceRequestApi = {
  /** What a date range would do: working days, skipped dates, and any rule it would break. Saves nothing. */
  previewWfhRange: (payload: WfhRangePayload, token: string) =>
    fetch(`${BASE}/wfh-range/preview`, { method: 'POST', headers: authHeaders(token), body: JSON.stringify(payload) })
      .then(r => handle<WfhRangePreview>(r)),

  /** One Work From Home request for a date range: one row per working day, saved together or not at all. */
  submitWfhRange: (payload: WfhRangePayload, token: string) =>
    fetch(`${BASE}/wfh-range`, { method: 'POST', headers: authHeaders(token), body: JSON.stringify(payload) })
      .then(r => handle<WfhRangeResult>(r)),

  /** The manager's decision on a range: the days listed are approved, every other pending day is rejected (with the comment). */
  decideWfhRange: (groupId: string, approvedRequestIds: string[], comment: string | undefined, token: string) =>
    fetch(`${BASE}/wfh-range/${groupId}/decide`, { method: 'POST', headers: authHeaders(token), body: JSON.stringify({ approvedRequestIds, comment }) })
      .then(r => handle<WfhRangeDecisionResult>(r)),

  submit: (payload: SubmitAttendanceRequestPayload, token: string) =>
    fetch(BASE, {
      method: 'POST', headers: authHeaders(token), body: JSON.stringify(payload),
    }).then(r => handle<AttendanceRequestRecord>(r)),

  /** WFH-04: withdraw a pending request or cancel an approved one. A reason is required for HR and for past dates. */
  cancel: (id: string, reason: string | undefined, token: string) =>
    fetch(`${BASE}/${id}/cancel`, { method: 'POST', headers: authHeaders(token), body: JSON.stringify({ reason: reason || undefined }) })
      .then(r => handle<AttendanceRequestRecord>(r)),

  /** WFH-04: withdrawn / cancelled requests for the Approval Center, plus (HR) the approved ones that can be cancelled. */
  cancelActivity: (token: string) =>
    fetch(`${BASE}/cancel-activity`, { headers: authHeaders(token) }).then(r => handle<WfhCancelActivity>(r)),

  mine: (token: string) =>
    fetch(`${BASE}/mine`, { headers: authHeaders(token) }).then(r => handle<AttendanceRequestRecord[]>(r)),

  pending: (token: string) =>
    fetch(`${BASE}/pending`, { headers: authHeaders(token) }).then(r => handle<AttendanceRequestRecord[]>(r)),

  /** Approved WFH requests in [from, to] for the caller's direct reports — My Team. */
  teamApprovedWfh: (from: string, to: string, token: string) =>
    fetch(`${BASE}/team/wfh?from=${from}&to=${to}`, { headers: authHeaders(token) }).then(r => handle<AttendanceRequestRecord[]>(r)),

  /** Approved WFH requests in [from, to] for the caller's peers — My Team: Peers view. */
  peerApprovedWfh: (from: string, to: string, token: string) =>
    fetch(`${BASE}/peers/wfh?from=${from}&to=${to}`, { headers: authHeaders(token) }).then(r => handle<AttendanceRequestRecord[]>(r)),

  approve: (id: string, token: string, comment?: string) =>
    fetch(`${BASE}/${id}/approve`, {
      method: 'PATCH', headers: authHeaders(token),
      body: JSON.stringify({ comment: comment || undefined }),
    }).then(r => handle<AttendanceRequestRecord>(r)),

  reject: (id: string, comment: string, token: string) =>
    fetch(`${BASE}/${id}/reject`, {
      method: 'PATCH', headers: authHeaders(token), body: JSON.stringify({ comment }),
    }).then(r => handle<AttendanceRequestRecord>(r)),

  /** "View Available Balance" — hours already committed in `date`'s month vs. the monthly cap. */
  partialDayBalance: (date: string, token: string) =>
    fetch(`${BASE}/partial-day-balance?date=${date}`, { headers: authHeaders(token) })
      .then(r => handle<PartialDayBalance>(r)),

  /** WFH-01: the caller's effective Work From Home policy, with usage and the earliest allowed dates. */
  wfhPolicy: (date: string, token: string) =>
    fetch(`${BASE}/wfh-policy?date=${date}`, { headers: authHeaders(token) })
      .then(r => handle<WfhPolicyForEmployee>(r)),

  /** WFH's "Remaining balance" line: days already committed in `date`'s month vs. the monthly limit. */
  wfhBalance: (date: string, token: string) =>
    fetch(`${BASE}/wfh-balance?date=${date}`, { headers: authHeaders(token) })
      .then(r => handle<WfhBalance>(r)),
};
