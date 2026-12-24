import { API_ORIGIN } from './config';
const BASE = `${API_ORIGIN}/api`;

/** Mirrors backend's MyPermissionsResponse — module -> action -> the scopes actually granted
 *  (NOT cascaded: an ALL grant lists only "ALL" — see hasPermission's SCOPE_COVERAGE). */
export interface MyPermissionsResponse {
  primaryRole: string;
  roles: string[];
  permissions: Record<string, Partial<Record<string, string[]>>>;
  /** The subset granted by custom (non-system) roles — drives the "custom roles" view in the Roles & Permissions UI. Optional: a
   *  persisted response from before this field existed simply has none. */
  customRolePermissions?: Record<string, Partial<Record<string, string[]>>>;
  /** True for the 1–2 Account Owners (V346) — opens Account Governance. Being an owner grants no other permission. */
  accountOwner?: boolean;
  /** "module:ACTION" pairs an Account Owner fence governs: assigning them needs a delegation grant. */
  fencedPermissions?: string[];
  /** "module:ACTION" -> widest scope this user may assign or remove, from their active delegation grants. */
  delegablePermissions?: Record<string, string>;
  /** True when a custom role of theirs is a stage of the active expense approval rule: opens the Approval Center for those claims. */
  expenseStageApprover?: boolean;
}

/** One page that needs a permission: open when the user holds AT LEAST ONE of `requires` ("module:ACTION:SCOPE").
 *  Served from the backend's permission-catalogue.yml; every page not listed is baseline self-service. */
export interface RouteRequirement {
  path: string;
  requires: string[];
}

export interface AccessCatalogue {
  routes: RouteRequirement[];
}

async function handle<T>(res: Response): Promise<T> {
  if (!res.ok) throw new Error('Request failed');
  return res.json() as Promise<T>;
}

export const meApi = {
  getPermissions: (token: string) =>
    fetch(`${BASE}/me/permissions`, {
      headers: { Authorization: `Bearer ${token}` },
    }).then(handle<MyPermissionsResponse>),
  getAccessCatalogue: (token: string) =>
    fetch(`${BASE}/me/access-catalogue`, {
      headers: { Authorization: `Bearer ${token}` },
    }).then(handle<AccessCatalogue>),
};
