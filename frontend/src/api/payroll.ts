import { API_ORIGIN } from './config';
import type { HistoricalLopRecord } from './lopReversal';
const BASE = `${API_ORIGIN}/api/payroll`;

function authHeaders(token: string) {
  return { 'Content-Type': 'application/json', Authorization: `Bearer ${token}` };
}

function bearerOnly(token: string) {
  return { Authorization: `Bearer ${token}` };
}

async function handle<T>(res: Response): Promise<T> {
  let body: { message?: string } = {};
  try { body = await res.json(); } catch { /* non-json */ }
  if (!res.ok) throw new Error((body as any).message ?? `Request failed (${res.status})`);
  return body as T;
}

export interface PayGroupResponse {
  id: string;
  name: string;
  legalEntity: string;
  address: string | null;
  frequency: string;
  currency: string;
  cycleStartDay: number;
  cycleEndDay: number;
  processingDay: number;
  active: boolean;
}

// Keka restyle — Filing Details (§3.8).
export interface PayGroupFilingDetailsResponse {
  payGroupId: string;
  pan: string | null;
  tan: string | null;
  tanCircleNumber: string | null;
  citTdsLocation: string | null;
  form130Signatory: string | null;
  signatoryDesignation: string | null;
  signatoryFatherName: string | null;
  pfEstablishmentId: string | null;
  esiEstablishmentId: string | null;
  updatedAt: string | null;
}

// Keka restyle — Import Financial Information (§3.4).
export interface EmployeeFinancialDetailsResponse {
  employeeId: string;
  employeeCode: string;
  employeeName: string;
  bankAccountNumber: string | null;
  bankName: string | null;
  bankIfsc: string | null;
  panNumber: string | null;
  uanNumber: string | null;
  esiNumber: string | null;
}

// Keka restyle — Configure Payslip Settings (§3.9).
export type PayslipFieldKey = 'dateOfJoining' | 'department' | 'designation' | 'uan' | 'esi' | 'pan' | 'paymentMode';

export interface PayslipSettingsResponse {
  payGroupId: string;
  passwordProtected: boolean;
  documentHeaderText: string | null;
  footerText: string | null;
  hasLogo: boolean;
  logoAlignment: 'LEFT' | 'RIGHT';
  logoSize: number;
  logoShape: 'SQUARE' | 'CIRCLE';
  excludeNaFields: boolean;
  earningsHeading: string | null;
  deductionsHeading: string | null;
  includeLeaveSummary: boolean;
  includeArrearBreakup: boolean;
  includeYtdColumn: boolean;
  includeEmployerContributions: boolean;
  payslipFields: PayslipFieldKey[];
}

export interface PtRegisteredLocationResponse {
  id: string;
  payGroupId: string;
  stateName: string;
  locationName: string;
  establishmentId: string | null;
  registrationDate: string | null;
  signatory: string | null;
  signatoryDesignation: string | null;
  signatoryFatherName: string | null;
}

/** PRK-01: OPEN (inputs editable, nothing calculated) → PROCESSED (can be re-run) → LOCKED (final; only Unlock reopens it). */
export type PayrollRunStatus = 'OPEN' | 'PROCESSED' | 'LOCKED';

export interface PayrollRunResponse {
  id: string;
  payGroupId: string;
  cycleStart: string;
  cycleEnd: string;
  status: PayrollRunStatus;
  employeeCount: number;
  totalGross: number;
  totalDeductions: number;
  totalNet: number;
  processedAt: string | null;
  processedBy: string | null;
  lockedAt: string | null;
  lockedBy: string | null;
  lastRolledBackAt: string | null;
  lastRollbackReason: string | null;
  lastRolledBackBy: string | null;
  approvalStages: string[] | null;
  pendingApprovalStage: string | null;
  createdAt: string;
}

export interface PayrollRunEventResponse {
  id: string;
  eventType: 'OPENED' | 'PROCESSED' | 'STEP_COMPLETED' | 'LOCKED' | 'UNLOCKED' | 'PAYSLIP_RECALCULATED';
  actorId: string | null;
  actorName: string | null;
  note: string | null;
  createdAt: string;
}

export interface PayrollRunSummaryResponse {
  totalEmployees: number;
  joinees: number;
  exits: number;
  calendarDays: number;
  processedCount: number;
  /** Employed in the cycle but not paid by this run, with the reason. */
  notCovered: { employeeId: string; employeeName: string; employeeCode: string | null; reason: string }[];
  /** Other pay groups with people employed in the cycle; each needs its own run. */
  otherPayGroups: { payGroupId: string; name: string; employees: number; runStatus: PayrollRunStatus | null }[];
  employeeDeposit: number;
  totalDeductions: number;
  totalContributions: number;
  totalPayrollCost: number;
  previousEmployeeDeposit: number | null;
  previousTotalDeductions: number | null;
  previousTotalContributions: number | null;
  previousTotalPayrollCost: number | null;
}

export interface PeriodTotalsResponse {
  grossPay: number;
  totalDeductions: number;
  netPay: number;
  employerContributions: number;
  employeeCount: number;
}

export interface EmployeeVarianceResponse {
  employeeId: string;
  employeeName: string;
  previousNetPay: number;
  currentNetPay: number;
  delta: number;
  drivers: string[];
}

export interface NeedsAttentionItemResponse {
  employeeId: string;
  employeeName: string;
  reasons: string[];
}

export interface PreApprovalSummaryResponse {
  current: PeriodTotalsResponse;
  previous: PeriodTotalsResponse | null;
  processedCount: number;
  onHoldCount: number;
  needsAttentionCount: number;
  needsAttentionDetails: NeedsAttentionItemResponse[];
  variances: EmployeeVarianceResponse[];
  /** PRK-04: exits of this cycle whose Full & Final settlement is still a draft. */
  draftSettlements: { employeeId: string; employeeName: string; lastWorkingDay: string }[];
}

export interface PayslipLineItemResponse {
  componentId: string;
  componentName: string;
  componentType: string;
  amount: number;
  prorated: boolean;
}

export interface PayslipResponse {
  id: string;
  payrollRunId: string;
  employeeId: string;
  ctc: number;
  cycleDays: number;
  lopDays: number;
  employedDays: number;
  prorationFactor: number;
  grossPay: number;
  totalDeductions: number;
  netPay: number;
  released: boolean;
  paymentWithheld: boolean;
  lineItems: PayslipLineItemResponse[];
}

export interface PayrollLopCalculationResponse {
  id: string;
  employeeId: string;
  cycleStart: string;
  cycleEnd: string;
  unpaidLeaveDays: number;
  penaltyLopDays: number;
  autoLopNoAttendanceDays: number;
  computedLopDays: number;
  needsManualReviewDates: string[];
  computedAt: string;
  overrideLopDays: number | null;
  overrideReason: string | null;
  overriddenBy: string | null;
  overriddenAt: string | null;
  effectiveLopDays: number;
}

export type ReviewStepType = 'LEAVE_APPLIED' | 'NO_ATTENDANCE' | 'LEAVE_DEBT';
export type ReviewDecision = 'PENDING' | 'APPROVED' | 'REJECTED' | 'MARK_LOP' | 'DEDUCT_FROM_LEAVE' | 'NO_ACTION' | 'WAIVE';

export interface PayrollRunReviewItemResponse {
  id: string;
  payrollRunId: string;
  employeeId: string;
  employeeName: string;
  stepType: ReviewStepType;
  sourceType: string | null;
  sourceId: string | null;
  itemDate: string;
  days: number;
  leaveTypeName: string | null;
  decision: ReviewDecision;
  selectedLeaveTypeId: string | null;
  comment: string | null;
  decidedByName: string | null;
  decidedAt: string | null;
  /** PN-02: set on a PENALTY item whose penalty the employee disputed. */
  disputeStatus?: "PENDING_MANAGER" | "PENDING_HR" | "UPHELD" | "REVERSED" | null;
  /** The decision changes loss of pay, but the payslip was calculated without it: process the payroll again. */
  notInPayslip: boolean;
}

