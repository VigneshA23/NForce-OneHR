import { API_ORIGIN } from './config';
import { confirmationQuery, highRiskErrorFrom, withHighRiskConfirm } from '../lib/highRisk';
const BASE = `${API_ORIGIN}/api`;

function authHeaders(token: string) {
  return { 'Content-Type': 'application/json', Authorization: `Bearer ${token}` };
}

async function handle<T>(res: Response): Promise<T> {
  let body: unknown = null;
  try { body = await res.json(); } catch { /* empty / non-json */ }
  // 428: a high-risk change (fenced / high-sensitivity permissions, the Super Admin role) — withHighRiskConfirm asks for a reason.
  const highRisk = highRiskErrorFrom(res.status, body);
  if (highRisk) throw highRisk;
  if (!res.ok) throw new Error((body as { message?: string } | null)?.message ?? `Request failed (${res.status})`);
  return body as T;
}

/** Mirrors backend RoleDtos — see RoleController. */
export interface Grant { module: string; action: string; scope: string; }

export interface RoleSummary {
  id: number;
  code: string;
  name: string;
  description: string | null;
  system: boolean;
  active: boolean;
  /** False for Super Admin — its permissions are locked. */
  permissionsEditable: boolean;
  /** False for every system role — name/description/status/delete are fixed. */
  metadataEditable: boolean;
  userCount: number;
  permissionCount: number;
  createdAt: string;
  updatedAt: string;
  /** Optimistic-lock version — sent back on every edit; a stale one gets a 409 "changed by someone else". */
  version: number;
}

export interface RoleMember { userId: string; fullName: string; email: string; employeeCode: string | null; active: boolean; }

export interface RoleDetail { role: RoleSummary; grants: Grant[]; members: RoleMember[]; }

/** `configurable: false` = still governed by role-code logic on the server; shown read-only. */
export interface CatalogueModule { code: string; name: string; configurable: boolean; actions: string[]; }

/** An action of a permission node and the scope range the backend evaluates for it (OWN < TEAM < ALL). */
export interface CatalogueAction { action: string; minScope: string; maxScope: string; }

/**
 * Module > Submodule > Section tree (GET /permissions/catalogue/tree). Only a leaf (non-empty `actions`)
 * holds grants - parents are grouping; `configurable: false` = read-only in the editor; `sensitive` = HIGH impact.
 */
export interface CatalogueNode {
  code: string;
  name: string;
  type: 'MODULE' | 'SUBMODULE' | 'SECTION';
  description: string;
  sensitive: boolean;
  configurable: boolean;
  actions: CatalogueAction[];
  children: CatalogueNode[];
  /** Frontend presentation only (never sent by the backend): why a row has nothing to tick, e.g. "Available to every signed-in user". */
  note?: string;
}

/** A Manager whose role was auto-granted before V269 and kept as explicit, listed for administrative review. */
export interface ConvertedManager {
  userId: string; fullName: string; email: string; employeeCode: string | null;
  autoGrantedAt: string | null; holdsManagerNow: boolean;
  directReportsAtConversion: number; directReportsNow: number; reviewedAt: string | null;
}

export interface RoleRef { id: number; code: string; name: string; system: boolean; active: boolean; /** @deprecated MANAGER is no longer granted automatically; always false. */ autoGranted?: boolean; }

/** One audited change to a role; `added`/`removed` are "module:ACTION:SCOPE" strings (permission edits only). */
export interface RoleHistoryEntry {
  id: number; occurredAt: string; action: string; actorName: string | null; summary: string; added: string[]; removed: string[];
  /** Set on saved versions only; null for membership changes, which are audited but not restore points. */
  versionNo: number | null;
  reason: string | null;
  /** True for every saved version except the newest (restoring the current state would change nothing). */
  restorable: boolean;
}

/** `skipped`: authorities in the restored version that no longer exist or can no longer be configured. */
export interface RoleRestoreResult { role: RoleDetail; skipped: string[]; }

/** A user who holds a permission through an active role, at the widest scope any of those roles grants. */
export interface PermissionHolder { userId: string; fullName: string; email: string; active: boolean; scope: string; roles: string[]; }

/** Per-user outcome of a bulk membership change. */
export interface BulkMemberResult { userId: string; name: string; ok: boolean; message: string; }

export interface EffectiveGrant { module: string; moduleName: string; action: string; scope: string; sources: string[]; }

export interface UserRoles { userId: string; fullName: string; email: string; roles: RoleRef[]; effective: EffectiveGrant[]; }

