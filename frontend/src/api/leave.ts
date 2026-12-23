import { API_ORIGIN } from './config';
import type { OptionalHolidayOptions } from './holidays';
const BASE = `${API_ORIGIN}/api/leave`;

function authHeaders(token: string) {
  return { 'Content-Type': 'application/json', Authorization: `Bearer ${token}` };
}

async function handle<T>(res: Response): Promise<T> {
  let body: { message?: string } = {};
  try { body = await res.json(); } catch { /* non-json */ }
  if (!res.ok) throw new Error((body as any).message ?? `Request failed (${res.status})`);
  return body as T;
}

export type LeaveTypeClassification = 'PAID' | 'UNPAID';

/** LV-12: who approves at a level of a multi-level leave approval. */
export type LeaveApproverType = 'REPORTING_MANAGER' | 'SKIP_LEVEL_MANAGER' | 'HR' | 'USER';
/** LV-12: WAITING = a later level; PENDING = its turn; ESCALATED = its SLA passed and the next level took over. */
export type LeaveApprovalStepStatus = 'WAITING' | 'PENDING' | 'APPROVED' | 'REJECTED' | 'ESCALATED' | 'SKIPPED' | 'CLOSED';

/** LV-12: one level of a leave request's approval chain. */
export interface LeaveApprovalStep {
  level: number;
  approverType: LeaveApproverType;
  /** "Reporting manager", "Skip-level manager", "HR" or "Named user". */
  approverLabel: string;
  /** Who that is; null for HR, or when nobody fits (the note says why). */
  approverName: string | null;
  status: LeaveApprovalStepStatus;
  slaHours: number | null;
  activatedAt: string | null;
  /** When a PENDING level's SLA runs out (ISO instant); null = no SLA. */
  dueAt: string | null;
  actedByName: string | null;
  actedAt: string | null;
  /** Set when a delegate acted: whose approval it was. */
  onBehalfOfName: string | null;
  note: string | null;
}

/** LV-12: an approver handing their leave approvals to someone else for a date range. */
export interface LeaveDelegation {
  id: string;
  delegatorUserId: string;
  delegatorName: string;
  delegateUserId: string;
  delegateName: string;
  startDate: string;
  endDate: string;
  reason: string | null;
  status: 'ACTIVE' | 'UPCOMING';
  given: boolean;
  createdAt: string;
}

export interface MyLeaveDelegations {
  given: LeaveDelegation[];
  received: LeaveDelegation[];
  /** People who approve leave and so can approve for the caller. */
  candidates: { userId: string; name: string; employeeCode: string | null }[];
}

/** ANNUAL = a yearly balance; PER_OCCURRENCE = e.g. Maternity, per eligible occurrence; UNLIMITED = unpaid. */
export type EntitlementBasis = 'ANNUAL' | 'PER_OCCURRENCE' | 'UNLIMITED';
export type CarryForwardPriority = 'CARRY_FORWARD_FIRST' | 'CURRENT_FIRST';
/**
 * YEARLY = the whole quota at once; HALF_YEARLY / QUARTERLY = six / three months' share together; MONTHLY = quota / 12
 * each month. When in the period it arrives is the plan's {@link CreditTiming} (LV-03).
 */
export type CreditFrequency = 'YEARLY' | 'HALF_YEARLY' | 'QUARTERLY' | 'MONTHLY';
/** LV-03: START = on the period's first day; END = once the period is over. */
export type CreditTiming = 'START' | 'END';

/**
 * LV-05: year-end settings of a regular paid type. Carry up to the max days and/or percent of the unused days, expiring
 * on a fixed date of the next year (month/day) or after N months; then encash up to encashMaxDays (null = all the rest)
 * at days × monthly Basic (or Basic + DA) ÷ 26 or 30; the rest lapses.
 */
export interface PlanYearEndSettings {
  carryForwardMaxPercent: number | null;
  carryForwardExpiryMonth: number | null;
  carryForwardExpiryDay: number | null;
  encashEnabled: boolean;
  encashMaxDays: number | null;
  encashBasis: 'BASIC' | 'BASIC_DA';
  encashDivisor: 26 | 30;
}

/** LV-03: when a period's days are credited and when they are withheld (null limits = never paused). */
export interface PlanAccrualSettings {
  timing: CreditTiming;
  pauseLopOverDays: number | null;
  pauseUnpaidOverDays: number | null;
}

/** Who a leave type applies to. Empty lists = no restriction of that kind. */
export interface EligibilityConfig {
  genders: string[];
  departmentIds: string[];
  locationIds: string[];
  employmentTypes: string[];
  includeEmployeeIds: string[];
  excludeEmployeeIds: string[];
  /** LV-06: e.g. "Married" (as on the employee profile). */
  maritalStatuses?: string[];
  /** LV-06: the grade of the employee's designation. */
  grades?: string[];
  /** LV-06: months of service needed, checked on the leave's start date; null = none. */
  minTenureMonths?: number | null;
  /** LV-06: false = not while on probation (credits held until then). Missing = true. */
  allowedDuringProbation?: boolean;
}

export interface LeaveType {
  id: string;
  code: string;
  name: string;
  classification: LeaveTypeClassification;
  entitlementBasis: EntitlementBasis;
  active: boolean;
  /** PAID / UNPAID for the two built-in types: can be renamed, never deleted, deactivated or reclassified. */
  systemKey?: 'PAID' | 'UNPAID' | null;
  // Filled only by the Leave Configuration listing (leaveConfigApi.listTypes).
  occurrenceWindowMonths?: number | null;
  /** LV-01: the leave plans that include this type (quotas and rules live there); empty = nobody can use it. */
  planNames?: string[];
  /** Records still using the type: above zero means deactivate, not delete. */
  referenceCount?: number;
  /** LV-02, listMyTypes only: the caller's plan rules for this type (null = no limits). */
  rules?: LeaveRuleSummary | null;
  /** LV-06, listMyTypes only: held back today by tenure or probation — the first day it can be taken (null = unknown). */
  availableFrom?: string | null;
  /** LV-06: why it is held back. */
  availabilityNote?: string | null;
  /** listMyTypes only: the caller's joining date (yyyy-mm-dd); leave can't start before it (null = not on file). */
  joiningDate?: string | null;
  /** LV-14: for the built-in Optional Holiday type, the employee's optional holidays and allowance. */
  optionalHolidays?: OptionalHolidayOptions | null;
}

/** LV-02: QUOTA = the plan's days; UNLIMITED = paid, nothing deducted; EARNED_ONLY = only what HR credits. */
export type EntitlementMode = 'QUOTA' | 'UNLIMITED' | 'EARNED_ONLY';

/** LV-02: a type's rules as the apply form shows them. Null numbers = no limit. */
export interface LeaveRuleSummary {
  entitlementMode: EntitlementMode;
  minDaysPerRequest: number | null;
  maxDaysPerRequest: number | null;
  maxRequestsPerMonth: number | null;
  maxRequestsPerYear: number | null;
  maxConsecutiveDays: number | null;
  noticeDays: number | null;
  noticeAppliesOverDays: number | null;
  allowHalfDay: boolean;
  allowHourly: boolean;
  minHours: number | null;
  attachmentRequiredOverDays: number | null;
  /** Lower-case extensions, e.g. ["pdf", "jpg"]; empty = any file. */
  attachmentAllowedTypes: string[];
  attachmentMaxMb: number | null;
  /** Leave types that can't be taken directly before or after this one. */
  notNextTo: string[];
  hoursPerDay: number;
  /** LV-07: weekly offs / holidays between leave days count as leave. */
  sandwichEnabled: boolean;
  sandwichAppliesTo: SandwichAppliesTo;
  sandwichMinDays: number | null;
  sandwichAcrossRequests: boolean;
  /** LV-09: leave may start up to this many days back (0 = not before today). */
  backdateWindowDays: number;
  /** LV-15: the balance may go this far below zero beyond the year's entitlement (plan editor summary only). */
  negativeBalanceLimitDays?: number | null;
}

