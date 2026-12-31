import { API_ORIGIN } from './config';
const BASE = `${API_ORIGIN}/api/exit`;

function authHeaders(token: string) {
  return { 'Content-Type': 'application/json', Authorization: `Bearer ${token}` };
}

async function handle<T>(res: Response): Promise<T> {
  let body: { message?: string } = {};
  try { body = await res.json(); } catch { /* empty / non-json body */ }
  if (!res.ok) throw new Error(body.message ?? `Request failed (${res.status})`);
  return body as T;
}

const get = <T>(path: string, token: string) => fetch(`${BASE}${path}`, { headers: authHeaders(token) }).then(handle<T>);
export interface PendingOnboardingItem { id: string; label: string }

const send = <T>(method: string, path: string, token: string, body?: unknown) =>
  fetch(`${BASE}${path}`, { method, headers: authHeaders(token), body: body === undefined ? undefined : JSON.stringify(body) }).then(handle<T>);

export type ExitStatus = 'PENDING_MANAGER' | 'UNDER_DISCUSSION' | 'PENDING_HR' | 'APPROVED' | 'CLEARANCE_COMPLETED' | 'REJECTED' | 'WITHDRAWN' | 'COMPLETED';
export type ExitType = 'RESIGNATION' | 'TERMINATION' | 'ABSCONDING' | 'RETIREMENT' | 'CONTRACT_END' | 'DEATH';
export type ReasonCategory = 'BETTER_OPPORTUNITY' | 'HIGHER_STUDIES' | 'RELOCATION' | 'PERSONAL' | 'HEALTH' | 'OTHER';
export type ShortfallDecision = 'WAIVE' | 'RECOVER';
export type WithdrawalStatus = 'NONE' | 'PENDING_MANAGER' | 'PENDING_HR' | 'REJECTED';
/** What the signed-in viewer may do with a case right now. */
export type ExitAction = 'WITHDRAW' | 'MANAGER_DECIDE' | 'MANAGER_WITHDRAWAL' | 'HR_APPROVE' | 'HR_REJECT' | 'HR_WITHDRAWAL' | 'RELEASE_FNF';

export interface ExitAccess { defaultView: 'my-request' | 'team' | 'org'; me: boolean; team: boolean; org: boolean }

export interface ResignPreview {
  resignationDate: string; noticeDays: number; probation: boolean; calculatedLwd: string;
  personalEmail: string | null; personalPhone: string | null;
}

export interface ExitCase {
  id: string; employeeUserId: string; employeeCode: string | null; employeeName: string; departmentName: string | null;
  managerName: string | null; status: ExitStatus; exitType: ExitType;
  /** Null for managers above the direct manager, who follow the exit without the reason or contact details. */
  reasonCategory: ReasonCategory | null;
  reasonDetail: string | null; reasonCode: string | null; resignationDate: string; probation: boolean; noticeDays: number;
  calculatedLwd: string; requestedLwd: string | null; managerLwd: string | null; finalLwd: string | null; lwdLocked: boolean;
  shortfallDays: number; personalEmail: string | null; personalPhone: string | null; letterName: string | null;
  managerDecision: string | null; managerComment: string | null; rehireEligible: boolean | null;
  shortfallRecommendation: ShortfallDecision | null; hrComment: string | null; shortfallDecision: ShortfallDecision | null;
  escalated: boolean; withdrawalStatus: WithdrawalStatus; withdrawalReason: string | null;
  withdrawalManagerComment: string | null; withdrawalHrComment: string | null; actions: ExitAction[];
  clearanceTotal: number; clearanceCleared: number; createdAt: string;
  notice: NoticeSettlement | null;
  initiatedByHr: boolean; immediate: boolean; immediateEffect: boolean; absentSince: string | null;
  noticesSentDates: string[]; fnfHold: boolean; fnfHoldReason: string | null; fnfReleasedAt: string | null;
  fnfReleaseComment: string | null; accessRevokeOn: string | null; clearanceCompletedAt: string | null;
  /** The viewer is the employee this exit is about; nobody can act on their own exit as HR. */
  ownCase: boolean;
}

