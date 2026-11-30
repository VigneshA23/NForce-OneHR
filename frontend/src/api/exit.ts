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
const send = <T>(method: string, path: string, token: string, body?: unknown) =>
  fetch(`${BASE}${path}`, { method, headers: authHeaders(token), body: body === undefined ? undefined : JSON.stringify(body) }).then(handle<T>);

export type ExitStatus = 'PENDING_MANAGER' | 'UNDER_DISCUSSION' | 'PENDING_HR' | 'APPROVED' | 'REJECTED' | 'WITHDRAWN' | 'COMPLETED';
export type ExitType = 'RESIGNATION' | 'TERMINATION' | 'ABSCONDING' | 'RETIREMENT' | 'CONTRACT_END' | 'DEATH';
export type ReasonCategory = 'BETTER_OPPORTUNITY' | 'HIGHER_STUDIES' | 'RELOCATION' | 'PERSONAL' | 'HEALTH' | 'OTHER';
export type ShortfallDecision = 'WAIVE' | 'RECOVER' | 'BUYOUT';
export type WithdrawalStatus = 'NONE' | 'PENDING_MANAGER' | 'PENDING_HR' | 'REJECTED';
/** What the signed-in viewer may do with a case right now. */
export type ExitAction = 'WITHDRAW' | 'MANAGER_DECIDE' | 'MANAGER_WITHDRAWAL' | 'HR_APPROVE' | 'HR_REJECT' | 'HR_WITHDRAWAL';

export interface ExitAccess { defaultView: 'my-request' | 'team' | 'org'; me: boolean; team: boolean; org: boolean }

export interface ResignPreview {
  resignationDate: string; noticeDays: number; probation: boolean; calculatedLwd: string;
  personalEmail: string | null; personalPhone: string | null;
}

export interface ExitCase {
  id: string; employeeUserId: string; employeeCode: string | null; employeeName: string; departmentName: string | null;
  managerName: string | null; status: ExitStatus; exitType: ExitType; reasonCategory: ReasonCategory;
  reasonDetail: string | null; reasonCode: string | null; resignationDate: string; probation: boolean; noticeDays: number;
  calculatedLwd: string; requestedLwd: string | null; managerLwd: string | null; finalLwd: string | null; lwdLocked: boolean;
  shortfallDays: number; personalEmail: string | null; personalPhone: string | null; letterName: string | null;
  managerDecision: string | null; managerComment: string | null; rehireEligible: boolean | null;
  shortfallRecommendation: ShortfallDecision | null; hrComment: string | null; shortfallDecision: ShortfallDecision | null;
  escalated: boolean; withdrawalStatus: WithdrawalStatus; withdrawalReason: string | null;
  withdrawalManagerComment: string | null; withdrawalHrComment: string | null; actions: ExitAction[];
  clearanceTotal: number; clearanceCleared: number; createdAt: string;
}

export interface ExitEvent { event: string; note: string | null; actorName: string | null; at: string }
export interface ClearanceTask { id: string; department: string; title: string; status: 'PENDING' | 'CLEARED' | 'CANCELLED'; clearedAt: string | null }
export interface LeaveBalance { leaveType: string; total: number; used: number; remaining: number }
export interface ExitCaseDetail { exitCase: ExitCase; timeline: ExitEvent[]; clearance: ClearanceTask[]; leaveBalances: LeaveBalance[] }
export interface MyExit { active: ExitCaseDetail | null; history: ExitCase[]; canResign: boolean; preview: ResignPreview }

export interface ExitSettings { noticeDaysConfirmed: number; noticeDaysProbation: number; managerSlaDays: number; updatedAt: string }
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
  comment?: string; confirmPastLwd?: boolean;
}
export interface InitiateInput {
  employeeUserId: string; exitType: ExitType; reasonDetail: string; reasonCode?: string; lwd: string;
  shortfallDecision?: ShortfallDecision | null; confirmPastLwd?: boolean;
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
  initiate: (token: string, input: InitiateInput) => send<ExitCaseDetail>('POST', '/org/initiate', token, input),
  settings: (token: string) => get<ExitSettings>('/org/settings', token),
  updateSettings: (token: string, input: Omit<ExitSettings, 'updatedAt'>) => send<ExitSettings>('PUT', '/org/settings', token, input),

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