export interface BulkDecideLeaveReviewResult {
  succeededIds: string[];
  failed: { itemId: string; reason: string }[];
}

export interface BulkAdHocPaymentResult {
  added: AdHocPaymentResponse[];
  skippedCount: number;
}

export interface RecurringAdHocPaymentRuleResponse {
  id: string;
  payGroupId: string | null;
  payGroupName: string;
  componentName: string;
  componentType: string;
  amount: number;
  reason: string;
  active: boolean;
  createdByName: string;
  createdAt: string;
}

export interface AdHocPaymentResponse {
  id: string;
  payrollRunId: string;
  employeeId: string;
  componentId: string;
  componentName: string;
  componentType: string;
  amount: number;
  reason: string;
  kind: 'ADHOC' | 'BONUS';
  addedByName: string;
  addedAt: string;
}

// PRK-03 — Leave, Attendance & Payable Units step
export interface LeaveAppliedRow {
  kind: 'LEAVE' | 'PENALTY'; id: string; employeeId: string; employeeName: string; employeeCode: string | null;
  startDate: string; endDate: string; halfDay: boolean; totalDays: number; leaveType: string; classification: 'PAID' | 'UNPAID' | null;
  status: 'PENDING' | 'PARTIALLY_APPROVED' | 'APPROVED' | 'REJECTED'; approver: string; actionable: boolean; decisionReason: string | null;
}
export interface DecideLeaveAppliedResult { succeeded: string[]; failed: { id: string; kind: string; reason: string }[] }
export interface LopSummaryRow {
  employeeId: string; employeeName: string; employeeCode: string | null;
  unpaidLeaveDays: number; penaltyLopDays: number; noAttendanceLopDays: number; computedLopDays: number;
  overrideLopDays: number | null; overrideReason: string | null; overriddenByName: string | null; overriddenAt: string | null; finalLopDays: number;
}

// PRK-05 - Statutory override step. ruleType: PROFESSIONAL_TAX | ESI | PF | TDS | LWF.
// PRK-06 - Pay Register
export type RegisterStatus = 'PROCESSED' | 'ON_HOLD' | 'NEEDS_ATTENTION';
export interface NamedId { id: string; name: string }
export interface RegisterColumn { name: string; group: 'EARNING' | 'DEDUCTION' | 'OUTSIDE_ANNUAL' }
export interface RegisterRow {
  employeeId: string; status: RegisterStatus; reasons: string[]; employeeCode: string | null; employeeName: string; jobTitle: string | null;
  dateOfJoining: string | null; dateOfBirth: string | null; department: string | null; workerType: string | null; businessUnit: string | null;
  location: string | null; payableDays: number; lopDays: number; gross: number; amounts: Record<string, number>; netPay: number;
}
export interface RegisterTotals { employees: number; employeeDeposit: number; totalDeductions: number; totalContributions: number; totalPayrollCost: number }
export interface RegisterOptions { workerTypes: string[]; businessUnits: NamedId[]; departments: NamedId[]; locations: NamedId[] }
export interface PayRegister {
  monthLabel: string; cycleStart: string; cycleEnd: string; runStatus: PayrollRunStatus; columns: RegisterColumn[]; rows: RegisterRow[];
  totals: RegisterTotals; options: RegisterOptions;
}
export interface RegisterFilter { workerType?: string; status?: string; businessUnitId?: string; departmentId?: string; locationId?: string }
export interface CalcLine {
  name: string; group: 'EARNING' | 'DEDUCTION' | 'CONTRIBUTION'; category: 'SALARY' | 'STATUTORY' | 'AD_HOC' | 'ARREARS' | 'OTHER';
  structureAmount: number | null; amount: number; prorated: boolean; overridden: boolean;
}
export interface PayRegisterCalculation {
  employeeId: string; payGroupId: string; employeeName: string; employeeCode: string | null; cycleStart: string; cycleEnd: string; runStatus: PayrollRunStatus;
  editable: boolean; cycleDays: number; employedDays: number; lopDays: number; payableDays: number; prorationFactor: number; ctc: number;
  statutoryBaseBasic: number; statutoryBaseGross: number; lines: CalcLine[]; gross: number; totalDeductions: number; netPay: number;
}

// PRK-07 - Payroll Outcome
export interface OutcomeShare { employees: number; employeeShare: number; employerShare: number }
export interface PayrollOutcome {
  runId: string; cycleStart: string; cycleEnd: string;
  payslips: { employees: number; released: number; onHold: number };
  payables: { toBePaid: number; bankTransfer: number; cheque: number; cash: number; paid: number };
  tds: { employees: number; incomeTax: number; surcharge: number; cess: number };
  pf: OutcomeShare; professionalTax: { employees: number; taxPayable: number } | null;
  esi: OutcomeShare | null; lwf: OutcomeShare | null;
}
export interface OutcomeFilter { workerType?: string; jobTitle?: string; businessUnitId?: string; departmentId?: string; locationId?: string; q?: string }
export interface OutcomePayslipRow {
  employeeId: string; employeeCode: string | null; employeeName: string; businessUnit: string | null; department: string | null; subDepartment: string | null;
  location: string | null; month: string; payrollType: string; released: boolean; releasedAt: string | null; emailSentAt: string | null;
}
export interface OutcomePayslipList {
  rows: OutcomePayslipRow[];
  options: { workerTypes: string[]; jobTitles: string[]; businessUnits: NamedId[]; departments: NamedId[]; locations: NamedId[] };
}
export interface OutcomeFnfRow {
  caseId: string; employeeId: string; employeeCode: string | null; employeeName: string; businessUnit: string | null; department: string | null;
  location: string | null; lastWorkingDay: string | null; settlementAmount: number; emailSentAt: string | null;
}
export interface BulkDownloadRow { id: string; requestedBy: string; requestedAt: string; fileCount: number; fileName: string }
export type PaymentMode = 'BANK_TRANSFER' | 'CHEQUE' | 'CASH';
export interface PaymentRow {
  employeeId: string; employeeCode: string | null; employeeName: string; netPay: number; mode: PaymentMode; modeFromBankDetails: boolean;
  bankName: string | null; accountLast4: string | null; paid: boolean; paidAt: string | null;
  /** What was paid, when known; differs from netPay if the payroll was recalculated afterwards. */
  paidAmount: number | null;
}
export interface BankTransferLeftOut { employeeId: string; employeeName: string; employeeCode: string | null; netPay: number; reason: string }
export interface OutcomePayments { rows: PaymentRow[]; onHold: number }
export interface OutcomeActionResult { done: number; skipped: number; message: string }

export type StatutoryStepType = 'PROFESSIONAL_TAX' | 'ESI' | 'PF' | 'TDS' | 'LWF';
export interface StatutoryOverrideRow {
  employeeId: string; employeeCode: string | null; employeeName: string; grossSalary: number | null;
  employeeCalculated: number | null; employeeOverride: number | null; employerCalculated: number | null; employerOverride: number | null;
  overrideMonth: string; comment: string;
}
export interface StatutoryOverridePage { rows: StatutoryOverrideRow[]; total: number; page: number; size: number }
export interface StatutoryStepPreview { grossSalary: number | null; employeeCalculated: number | null; employerCalculated: number | null; note: string | null }

export type PayrollStepKey = 'LEAVE_ATTENDANCE' | 'JOINERS_EXITS' | 'BONUS_REVISIONS_OT' | 'REIMBURSEMENT_ADHOC' | 'HOLDS_ARREARS' | 'OVERRIDE';

/** PRK-02 - one card of the Run Payroll panel. lastChangedAt is null while nothing has changed in the step. */
export interface PayrollRunStepResponse {
  stepKey: PayrollStepKey;
  label: string;
  status: 'NOT_STARTED' | 'IN_PROGRESS' | 'COMPLETED';
  lastChangedAt: string | null;
  lastChangedBy: string | null;
  lastChangedByName: string | null;
  completedAt: string | null;
  completedBy: string | null;
  completedByName: string | null;
}

