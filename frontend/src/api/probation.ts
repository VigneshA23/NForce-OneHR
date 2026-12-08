import { API_ORIGIN } from './config';
const BASE = `${API_ORIGIN}/api/probation`;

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

export type ProbationStatus = 'NOT_APPLICABLE' | 'ON_PROBATION' | 'EXTENDED' | 'OVERDUE' | 'CONFIRMED';
export type ProbationFilter = 'ACTIVE' | 'ENDING_SOON' | 'OVERDUE' | 'CONFIRMED' | 'NOT_SET';

export interface ProbationSettings {
  enabled: boolean;
  defaultMonths: number;
  fullTimeMonths: number | null;
  partTimeMonths: number | null;
  contractMonths: number | null;
  internMonths: number | null;
  reminderDaysBefore: number;
  maxExtensions: number;
  autoConfirm: boolean;
}

export interface DefaultEndDate { probationEndDate: string | null; months: number; enabled: boolean }

export interface ProbationRow {
  userId: string; employeeCode: string | null; fullName: string; departmentName: string | null;
  designationName: string | null; employmentType: string | null; managerName: string | null;
  joiningDate: string | null; probationEndDate: string | null; confirmationDate: string | null;
  extensionCount: number; status: ProbationStatus; daysRemaining: number | null;
}

export interface ProbationStats { onProbation: number; endingSoon: number; overdue: number; confirmedLast30Days: number; notSet: number }

export interface ProbationEvent {
  id: string; event: 'SET' | 'REVISED' | 'EXTENDED' | 'CONFIRMED' | 'AUTO_CONFIRMED' | 'REMOVED';
  oldEndDate: string | null; newEndDate: string | null; confirmationDate: string | null;
  note: string | null; actorName: string | null; createdAt: string;
}

export interface ProbationDetail { probation: ProbationRow; maxExtensions: number; history: ProbationEvent[] }

export const probationApi = {
  settings: (token: string) => get<ProbationSettings>('/settings', token),
  updateSettings: (s: ProbationSettings, token: string) => send<ProbationSettings>('PUT', '/settings', token, s),
  defaultEndDate: (joiningDate: string, employmentType: string | undefined, token: string) =>
    get<DefaultEndDate>(`/default-end-date?joiningDate=${encodeURIComponent(joiningDate)}${employmentType ? `&employmentType=${encodeURIComponent(employmentType)}` : ''}`, token),
  list: (filter: ProbationFilter, token: string) =>
    get<{ rows: ProbationRow[]; stats: ProbationStats }>(`/employees?filter=${filter}`, token),
  detail: (userId: string, token: string) => get<ProbationDetail>(`/employees/${userId}`, token),
  setEndDate: (userId: string, probationEndDate: string | null, note: string | undefined, token: string) =>
    send<ProbationDetail>('PUT', `/employees/${userId}`, token, { probationEndDate, note }),
  extend: (userId: string, newEndDate: string, reason: string, token: string) =>
    send<ProbationDetail>('POST', `/employees/${userId}/extend`, token, { newEndDate, reason }),
  confirm: (userId: string, confirmationDate: string, note: string | undefined, token: string) =>
    send<ProbationDetail>('POST', `/employees/${userId}/confirm`, token, { confirmationDate, note }),
};

export const PROBATION_STATUS_LABEL: Record<ProbationStatus, string> = {
  NOT_APPLICABLE: 'Not on probation',
  ON_PROBATION: 'On probation',
  EXTENDED: 'Probation extended',
  OVERDUE: 'Confirmation pending',
  CONFIRMED: 'Confirmed',
};

/** Pill colour for a status (design tokens). */
export const PROBATION_STATUS_TONE: Record<ProbationStatus, string> = {
  NOT_APPLICABLE: 'var(--txt-mut)',
  ON_PROBATION: 'var(--info)',
  EXTENDED: 'var(--warn)',
  OVERDUE: 'var(--risk)',
  CONFIRMED: 'var(--ok)',
};