export const rolesApi = {
  list: (token: string) =>
    fetch(`${BASE}/roles`, { headers: authHeaders(token) }).then(handle<RoleSummary[]>),

  get: (id: number, token: string) =>
    fetch(`${BASE}/roles/${id}`, { headers: authHeaders(token) }).then(handle<RoleDetail>),

  catalogue: (token: string) =>
    fetch(`${BASE}/permissions/catalogue`, { headers: authHeaders(token) }).then(handle<CatalogueModule[]>),

  catalogueTree: (token: string) =>
    fetch(`${BASE}/permissions/catalogue/tree`, { headers: authHeaders(token) }).then(handle<CatalogueNode[]>),

  convertedManagers: (token: string) =>
    fetch(`${BASE}/roles/converted-managers`, { headers: authHeaders(token) }).then(handle<ConvertedManager[]>),

  markConvertedManagerReviewed: (userId: string, token: string) =>
    fetch(`${BASE}/roles/converted-managers/${userId}/reviewed`, { method: 'POST', headers: authHeaders(token) }).then(handle<null>),

  // Writes below that can be high-risk go through withHighRiskConfirm: on 428 the app-wide dialog asks for a
  // reason and the request is re-sent once with { reason, confirmHighRisk: true }.
  create: (payload: { name: string; description?: string; grants: Grant[] }, token: string) =>
    withHighRiskConfirm(c => fetch(`${BASE}/roles`, { method: 'POST', headers: authHeaders(token), body: JSON.stringify({ ...payload, ...c }) }).then(handle<RoleDetail>)),

  update: (id: number, payload: { name: string; description?: string; version: number; reason?: string }, token: string) =>
    fetch(`${BASE}/roles/${id}`, { method: 'PUT', headers: authHeaders(token), body: JSON.stringify(payload) }).then(handle<RoleDetail>),

  setPermissions: (id: number, grants: Grant[], version: number, token: string, reason?: string) =>
    withHighRiskConfirm(c => fetch(`${BASE}/roles/${id}/permissions`, { method: 'PUT', headers: authHeaders(token),
      body: JSON.stringify({ grants, version, reason, ...c }) }).then(handle<RoleDetail>), { initialReason: reason }),

  /** Puts the role back to a saved version (Super Admin only). Saved as a new version; membership is untouched. */
  restore: (id: number, versionNo: number, version: number, reason: string | undefined, token: string) =>
    withHighRiskConfirm(c => fetch(`${BASE}/roles/${id}/versions/${versionNo}/restore`, { method: 'POST', headers: authHeaders(token),
      body: JSON.stringify({ version, reason, ...c }) }).then(handle<RoleRestoreResult>), { initialReason: reason }),

  setStatus: (id: number, active: boolean, version: number, token: string) =>
    fetch(`${BASE}/roles/${id}/status`, { method: 'PATCH', headers: authHeaders(token), body: JSON.stringify({ active, version }) }).then(handle<RoleDetail>),

  /** `removeFromUsers`: take the role off every holder first (each is signed out), then delete. */
  remove: (id: number, token: string, removeFromUsers = false) =>
    withHighRiskConfirm(c => fetch(`${BASE}/roles/${id}?removeFromUsers=${removeFromUsers}${confirmationQuery(c)}`,
      { method: 'DELETE', headers: authHeaders(token) }).then(handle<null>)),

  addMember: (id: number, userId: string, token: string) =>
    withHighRiskConfirm(c => fetch(`${BASE}/roles/${id}/members`, { method: 'POST', headers: authHeaders(token),
      body: JSON.stringify({ userId, ...c }) }).then(handle<RoleDetail>)),

  removeMember: (id: number, userId: string, token: string) =>
    withHighRiskConfirm(c => fetch(`${BASE}/roles/${id}/members/${userId}?${confirmationQuery(c).slice(1)}`,
      { method: 'DELETE', headers: authHeaders(token) }).then(handle<RoleDetail>)),

  history: (id: number, token: string) =>
    fetch(`${BASE}/roles/${id}/history`, { headers: authHeaders(token) }).then(handle<RoleHistoryEntry[]>),

  /** Reverse lookup: who holds module:action through an active role. */
  holders: (module: string, action: string, token: string) =>
    fetch(`${BASE}/permissions/holders?module=${encodeURIComponent(module)}&action=${encodeURIComponent(action)}`, { headers: authHeaders(token) }).then(handle<PermissionHolder[]>),

  /** Add or remove one role for several users; each user succeeds or fails on its own. */
  bulkMembers: (id: number, userIds: string[], remove: boolean, token: string) =>
    withHighRiskConfirm(c => fetch(`${BASE}/roles/${id}/members/bulk`, { method: 'POST', headers: authHeaders(token),
      body: JSON.stringify({ userIds, remove, ...c }) }).then(handle<BulkMemberResult[]>)),

  userRoles: (userId: string, token: string) =>
    fetch(`${BASE}/users/${userId}/roles`, { headers: authHeaders(token) }).then(handle<UserRoles>),

  setUserRoles: (userId: string, roleIds: number[], token: string) =>
    withHighRiskConfirm(c => fetch(`${BASE}/users/${userId}/roles`, { method: 'PUT', headers: authHeaders(token),
      body: JSON.stringify({ roleIds, ...c }) }).then(handle<UserRoles>)),
};