export type SandwichAppliesTo = 'HOLIDAYS' | 'WEEK_OFFS' | 'BOTH';

/** LV-07: what an unsaved request would take (POST /requests/preview). Only `problem` is set when the dates can't be counted. */
export interface LeavePreview {
  totalDays: number | null;
  workingDays: number | null;
  sandwichedDays: number | null;
  /** "4 days: 2 working + 2 sandwiched" */
  summary: string | null;
  daysByYear: Record<string, number>;
  days: { date: string; kind: 'WORKING' | 'SANDWICHED' | 'WEEKLY_OFF' | 'HOLIDAY'; days: number; note: string | null }[];
  /** The first reason it would be refused (dates, a plan rule, the balance), else null. */
  problem: string | null;
  /**
   * Set when only the balance is short (a new request of a regular paid type, at least half a day left): how it would
   * be raised as two separate requests instead (POST /requests/split).
   */
  split?: LeaveSplitProposal | null;
}

/** One of the two requests a split raises: its dates and halves (as on the form), and its day count. */
export interface LeaveSplitPart {
  startDate: string;
  endDate: string;
  halfDay: boolean;
  halfDaySession: 'FIRST_HALF' | 'SECOND_HALF' | null;
  startSession: 'FIRST_HALF' | 'SECOND_HALF' | null;
  endSession: 'FIRST_HALF' | 'SECOND_HALF' | null;
  /** The first part's count; null on the second (it depends on the type chosen, see the options). */
  days: number | null;
  /** Why the first part would be refused on its own (a plan rule), else null. */
  problem: string | null;
}

/** A leave type the second request can be: its day count there, and why it can't take the days, else null. */
export interface LeaveSplitOption {
  leaveTypeCode: string;
  leaveTypeName: string;
  classification: LeaveTypeClassification;
  days: number | null;
  problem: string | null;
}

/** Not enough balance: the first request (the type applied for) takes what the balance covers, the second the rest. */
export interface LeaveSplitProposal {
  leaveTypeCode: string;
  leaveTypeName: string;
  first: LeaveSplitPart;
  second: LeaveSplitPart;
  /** Unpaid Leave first, then the other types the employee may apply for. */
  options: LeaveSplitOption[];
}

export interface CreateLeaveTypePayload {
  code: string;
  name: string;
  classification: LeaveTypeClassification;
  entitlementBasis?: 'ANNUAL' | 'PER_OCCURRENCE';
  occurrenceWindowMonths?: number;
}

export interface UpdateLeaveTypePayload {
  name?: string;
  /** Only while nothing uses the type yet. */
  classification?: LeaveTypeClassification;
  entitlementBasis?: 'ANNUAL' | 'PER_OCCURRENCE';
  occurrenceWindowMonths?: number;
}

export interface LeaveBalance {
  /** Set by listTeamBalances and the admin view — null for the caller's own balances. */
  employeeUserId?: string | null;
  /** Admin view: the row a manual adjustment targets (regular paid types only). */
  balanceId?: string | null;
  leaveTypeId?: string;
  leaveTypeCode: string;
  leaveTypeName: string;
  /** False for a deactivated type (listed in the admin view only). */
  leaveTypeActive?: boolean;
  classification?: LeaveTypeClassification;
  entitlementBasis?: EntitlementBasis;
  /** Unpaid leave: no limit — the numeric fields below are null. */
  unlimited?: boolean;
  year: number;
  /** "2026", or "FY 2026-27" when the leave year doesn't start in January (YE-06). */
  yearLabel?: string;
  /** The leave year hasn't started: figures are what is expected (annualQuotaDays), nothing is credited yet. */
  expected?: boolean;
  totalDays: number | null;
  usedDays: number | null;
  pendingDays?: number | null;
  remainingDays: number | null;
  carriedForwardDays?: number | null;
  carriedForwardUsedDays?: number | null;
  carriedForwardExpiredDays?: number | null;
  carriedForwardRemainingDays?: number | null;
  carriedForwardExpiresOn?: string | null;
  occurrenceStartDate?: string | null;
  occurrenceWindowEndDate?: string | null;
  // Crediting (regular paid types). totalDays = credited so far; remainingDays can go negative.
  creditFrequency?: CreditFrequency | null;
  /** This year's full quota for this employee: credited + still to come. */
  annualQuotaDays?: number | null;
  upcomingCreditDays?: number | null;
  /** What a new request may use: what is left plus credits still to come this year, up to negativeLimitDays of them. */
  availableToApplyDays?: number | null;
  /** The plan's "below zero up to" days: how much of the credits still to come may be taken in advance. */
  negativeLimitDays?: number | null;
  nextCreditDate?: string | null;
  nextCreditDays?: number | null;
}

export interface LeaveRequestRecord {
  id: string;
  employeeUserId: string;
  employeeName: string;
  /** Null for a User with no Employee row (auth-only account) — same fallback as employeeName's
   * own "Unknown", just displayed as absent rather than a placeholder string. */
  employeeCode: string | null;
  leaveTypeCode: string;
  leaveTypeName: string;
  /** The type before every type was merged into Paid / Unpaid (e.g. "Sick Leave"); null otherwise. */
  originalLeaveTypeName?: string | null;
  leaveTypeClassification: LeaveTypeClassification;
  startDate: string;
  endDate: string;
  halfDay: boolean;
  halfDaySession: 'FIRST_HALF' | 'SECOND_HALF' | null;
  /** A multi-day request that starts in the afternoon: SECOND_HALF (its first date is half a day); null = full. */
  startSession?: 'SECOND_HALF' | null;
  /** A multi-day request that ends at midday: FIRST_HALF (its last date is half a day); null = full. */
  endSession?: 'FIRST_HALF' | null;
  totalDays: number;
  /** V354: days taken in advance (not covered by credited days when applied / approved); 0 or null = none. */
  advanceDays?: number | null;
  /** LV-07: weekly offs / holidays included in totalDays by the sandwich rule. */
  sandwichedDays?: number | null;
  durationType?: 'FULL_DAY' | 'HALF_DAY' | 'HOURLY' | 'QUARTER_DAY';
  /** LV-02 / LV-13: hours of an hourly or quarter-day request (totalDays is the day equivalent). */
  hours?: number | null;
  /** LV-02: the attached file's name (download with leaveApi.downloadAttachment); null = none. */
  attachmentName?: string | null;
  /** Leave year -> days, only for a request spanning two leave years (each part uses its own year's balance). */
  daysByYear?: Record<string, number> | null;
  /** PENALIZED = read-only row synthesized from an attendance penalty's leave deduction (own requests only). */
  /** LV-08: WITHDRAWN = withdrawn while pending; CANCELLED = every day of the approved leave cancelled. */
  status: 'PENDING' | 'APPROVED' | 'REJECTED' | 'PENALIZED' | 'WITHDRAWN' | 'CANCELLED';
  /** LV-08: what to show — status, or CANCEL_REQUESTED while a cancellation waits for the manager (the leave stays approved). */
  displayStatus?: LeaveDisplayStatus | null;
  /** LV-08: this leave's cancellations, oldest first (absent on team / organization lists). */
  cancellations?: LeaveCancellation[] | null;
  /** LV-09: applied for after it started. */
  backdated?: boolean;
  /** LV-09: a pending request in a payroll cycle already processed — only HR can approve it. */
  payrollLockNote?: string | null;
  /** LV-12: the levels of a multi-level request (Workflow Studio leave rule); empty for a single-level one. */
  approvalSteps?: LeaveApprovalStep[] | null;
  /** LV-12: in an approver's queue — whose approval the viewer gives as their delegate. */
  approvingForName?: string | null;
  /** LV-14: the optional holiday an Optional Holiday request is for. */
  holidayName?: string | null;
  employeeReason: string;
  decisionReason: string | null;
  decidedByName: string | null;
  decidedAt: string | null;
  createdAt: string;
  /** When the employee last changed the request while it was pending; null = never edited. */
  editedAt?: string | null;
}