/** US-E06: notice served, shortfall and the recovery that goes to Final Settlement. Amounts are null for viewers who may not see them. */
export interface NoticeSettlement {
  servedDays: number; policyNoticeDays: number; shortfallDays: number; leaveAdjustedDays: number; netShortfallDays: number;
  basis: 'BASIC' | 'GROSS' | null; perDayPay: number | null; recoveryAmount: number | null; waived: boolean; waiverReason: string | null;
  waivedBy: string | null; waivedAt: string | null; payMissing: boolean;
}

export interface ExitEvent { event: string; note: string | null; actorName: string | null; at: string }
export type ClearanceStatus = 'PENDING' | 'CLEARED' | 'DUES_FOUND' | 'CANCELLED';
/** remarks and duesAmount are null when the employee is the viewer (they see the status only). */
export interface ClearanceTask {
  id: string; department: string; title: string; status: ClearanceStatus; clearedAt: string | null; ownerName: string | null;
  dueDate: string | null; overdue: boolean; remarks: string | null; duesAmount: number | null; tracksAssets: boolean;
}
export interface MyClearanceTask { task: ClearanceTask; caseId: string; employeeName: string; employeeCode: string | null; lastWorkingDay: string | null }
export interface AssetReturn {
  id: string; assetId: number; assetTag: string | null; category: string | null; brand: string | null; model: string | null;
  serialNumber: string | null; status: 'PENDING' | 'RETURNED' | 'LOST' | 'DAMAGED'; returnCondition: string | null;
  returnedOn: string | null; recoveryAmount: number | null; remarks: string | null;
}
export interface ClearanceTemplateItem { id?: string; department: string; title: string; dueDaysBeforeLwd: number; tracksAssets: boolean; autoKey: string | null; active: boolean }
export interface ClearanceOwner { department: string; userId: string; userName?: string }

export interface InterviewQuestion { id?: string; position?: number; kind: 'RATING' | 'TEXT'; category: string | null; prompt: string; required: boolean; active: boolean }
export interface InterviewState { state: 'UNAVAILABLE' | 'NOT_OPEN' | 'OPEN' | 'SUBMITTED'; opensOn: string | null; submittedAt: string | null; questions: InterviewQuestion[] }
export interface InterviewAnswerInput { questionId: string; rating?: number | null; text?: string | null }
export interface InterviewResponse { submittedAt: string; answers: { prompt: string; kind: 'RATING' | 'TEXT'; category: string | null; rating: number | null; text: string | null }[] }
export interface InterviewSummary {
  responses: number; hidden: boolean; minGroup: number;
  questions: { prompt: string; kind: 'RATING' | 'TEXT'; category: string | null; answered: number; average: number | null; distribution: Record<string, number>; comments: string[] }[];
}
export interface LeaveBalance { leaveType: string; total: number; used: number; remaining: number }
export interface ExitCaseDetail { exitCase: ExitCase; timeline: ExitEvent[]; clearance: ClearanceTask[]; leaveBalances: LeaveBalance[] }
export interface MyExit { active: ExitCaseDetail | null; history: ExitCase[]; canResign: boolean; preview: ResignPreview }

export interface ExitSettings {
  noticeDaysConfirmed: number; noticeDaysProbation: number; managerSlaDays: number; buyoutBasis: 'BASIC' | 'GROSS';
  allowLeaveAdjustment: boolean; leaveAdjustTypeId: string | null; retirementAge: number; interviewWindowDays: number;
  encashBasis: 'BASIC' | 'BASIC_DA'; encashDivisor: number; encashMaxDays: number | null;
  gratuityEnabled: boolean; gratuityMinYears: number; gratuityRoundUpDays: number; gratuityDivisor: number; gratuityDays: number; gratuityCap: number;
  fnfPaymentDays: number; exAccessDays: number; reasonCodes: string[]; updatedAt: string;
}
export interface ExitDashboard {
  active: number; pendingManager: number; underDiscussion: number; pendingHr: number; serving: number;
  escalated: number; withdrawalRequests: number; byStatus: Record<string, number>;
}

