import { API_ORIGIN } from './config';

/**
 * WFH-05: office (anchor) days per team, department or location, the caller's own anchor days, and the weekly
 * hybrid roster. Days are java.time.DayOfWeek names such as TUESDAY.
 */
const BASE = `${API_ORIGIN}/api/wfh-anchor`;

function headers(token: string) {
  return { 'Content-Type': 'application/json', Authorization: `Bearer ${token}` };
}

async function handle<T>(res: Response): Promise<T> {
  let body: { message?: string } = {};
  try { body = await res.json(); } catch { /* no body */ }
  if (!res.ok) throw new Error(body.message ?? `Request failed (${res.status})`);
  return body as T;
}

export type AnchorScopeType = 'TEAM' | 'DEPARTMENT' | 'LOCATION';
export type WeekDay = 'MONDAY' | 'TUESDAY' | 'WEDNESDAY' | 'THURSDAY' | 'FRIDAY' | 'SATURDAY' | 'SUNDAY';
export const WEEK_DAYS: { key: WeekDay; short: string; long: string }[] = [
  { key: 'MONDAY', short: 'Mon', long: 'Monday' },
  { key: 'TUESDAY', short: 'Tue', long: 'Tuesday' },
  { key: 'WEDNESDAY', short: 'Wed', long: 'Wednesday' },
  { key: 'THURSDAY', short: 'Thu', long: 'Thursday' },
  { key: 'FRIDAY', short: 'Fri', long: 'Friday' },
  { key: 'SATURDAY', short: 'Sat', long: 'Saturday' },
  { key: 'SUNDAY', short: 'Sun', long: 'Sunday' },
];

export interface AnchorRule {
  id: string;
  scopeType: AnchorScopeType;
  scopeId: string;
  scopeName: string;
  days: WeekDay[];
  memberCount: number;
  updatedAt: string | null;
}

export interface AnchorScopeOption { id: string; name: string; memberCount: number }
export interface AnchorScopes {
  teams: AnchorScopeOption[];
  departments: AnchorScopeOption[];
  locations: AnchorScopeOption[];
  /** HR can set any scope; a manager only their own team. */
  canSetOrgWide: boolean;
}

/** One member on one day. OFF is a week-off or holiday; REMOTE is a REMOTE work-mode employee. */
export type RosterStatus = 'OFFICE' | 'WFH' | 'WFH_PENDING' | 'LEAVE' | 'OFF' | 'REMOTE';
export interface RosterCell { date: string; status: RosterStatus; anchor: boolean; fraction: number }
export interface RosterMember { userId: string; name: string; code: string; workMode: string; cells: RosterCell[] }
export interface RosterDay { date: string; dayName: string; anchor: boolean }
export interface RosterOccupancy { date: string; office: number; wfh: number; leave: number; off: number; remote: number; total: number }
export interface Roster {
  weekStart: string;
  weekEnd: string;
  scopeType: AnchorScopeType | 'ALL';
  scopeId: string | null;
  scopeName: string;
  anchorDays: WeekDay[];
  days: RosterDay[];
  members: RosterMember[];
  occupancy: RosterOccupancy[];
}

export const wfhAnchorApi = {
  rules: (token: string) => fetch(`${BASE}/rules`, { headers: headers(token) }).then(r => handle<AnchorRule[]>(r)),
  scopes: (token: string) => fetch(`${BASE}/scopes`, { headers: headers(token) }).then(r => handle<AnchorScopes>(r)),
  save: (scopeType: AnchorScopeType, scopeId: string, days: WeekDay[], token: string) =>
    fetch(`${BASE}/rules`, { method: 'PUT', headers: headers(token), body: JSON.stringify({ scopeType, scopeId, days }) }).then(r => handle<AnchorRule>(r)),
  remove: (id: string, token: string) =>
    fetch(`${BASE}/rules/${id}`, { method: 'DELETE', headers: headers(token) }).then(async r => { if (!r.ok) await handle(r); }),
  roster: (token: string, weekStart: string, scopeType?: string, scopeId?: string) => {
    const q = new URLSearchParams({ weekStart });
    if (scopeType) q.set('scopeType', scopeType);
    if (scopeId) q.set('scopeId', scopeId);
    return fetch(`${BASE}/roster?${q}`, { headers: headers(token) }).then(r => handle<Roster>(r));
  },
};
