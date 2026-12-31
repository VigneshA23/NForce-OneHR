import { API_ORIGIN } from './config';
const BASE = `${API_ORIGIN}/api/payroll/lop-reversals`;

async function handle<T>(res: Response): Promise<T> {
  let body: { message?: string } = {};
  try { body = await res.json(); } catch { /* non-json */ }
  if (!res.ok) throw new Error(body.message ?? `Request failed (${res.status})`);
  return body as T;
}

function get<T>(path: string, token: string) {
  return fetch(`${BASE}${path}`, { headers: { Authorization: `Bearer ${token}` } }).then(handle<T>);
}

function post<T>(path: string, token: string, body: unknown) {
  return fetch(`${BASE}${path}`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${token}` },
    body: JSON.stringify(body),
  }).then(handle<T>);
}

function qs(params: Record<string, string | undefined>) {
  const p = new URLSearchParams();
  Object.entries(params).forEach(([k, v]) => { if (v) p.set(k, v); });
  const s = p.toString();
  return s ? `?${s}` : '';
}

export type LopReversalStatus = 'PENDING' | 'APPROVED' | 'REJECTED' | 'PROCESSED';

export interface HistoricalLopRecord {
  payslipId: string; payrollRunId: string; employeeId: string; employeeName: string | null; employeeCode: string | null;
  payrollMonth: string; cycleStart: string; cycleEnd: string; lopDays: number; lopAmount: number; perDayAmount: number;
  payrollStatus: string; reversedDays: number; reversibleDays: number;
}

export interface LopReversalPreview {
  payslipId: string; originalLopDays: number; alreadyClaimedDays: number; reversibleDays: number;
  reversalDays: number | null; perDayAmount: number; reversalAmount: number;
}

export interface LopReversalSummary {
  id: string; employeeId: string; employeeName: string | null; employeeCode: string | null; payrollMonth: string;
  originalLopDays: number; reversalDays: number; reversalAmount: number; reason: string; status: LopReversalStatus;
  requestedBy: string; requestedByName: string | null; requestedAt: string; decidedByName: string | null;
  decidedAt: string | null; decisionComments: string | null;
}

export interface LopReversalDocument { id: string; fileName: string; contentType: string | null; uploadedByName: string | null; uploadedAt: string }

export interface LopReversalEvent {
  id: string; eventType: 'INITIATED' | 'APPROVED' | 'REJECTED' | 'PROCESSED'; actorId: string; actorName: string | null;
  reason: string | null; comments: string | null; reversalDays: number | null; adjustmentAmount: number | null; createdAt: string;
}

export interface LopReversalDetail {
  summary: LopReversalSummary; perDayAmount: number; cycleStart: string | null; cycleEnd: string | null;
  processedByName: string | null; processedAt: string | null; processingComments: string | null;
  /** Set when payroll pays this reversal as arrears; null when it does not. */
  arrearsStatus: 'PENDING' | 'APPLIED' | null;
  documents: LopReversalDocument[]; history: LopReversalEvent[];
}

export const lopReversalApi = {
  history: (token: string, f: { q?: string; employeeId?: string; month?: string }) =>
    get<HistoricalLopRecord[]>(`/history${qs(f)}`, token),
  preview: (token: string, payslipId: string, days: string) =>
    get<LopReversalPreview>(`/preview${qs({ payslipId, days })}`, token),
  initiate: (token: string, input: { payslipId: string; reversalDays: number; reason: string }, documents: File[]) => {
    const form = new FormData();
    form.append('request', new Blob([JSON.stringify(input)], { type: 'application/json' }));
    documents.forEach(d => form.append('documents', d));
    return fetch(BASE, { method: 'POST', headers: { Authorization: `Bearer ${token}` }, body: form }).then(handle<LopReversalDetail>);
  },
  list: (token: string, f: { employeeId?: string; month?: string; status?: string }) =>
    get<LopReversalSummary[]>(`${qs(f)}`, token),
  pending: (token: string) => get<LopReversalSummary[]>('/pending', token),
  get: (token: string, id: string) => get<LopReversalDetail>(`/${id}`, token),
  approve: (token: string, id: string, comments: string) => post<LopReversalDetail>(`/${id}/approve`, token, { comments }),
  reject: (token: string, id: string, comments: string) => post<LopReversalDetail>(`/${id}/reject`, token, { comments }),
  process: (token: string, id: string, comments: string) => post<LopReversalDetail>(`/${id}/process`, token, { comments }),
  downloadDocument: async (token: string, id: string, doc: LopReversalDocument) => {
    const res = await fetch(`${BASE}/${id}/documents/${doc.id}`, { headers: { Authorization: `Bearer ${token}` } });
    if (!res.ok) throw new Error(`Could not download the file (${res.status})`);
    const url = URL.createObjectURL(await res.blob());
    const a = document.createElement('a');
    a.href = url; a.download = doc.fileName; a.click();
    URL.revokeObjectURL(url);
  },
};