export interface ResignInput {
  reasonCategory: ReasonCategory; reasonDetail: string; requestedLwd?: string | null; personalEmail: string; personalPhone: string;
}
export interface ManagerDecisionInput {
  action: 'APPROVE' | 'HOLD' | 'REJECT'; comment?: string; lwd?: string | null; rehireEligible?: boolean | null;
  shortfallRecommendation?: ShortfallDecision | null;
}
export interface HrApproveInput {
  finalLwd?: string | null; exitType?: ExitType; reasonCode?: string; shortfallDecision?: ShortfallDecision | null;
  comment?: string; confirmPastLwd?: boolean; waiverReason?: string; adjustLeave?: boolean;
}
export interface InitiateInput {
  employeeUserId: string; exitType: ExitType; reasonDetail: string; reasonCode?: string; lwd?: string | null; noticeDate?: string | null;
  immediateEffect?: boolean; absentSince?: string | null; noticesSentDates?: string[];
  shortfallDecision?: ShortfallDecision | null; confirmPastLwd?: boolean;
}

// ---- US-E11 F&F
export interface FnfLine { id: string; lineType: string; direction: 'EARNING' | 'DEDUCTION'; description: string; amount: number; manual: boolean }
export interface FnfSheet {
  caseId: string; employeeName: string | null; employeeCode: string | null; lastWorkingDay: string | null;
  status: 'NOT_STARTED' | 'DRAFT' | 'FINALIZED'; calculated: boolean; earnings: FnfLine[]; deductions: FnfLine[];
  totalEarnings: number; totalDeductions: number; netAmount: number; recoverable: boolean; netLabel: string;
  paymentDate: string | null; calculatedAt: string | null; finalizedAt: string | null; reopenCount: number; reopenReason: string | null;
  onHold: boolean; canFinalize: boolean; warnings: string[];
}
// ---- US-E12 documents
export interface ExitDocument { id: string; docType: 'RELIEVING' | 'EXPERIENCE' | 'FNF_STATEMENT'; fileName: string; generatedAt: string; emailedAt: string | null; override: boolean }
export interface DocumentsState { documents: ExitDocument[]; canGenerate: boolean; experienceNeedsOverride: boolean; blockedReason: string | null }
// ---- US-E16 dashboard
export type ExitTile = 'ACTIVE' | 'PENDING_APPROVAL' | 'SERVING_NOTICE' | 'CLEARANCE_PENDING' | 'FNF_PENDING' | 'EXITED_THIS_MONTH';
export interface ReportTiles { active: number; pendingApproval: number; servingNotice: number; clearancePending: number; fnfPending: number; exitedThisMonth: number }
export interface ReportRow {
  id: string; employeeName: string; employeeCode: string | null; department: string | null; location: string | null; exitType: ExitType;
  status: ExitStatus; reason: string | null; resignationDate: string; lastWorkingDay: string | null; fnfStatus: string; clearanceTotal: number; clearanceCleared: number;
}
export interface ExitReport { tiles: ReportTiles; rows: ReportRow[] }
export interface ReportFilter { department?: string; location?: string; exitType?: string; status?: string; from?: string; to?: string; tile?: string }
export interface ExitAnalytics {
  year: number; byMonth: { month: string; exits: number; averageHeadcount: number; attritionPercent: number }[];
  byDepartment: { label: string; count: number }[]; byReason: { label: string; count: number }[]; byType: { label: string; count: number }[];
}
const query = (f: ReportFilter) => {
  const p = new URLSearchParams();
  Object.entries(f).forEach(([k, v]) => { if (v) p.set(k, v); });
  const qs = p.toString();
  return qs ? `?${qs}` : '';
};
async function download(token: string, path: string, fallbackName: string) {
  const res = await fetch(`${BASE}${path}`, { headers: { Authorization: `Bearer ${token}` } });
  if (!res.ok) throw new Error(`Could not download the file (${res.status})`);
  const cd = res.headers.get('Content-Disposition') ?? '';
  const name = /filename\*?=(?:UTF-8'')?"?([^";]+)"?/i.exec(cd)?.[1];
  const url = URL.createObjectURL(await res.blob());
  const a = document.createElement('a');
  a.href = url; a.download = name ? decodeURIComponent(name) : fallbackName; a.click();
  URL.revokeObjectURL(url);
}