export interface AdHocDeductionResponse {
  id: string;
  employeeId: string;
  componentId: string;
  componentName: string;
  componentType: string;
  totalAmount: number;
  installmentAmount: number;
  remainingBalance: number;
  status: string;
  reason: string;
  createdByName: string;
  createdAt: string;
}

export interface AdHocDeductionInstallmentResponse {
  id: string;
  payrollRunId: string;
  amount: number;
  appliedAt: string;
}

export type SalaryHoldType = 'PROCESSING' | 'PAYOUT';

export interface SalaryHoldResponse {
  id: string;
  payrollRunId: string;
  employeeId: string;
  reason: string;
  holdType: SalaryHoldType;
  status: string;
  createdByName: string;
  createdAt: string;
  releasedByName: string | null;
  releasedAt: string | null;
}

export interface SalaryComponentRequest {
  componentName: string;
  calcType: 'FIXED' | 'PERCENT_OF_GROSS' | 'PERCENT_OF_COMPONENT' | 'BALANCING_REMAINDER';
  value?: number | null;
  referenceComponentName?: string | null;
  cap?: number | null;
  useLowerOfCap?: boolean;
}

export interface SalaryComponentResponse {
  id: string;
  componentId: string;
  componentName: string;
  type: string;
  taxable: boolean;
  includedInCtc: boolean;
  shownOnPayslip: boolean;
  prorateOnLop: boolean;
  calcType: string;
  value: number | null;
  referenceComponentName: string | null;
  cap: number | null;
  useLowerOfCap: boolean;
}

export interface SalaryStructureResponse {
  id: string;
  name: string;
  grade: string | null;
  financialYear: string | null;
  components: SalaryComponentResponse[];
  createdAt: string;
}

export interface EmployeeCompensationResponse {
  id: string;
  employeeId: string;
  payGroupId: string;
  structureId: string;
  structureName: string;
  ctc: number;
  effectiveFrom: string;
  effectiveTo: string | null;
  createdAt: string;
}

export interface MyCtcComponentResponse {
  componentName: string;
  componentType: string;
  annualAmount: number;
  monthlyAmount: number;
}

// Keka restyle — "Current Salary Structure" report (§3.6): the org-wide version of the My
// Finances CTC breakdown, one row per employee.
export interface CurrentSalaryStructureRowResponse {
  employeeId: string;
  structureId: string;
  structureName: string;
  ctc: number;
  effectiveFrom: string;
  components: MyCtcComponentResponse[];
}

export interface SalaryComponentCatalogResponse {
  id: string;
  name: string;
  type: string;
  taxable: boolean;
  /** TX-01: also exempt under the new tax regime (Rule 2BB(3)); only meaningful when taxable is false. */
  exemptNewRegime: boolean;
  /** TX-02: paid outside the annual salary (always true for ad-hoc earnings). */
  paidOutsideAnnual: boolean;
  /** TX-02: whether a paid-outside-annual component counts in the tax computation. */
  includeInTax: boolean;
  taxSection: string | null;
  includedInCtc: boolean;
  shownOnPayslip: boolean;
  prorateOnLop: boolean;
  active: boolean;
  displayOrder: number;
  accountingCode: string | null;
}

export interface DepartmentCostResponse {
  departmentId: string | null;
  departmentName: string;
  employeeCount: number;
  grossPay: number;
  totalDeductions: number;
  netPay: number;
  /** TX-02: paid outside the annual salary (bonus, one-time payouts). */
  outsideAnnual: number;
}

export interface ProjectCostResponse {
  projectId: string | null;
  projectCode: string | null;
  projectName: string;
  grossPay: number;
  totalDeductions: number;
  netPay: number;
}

export interface PayrollCostReportResponse {
  runId: string;
  cycleStart: string;
  cycleEnd: string;
  employeeCount: number;
  grossPay: number;
  totalDeductions: number;
  netPay: number;
  outsideAnnual: number;
  byDepartment: DepartmentCostResponse[];
  byProject: ProjectCostResponse[];
}

// US-C13 — opaque, version-dated statutory config (PF/ESI/PT/TDS slabs etc.). Phase 2 only stores
// and versions it; nothing in payroll-run generation reads slabConfig yet (see payroll-no-hardcoded-
// values memory — this is the HR-editable config layer that replaces hardcoded Java constants, once
// a later phase wires computation up to it).
export type PayAction = 'PAY' | 'HOLD' | 'ARREARS_NEXT';

/** PRK-04 - unitsWorked is the paid days (days employed in the cycle less LOP); salary is the gross for them (null without a salary structure). */
export interface JoinerRow {
  employeeId: string; employeeName: string; employeeCode: string | null; dateOfJoining: string;
  unitsWorked: number; cycleDays: number; salary: number | null; payAction: PayAction; comment: string | null;
}
export interface ExitRow {
  employeeId: string; employeeName: string; employeeCode: string | null; lastWorkingDay: string;
  unitsWorked: number; cycleDays: number; salary: number | null;
  /** Days of paid leave to encash / recover on exit (null = not computed). */
  leaveToEncash: number | null; leaveToRecover: number | null; payAction: PayAction; comment: string | null;
}
export interface SettlementRow {
  caseId: string; employeeId: string; employeeName: string; employeeCode: string | null; lastWorkingDay: string;
  amount: number | null; status: 'DRAFT' | 'FINALISED'; addedToRun: boolean;
}
export interface PayrollJoinersExitsResponse {
  runId: string;
  cycleStart: string;
  cycleEnd: string;
  editable: boolean;
  joiners: JoinerRow[];
  exits: ExitRow[];
  settlements: SettlementRow[];
}

export interface PayrollClaimResponse {
  id: string;
  employeeId: string;
  employeeName: string;
  categoryName: string;
  amount: number;
  expenseDate: string;
  status: string;
}

export interface StatutoryOverrideResponse {
  id: string;
  employeeId: string;
  country: string;
  ruleType: string;
  cycleStart: string;
  cycleEnd: string;
  overrideAmount: number;
  overrideReason: string;
  overriddenBy: string;
  overriddenAt: string;
}

export interface StatutoryPreviewResponse {
  computedAmount: number | null;
  note: string | null;
}

export interface ArrearsResponse {
  id: string;
  employeeId: string;
  employeeName: string;
  amount: number;
  reason: string;
  sourceType: string;
  sourceCycleStart: string;
  sourceCycleEnd: string;
  status: string;
  appliedToRunId: string | null;
  createdAt: string;
}

export interface StatutoryRuleResponse {
  id: string;
  country: string;
  ruleType: string;
  slabConfig: string;
  effectiveFrom: string;
  effectiveTo: string | null;
  createdAt: string;
}

export interface LocationCountryMismatchResponse {
  /** null = active employees with no location at all. */
  locationId: string | null;
  locationName: string;
  country: string | null;
  employeeCount: number;
}

function qs(f: object) {
  const p = new URLSearchParams();
  Object.entries(f).forEach(([k, v]) => { if (v !== undefined && v !== null && v !== '') p.set(k, String(v)); });
  const s = p.toString();
  return s ? `?${s}` : '';
}

/** Fetches a file and saves it under the name the server gives it. */
async function download(url: string, token: string, fallbackName: string, init: RequestInit = { headers: bearerOnly(token) }) {
  const res = await fetch(url, init);
  if (!res.ok) {
    let msg = `Download failed (${res.status})`;
    try { const j = await res.json(); if (j?.message) msg = j.message; } catch { /* keep the default message */ }
    throw new Error(msg);
  }
  const match = /filename="?([^";]+)"?/.exec(res.headers.get('Content-Disposition') ?? '');
  const href = URL.createObjectURL(await res.blob());
  const a = document.createElement('a');
  a.href = href;
  a.download = match ? match[1] : fallbackName;
  a.click();
  window.setTimeout(() => URL.revokeObjectURL(href), 60_000);
}

