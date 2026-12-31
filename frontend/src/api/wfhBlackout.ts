import { API_ORIGIN } from './config';

/** WFH-06: Work From Home blackout dates. HR manages them; the request form reads the ones that apply to the caller. */
const BASE = `${API_ORIGIN}/api/wfh-blackouts`;

function headers(token: string) {
  return { 'Content-Type': 'application/json', Authorization: `Bearer ${token}` };
}

async function handle<T>(res: Response): Promise<T> {
  let body: { message?: string } = {};
  try { body = await res.json(); } catch { /* no body */ }
  if (!res.ok) throw new Error(body.message ?? `Request failed (${res.status})`);
  return body as T;
}

export type BlackoutScopeType = 'ORGANISATION' | 'LOCATION' | 'DEPARTMENT';

export interface WfhBlackout {
  id: string;
  startDate: string;
  endDate: string;
  reason: string;
  scopeType: BlackoutScopeType;
  scopeId: string | null;
  scopeName: string;
  /** Approved WFH days from today on that fall in it. They are flagged to the managers, never cancelled. */
  flaggedCount: number;
  updatedAt: string | null;
}

export interface WfhBlackoutPayload {
  startDate: string;
  endDate: string;
  reason: string;
  scopeType: BlackoutScopeType;
  scopeId?: string | null;
}

/** A blackout that applies to the caller. */
export interface WfhBlackoutWindow {
  id: string;
  startDate: string;
  endDate: string;
  reason: string;
  scopeType: BlackoutScopeType;
  scopeName: string;
}

/** An approved request on a date a blackout now blocks. */
export interface WfhBlackoutFlag {
  requestId: string;
  employeeUserId: string;
  employeeName: string;
  date: string;
  mode: string | null;
  status: string;
  blackoutId: string;
  reason: string;
  scopeName: string;
}

export const wfhBlackoutApi = {
  list: (token: string) => fetch(BASE, { headers: headers(token) }).then(r => handle<WfhBlackout[]>(r)),
  create: (payload: WfhBlackoutPayload, token: string) =>
    fetch(BASE, { method: 'POST', headers: headers(token), body: JSON.stringify(payload) }).then(r => handle<WfhBlackout>(r)),
  update: (id: string, payload: WfhBlackoutPayload, token: string) =>
    fetch(`${BASE}/${id}`, { method: 'PUT', headers: headers(token), body: JSON.stringify(payload) }).then(r => handle<WfhBlackout>(r)),
  remove: (id: string, token: string) =>
    fetch(`${BASE}/${id}`, { method: 'DELETE', headers: headers(token) }).then(async r => { if (!r.ok) await handle(r); }),
  mine: (token: string, from?: string, to?: string) => {
    const q = new URLSearchParams();
    if (from) q.set('from', from);
    if (to) q.set('to', to);
    return fetch(`${BASE}/mine${q.toString() ? `?${q}` : ''}`, { headers: headers(token) }).then(r => handle<WfhBlackoutWindow[]>(r));
  },
  flagged: (token: string) => fetch(`${BASE}/flagged`, { headers: headers(token) }).then(r => handle<WfhBlackoutFlag[]>(r)),
};
