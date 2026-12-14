import { API_ORIGIN } from './config';
const BASE = `${API_ORIGIN}/api/audit-logs`;

function authHeaders(token: string) {
  return { 'Content-Type': 'application/json', Authorization: `Bearer ${token}` };
}

async function handle<T>(res: Response): Promise<T> {
  let body: { message?: string } = {};
  try { body = await res.json(); } catch { /* non-json */ }
  if (!res.ok) throw new Error(body.message ?? `Request failed (${res.status})`);
  return body as T;
}

export type ActionCategory = 'HR_OPERATIONAL' | 'ACCESS_CONTROL';
export type ActionGroup = 'EMPLOYEE' | 'ATTENDANCE' | 'LEAVE' | 'EXPENSE' | 'ASSET' | 'ACCESS' | 'OTHER';

export interface AuditLogEntry {
  id: number;
  occurredAt: string;
  actorId: string | null;
  actorName: string | null;
  actorEmail: string | null;
  action: string;
  actionCategory: ActionCategory;
  actionGroup: ActionGroup;
  targetId: string | null;
  targetLabel: string;
  targetEmployeeCode: string | null; // affected employee's business id (e.g. "NF-00001"), for the Excel export — never a UUID
  // Populated only for actions where "affected user" is a set of employees rather than one
  // (penalization policy changes, leave plan changes) — null for every other action, where
  // targetLabel already covers it.
  affectedUsers: AffectedUser[] | null;
  // affectedUsers.length, or null when the affected user is one person (or, for a leave plan change logged before
  // the employees were recorded, unknown). Shown as a clickable count.
  affectedUserCount?: number | null;
  beforeState: string | null;
  afterState: string | null;
}

/** One employee an audit event affected (see AuditLogEntry.affectedUsers). */
export interface AffectedUser {
  userId: string;
  /** null when the employee record no longer exists. */
  fullName: string | null;
  employeeCode?: string | null;
}

export interface PagedAuditLogs {
  content: AuditLogEntry[];
  totalElements: number;
  totalPages: number;
  number: number;
  size: number;
}

export interface AuditLogStats {
  totalCount: number;
  todayCount: number;
  /** Keys: EMPLOYEE, ATTENDANCE, LEAVE, EXPENSE, ASSET, ACCESS (Super Admin only), OTHER. */
  byGroup: Record<string, number>;
}

export interface AuditLogFilters {
  targetSearch?: string;
  action?: string;
  group?: ActionGroup;
  from?: string; // yyyy-MM-dd
  to?: string;   // yyyy-MM-dd
}

function buildQuery(filters: AuditLogFilters, extra?: Record<string, string | number>): string {
  const params = new URLSearchParams();
  if (filters.targetSearch) params.set('targetSearch', filters.targetSearch);
  if (filters.action)       params.set('action', filters.action);
  if (filters.group)        params.set('group', filters.group);
  // Backend binds from/to as LocalDateTime — expand the date-only picker value to day bounds.
  if (filters.from)         params.set('from', `${filters.from}T00:00:00`);
  if (filters.to)           params.set('to', `${filters.to}T23:59:59`);
  if (extra) for (const [k, v] of Object.entries(extra)) params.set(k, String(v));
  const qs = params.toString();
  return qs ? `?${qs}` : '';
}

/** Filters of the Super Admin's org-wide "access changes" view. Without `from` the server uses the last 30 days. */
export interface AccessChangeFilters {
  actorSearch?: string;
  targetSearch?: string;
  action?: string;
  from?: string; // yyyy-MM-dd
  to?: string;   // yyyy-MM-dd
}

function accessChangeQuery(filters: AccessChangeFilters, extra?: Record<string, string | number>): string {
  const params = new URLSearchParams();
  if (filters.actorSearch)  params.set('actorSearch', filters.actorSearch);
  if (filters.targetSearch) params.set('targetSearch', filters.targetSearch);
  if (filters.action)       params.set('action', filters.action);
  if (filters.from)         params.set('from', `${filters.from}T00:00:00`);
  if (filters.to)           params.set('to', `${filters.to}T23:59:59`);
  if (extra) for (const [k, v] of Object.entries(extra)) params.set(k, String(v));
  const qs = params.toString();
  return qs ? `?${qs}` : '';
}

export const auditApi = {
  /** Org-wide role / permission / user-account changes by anyone (audit_security:VIEW:ALL). */
  accessChanges: (filters: AccessChangeFilters, page: number, size: number, token: string) =>
    fetch(`${BASE}/access-changes${accessChangeQuery(filters, { page, size })}`, { headers: authHeaders(token) })
      .then(handle<PagedAuditLogs>),

  /** Same filters, unpaginated (server-capped) — backs the export of exactly what is on screen. */
  exportAccessChanges: (filters: AccessChangeFilters, token: string) =>
    fetch(`${BASE}/access-changes/export${accessChangeQuery(filters)}`, { headers: authHeaders(token) })
      .then(handle<AuditLogEntry[]>),

  list: (filters: AuditLogFilters, page: number, size: number, token: string) =>
    fetch(`${BASE}${buildQuery(filters, { page, size })}`, { headers: authHeaders(token) })
      .then(handle<PagedAuditLogs>),

  stats: (filters: AuditLogFilters, token: string) =>
    fetch(`${BASE}/stats${buildQuery(filters)}`, { headers: authHeaders(token) })
      .then(handle<AuditLogStats>),

  // Unpaginated — backs the "export matches current filters exactly" requirement.
  exportAll: (filters: AuditLogFilters, token: string) =>
    fetch(`${BASE}/export${buildQuery(filters)}`, { headers: authHeaders(token) })
      .then(handle<AuditLogEntry[]>),
};