export const payrollApi = {
  // Pay groups (read-only picker for this slice)
  listPayGroups: (token: string) =>
    fetch(`${BASE}/pay-groups`, { headers: bearerOnly(token) }).then(handle<PayGroupResponse[]>),

  // Salary component catalog (for ad-hoc payment/deduction pickers)
  listSalaryComponents: (token: string) =>
    fetch(`${BASE}/salary-components`, { headers: bearerOnly(token) }).then(handle<SalaryComponentCatalogResponse[]>),

  // US-C01 — Salary Structures
  listSalaryStructures: (token: string) =>
    fetch(`${BASE}/salary-structures`, { headers: bearerOnly(token) }).then(handle<SalaryStructureResponse[]>),

  createSalaryStructure: (payload: { name: string; grade?: string; financialYear?: string; components: SalaryComponentRequest[] }, token: string) =>
    fetch(`${BASE}/salary-structures`, { method: 'POST', headers: authHeaders(token), body: JSON.stringify(payload) }).then(handle<SalaryStructureResponse>),

  updateSalaryStructure: (id: string, payload: { name: string; grade?: string; financialYear?: string; components: SalaryComponentRequest[] }, token: string) =>
    fetch(`${BASE}/salary-structures/${id}`, { method: 'PUT', headers: authHeaders(token), body: JSON.stringify(payload) }).then(handle<SalaryStructureResponse>),

  // US-C02 — Assign/revise an employee's compensation
  assignCompensation: (payload: { employeeId: string; payGroupId: string; structureId: string; ctc: number; effectiveFrom: string }, token: string) =>
    fetch(`${BASE}/employee-compensation`, { method: 'POST', headers: authHeaders(token), body: JSON.stringify(payload) }).then(handle<EmployeeCompensationResponse>),

  getCurrentCompensation: (employeeId: string, token: string) =>
    fetch(`${BASE}/employee-compensation/employee/${employeeId}/current`, { headers: bearerOnly(token) }).then(handle<EmployeeCompensationResponse>),

  getCompensationHistory: (employeeId: string, token: string) =>
    fetch(`${BASE}/employee-compensation/employee/${employeeId}/history`, { headers: bearerOnly(token) }).then(handle<EmployeeCompensationResponse[]>),

  // Org-wide "who was revised when" admin view — every compensation row across every employee.
  // Pair with auditApi (action: 'EMPLOYEE_COMPENSATION_ASSIGNED') to find who made each change and
  // when; this endpoint itself carries no actor/timestamp of its own (see the backend service's
  // own comment for why).
  listAllCompensationHistory: (token: string) =>
    fetch(`${BASE}/employee-compensation/history`, { headers: bearerOnly(token) }).then(handle<EmployeeCompensationResponse[]>),

  // Keka restyle — "Current CTC Report" (§3.6 Reports Home). asOf defaults to today server-side.
  listAllCurrentCompensation: (token: string, asOf?: string) =>
    fetch(`${BASE}/employee-compensation/current${asOf ? `?asOf=${asOf}` : ''}`, { headers: bearerOnly(token) }).then(handle<EmployeeCompensationResponse[]>),

  // Keka restyle — "Employee CTC Report" (§3.6), a chosen date range across every employee.
  listCompensationBetween: (start: string, end: string, token: string) =>
    fetch(`${BASE}/employee-compensation/between?${new URLSearchParams({ start, end }).toString()}`, { headers: bearerOnly(token) }).then(handle<EmployeeCompensationResponse[]>),

  // Keka restyle — "Current Salary Structure" report (§3.6): every employee's current per-
  // component breakup.
  listAllCurrentSalaryStructure: (token: string, asOf?: string) =>
    fetch(`${BASE}/employee-compensation/current/breakdown${asOf ? `?asOf=${asOf}` : ''}`, { headers: bearerOnly(token) }).then(handle<CurrentSalaryStructureRowResponse[]>),

  // US-C02 self-service follow-up — "me" resolved server-side from the JWT, no employeeId needed.
  // Returns null (not a thrown error) when nothing's been assigned yet — a real, expected state for
  // this endpoint specifically, unlike every other call here where a 404 means something's wrong.
  getMyCurrentCompensation: async (token: string): Promise<EmployeeCompensationResponse | null> => {
    const res = await fetch(`${BASE}/employee-compensation/me/current`, { headers: bearerOnly(token) });
    if (res.status === 404) return null;
    return handle<EmployeeCompensationResponse>(res);
  },

  getMyCompensationHistory: (token: string) =>
    fetch(`${BASE}/employee-compensation/me/history`, { headers: bearerOnly(token) }).then(handle<EmployeeCompensationResponse[]>),

  // Runs
  /** PRK-01: opens the month (OPEN, nothing calculated); idempotent. */
  openRun: (payload: { payGroupId: string; referenceDate?: string }, token: string) =>
    fetch(`${BASE}/runs/open`, { method: 'POST', headers: authHeaders(token), body: JSON.stringify(payload) }).then(handle<PayrollRunResponse>),

  listRuns: (payGroupId: string, token: string) =>
    fetch(`${BASE}/runs?${new URLSearchParams({ payGroupId }).toString()}`, { headers: bearerOnly(token) }).then(handle<PayrollRunResponse[]>),

  getRun: (runId: string, token: string) =>
    fetch(`${BASE}/runs/${runId}`, { headers: bearerOnly(token) }).then(handle<PayrollRunResponse>),

  processRun: (runId: string, token: string) =>
    fetch(`${BASE}/runs/${runId}/process`, { method: 'POST', headers: authHeaders(token) }).then(handle<PayrollRunResponse>),

  lockRun: (runId: string, token: string) =>
    fetch(`${BASE}/runs/${runId}/lock`, { method: 'POST', headers: authHeaders(token) }).then(handle<PayrollRunResponse>),

  unlockRun: (runId: string, reason: string, token: string) =>
    fetch(`${BASE}/runs/${runId}/unlock`, { method: 'POST', headers: authHeaders(token), body: JSON.stringify({ reason }) }).then(handle<PayrollRunResponse>),

  unlockHistory: (runId: string, token: string) =>
    fetch(`${BASE}/runs/${runId}/unlock-history`, { headers: bearerOnly(token) }).then(handle<PayrollRunEventResponse[]>),

  runActivity: (runId: string, token: string) =>
    fetch(`${BASE}/runs/${runId}/activity`, { headers: bearerOnly(token) }).then(handle<PayrollRunEventResponse[]>),

  runSteps: (runId: string, token: string) =>
    fetch(`${BASE}/runs/${runId}/steps`, { headers: bearerOnly(token) }).then(handle<PayrollRunStepResponse[]>),

  completeRunStep: (runId: string, stepKey: PayrollStepKey, token: string) =>
    fetch(`${BASE}/runs/${runId}/steps/${stepKey}/complete`, { method: 'POST', headers: authHeaders(token) }).then(handle<PayrollRunStepResponse>),

  /** Records a change made inside a step whose backend isn't run-scoped (salary revision, deductions, claims, overrides). */
  touchRunStep: (runId: string, stepKey: PayrollStepKey, token: string) =>
    fetch(`${BASE}/runs/${runId}/steps/${stepKey}/touch`, { method: 'POST', headers: authHeaders(token) }).then(handle<void>),

  runSummary: (runId: string, token: string) =>
    fetch(`${BASE}/runs/${runId}/summary`, { headers: bearerOnly(token) }).then(handle<PayrollRunSummaryResponse>),

  preApprovalSummary: (runId: string, token: string) =>
    fetch(`${BASE}/runs/${runId}/pre-approval-summary`, { headers: bearerOnly(token) }).then(handle<PreApprovalSummaryResponse>),

  // Payslips
  listPayslips: (runId: string, token: string) =>
    fetch(`${BASE}/runs/${runId}/payslips`, { headers: bearerOnly(token) }).then(handle<PayslipResponse[]>),

  getPayslip: (runId: string, employeeId: string, token: string) =>
    fetch(`${BASE}/runs/${runId}/payslips/${employeeId}`, { headers: bearerOnly(token) }).then(handle<PayslipResponse>),

  rollbackEmployeePayslip: (runId: string, employeeId: string, reason: string, token: string) =>
    fetch(`${BASE}/runs/${runId}/payslips/${employeeId}/rollback`, { method: 'POST', headers: authHeaders(token), body: JSON.stringify({ reason }) }).then(handle<PayslipResponse>),

  /** Opens the employee's actual rendered payslip PDF in a new tab — same document My Finances
   * would show them, viewed from the run console instead. */
  viewPayslipPdf: async (runId: string, employeeId: string, token: string) => {
    const res = await fetch(`${BASE}/runs/${runId}/payslips/${employeeId}/pdf`, { headers: bearerOnly(token) });
    if (!res.ok) throw new Error(`Failed to open payslip (${res.status})`);
    const url = URL.createObjectURL(await res.blob());
    window.open(url, '_blank');
    window.setTimeout(() => URL.revokeObjectURL(url), 60_000);
  },

  /** Centralized "Distribute Payslips" — one call for the whole run (or an explicit subset),
   * never a per-employee send button. `employeeIds` omitted/empty means every payslip in the run. */
  distributePayslips: (runId: string, payload: { employeeIds?: string[]; channels: ('PORTAL' | 'EMAIL')[] }, token: string) =>
    fetch(`${BASE}/runs/${runId}/payslips/distribute`, { method: 'POST', headers: authHeaders(token), body: JSON.stringify(payload) })
      .then(handle<{ releasedCount: number; emailedCount: number; emailFailedCount: number }>),

  /** "Download All" — every payslip in the run, zipped, regardless of distribution state. */
  downloadAllPayslips: async (runId: string, token: string) => {
    const res = await fetch(`${BASE}/runs/${runId}/payslips/bulk-pdf`, { headers: bearerOnly(token) });
    if (!res.ok) throw new Error(`Failed to download payslips (${res.status})`);
    const disposition = res.headers.get('Content-Disposition') ?? '';
    const match = /filename="?([^";]+)"?/.exec(disposition);
    const fileName = match ? match[1] : 'payslips.zip';
    const url = URL.createObjectURL(await res.blob());
    const a = document.createElement('a');
    a.href = url;
    a.download = fileName;
    a.click();
    window.setTimeout(() => URL.revokeObjectURL(url), 60_000);
  },

  /** "Export to Excel" — one Pay Register workbook, every employee in the run as a row. */
  downloadPayRegister: async (runId: string, token: string) => {
    const res = await fetch(`${BASE}/runs/${runId}/pay-register`, { headers: bearerOnly(token) });
    if (!res.ok) throw new Error(`Failed to download pay register (${res.status})`);
    const disposition = res.headers.get('Content-Disposition') ?? '';
    const match = /filename="?([^";]+)"?/.exec(disposition);
    const fileName = match ? match[1] : 'pay-register.xlsx';
    const url = URL.createObjectURL(await res.blob());
    const a = document.createElement('a');
    a.href = url;
    a.download = fileName;
    a.click();
    window.setTimeout(() => URL.revokeObjectURL(url), 60_000);
  },

  /** Bank-details ticket — the bank bulk-upload sheet: bank details + net pay only.
   *  Everyone left out is on its second sheet with the reason (also listed by {@link bankTransferLeftOut}). */
  downloadBankTransfer: async (runId: string, token: string) => {
    const res = await fetch(`${BASE}/runs/${runId}/bank-transfer`, { headers: bearerOnly(token) });
    if (!res.ok) throw new Error(`Failed to download bank transfer file (${res.status})`);
    const disposition = res.headers.get('Content-Disposition') ?? '';
    const match = /filename="?([^";]+)"?/.exec(disposition);
    const fileName = match ? match[1] : 'bank-transfer.xlsx';
    const url = URL.createObjectURL(await res.blob());
    const a = document.createElement('a');
    a.href = url;
    a.download = fileName;
    a.click();
    window.setTimeout(() => URL.revokeObjectURL(url), 60_000);
  },

  bankTransferLeftOut: (runId: string, token: string) =>
    fetch(`${BASE}/runs/${runId}/bank-transfer/left-out`, { headers: bearerOnly(token) }).then(handle<BankTransferLeftOut[]>),

  // LOP
  recomputeLop: (payload: { employeeId: string; payGroupId: string; referenceDate?: string; runId?: string }, token: string) =>
    fetch(`${BASE}/lop/recompute`, { method: 'POST', headers: authHeaders(token), body: JSON.stringify(payload) }).then(handle<PayrollLopCalculationResponse>),

  overrideLop: (payload: { employeeId: string; payGroupId: string; referenceDate?: string; overrideLopDays?: number | null; overrideReason: string }, token: string) =>
    fetch(`${BASE}/lop/override`, { method: 'POST', headers: authHeaders(token), body: JSON.stringify(payload) }).then(handle<PayrollLopCalculationResponse>),

  getLop: (employeeId: string, payGroupId: string, token: string, referenceDate?: string) => {
    const params = new URLSearchParams({ payGroupId });
    if (referenceDate) params.set('referenceDate', referenceDate);
    return fetch(`${BASE}/lop/${employeeId}?${params.toString()}`, { headers: bearerOnly(token) }).then(handle<PayrollLopCalculationResponse>);
  },

  // US-C22 — Leave Applied review
  listLeaveAppliedReview: (runId: string, token: string) =>
    fetch(`${BASE}/runs/${runId}/review/leave-applied`, { headers: bearerOnly(token) }).then(handle<PayrollRunReviewItemResponse[]>),

  bulkDecideLeaveApplied: (runId: string, payload: { itemIds: string[]; decision: 'APPROVED' | 'REJECTED'; reason?: string }, token: string) =>
    fetch(`${BASE}/runs/${runId}/review/leave-applied/decide`, { method: 'POST', headers: authHeaders(token), body: JSON.stringify(payload) }).then(handle<BulkDecideLeaveReviewResult>),

  // PRK-03 — Leave, Attendance & Payable Units step
  listLeaveApplied: (runId: string, f: { leaveType?: string; status?: string; q?: string }, token: string) => {
    const p = new URLSearchParams();
    Object.entries(f).forEach(([k, v]) => { if (v) p.set(k, v); });
    const qs = p.toString();
    return fetch(`${BASE}/runs/${runId}/leave-attendance/leave-applied${qs ? `?${qs}` : ''}`, { headers: bearerOnly(token) }).then(handle<LeaveAppliedRow[]>);
  },

  decideLeaveApplied: (runId: string, payload: { leaveRequestIds: string[]; penaltyItemIds: string[]; decision: 'APPROVED' | 'REJECTED'; reason?: string }, token: string) =>
    fetch(`${BASE}/runs/${runId}/leave-attendance/leave-applied/decide`, { method: 'POST', headers: authHeaders(token), body: JSON.stringify(payload) }).then(handle<DecideLeaveAppliedResult>),

  listLopSummary: (runId: string, q: string | undefined, token: string) =>
    fetch(`${BASE}/runs/${runId}/leave-attendance/lop-summary${q ? `?q=${encodeURIComponent(q)}` : ''}`, { headers: bearerOnly(token) }).then(handle<LopSummaryRow[]>),

  listRunLopReversalHistory: (runId: string, f: { q?: string; month?: string }, token: string) => {
    const p = new URLSearchParams();
    Object.entries(f).forEach(([k, v]) => { if (v) p.set(k, v); });
    const qs = p.toString();
    return fetch(`${BASE}/runs/${runId}/leave-attendance/lop-reversal/history${qs ? `?${qs}` : ''}`, { headers: bearerOnly(token) }).then(handle<HistoricalLopRecord[]>);
  },

  // US-C23 — No Attendance review
  listNoAttendanceReview: (runId: string, token: string) =>
    fetch(`${BASE}/runs/${runId}/review/no-attendance`, { headers: bearerOnly(token) }).then(handle<PayrollRunReviewItemResponse[]>),

  decideNoAttendance: (runId: string, itemId: string, payload: { action: 'DEDUCT_FROM_LEAVE' | 'MARK_LOP' | 'NO_ACTION'; selectedLeaveTypeId?: string; comment?: string }, token: string) =>
    fetch(`${BASE}/runs/${runId}/review/no-attendance/${itemId}/decide`, { method: 'POST', headers: authHeaders(token), body: JSON.stringify(payload) }).then(handle<PayrollRunReviewItemResponse>),

  bulkDecideNoAttendance: (runId: string, payload: { itemIds: string[]; action: 'DEDUCT_FROM_LEAVE' | 'MARK_LOP' | 'NO_ACTION'; selectedLeaveTypeId?: string; comment?: string }, token: string) =>
    fetch(`${BASE}/runs/${runId}/review/no-attendance/decide`, { method: 'POST', headers: authHeaders(token), body: JSON.stringify(payload) }).then(handle<PayrollRunReviewItemResponse[]>),

  /** V365: leave taken beyond credits that will never arrive (a paused credit, a smaller plan, a removed type). */
  listLeaveDebtReview: (runId: string, token: string) =>
    fetch(`${BASE}/runs/${runId}/review/leave-debt`, { headers: bearerOnly(token) }).then(handle<PayrollRunReviewItemResponse[]>),

  decideLeaveDebt: (runId: string, itemId: string, payload: { decision: 'MARK_LOP' | 'WAIVE'; comment?: string }, token: string) =>
    fetch(`${BASE}/runs/${runId}/review/leave-debt/${itemId}/decide`, { method: 'POST', headers: authHeaders(token), body: JSON.stringify(payload) }).then(handle<PayrollRunReviewItemResponse>),

  // US-C24 — Ad-hoc payments (run-scoped)
  listAdHocPayments: (runId: string, token: string, kind?: 'ADHOC' | 'BONUS') =>
    fetch(`${BASE}/runs/${runId}/ad-hoc-payments${kind ? `?kind=${kind}` : ''}`, { headers: bearerOnly(token) }).then(handle<AdHocPaymentResponse[]>),

  addAdHocPayment: (runId: string, payload: { employeeId: string; componentName: string; amount: number; reason: string; kind?: 'ADHOC' | 'BONUS' }, token: string) =>
    fetch(`${BASE}/runs/${runId}/ad-hoc-payments`, { method: 'POST', headers: authHeaders(token), body: JSON.stringify(payload) }).then(handle<AdHocPaymentResponse>),

  bulkAddAdHocPayment: (runId: string, payload: { componentName: string; amount: number; reason: string; kind?: 'ADHOC' | 'BONUS' }, token: string) =>
    fetch(`${BASE}/runs/${runId}/ad-hoc-payments/bulk`, { method: 'POST', headers: authHeaders(token), body: JSON.stringify(payload) }).then(handle<BulkAdHocPaymentResult>),

  removeAdHocPayment: (runId: string, paymentId: string, token: string) =>
    fetch(`${BASE}/runs/${runId}/ad-hoc-payments/${paymentId}`, { method: 'DELETE', headers: authHeaders(token) }).then(handle<void>),

  // US-C24 follow-up — recurring ad-hoc payment rules (Payroll Setup, not run-scoped)
  listRecurringAdHocPaymentRules: (token: string) =>
    fetch(`${BASE}/recurring-ad-hoc-payment-rules`, { headers: bearerOnly(token) }).then(handle<RecurringAdHocPaymentRuleResponse[]>),

  createRecurringAdHocPaymentRule: (payload: { payGroupId?: string | null; componentName: string; amount: number; reason: string }, token: string) =>
    fetch(`${BASE}/recurring-ad-hoc-payment-rules`, { method: 'POST', headers: authHeaders(token), body: JSON.stringify(payload) }).then(handle<RecurringAdHocPaymentRuleResponse>),

  setRecurringAdHocPaymentRuleActive: (id: string, active: boolean, token: string) =>
    fetch(`${BASE}/recurring-ad-hoc-payment-rules/${id}/active`, { method: 'PATCH', headers: authHeaders(token), body: JSON.stringify({ active }) }).then(handle<RecurringAdHocPaymentRuleResponse>),

  // US-C25 — Ad-hoc deductions (employee-scoped, not run-scoped)
  listAdHocDeductionsByEmployee: (employeeId: string, token: string) =>
    fetch(`${BASE}/ad-hoc-deductions?${new URLSearchParams({ employeeId }).toString()}`, { headers: bearerOnly(token) }).then(handle<AdHocDeductionResponse[]>),

  createAdHocDeduction: (payload: { employeeId: string; componentName: string; totalAmount: number; installmentAmount: number; reason: string }, token: string) =>
    fetch(`${BASE}/ad-hoc-deductions`, { method: 'POST', headers: authHeaders(token), body: JSON.stringify(payload) }).then(handle<AdHocDeductionResponse>),

  cancelAdHocDeduction: (deductionId: string, token: string) =>
    fetch(`${BASE}/ad-hoc-deductions/${deductionId}/cancel`, { method: 'POST', headers: authHeaders(token) }).then(handle<AdHocDeductionResponse>),

  listAdHocDeductionInstallments: (deductionId: string, token: string) =>
    fetch(`${BASE}/ad-hoc-deductions/${deductionId}/installments`, { headers: bearerOnly(token) }).then(handle<AdHocDeductionInstallmentResponse[]>),

  // US-C26 — Salary holds (run-scoped)
  listSalaryHolds: (runId: string, token: string) =>
    fetch(`${BASE}/runs/${runId}/salary-holds`, { headers: bearerOnly(token) }).then(handle<SalaryHoldResponse[]>),

  createSalaryHold: (runId: string, payload: { employeeId: string; reason: string; type: SalaryHoldType }, token: string) =>
    fetch(`${BASE}/runs/${runId}/salary-holds`, { method: 'POST', headers: authHeaders(token), body: JSON.stringify(payload) }).then(handle<SalaryHoldResponse>),

  releaseSalaryHold: (runId: string, holdId: string, token: string) =>
    fetch(`${BASE}/runs/${runId}/salary-holds/${holdId}/release`, { method: 'POST', headers: authHeaders(token) }).then(handle<SalaryHoldResponse>),

  // US-C16 — Cost report (only buildable once a run is LOCKED — backend-enforced)
  getCostReport: (runId: string, token: string) =>
    fetch(`${BASE}/runs/${runId}/cost-report`, { headers: bearerOnly(token) }).then(handle<PayrollCostReportResponse>),

  // New Joinees & Exits
  getJoinersExits: (runId: string, token: string) =>
    fetch(`${BASE}/runs/${runId}/joiners-exits`, { headers: bearerOnly(token) }).then(handle<PayrollJoinersExitsResponse>),

  setPayAction: (runId: string, payload: { employeeId: string; action: PayAction; comment?: string }, token: string) =>
    fetch(`${BASE}/runs/${runId}/joiners-exits/pay-action`, { method: 'PUT', headers: authHeaders(token), body: JSON.stringify(payload) }).then(async res => {
      if (!res.ok) await handle<never>(res);
    }),

  // PRK-06 Pay Register
  payRegisterView: (runId: string, f: RegisterFilter, token: string) =>
    fetch(`${BASE}/runs/${runId}/pay-register-view${qs(f)}`, { headers: bearerOnly(token) }).then(handle<PayRegister>),

  downloadPayRegisterView: (runId: string, f: RegisterFilter, token: string) => download(`${BASE}/runs/${runId}/pay-register-view/excel${qs(f)}`, token, 'pay-register.xlsx'),

  payRegisterCalculation: (runId: string, employeeId: string, token: string) =>
    fetch(`${BASE}/runs/${runId}/pay-register-view/${employeeId}/calculation`, { headers: bearerOnly(token) }).then(handle<PayRegisterCalculation>),

  // PRK-07 Payroll Outcome
  outcome: (runId: string, token: string) =>
    fetch(`${BASE}/runs/${runId}/outcome`, { headers: bearerOnly(token) }).then(handle<PayrollOutcome>),

  outcomePayslips: (runId: string, f: OutcomeFilter, token: string) =>
    fetch(`${BASE}/runs/${runId}/outcome/payslips${qs(f)}`, { headers: bearerOnly(token) }).then(handle<OutcomePayslipList>),

  outcomeAction: (runId: string, action: 'payslips/release' | 'payslips/hold-back' | 'payslips/send-email' | 'payments/mark-paid', employeeIds: string[], token: string) =>
    fetch(`${BASE}/runs/${runId}/outcome/${action}`, { method: 'POST', headers: authHeaders(token), body: JSON.stringify({ employeeIds }) }).then(handle<OutcomeActionResult>),

  downloadOutcomePayslips: (runId: string, employeeIds: string[], token: string) =>
    download(`${BASE}/runs/${runId}/outcome/payslips/download`, token, 'payslips.zip', { method: 'POST', headers: authHeaders(token), body: JSON.stringify({ employeeIds }) }),

  outcomeBulkDownloads: (runId: string, token: string) =>
    fetch(`${BASE}/runs/${runId}/outcome/bulk-downloads`, { headers: bearerOnly(token) }).then(handle<BulkDownloadRow[]>),

  redownloadOutcomeBulk: (runId: string, downloadId: string, token: string) =>
    download(`${BASE}/runs/${runId}/outcome/bulk-downloads/${downloadId}`, token, 'payslips.zip'),

  outcomeFnf: (runId: string, token: string) =>
    fetch(`${BASE}/runs/${runId}/outcome/fnf`, { headers: bearerOnly(token) }).then(handle<OutcomeFnfRow[]>),

  sendOutcomeFnf: (runId: string, caseIds: string[], token: string) =>
    fetch(`${BASE}/runs/${runId}/outcome/fnf/send-email`, { method: 'POST', headers: authHeaders(token), body: JSON.stringify({ caseIds }) }).then(handle<OutcomeActionResult>),

  outcomePayments: (runId: string, token: string) =>
    fetch(`${BASE}/runs/${runId}/outcome/payments`, { headers: bearerOnly(token) }).then(handle<OutcomePayments>),

  setOutcomePaymentMode: (runId: string, employeeIds: string[], mode: PaymentMode, token: string) =>
    fetch(`${BASE}/runs/${runId}/outcome/payments/mode`, { method: 'POST', headers: authHeaders(token), body: JSON.stringify({ employeeIds, mode }) }).then(handle<OutcomeActionResult>),

  listStatutoryStep: (runId: string, ruleType: StatutoryStepType, f: { q?: string; page: number; size: number }, token: string) => {
    const p = new URLSearchParams({ page: String(f.page), size: String(f.size) });
    if (f.q) p.set('q', f.q);
    return fetch(`${BASE}/runs/${runId}/statutory-overrides/${ruleType}?${p.toString()}`, { headers: bearerOnly(token) }).then(handle<StatutoryOverridePage>);
  },

  previewStatutoryStep: (runId: string, ruleType: StatutoryStepType, employeeId: string, token: string) =>
    fetch(`${BASE}/runs/${runId}/statutory-overrides/${ruleType}/preview?employeeId=${employeeId}`, { headers: bearerOnly(token) }).then(handle<StatutoryStepPreview>),

  saveStatutoryStep: (runId: string, ruleType: StatutoryStepType, payload: { employeeId: string; employeeAmount: number | null; employerAmount: number | null; comment: string }, token: string) =>
    fetch(`${BASE}/runs/${runId}/statutory-overrides/${ruleType}`, { method: 'PUT', headers: authHeaders(token), body: JSON.stringify(payload) }).then(handle<StatutoryOverrideRow>),

  clearStatutoryStep: (runId: string, ruleType: StatutoryStepType, employeeId: string, token: string) =>
    fetch(`${BASE}/runs/${runId}/statutory-overrides/${ruleType}?employeeId=${employeeId}`, { method: 'DELETE', headers: bearerOnly(token) }).then(async res => {
      if (!res.ok) await handle<never>(res);
    }),

  // Salary Component Claim / Expenses — read-only visibility into expense claims cleared for payroll
  getClaims: (runId: string, token: string) =>
    fetch(`${BASE}/runs/${runId}/claims`, { headers: bearerOnly(token) }).then(handle<PayrollClaimResponse[]>),

  // Statutory Override — one employee's PF/ESI/Professional Tax amount for one cycle
  createStatutoryOverride: (payload: { employeeId: string; payGroupId: string; referenceDate?: string; ruleType: string; overrideAmount: number; overrideReason: string }, token: string) =>
    fetch(`${BASE}/statutory-overrides`, { method: 'POST', headers: authHeaders(token), body: JSON.stringify(payload) }).then(handle<StatutoryOverrideResponse>),

  clearStatutoryOverride: (employeeId: string, ruleType: string, payGroupId: string, referenceDate: string | undefined, token: string) => {
    const params = new URLSearchParams({ employeeId, ruleType, payGroupId });
    if (referenceDate) params.set('referenceDate', referenceDate);
    return fetch(`${BASE}/statutory-overrides?${params.toString()}`, { method: 'DELETE', headers: authHeaders(token) }).then(handle<void>);
  },

  listStatutoryOverridesForEmployee: (employeeId: string, token: string) =>
    fetch(`${BASE}/statutory-overrides/by-employee/${employeeId}`, { headers: bearerOnly(token) }).then(handle<StatutoryOverrideResponse[]>),

  // What the StatutoryRule formula alone would compute right now, ignoring any existing override —
  // shown on the Override form as a "here's what you'd be overriding" reference.
  previewStatutoryAmount: (employeeId: string, ruleType: string, payGroupId: string, referenceDate: string | undefined, token: string) => {
    const params = new URLSearchParams({ employeeId, ruleType, payGroupId });
    if (referenceDate) params.set('referenceDate', referenceDate);
    return fetch(`${BASE}/statutory-overrides/preview?${params.toString()}`, { headers: bearerOnly(token) }).then(handle<StatutoryPreviewResponse>);
  },

  // Arrears — read-only, auto-computed (see Arrears' own backend doc comment)
  getArrears: (runId: string, token: string) =>
    fetch(`${BASE}/runs/${runId}/arrears`, { headers: bearerOnly(token) }).then(handle<ArrearsResponse[]>),

  // US-C19 — Pay Groups (full CRUD; previously only wrapped for reading)
  createPayGroup: (payload: { name: string; legalEntity?: string; address?: string; frequency?: string; currency?: string; cycleStartDay: number; cycleEndDay: number; processingDay: number }, token: string) =>
    fetch(`${BASE}/pay-groups`, { method: 'POST', headers: authHeaders(token), body: JSON.stringify(payload) }).then(handle<PayGroupResponse>),

  updatePayGroup: (id: string, payload: Partial<{ name: string; legalEntity: string; address: string; frequency: string; currency: string; cycleStartDay: number; cycleEndDay: number; processingDay: number; active: boolean }>, token: string) =>
    fetch(`${BASE}/pay-groups/${id}`, { method: 'PATCH', headers: authHeaders(token), body: JSON.stringify(payload) }).then(handle<PayGroupResponse>),

  // Keka restyle — Filing Details (§3.8): Income Tax/PF/ESI, one row per pay group.
  getFilingDetails: (payGroupId: string, token: string) =>
    fetch(`${BASE}/pay-groups/${payGroupId}/filing-details`, { headers: bearerOnly(token) }).then(handle<PayGroupFilingDetailsResponse>),

  updateFilingDetails: (payGroupId: string, payload: {
    pan?: string; tan?: string; tanCircleNumber?: string; citTdsLocation?: string; form130Signatory?: string;
    signatoryDesignation?: string; signatoryFatherName?: string; pfEstablishmentId?: string; esiEstablishmentId?: string;
  }, token: string) =>
    fetch(`${BASE}/pay-groups/${payGroupId}/filing-details`, { method: 'PUT', headers: authHeaders(token), body: JSON.stringify(payload) }).then(handle<PayGroupFilingDetailsResponse>),

  // Keka restyle — "PT Registered states"/"Registered PT Locations" (§3.8).
  listPtLocations: (payGroupId: string, token: string) =>
    fetch(`${BASE}/pay-groups/${payGroupId}/pt-locations`, { headers: bearerOnly(token) }).then(handle<PtRegisteredLocationResponse[]>),

  createPtLocation: (payGroupId: string, payload: {
    stateName: string; locationName: string; establishmentId?: string; registrationDate?: string;
    signatory?: string; signatoryDesignation?: string; signatoryFatherName?: string;
  }, token: string) =>
    fetch(`${BASE}/pay-groups/${payGroupId}/pt-locations`, { method: 'POST', headers: authHeaders(token), body: JSON.stringify(payload) }).then(handle<PtRegisteredLocationResponse>),

  updatePtLocation: (payGroupId: string, id: string, payload: {
    stateName: string; locationName: string; establishmentId?: string; registrationDate?: string;
    signatory?: string; signatoryDesignation?: string; signatoryFatherName?: string;
  }, token: string) =>
    fetch(`${BASE}/pay-groups/${payGroupId}/pt-locations/${id}`, { method: 'PUT', headers: authHeaders(token), body: JSON.stringify(payload) }).then(handle<PtRegisteredLocationResponse>),

  deletePtLocation: (payGroupId: string, id: string, token: string) =>
    fetch(`${BASE}/pay-groups/${payGroupId}/pt-locations/${id}`, { method: 'DELETE', headers: authHeaders(token) }).then(res => {
      if (!res.ok) throw new Error(`Request failed (${res.status})`);
    }),

  // Keka restyle — Configure Payslip Settings (§3.9). Genuinely read by the PDF renderer
  // (PayslipService#toModel) — a pay group with no row renders exactly as it always has.
  getPayslipSettings: (payGroupId: string, token: string) =>
    fetch(`${BASE}/pay-groups/${payGroupId}/payslip-settings`, { headers: bearerOnly(token) }).then(handle<PayslipSettingsResponse>),

  updatePayslipSettings: (payGroupId: string, payload: {
    passwordProtected: boolean; documentHeaderText?: string; footerText?: string;
    logoAlignment?: 'LEFT' | 'RIGHT'; logoSize?: number; logoShape?: 'SQUARE' | 'CIRCLE'; excludeNaFields?: boolean;
    earningsHeading?: string; deductionsHeading?: string;
    includeLeaveSummary?: boolean; includeArrearBreakup?: boolean;
    includeYtdColumn?: boolean; includeEmployerContributions?: boolean;
    payslipFields?: PayslipFieldKey[];
  }, token: string) =>
    fetch(`${BASE}/pay-groups/${payGroupId}/payslip-settings`, { method: 'PUT', headers: authHeaders(token), body: JSON.stringify(payload) }).then(handle<PayslipSettingsResponse>),

  payslipLogoUrl: (payGroupId: string) => `${BASE}/pay-groups/${payGroupId}/payslip-settings/logo`,

  uploadPayslipLogo: (payGroupId: string, file: File, token: string) => {
    const form = new FormData();
    form.append('file', file);
    return fetch(`${BASE}/pay-groups/${payGroupId}/payslip-settings/logo`, {
      method: 'POST', headers: bearerOnly(token), body: form,
    }).then(handle<PayslipSettingsResponse>);
  },

  removePayslipLogo: (payGroupId: string, token: string) =>
    fetch(`${BASE}/pay-groups/${payGroupId}/payslip-settings/logo`, { method: 'DELETE', headers: authHeaders(token) })
      .then(handle<PayslipSettingsResponse>),

  // Keka restyle — Import Financial Information (§3.4). The import wizard calls the per-employee
  // form once per valid row, same loop pattern as the salary import.
  getEmployeeFinancialDetails: (employeeId: string, token: string) =>
    fetch(`${BASE}/employees/${employeeId}/financial-details`, { headers: bearerOnly(token) }).then(handle<EmployeeFinancialDetailsResponse>),

  updateEmployeeFinancialDetails: (employeeId: string, payload: Partial<{
    bankAccountNumber: string; bankName: string; bankIfsc: string; panNumber: string; uanNumber: string; esiNumber: string;
  }>, token: string) =>
    fetch(`${BASE}/employees/${employeeId}/financial-details`, { method: 'PUT', headers: authHeaders(token), body: JSON.stringify(payload) }).then(handle<EmployeeFinancialDetailsResponse>),

  // Keka restyle — "Financial Information" report (§3.6): every employee in one table.
  /** US-F03 — "Missing bank details" list (Super Admin). */
  listMissingBankDetails: (token: string) =>
    fetch(`${BASE}/employees/missing-bank-details`, { headers: bearerOnly(token) })
      .then(handle<{ employeeId: string; employeeCode: string; employeeName: string; missingFields: string[] }[]>),

  // TX-03 - the tax settings payroll screens read
  taxSettings: (token: string) =>
    fetch(`${BASE}/tax-settings`, { headers: bearerOnly(token) }).then(handle<{ professionalTaxEnabled: boolean }>),

  listAllFinancialDetails: (token: string) =>
    fetch(`${BASE}/employees/financial-details`, { headers: bearerOnly(token) }).then(handle<EmployeeFinancialDetailsResponse[]>),

  // US-C20 — Salary Component catalog (full CRUD; previously only wrapped for reading)
  createSalaryComponent: (payload: { name: string; type: string; taxable?: boolean; exemptNewRegime?: boolean; paidOutsideAnnual?: boolean; includeInTax?: boolean; taxSection?: string; includedInCtc?: boolean; shownOnPayslip?: boolean; prorateOnLop?: boolean }, token: string) =>
    fetch(`${BASE}/salary-components`, { method: 'POST', headers: authHeaders(token), body: JSON.stringify(payload) }).then(handle<SalaryComponentCatalogResponse>),

  updateSalaryComponent: (id: string, payload: Partial<{ name: string; type: string; taxable: boolean; exemptNewRegime: boolean; paidOutsideAnnual: boolean; includeInTax: boolean; taxSection: string; includedInCtc: boolean; shownOnPayslip: boolean; prorateOnLop: boolean; active: boolean; accountingCode: string }>, token: string) =>
    fetch(`${BASE}/salary-components/${id}`, { method: 'PATCH', headers: authHeaders(token), body: JSON.stringify(payload) }).then(handle<SalaryComponentCatalogResponse>),

  // Keka's "Order of components" screen (§3.8) — the full catalog's ids in the desired order;
  // the backend assigns displayOrder = index in one transaction.
  reorderSalaryComponents: (orderedIds: string[], token: string) =>
    fetch(`${BASE}/salary-components/order`, { method: 'PATCH', headers: authHeaders(token), body: JSON.stringify({ orderedIds }) }).then(handle<SalaryComponentCatalogResponse[]>),

  // US-C13 — Statutory Rules (config/versioning only — see StatutoryRuleResponse's own doc comment)
  listStatutoryRules: (token: string) =>
    fetch(`${BASE}/statutory-rules`, { headers: bearerOnly(token) }).then(handle<StatutoryRuleResponse[]>),

  getStatutoryRuleHistory: (country: string, ruleType: string, token: string) =>
    fetch(`${BASE}/statutory-rules/history?${new URLSearchParams({ country, ruleType }).toString()}`, { headers: bearerOnly(token) }).then(handle<StatutoryRuleResponse[]>),

  createOrReviseStatutoryRule: (payload: { country: string; ruleType: string; slabConfig: string; effectiveFrom: string }, token: string) =>
    fetch(`${BASE}/statutory-rules`, { method: 'POST', headers: authHeaders(token), body: JSON.stringify(payload) }).then(handle<StatutoryRuleResponse>),

  // Safety check: a Location with employees whose Country doesn't match any configured rule.
  getLocationCountryMismatches: (token: string) =>
    fetch(`${BASE}/statutory-rules/location-mismatches`, { headers: bearerOnly(token) }).then(handle<LocationCountryMismatchResponse[]>),
};