export type LeaveDisplayStatus = LeaveRequestRecord['status'] | 'CANCEL_REQUESTED';

/** LV-08: one cancellation of an approved leave (all of it, or days at its start or end). */
export interface LeaveCancellation {
  id: string;
  leaveRequestId: string;
  cancelFrom: string;
  cancelTo: string;
  days: number;
  status: 'PENDING' | 'APPROVED' | 'REJECTED' | 'WITHDRAWN';
  autoApproved: boolean;
  byHr: boolean;
  reason: string;
  requestedByName: string;
  requestedAt: string;
  decidedByName: string | null;
  decidedAt: string | null;
  decisionReason: string | null;
  /** The dates were in a payroll run past draft: ARREARS (paid back next run), REVIEW (regenerate the run), NO_PAY_CHANGE. */
  payrollFlag: 'ARREARS' | 'REVIEW' | 'NO_PAY_CHANGE' | null;
  payrollNote: string | null;
}

/** LV-08: cancel an approved leave; from/to omitted = every day. */
export interface CancelLeavePayload {
  from?: string | null;
  to?: string | null;
  reason: string;
}

/** LV-11: one movement of a yearly paid-leave balance. `days` is signed; `balanceAfter` is the running total. */
export type LedgerEntryType = 'OPENING' | 'ACCRUAL' | 'AVAILED' | 'CANCELLED' | 'PENALTY' | 'CARRY_FORWARD' | 'LAPSE'
  | 'ENCASHMENT' | 'ADJUSTMENT' | 'DEBT_SETTLED';

export interface LedgerEntry {
  id: string;
  date: string;
  type: LedgerEntryType;
  bucket: 'CURRENT' | 'CARRIED_FORWARD';
  days: number;
  balanceAfter: number;
  note: string | null;
  byName: string;
  recordedAt: string;
}

/** One leave type's ledger for a year; `reconciled` = the entries add up to the balance. */
export interface TypeLedger {
  leaveTypeId: string;
  leaveTypeName: string;
  balanceId: string | null;
  entries: LedgerEntry[];
  ledgerTotal: number;
  balanceTotal: number;
  reconciled: boolean;
}

export interface LedgerView {
  employeeUserId: string;
  employeeName: string | null;
  employeeCode: string | null;
  year: number;
  types: TypeLedger[];
}

export interface SubmitLeaveRequestPayload {
  leaveTypeCode: string;
  startDate: string;
  endDate: string;
  halfDay: boolean;
  halfDaySession?: 'FIRST_HALF' | 'SECOND_HALF';
  /**
   * A multi-day request's first date: SECOND_HALF = from the afternoon (half a day); FIRST_HALF / omitted = full day.
   * Not with halfDay / hours / quarterDay.
   */
  startSession?: 'FIRST_HALF' | 'SECOND_HALF';
  /** A multi-day request's last date: FIRST_HALF = until midday (half a day); SECOND_HALF / omitted = full day. */
  endSession?: 'FIRST_HALF' | 'SECOND_HALF';
  /** LV-02: hours on a single day (hourly leave); omit for a full or half day. */
  hours?: number | null;
  /** LV-13: a quarter of a day on a single date (offered where the type allows hourly leave). */
  quarterDay?: boolean;
  reason: string;
}

/** JSON alone, or multipart ("request" JSON part + "attachment" file) when there is a file. */
function requestInit(method: string, payload: SubmitLeaveRequestPayload & { splitLeaveTypeCode?: string }, token: string, file?: File | null): RequestInit {
  if (!file) return { method, headers: authHeaders(token), body: JSON.stringify(payload) };
  const form = new FormData();
  form.append('request', new Blob([JSON.stringify(payload)], { type: 'application/json' }));
  form.append('attachment', file);
  return { method, headers: { Authorization: `Bearer ${token}` }, body: form };
}

/** YE-06: one leave year — its id (start year), label ("2026" or "FY 2026-27") and dates. */
export interface LeaveYearInfo {
  year: number;
  label: string;
  start: string;
  end: string;
  /** 12, or 1–23 for a leave year a leave-year change stretched or shrank. */
  months: number;
}

/** From leave year `fromYear` on, leave years start in `startMonth` (a leave-year change). */
export interface LeaveYearChangeRule {
  fromYear: number;
  startMonth: number;
}

/**
 * YE-06: the organisation's leave year: start month, the current one, the years whose balances can be viewed now, and
 * the rules the leave years follow (`baseMonth` before the first change, then each change) for the leaveDays helpers.
 */
export interface LeaveYearView {
  startMonth: number;
  startMonthName: string;
  current: LeaveYearInfo;
  viewable: LeaveYearInfo[];
  baseMonth?: number;
  changes?: LeaveYearChangeRule[];
}

/** YE-06: the settings card — plus whether the start month can be saved directly and why not, and the next leave year. */
export interface LeaveYearSettings {
  startMonth: number;
  startMonthName: string;
  current: LeaveYearInfo;
  locked: boolean;
  lockReason: string | null;
  next?: LeaveYearInfo;
}

/** One way to make leave years start in a new month: which leave year is stretched or shrunk, and to when. */
export interface LeaveYearChangeOption {
  firstNewYearStart: string;
  firstNewYearLabel: string;
  firstNewYearEnd: string;
  reshapedYear: number;
  reshapedLabelBefore: string;
  reshapedLabelAfter: string;
  reshapedStart: string;
  oldEnd: string;
  newEnd: string;
  monthsBefore: number;
  monthsAfter: number;
  currentYear: boolean;
}

export interface LeaveYearChangeOptions {
  startMonth: number;
  startMonthName: string;
  currentStartMonth: number;
  /** No balance or change exists yet: save the month directly instead. */
  direct: boolean;
  blockedReason: string | null;
  options: LeaveYearChangeOption[];
}

export interface LeaveYearDays {
  year: number;
  label: string;
  days: number;
}

export interface LeaveYearMovedLeave {
  requestId: string;
  employeeUserId: string;
  employeeName: string | null;
  employeeCode: string | null;
  leaveTypeName: string;
  startDate: string;
  endDate: string;
  before: LeaveYearDays[];
  after: LeaveYearDays[];
}

export interface LeaveYearCreditChange {
  employeeUserId: string;
  employeeName: string | null;
  employeeCode: string | null;
  leaveTypeName: string;
  entitlementBefore: number;
  entitlementAfter: number;
  creditedNow: number;
  creditedAfter: number;
}

export interface LeaveYearTypeSummary {
  leaveTypeName: string;
  employees: number;
  entitlementChange: number;
  creditsTakenBack: number;
}

export interface LeaveYearDebt {
  employeeUserId: string;
  employeeName: string | null;
  employeeCode: string | null;
  leaveTypeName: string;
  yearLabel: string;
  before: number;
  after: number;
  upcoming: number;
  debt: number;
}

export interface LeaveYearOptionalHolidayWarning {
  employeeUserId: string;
  employeeName: string | null;
  employeeCode: string | null;
  yearLabel: string;
  picks: number;
  allowance: number;
}