export const exitApi = {
  access: (token: string) => get<ExitAccess>('/access', token),
  mine: (token: string) => get<MyExit>('/me', token),
  resign: (token: string, input: ResignInput, letter: File | null) => {
    const form = new FormData();
    form.append('request', new Blob([JSON.stringify(input)], { type: 'application/json' }));
    if (letter) form.append('letter', letter);
    return fetch(`${BASE}/me/resign`, { method: 'POST', headers: { Authorization: `Bearer ${token}` }, body: form }).then(handle<ExitCaseDetail>);
  },
  withdraw: (token: string, reason: string) => send<ExitCaseDetail>('POST', '/me/withdraw', token, { reason }),

  team: (token: string) => get<ExitCase[]>('/team', token),
  teamCase: (token: string, id: string) => get<ExitCaseDetail>(`/team/${id}`, token),
  decide: (token: string, id: string, input: ManagerDecisionInput) => send<ExitCaseDetail>('POST', `/team/${id}/decision`, token, input),
  decideWithdrawal: (token: string, id: string, approve: boolean, comment?: string) =>
    send<ExitCaseDetail>('POST', `/team/${id}/withdrawal`, token, { approve, comment }),

  dashboard: (token: string) => get<ExitDashboard>('/org/dashboard', token),
  orgCases: (token: string, status?: string, q?: string) => {
    const p = new URLSearchParams();
    if (status) p.set('status', status);
    if (q) p.set('q', q);
    const qs = p.toString();
    return get<ExitCase[]>(`/org/cases${qs ? `?${qs}` : ''}`, token);
  },
  orgCase: (token: string, id: string) => get<ExitCaseDetail>(`/org/cases/${id}`, token),
  approve: (token: string, id: string, input: HrApproveInput) => send<ExitCaseDetail>('POST', `/org/cases/${id}/approve`, token, input),
  reject: (token: string, id: string, comment: string) => send<ExitCaseDetail>('POST', `/org/cases/${id}/reject`, token, { comment }),
  hrWithdrawal: (token: string, id: string, approve: boolean, comment?: string) =>
    send<ExitCaseDetail>('POST', `/org/cases/${id}/withdrawal`, token, { approve, comment }),
  initiate: (token: string, input: InitiateInput, letter: File | null) => {
    const form = new FormData();
    form.append('request', new Blob([JSON.stringify(input)], { type: 'application/json' }));
    if (letter) form.append('letter', letter);
    return fetch(`${BASE}/org/initiate`, { method: 'POST', headers: { Authorization: `Bearer ${token}` }, body: form }).then(handle<ExitCaseDetail>);
  },
  retirementDate: (token: string, employeeUserId: string) =>
    get<{ dateOfBirth: string; retirementAge: number; retirementDate: string }>(`/org/retirement-date?employeeUserId=${employeeUserId}`, token),
  onboardingPending: (token: string, id: string) => send<PendingOnboardingItem[]>('GET', `/org/cases/${id}/onboarding-pending`, token),
  onboardingNotApplicable: (token: string, id: string, itemIds: string[]) =>
    send<PendingOnboardingItem[]>('POST', `/org/cases/${id}/onboarding-not-applicable`, token, itemIds),
  releaseFnf: (token: string, id: string, comment: string) => send<ExitCaseDetail>('POST', `/org/cases/${id}/release-fnf`, token, { comment }),

  // clearance (US-E08) and assets (US-E09)
  myClearance: (token: string) => get<MyClearanceTask[]>('/clearance/mine', token),
  updateClearance: (token: string, taskId: string, input: { status: 'PENDING' | 'CLEARED' | 'DUES_FOUND'; remarks?: string; duesAmount?: number | null }) =>
    send<ClearanceTask>('PUT', `/clearance/tasks/${taskId}`, token, input),
  assets: (token: string, caseId: string) => get<AssetReturn[]>(`/cases/${caseId}/assets`, token),
  markAsset: (token: string, returnId: string, input: { status: 'RETURNED' | 'LOST' | 'DAMAGED'; condition?: string; returnedOn?: string | null; recoveryAmount?: number | null; remarks?: string }) =>
    send<AssetReturn>('PUT', `/assets/${returnId}`, token, input),
  clearanceTemplate: (token: string) => get<ClearanceTemplateItem[]>('/org/clearance/template', token),
  saveClearanceTemplate: (token: string, items: ClearanceTemplateItem[]) => send<ClearanceTemplateItem[]>('PUT', '/org/clearance/template', token, items),
  clearanceOwners: (token: string) => get<ClearanceOwner[]>('/org/clearance/owners', token),
  saveClearanceOwners: (token: string, items: ClearanceOwner[]) =>
    send<ClearanceOwner[]>('PUT', '/org/clearance/owners', token, items.map(({ department, userId }) => ({ department, userId }))),

  // exit interview (US-E10)
  myInterview: (token: string) => get<InterviewState>('/me/interview', token),
  submitInterview: (token: string, answers: InterviewAnswerInput[]) => send<InterviewState>('POST', '/me/interview', token, { answers }),
  caseInterview: (token: string, id: string) => get<InterviewResponse | null>(`/org/cases/${id}/interview`, token),
  interviewSummary: (token: string) => get<InterviewSummary>('/org/interview/summary', token),
  interviewQuestions: (token: string) => get<InterviewQuestion[]>('/org/interview/questions', token),
  saveInterviewQuestions: (token: string, items: InterviewQuestion[]) => send<InterviewQuestion[]>('PUT', '/org/interview/questions', token, items),
  noticePreview: (token: string, id: string, p: { lwd?: string; decision?: string; adjustLeave?: boolean }) => {
    const q = new URLSearchParams();
    if (p.lwd) q.set('lwd', p.lwd);
    if (p.decision) q.set('decision', p.decision);
    if (p.adjustLeave !== undefined) q.set('adjustLeave', String(p.adjustLeave));
    return get<NoticeSettlement>(`/org/cases/${id}/notice?${q}`, token);
  },
  updateShortfall: (token: string, id: string, input: { decision: ShortfallDecision; waiverReason?: string; adjustLeave?: boolean }) =>
    send<ExitCaseDetail>('PUT', `/org/cases/${id}/shortfall`, token, input),
  settings: (token: string) => get<ExitSettings>('/org/settings', token),
  updateSettings: (token: string, input: Omit<ExitSettings, 'updatedAt'>) => send<ExitSettings>('PUT', '/org/settings', token, input),

  // F&F (US-E11)
  fnf: (token: string, id: string) => get<FnfSheet>(`/org/cases/${id}/fnf`, token),
  calculateFnf: (token: string, id: string) => send<FnfSheet>('POST', `/org/cases/${id}/fnf/calculate`, token),
  addFnfLine: (token: string, id: string, input: { kind: 'BONUS' | 'TDS' | 'MANUAL_EARNING' | 'MANUAL_DEDUCTION'; description: string; amount: number }) =>
    send<FnfSheet>('POST', `/org/cases/${id}/fnf/lines`, token, input),
  removeFnfLine: (token: string, id: string, lineId: string) => send<FnfSheet>('DELETE', `/org/cases/${id}/fnf/lines/${lineId}`, token),
  finalizeFnf: (token: string, id: string) => send<FnfSheet>('POST', `/org/cases/${id}/fnf/finalize`, token),
  reopenFnf: (token: string, id: string, reason: string) => send<FnfSheet>('POST', `/org/cases/${id}/fnf/reopen`, token, { reason }),

  // documents (US-E12)
  documents: (token: string, id: string) => get<DocumentsState>(`/org/cases/${id}/documents`, token),
  generateDocuments: (token: string, id: string, input: { includeExperience: boolean; overrideReason?: string }) =>
    send<DocumentsState>('POST', `/org/cases/${id}/documents`, token, input),
  myDocuments: (token: string) => get<ExitDocument[]>('/me/documents', token),
  downloadDocument: (token: string, doc: ExitDocument) => download(token, `/documents/${doc.id}/download`, doc.fileName),

  // reportees to reassign (US-E13)
  reportees: (token: string, id: string) => get<{ userId: string; name: string; code: string | null }[]>(`/org/cases/${id}/reportees`, token),

  // dashboard (US-E16)
  report: (token: string, f: ReportFilter) => get<ExitReport>(`/org/report${query(f)}`, token),
  exportReport: (token: string, f: ReportFilter) => download(token, `/org/report/export${query(f)}`, 'exits.xlsx'),
  analytics: (token: string, year?: number) => get<ExitAnalytics>(`/org/analytics${year ? `?year=${year}` : ''}`, token),

  /** Downloads the resignation letter (needs the bearer token, so not a plain link). */
  downloadLetter: async (token: string, id: string, name: string) => {
    const res = await fetch(`${BASE}/cases/${id}/letter`, { headers: { Authorization: `Bearer ${token}` } });
    if (!res.ok) throw new Error(`Could not download the letter (${res.status})`);
    const url = URL.createObjectURL(await res.blob());
    const a = document.createElement('a');
    a.href = url; a.download = name; a.click();
    URL.revokeObjectURL(url);
  },
};