/** What a leave-year change would do; nothing is written. */
export interface LeaveYearChangePreview {
  startMonth: number;
  startMonthName: string;
  option: LeaveYearChangeOption;
  approvedMoves: LeaveYearMovedLeave[];
  pendingMoves: LeaveYearMovedLeave[];
  credits: LeaveYearTypeSummary[];
  creditChanges: LeaveYearCreditChange[];
  leaveDebts: LeaveYearDebt[];
  optionalHolidays: LeaveYearOptionalHolidayWarning[];
  employeesNotified: number;
}

/** A leave-year change in the history (newest first). */
export interface LeaveYearChangeView {
  id: string;
  fromYear: number;
  startMonth: number;
  startMonthName: string;
  previousStartMonth: number;
  previousStartMonthName: string;
  reshapedYear: number;
  oldEnd: string;
  newEnd: string;
  status: 'APPLIED' | 'UNDONE';
  reason: string | null;
  createdByName: string | null;
  createdAt: string;
  undoneAt: string | null;
  canUndo: boolean;
  summary: Record<string, unknown>;
}

export const leaveApi = {
  /** YE-06: the leave year (any signed-in user). */
  leaveYear: (token: string) =>
    fetch(`${BASE}/leave-year`, { headers: authHeaders(token) }).then(handle<LeaveYearView>),

  /** Active leave types only (all of them, for admin pickers). */
  listTypes: (token: string) =>
    fetch(`${BASE}/types`, { headers: authHeaders(token) }).then(handle<LeaveType[]>),

  /** The active types the caller may apply for (their "applies to" rules) — the request form. */
  listMyTypes: (token: string) =>
    fetch(`${BASE}/types/mine`, { headers: authHeaders(token) }).then(handle<LeaveType[]>),

  /** The caller's balances for the current leave year, or `year` = the next one (a read-only "expected" view). */
  listBalances: (token: string, year?: number) =>
    fetch(`${BASE}/balances${year != null ? `?year=${year}` : ''}`, { headers: authHeaders(token) }).then(handle<LeaveBalance[]>),

  /** Balances for the caller's direct reports (each row tagged with employeeUserId), current or next leave year. */
  listTeamBalances: (token: string, year?: number) =>
    fetch(`${BASE}/balances/team${year != null ? `?year=${year}` : ''}`, { headers: authHeaders(token) }).then(handle<LeaveBalance[]>),

  submit: (payload: SubmitLeaveRequestPayload, token: string, file?: File | null) =>
    fetch(`${BASE}/requests`, requestInit('POST', payload, token, file)).then(handle<LeaveRequestRecord>),

  /**
   * Not enough balance: raise the request as two separate requests, the second as `splitLeaveTypeCode` (the server
   * works out the cut again). Both or neither are saved; a file goes on both.
   */
  submitSplit: (payload: SubmitLeaveRequestPayload, splitLeaveTypeCode: string, token: string, file?: File | null) =>
    fetch(`${BASE}/requests/split`, requestInit('POST', { ...payload, splitLeaveTypeCode }, token, file))
      .then(handle<LeaveRequestRecord[]>),

  /** Edit a still-pending request — own requests only, PENDING status only (server-enforced). A file replaces the attachment. */
  update: (id: string, payload: SubmitLeaveRequestPayload, token: string, file?: File | null) =>
    fetch(`${BASE}/requests/${id}`, requestInit('PATCH', payload, token, file)).then(handle<LeaveRequestRecord>),

  /** LV-07: the day count and first problem of an unsaved request; `editingId` = the own pending request being edited. */
  preview: (payload: Omit<SubmitLeaveRequestPayload, 'reason'> & { reason?: string }, token: string, editingId?: string) =>
    fetch(`${BASE}/requests/preview${editingId ? `?editing=${editingId}` : ''}`, {
      method: 'POST', headers: authHeaders(token), body: JSON.stringify(payload),
    }).then(handle<LeavePreview>),

  /** LV-02: the request's attachment as a file download (the requester, or whoever may decide it). */
  downloadAttachment: async (id: string, fileName: string, token: string) => {
    const res = await fetch(`${BASE}/requests/${id}/attachment`, { headers: { Authorization: `Bearer ${token}` } });
    if (!res.ok) await handle(res);
    const url = URL.createObjectURL(await res.blob());
    const a = document.createElement('a');
    a.href = url;
    a.download = fileName;
    a.click();
    URL.revokeObjectURL(url);
  },

  listMine: (token: string) =>
    fetch(`${BASE}/requests/mine`, { headers: authHeaders(token) }).then(handle<LeaveRequestRecord[]>),

  /** LV-12: the caller's current and upcoming delegations (given and received), and who they may delegate to. */
  myDelegations: (token: string) =>
    fetch(`${BASE}/delegations`, { headers: authHeaders(token) }).then(handle<MyLeaveDelegations>),

  /** LV-12: hand the caller's leave approvals to someone from startDate to endDate (inclusive). */
  delegate: (payload: { delegateUserId: string; startDate: string; endDate: string; reason?: string }, token: string) =>
    fetch(`${BASE}/delegations`, { method: 'POST', headers: authHeaders(token), body: JSON.stringify(payload) })
      .then(handle<LeaveDelegation>),

  /** LV-12: end a delegation the caller gave, at once. */
  revokeDelegation: (id: string, token: string) =>
    fetch(`${BASE}/delegations/${id}/revoke`, { method: 'POST', headers: authHeaders(token) }).then(res => {
      if (!res.ok) return handle<void>(res);
      return undefined;
    }),

  /** LV-11: the caller's own leave ledger for a year (default: current). */
  myLedger: (token: string, year?: number) =>
    fetch(`${BASE}/ledger${year != null ? `?year=${year}` : ''}`, { headers: authHeaders(token) }).then(handle<LedgerView>),

  /** LV-08: withdraw the caller's own pending request. */
  withdraw: (id: string, token: string) =>
    fetch(`${BASE}/requests/${id}/withdraw`, { method: 'POST', headers: authHeaders(token) }).then(handle<LeaveRequestRecord>),

  /** LV-08: cancel approved leave — own leave starting after today, or any approved leave as HR (applied at once). */
  cancel: (id: string, payload: CancelLeavePayload, token: string) =>
    fetch(`${BASE}/requests/${id}/cancel`, { method: 'POST', headers: authHeaders(token), body: JSON.stringify(payload) })
      .then(handle<LeaveRequestRecord>),

  /** LV-08: take back the caller's own pending cancellation request (the leave stays). */
  withdrawCancellation: (cancellationId: string, token: string) =>
    fetch(`${BASE}/cancellations/${cancellationId}/withdraw`, { method: 'POST', headers: authHeaders(token) })
      .then(handle<LeaveRequestRecord>),

  approveCancellation: (cancellationId: string, token: string, reason?: string) =>
    fetch(`${BASE}/cancellations/${cancellationId}/approve`, {
      method: 'POST', headers: authHeaders(token), body: JSON.stringify({ reason: reason ?? null }),
    }).then(handle<LeaveRequestRecord>),

  rejectCancellation: (cancellationId: string, reason: string, token: string) =>
    fetch(`${BASE}/cancellations/${cancellationId}/reject`, {
      method: 'POST', headers: authHeaders(token), body: JSON.stringify({ reason }),
    }).then(handle<LeaveRequestRecord>),

  listApprovals: (token: string) =>
    fetch(`${BASE}/approvals`, { headers: authHeaders(token) }).then(handle<LeaveRequestRecord[]>),

  /** Approved leave for the manager's direct reports overlapping [from, to]. */
  team: (from: string, to: string, token: string) =>
    fetch(`${BASE}/team?from=${from}&to=${to}`, { headers: authHeaders(token) }).then(handle<LeaveRequestRecord[]>),

  /** Approved leave org-wide overlapping [from, to] — HR/Super Admin's On Leave KPI. */
  organization: (from: string, to: string, token: string) =>
    fetch(`${BASE}/organization?from=${from}&to=${to}`, { headers: authHeaders(token) }).then(handle<LeaveRequestRecord[]>),

  /** Approved leave for the caller's current peers overlapping [from, to] — Peers view (ONEHR-73). */
  peers: (from: string, to: string, token: string) =>
    fetch(`${BASE}/peers?from=${from}&to=${to}`, { headers: authHeaders(token) }).then(handle<LeaveRequestRecord[]>),

  approve: (id: string, token: string) =>
    fetch(`${BASE}/requests/${id}/approve`, { method: 'POST', headers: authHeaders(token) }).then(handle<LeaveRequestRecord>),

  reject: (id: string, reason: string, token: string) =>
    fetch(`${BASE}/requests/${id}/reject`, { method: 'POST', headers: authHeaders(token), body: JSON.stringify({ reason }) }).then(handle<LeaveRequestRecord>),
};

// ── Leave Configuration (Organization Masters > Leave) — every call needs leave_configuration ──

const CONFIG = `${API_ORIGIN}/api/leave-config`;

// ── LV-01 Leave Plans ──

export interface LeavePlanSummary {
  id: string;
  name: string;
  description: string | null;
  leaveYearStartMonth: number;
  status: 'ACTIVE' | 'INACTIVE';
  orgDefault: boolean;
  currentVersion: number | null;
  currentVersionFrom: string | null;
  leaveTypeCount: number;
  /** Employees on the plan today (allocation, rule or default). */
  employeeCount: number;
  updatedAt: string;
  /** LV-04: how a part-year entitlement is prorated. */
  proration: PlanProration;
  /** LV-08: employees' cancellations of future approved leave are approved at once instead of going to the manager. */
  cancellationAutoApprove: boolean;
}

/**
 * LV-04: MONTHS (whole months; with a cut-off day, joining after it skips the joining month and leaving before it
 * skips the exit month) or CALENDAR_DAYS (the days served in those months); then rounded to a half day.
 */
export interface PlanProration {
  method: 'MONTHS' | 'CALENDAR_DAYS';
  cutoffDay: number | null;
  rounding: 'NEAREST_HALF' | 'DOWN_HALF' | 'UP_HALF' | 'NONE';
}

/** LV-04: a leaver's regular paid leave for the leave year of their last working day. */
export interface ExitSettlement {
  employeeUserId: string;
  employeeName: string;
  employeeCode: string | null;
  lastWorkingDay: string;
  leaveTypeId: string;
  leaveTypeName: string;
  year: number;
  entitledDays: number;
  carriedForwardDays: number;
  usedDays: number;
  encashableDays: number;
  /** Leave taken beyond the entitlement, to recover in the final settlement. */
  recoveryDays: number;
  computedAt: string;
}

export interface LeavePlanVersionSummary {
  id: string;
  version: number;
  effectiveFrom: string;
  effectiveTo: string | null;
  status: 'PAST' | 'CURRENT' | 'SCHEDULED';
  createdByName: string;
  createdAt: string;
}

export interface LeavePlanDetail {
  plan: LeavePlanSummary;
  versions: LeavePlanVersionSummary[];
}

/** One leave type inside a plan version. */
export interface PlanTypeRule {
  leaveTypeId: string;
  leaveTypeCode: string;
  leaveTypeName: string;
  classification: LeaveTypeClassification;
  entitlementBasis: EntitlementBasis;
  leaveTypeActive: boolean;
  days: number | null;
  creditFrequency: CreditFrequency | null;
  carryForwardEnabled: boolean;
  carryForwardMaxDays: number | null;
  carryForwardExpiryMonths: number | null;
  carryForwardPriority: CarryForwardPriority;
  eligibility: EligibilityConfig;
  limits: PlanRuleLimits;
  /** Regular paid (annual) types only; null for others. */
  accrual?: PlanAccrualSettings | null;
  yearEnd?: PlanYearEndSettings | null;
}

/** LV-02: how a type may be requested under a plan. Null numbers = no limit. */
export interface PlanRuleLimits {
  entitlementMode: EntitlementMode;
  minDaysPerRequest: number | null;
  maxDaysPerRequest: number | null;
  maxRequestsPerMonth: number | null;
  maxRequestsPerYear: number | null;
  maxConsecutiveDays: number | null;
  noticeDays: number | null;
  noticeAppliesOverDays: number | null;
  allowHalfDay: boolean;
  allowHourly: boolean;
  minHours: number | null;
  attachmentRequiredOverDays: number | null;
  /** Comma-separated extensions, e.g. "pdf,jpg"; blank = any. */
  attachmentAllowedTypes: string | null;
  attachmentMaxMb: number | null;
  /** Leave type ids that can't be taken directly before or after this type. */
  notNextToTypeIds: string[];
  /** LV-07 sandwich rule. */
  sandwichEnabled: boolean;
  sandwichAppliesTo: SandwichAppliesTo;
  sandwichMinDays: number | null;
  sandwichAcrossRequests: boolean;
  /** LV-09: leave may start up to this many days before it is applied for; null = not back-dated. */
  backdateWindowDays: number | null;
  /** LV-15: the balance may go this far below zero once the year's whole entitlement is used; 0 / null = not at all. */
  negativeBalanceLimitDays?: number | null;
}

/**
 * Saving a plan's rules: UPDATE the version viewed (`baseVersionId`) in place, or CREATE a new version from
 * `effectiveFrom`. Either way, what changed since `baseVersionId` is carried into later versions that still had its values.
 */
export interface SavePlanVersionPayload {
  mode: 'UPDATE' | 'CREATE';
  baseVersionId: string;
  effectiveFrom: string | null;
  rules: PlanTypeRulePayload[];
  recreditCredited: boolean;
}

/** One changed setting of one leave type. */
export interface PlanRuleChange {
  leaveTypeName: string;
  setting: string;
  before: string;
  after: string;
}

/** What a save does to a later version: settings that get the change, and ones that keep the version's own value. */
export interface PlanLaterVersionChange {
  version: number;
  effectiveFrom: string;
  effectiveTo: string | null;
  applied: string[];
  kept: string[];
  /** Why nothing could be carried into it, else null. */
  problem: string | null;
}

/** What saving would do, before it is saved (POST /plans/{id}/versions/preview). */
export interface PlanVersionImpact {
  action: 'UPDATE' | 'CREATE';
  /** The version updated; null for a new version. */
  version: number | null;
  effectiveFrom: string;
  effectiveTo: string | null;
  nothingChanged: boolean;
  changes: PlanRuleChange[];
  laterVersions: PlanLaterVersionChange[];
  /** Employees on the plan in those dates. */
  employees: number;
  /** Their requests of a changed type starting in those dates — never recalculated. */
  pendingLeave: number;
  approvedLeave: number;
  /** The dates start today or earlier: months already credited may differ (re-credit). */
  affectsPast: boolean;
}

export interface LeavePlanVersionDetail {
  planId: string;
  planName: string;
  version: LeavePlanVersionSummary;
  rules: PlanTypeRule[];
}

/** What the plan editor sends for one leave type. */
export interface PlanTypeRulePayload {
  leaveTypeId: string;
  days?: number | null;
  creditFrequency?: CreditFrequency | null;
  carryForwardEnabled: boolean;
  carryForwardMaxDays?: number | null;
  carryForwardExpiryMonths?: number | null;
  carryForwardPriority?: CarryForwardPriority;
  eligibility?: EligibilityConfig;
  limits?: PlanRuleLimits;
  accrual?: PlanAccrualSettings | null;
  yearEnd?: PlanYearEndSettings | null;
}

export type PlanSource = 'ALLOCATION' | 'RULE' | 'DEFAULT';

export interface PlanAllocation {
  id: string;
  employeeUserId: string;
  planId: string;
  planName: string;
  effectiveFrom: string;
  effectiveTo: string | null;
  status: 'CURRENT' | 'FUTURE' | 'HISTORICAL';
  createdAt: string;
}

/**
 * One leave type and leave year in the assignment preview. RECREDIT: months already credited are re-credited when
 * the plan is assigned (credited/left = credited minus used, carried-forward days not included). NEXT_RUN: credits
 * not given yet that the next crediting run adds (current plan vs new plan).
 */
export interface BalanceChangeLine {
  kind: 'RECREDIT' | 'NEXT_RUN';
  leaveTypeId: string;
  leaveTypeName: string;
  yearLabel: string;
  creditedBefore: number | null;
  creditedAfter: number | null;
  leftBefore: number | null;
  leftAfter: number | null;
  months: { month: string; before: number; after: number }[];
  nextRunBefore: number | null;
  nextRunAfter: number | null;
}

/** What assigning a plan would do to balances (nothing saved). A month goes by the plan in effect on its 1st. */
export interface AllocationPreview {
  planName: string;
  effectiveFrom: string;
  pastDate: boolean;
  /** First month credited under the new plan, e.g. "Jul 2026". */
  firstMonth: string;
  /** The month "From" falls in when it isn't the 1st: it stays on the current plan. */
  keptMonth: string | null;
  /** "Until" is before today: the assignment is history once saved and can't be edited or removed. */
  endsInPast: boolean;
  previewLimit: number;
  employeesPreviewed: number;
  employeesSkipped: number;
  employeesNotPreviewed: number;
  employees: { employeeUserId: string; fullName: string | null; employeeCode: string | null; lines: BalanceChangeLine[] }[];
}

export interface EmployeePlanRow {
  employeeUserId: string;
  employeeCode: string | null;
  fullName: string;
  active: boolean;
  departmentId: string | null;
  departmentName: string | null;
  locationId: string | null;
  locationName: string | null;
  planId: string | null;
  planName: string | null;
  source: PlanSource | null;
  ruleName: string | null;
  currentAllocation: PlanAllocation | null;
  upcomingAllocation: PlanAllocation | null;
}

export interface BulkResult {
  succeededIds: string[];
  failed: { employeeUserId: string; reason: string }[];
}

export interface CarryForwardTransfer {
  id: string;
  employeeUserId: string;
  employeeName: string;
  employeeCode: string | null;
  leaveTypeCode: string;
  leaveTypeName: string;
  fromYear: number;
  unusedDays: number;
  carriedDays: number;
  lapsedDays: number;
  expiresOn: string | null;
  processedAt: string;
  updatedAt: string;
  /** LV-05: days paid out at year-end. */
  encashedDays?: number | null;
}

/** LV-05: a year-end wizard run. */
export type YearEndRunStatus = 'PREVIEW' | 'CONFIRMED' | 'ROLLED_BACK';

export interface YearEndRunSummary {
  id: string;
  fromYear: number;
  status: YearEndRunStatus;
  createdByName: string | null;
  createdAt: string;
  confirmedByName: string | null;
  confirmedAt: string | null;
  /** Confirmed runs: the last moment a rollback is allowed. */
  rollbackUntil: string | null;
  rolledBackByName: string | null;
  rolledBackAt: string | null;
  lines: number;
  adjustedLines: number;
  closingDays: number;
  carryDays: number;
  encashDays: number;
  lapseDays: number;
  encashAmount: number;
}

export interface YearEndRunLine {
  id: string;
  employeeUserId: string;
  employeeName: string;
  employeeCode: string | null;
  leaveTypeId: string;
  leaveTypeName: string;
  closingDays: number;
  suggestedCarry: number;
  suggestedEncash: number;
  carryDays: number;
  encashDays: number;
  lapseDays: number;
  /** LV-15: a balance below zero at year end, carried into next year as days already used. */
  advanceDays?: number | null;
  expiresOn: string | null;
  encashBasis: 'BASIC' | 'BASIC_DA' | null;
  encashDivisor: number | null;
  monthlyBase: number | null;
  encashAmount: number | null;
  note: string | null;
  adjusted: boolean;
  /** Once confirmed: PENDING (waiting for payroll), ADDED (in a payroll draft) or CANCELLED. */
  encashmentStatus: 'PENDING' | 'ADDED' | 'CANCELLED' | null;
}

export interface YearEndRunDetail {
  run: YearEndRunSummary;
  lines: YearEndRunLine[];
  /** Balances closed before LV-05 by the nightly job, not part of the run. */
  alreadyClosed: number;
  /** Employees whose last working day is in the year: settled by their exit instead. */
  leaversSkipped: number;
}

export interface YearEndRunResult {
  fromYear: number;
  balancesChecked: number;
  transfersCreated: number;
  expiriesUpdated: number;
  failures: number;
  /** Codes of the employees that failed (retried on the next run). */
  failedEmployees?: string[];
}

export interface AccrualRunResult {
  year: number;
  employeesChecked: number;
  creditsAdded: number;
  failures: number;
  /** Codes of the employees that failed (retried on the next run). */
  failedEmployees?: string[];
  /** LV-03: months withheld (accrual paused for loss of pay / unpaid leave). */
  creditsPaused?: number;
}

/** LV-03 dry run: one credit a run would post. */
export interface AccrualPreviewLine {
  employeeUserId: string;
  employeeName: string | null;
  employeeCode: string | null;
  leaveTypeId: string;
  leaveTypeName: string;
  year: number;
  /** Months 1-12 credited together. */
  months: number[];
  days: number;
  creditDate: string;
  frequency: CreditFrequency;
  /** PAUSED: every credit in the period withheld; PARTLY_PAUSED: some of them (the reason names which). */
  status: 'CREDIT' | 'PAUSED' | 'PARTLY_PAUSED';
  reason: string | null;
  /** The months covered as a range: "Jan – Mar 2027" or "Dec 2026 – Feb 2027". */
  period?: string;
  /** First and last credit date of the period (creditDate is the last). */
  firstCreditDate?: string | null;
  /** The employee's balance of this type and leave year today, and once the period is credited. */
  balanceNow?: number | null;
  balanceAfter?: number | null;
}

export interface AccrualPreview {
  asOf: string;
  employees: number;
  /** Days that would be credited (paused credits excluded). */
  creditDays: number;
  paused: number;
  lines: AccrualPreviewLine[];
  /** From the first month still due to the month of asOf, e.g. "Dec 2026 – Feb 2027"; null when nothing is due. */
  period?: string | null;
}

/** YE-02: one employee x leave type row of the opening-balance template. */
export interface OpeningBalanceTemplateRow {
  employeeCode: string;
  employeeName: string;
  leaveType: string;
  usedDays: number;
  currentCredited: number;
  currentCarriedForward: number;
}

/** One uploaded row; the new values are the cells as typed (blank = unchanged). */
export interface OpeningBalanceUploadRow {
  rowNumber: number;
  employeeCode: string;
  leaveType: string;
  newCredited: string | null;
  newCarriedForward: string | null;
  reason: string | null;
}

export interface OpeningBalanceRowResult {
  rowNumber: number;
  employeeCode: string;
  employeeName: string | null;
  leaveType: string;
  currentCredited: number;
  newCredited: number;
  currentCarriedForward: number;
  newCarriedForward: number;
  changed: boolean;
  errors: string[];
  warnings: string[];
}

export interface OpeningBalanceValidation {
  year: number;
  rows: number;
  changes: number;
  errorRows: number;
  results: OpeningBalanceRowResult[];
}

/** YE-07: the last run of a nightly leave job — when, by whom (null = the scheduler) and its counts. */
export interface LeaveJobRun {
  job: string;
  ranAt: string;
  actorId: string | null;
  actorName: string | null;
  details: Record<string, unknown> & { failures?: number; failedEmployees?: string[] };
}

export interface AccrualCredit {
  year: number;
  month: number;
  days: number;
  /** ACCRUAL = a real credit; MIGRATION = a month covered by a balance from before crediting existed. */
  /** PAUSED (LV-03): the month's credit was withheld for loss of pay / unpaid leave; 0 days. */
  source: 'ACCRUAL' | 'MIGRATION' | 'PAUSED';
  creditedAt: string;
  /** "Nov 2026": the calendar month (`month` is the position in the leave year, YE-06). */
  label?: string;
}

/** LV-06: one employee an "applies to" rule covers today, with the facts the rule looks at. */
export interface EligibleEmployee {
  userId: string;
  name: string;
  employeeCode: string | null;
  gender: string | null;
  maritalStatus: string | null;
  grade: string | null;
  employmentType: string | null;
  departmentId: string | null;
  locationId: string | null;
  joiningDate: string | null;
  /** Hand-picked under "Always include". */
  alwaysIncluded: boolean;
}

export interface DirectoryEmployee {
  userId: string;
  name: string;
  employeeCode: string | null;
}

function send<T>(method: string, url: string, token: string, body?: unknown): Promise<T> {
  return fetch(url, { method, headers: authHeaders(token), body: body === undefined ? undefined : JSON.stringify(body) }).then(handle<T>);
}

export const leaveConfigApi = {
  listTypes: (token: string) => send<LeaveType[]>('GET', `${CONFIG}/types`, token),
  createType: (payload: CreateLeaveTypePayload, token: string) => send<LeaveType>('POST', `${CONFIG}/types`, token, payload),
  updateType: (id: string, payload: UpdateLeaveTypePayload, token: string) => send<LeaveType>('PATCH', `${CONFIG}/types/${id}`, token, payload),
  setActive: (id: string, active: boolean, token: string) => send<LeaveType>('PATCH', `${CONFIG}/types/${id}/active`, token, { active }),
  deleteType: (id: string, token: string) => send<void>('DELETE', `${CONFIG}/types/${id}`, token),

  previewEligibility: (config: EligibilityConfig, token: string) =>
    send<{ eligibleCount: number; totalCount: number }>('POST', `${CONFIG}/types/eligibility-preview`, token, config),

  /** LV-06: who those rules cover today, by name. */
  eligibleEmployees: (config: EligibilityConfig, token: string) =>
    send<EligibleEmployee[]>('POST', `${CONFIG}/types/eligibility-preview/employees`, token, config),

  runAccrual: (token: string) => send<AccrualRunResult>('POST', `${CONFIG}/accrual/run`, token),
  /** LV-03 dry run: what crediting on asOf (default today) would post; writes nothing. */
  previewAccrual: (token: string, asOf?: string) =>
    send<AccrualPreview>('GET', `${CONFIG}/accrual/preview${asOf ? `?asOf=${asOf}` : ''}`, token),
  /** Last run of the crediting ("accrual") and year-end ("yearEnd") jobs; a job that never ran is absent. */
  jobs: (token: string) => send<Partial<Record<'accrual' | 'yearEnd', LeaveJobRun>>>('GET', `${CONFIG}/jobs`, token),
  creditHistory: (balanceId: string, token: string) => send<AccrualCredit[]>('GET', `${CONFIG}/balances/${balanceId}/credits`, token),

  /** YE-06: the leave-year start month and whether it can be changed now. */
  leaveYear: (token: string) => send<LeaveYearSettings>('GET', `${CONFIG}/leave-year`, token),
  /** YE-06: 409 while balances exist for the current leave year. */
  updateLeaveYear: (startMonth: number, token: string) =>
    send<LeaveYearSettings>('PUT', `${CONFIG}/leave-year`, token, { startMonth }),
  /** Leave-year changes made after balances existed, newest first. */
  leaveYearChanges: (token: string) => send<LeaveYearChangeView[]>('GET', `${CONFIG}/leave-year/changes`, token),
  /** The ways to make leave years start in `startMonth` (which leave year is stretched or shrunk). */
  leaveYearChangeOptions: (startMonth: number, token: string) =>
    send<LeaveYearChangeOptions>('GET', `${CONFIG}/leave-year/change-options?startMonth=${startMonth}`, token),
  previewLeaveYearChange: (startMonth: number, firstNewYearStart: string, token: string) =>
    send<LeaveYearChangePreview>('POST', `${CONFIG}/leave-year/change/preview`, token, { startMonth, firstNewYearStart }),
  applyLeaveYearChange: (startMonth: number, firstNewYearStart: string, reason: string, token: string) =>
    send<LeaveYearChangeView>('POST', `${CONFIG}/leave-year/change`, token, { startMonth, firstNewYearStart, reason }),
  undoLeaveYearChange: (id: string, token: string) =>
    send<LeaveYearChangeView>('POST', `${CONFIG}/leave-year/changes/${id}/undo`, token),

  listTransfers: (fromYear: number, token: string) =>
    send<CarryForwardTransfer[]>('GET', `${CONFIG}/carry-forward/transfers?fromYear=${fromYear}`, token),
  runYearEnd: (fromYear: number, token: string) =>
    send<YearEndRunResult>('POST', `${CONFIG}/carry-forward/run?fromYear=${fromYear}`, token),
  // LV-05: the year-end wizard
  yearEndRuns: (fromYear: number, token: string) =>
    send<YearEndRunSummary[]>('GET', `${CONFIG}/year-end/runs?fromYear=${fromYear}`, token),
  yearEndRun: (runId: string, token: string) => send<YearEndRunDetail>('GET', `${CONFIG}/year-end/runs/${runId}`, token),
  previewYearEnd: (fromYear: number, token: string) =>
    send<YearEndRunDetail>('POST', `${CONFIG}/year-end/runs`, token, { fromYear }),
  adjustYearEndLine: (runId: string, lineId: string, carryDays: number, encashDays: number, token: string) =>
    send<YearEndRunLine>('PATCH', `${CONFIG}/year-end/runs/${runId}/lines/${lineId}`, token, { carryDays, encashDays }),
  confirmYearEnd: (runId: string, token: string) => send<YearEndRunDetail>('POST', `${CONFIG}/year-end/runs/${runId}/confirm`, token),
  rollbackYearEnd: (runId: string, token: string) => send<YearEndRunDetail>('POST', `${CONFIG}/year-end/runs/${runId}/rollback`, token),

  /** YE-02: opening-balance template rows (the browser builds the .xlsx), row-level validation and apply. */
  openingBalanceTemplate: (year: number, token: string) =>
    send<OpeningBalanceTemplateRow[]>('GET', `${CONFIG}/opening-balances?year=${year}`, token),
  validateOpeningBalances: (year: number, rows: OpeningBalanceUploadRow[], token: string) =>
    send<OpeningBalanceValidation>('POST', `${CONFIG}/opening-balances/validate?year=${year}`, token, rows),
  applyOpeningBalances: (year: number, rows: OpeningBalanceUploadRow[], token: string) =>
    send<{ year: number; changes: number }>('POST', `${CONFIG}/opening-balances/apply?year=${year}`, token, rows),

  employees: (token: string) => send<DirectoryEmployee[]>('GET', `${CONFIG}/employees`, token),
  employeeBalances: (userId: string, year: number, token: string) =>
    send<LeaveBalance[]>('GET', `${CONFIG}/employees/${userId}/balances?year=${year}`, token),
  /** LV-11: one employee's leave ledger for a year. */
  employeeLedger: (userId: string, year: number, token: string) =>
    send<LedgerView>('GET', `${CONFIG}/employees/${userId}/ledger?year=${year}`, token),
  /** LV-11: a manual credit (positive days) or debit (negative), with a reason — needs leave:ADJUST. */
  adjust: (payload: LedgerAdjustment, token: string) => send<LedgerView>('POST', `${CONFIG}/adjustments`, token, payload),
  validateAdjustments: (rows: LedgerUploadRow[], token: string) =>
    send<LedgerUploadValidation>('POST', `${CONFIG}/adjustments/upload/validate`, token, rows),
  applyAdjustments: (rows: LedgerUploadRow[], token: string) =>
    send<{ applied: number }>('POST', `${CONFIG}/adjustments/upload/apply`, token, rows),
  /** LV-11: balances whose ledger doesn't add up to them (empty = all reconcile). */
  reconciliation: (year: number, token: string) =>
    send<LedgerMismatch[]>('GET', `${CONFIG}/ledger/reconciliation?year=${year}`, token),
  /** LV-08: one employee's leave requests touching a leave year, with their cancellations (HR cancels past leave here). */
  employeeRequests: (userId: string, year: number, token: string) =>
    send<LeaveRequestRecord[]>('GET', `${CONFIG}/employees/${userId}/requests?year=${year}`, token),
  adjustBalance: (balanceId: string, payload: { entitlementDays: number; carriedForwardDays: number; reason: string }, token: string) =>
    send<LeaveBalance>('PATCH', `${CONFIG}/balances/${balanceId}`, token, payload),

  // ── LV-01 Leave Plans ──
  plans: (token: string) => send<LeavePlanSummary[]>('GET', `${CONFIG}/plans`, token),
  plan: (id: string, token: string) => send<LeavePlanDetail>('GET', `${CONFIG}/plans/${id}`, token),
  currentPlanVersion: (id: string, token: string) => send<LeavePlanVersionDetail>('GET', `${CONFIG}/plans/${id}/current-version`, token),
  planVersion: (versionId: string, token: string) => send<LeavePlanVersionDetail>('GET', `${CONFIG}/plan-versions/${versionId}`, token),
  createPlan: (payload: { name: string; description?: string; rules: PlanTypeRulePayload[]; proration?: PlanProration; cancellationAutoApprove?: boolean }, token: string) =>
    send<LeavePlanDetail>('POST', `${CONFIG}/plans`, token, payload),
  updatePlan: (id: string, payload: { name: string; description?: string; proration?: PlanProration; cancellationAutoApprove?: boolean }, token: string) =>
    send<LeavePlanDetail>('PATCH', `${CONFIG}/plans/${id}`, token, payload),
  /** LV-04: leavers with a last working day in [from, to] (default ±60 days). */
  exitSettlements: (token: string, from?: string, to?: string) =>
    send<ExitSettlement[]>('GET', `${CONFIG}/exit-settlements${from || to ? `?${new URLSearchParams({ ...(from ? { from } : {}), ...(to ? { to } : {}) })}` : ''}`, token),
  recomputeExitSettlement: (userId: string, token: string) =>
    send<ExitSettlement[]>('POST', `${CONFIG}/exit-settlements/${userId}/recompute`, token),
  savePlanVersion: (id: string, payload: SavePlanVersionPayload, token: string) =>
    send<LeavePlanDetail>('POST', `${CONFIG}/plans/${id}/versions`, token, payload),
  previewPlanVersion: (id: string, payload: SavePlanVersionPayload, token: string) =>
    send<PlanVersionImpact>('POST', `${CONFIG}/plans/${id}/versions/preview`, token, payload),
  /** Only a scheduled version; the version before it runs on in its place. */
  deletePlanVersion: (versionId: string, token: string) =>
    send<LeavePlanDetail>('DELETE', `${CONFIG}/plan-versions/${versionId}`, token),
  clonePlan: (id: string, name: string, token: string) => send<LeavePlanDetail>('POST', `${CONFIG}/plans/${id}/clone`, token, { name }),
  setPlanActive: (id: string, active: boolean, token: string) => send<LeavePlanDetail>('PATCH', `${CONFIG}/plans/${id}/active`, token, { active }),
  setDefaultPlan: (id: string, token: string) => send<LeavePlanDetail>('PATCH', `${CONFIG}/plans/${id}/default`, token),
  deletePlan: (id: string, token: string) => send<void>('DELETE', `${CONFIG}/plans/${id}`, token),

  planEmployees: (token: string) => send<EmployeePlanRow[]>('GET', `${CONFIG}/plan-allocations/employees`, token),
  planEmployee: (userId: string, token: string) =>
    send<{ row: EmployeePlanRow; history: PlanAllocation[] }>('GET', `${CONFIG}/plan-allocations/employees/${userId}`, token),
  allocatePlan: (payload: { employeeUserId: string; planId: string; effectiveFrom: string; effectiveTo?: string | null }, token: string) =>
    send<PlanAllocation>('POST', `${CONFIG}/plan-allocations`, token, payload),
  updatePlanAllocation: (id: string, payload: { planId: string; effectiveFrom: string; effectiveTo?: string | null }, token: string) =>
    send<PlanAllocation>('PUT', `${CONFIG}/plan-allocations/${id}`, token, payload),
  removePlanAllocation: (id: string, token: string) => send<void>('DELETE', `${CONFIG}/plan-allocations/${id}`, token),
  bulkAllocatePlan: (payload: { employeeUserIds: string[]; planId: string; effectiveFrom: string; effectiveTo?: string | null }, token: string) =>
    send<BulkResult>('POST', `${CONFIG}/plan-allocations/bulk`, token, payload),
  bulkRemovePlan: (employeeUserIds: string[], token: string) =>
    send<BulkResult>('POST', `${CONFIG}/plan-allocations/bulk-remove`, token, { employeeUserIds }),
  checkPlanConflicts: (payload: { employeeUserIds: string[]; effectiveFrom: string; effectiveTo?: string | null }, token: string) =>
    send<Record<string, PlanAllocation>>('POST', `${CONFIG}/plan-allocations/check-conflicts`, token, payload),
  previewPlanAllocation: (payload: { employeeUserIds: string[]; planId: string; effectiveFrom: string; effectiveTo?: string | null }, token: string) =>
    send<AllocationPreview>('POST', `${CONFIG}/plan-allocations/preview`, token, payload),
};

// ── LV-11: HR adjustments ──

export interface LedgerAdjustment {
  employeeUserId: string;
  leaveTypeId: string;
  year: number;
  /** Positive credits, negative debits; steps of 0.5. */
  days: number;
  bucket: 'CURRENT' | 'CARRIED_FORWARD';
  reason: string;
}

/** One row of a bulk adjustment file, as typed. */
export interface LedgerUploadRow {
  rowNumber: number;
  employeeCode: string;
  leaveType: string;
  year: string;
  days: string;
  bucket: string;
  reason: string;
}

export interface LedgerUploadResult {
  rowNumber: number;
  employeeCode: string;
  employeeName: string | null;
  leaveType: string;
  year: number | null;
  days: number | null;
  bucket: string | null;
  balanceBefore: number | null;
  balanceAfter: number | null;
  errors: string[];
}

export interface LedgerUploadValidation {
  rows: number;
  errorRows: number;
  results: LedgerUploadResult[];
}

export interface LedgerMismatch {
  employeeUserId: string;
  employeeName: string | null;
  employeeCode: string | null;
  leaveTypeName: string;
  year: number;
  ledgerTotal: number;
  balanceTotal: number;
  difference: number;
}
