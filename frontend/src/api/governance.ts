import { API_ORIGIN } from './config';
import { highRiskErrorFrom } from '../lib/highRisk';

const BASE = `${API_ORIGIN}/api/governance`;

/**
 * Account Owner governance (backend V346, GovernanceController). Every endpoint is owner-only on the server;
 * every change needs `reason` (10–500 characters) and `confirmHighRisk: true`, which the Governance page
 * always collects up front.
 */

export type Scope = 'OWN' | 'TEAM' | 'ALL';

export interface OwnerView {
  userId: string; name: string; email: string; slot: number;
  nominatedBy: string | null; nominatedByName: string | null; nominatedAt: string; nominationReason: string | null;
  you: boolean;
}

export interface RuleView {
  module: string; moduleName: string; action: string;
  /** Widest scope Super Admins may exercise; null = not at all. */
  saMaxScope: Scope | null;
  minScope: Scope; maxScope: Scope;
  /** False = the rule sits outside the fence's areas/actions (added before V366); the fence can't be saved until it is fixed. */
  withinCoverage: boolean;
}

export interface Restriction { module: string; moduleName: string; action: string; allowedScope: Scope | null; exempt: boolean; }
/** `accountOwner`: an owner who holds Super Admin. No fence restricts them. */
export interface AffectedSuperAdmin { userId: string; name: string; email: string; restrictions: Restriction[]; accountOwner: boolean; }

export interface FenceView {
  code: string; name: string; description: string | null; version: number; updatedAt: string; updatedByName: string | null;
  rules: RuleView[]; superAdmins: AffectedSuperAdmin[];
  /** Catalogue node codes the fence covers; empty = every area (V366). */
  areas: string[];
  /** Action types the fence covers; empty = every action (V366). */
  actions: string[];
  /** Active exemptions / delegations on this fence's permissions (revoked if those permissions leave the fence). */
  exemptions: GrantView[]; delegations: GrantView[];
}

/** A catalogue node, for choosing the areas a fence covers. */
export interface AreaNode { code: string; name: string; children: AreaNode[]; }

/** A fence's own settings. On update, an omitted field keeps its current value. */
export interface FenceDetails { name?: string; description?: string; areas?: string[]; actions?: string[]; }

export interface GrantView {
  id: string; userId: string; userName: string; userEmail: string; module: string; moduleName: string; action: string;
  maxScope: Scope; reason: string; grantedBy: string | null; grantedByName: string | null; grantedAt: string;
}

export interface EventView {
  id: string; eventType: string; outcome: 'APPLIED' | 'REJECTED'; actorId: string | null; actorName: string | null;
  targetUserId: string | null; targetName: string | null; targetRoleId: number | null; fenceCode: string | null;
  permission: string | null; before: string | null; after: string | null; reason: string | null; createdAt: string;
  /** The fence's current name, or its code once deleted. */
  fenceName: string | null;
}

export interface Page<T> { content: T[]; totalElements: number; totalPages: number; number: number; size: number; }

export interface PermissionOption {
  module: string; moduleName: string; action: string; fenceCode: string | null; high: boolean; minScope: Scope; maxScope: Scope;
  /** The permission's catalogue node and its ancestors, root first: matched against a fence's areas. */
  areas: string[];
}

export interface UserOption { userId: string; name: string; email: string; superAdmin: boolean; accountOwner: boolean; }

export interface RuleInput { module: string; action: string; saMaxScope: Scope | null; }

export interface Confirmed { reason: string; confirmHighRisk: true; }

function headers(token: string) {
  return { 'Content-Type': 'application/json', Authorization: `Bearer ${token}` };
}

async function handle<T>(res: Response): Promise<T> {
  let body: unknown = null;
  try { body = await res.json(); } catch { /* empty body (204) */ }
  const highRisk = highRiskErrorFrom(res.status, body);
  if (highRisk) throw highRisk;
  if (!res.ok) throw new Error((body as { message?: string } | null)?.message ?? `Request failed (${res.status})`);
  return body as T;
}

const get = <T,>(path: string, token: string) => fetch(`${BASE}${path}`, { headers: headers(token) }).then(handle<T>);
const send = <T,>(method: string, path: string, token: string, body: unknown) =>
  fetch(`${BASE}${path}`, { method, headers: headers(token), body: JSON.stringify(body) }).then(handle<T>);

export const governanceApi = {
  owners: (token: string) => get<OwnerView[]>('/owners', token),
  nominate: (userId: string, c: Confirmed, token: string) => send<OwnerView>('POST', '/owners', token, { userId, ...c }),
  removeOwner: (userId: string, c: Confirmed, token: string) => send<null>('POST', `/owners/${userId}/remove`, token, c),

  fences: (token: string) => get<FenceView[]>('/fences', token),
  areas: (token: string) => get<AreaNode[]>('/areas', token),
  createFence: (details: Required<Pick<FenceDetails, 'name'>> & FenceDetails, rules: RuleInput[], c: Confirmed, token: string) =>
    send<FenceView>('POST', '/fences', token, { ...details, rules, ...c }),
  updateFence: (code: string, rules: RuleInput[], expectedVersion: number, c: Confirmed, token: string, details: FenceDetails = {}) =>
    send<FenceView>('PUT', `/fences/${encodeURIComponent(code)}`, token, { ...details, rules, expectedVersion, ...c }),
  deleteFence: (code: string, expectedVersion: number, c: Confirmed, token: string) =>
    send<null>('POST', `/fences/${encodeURIComponent(code)}/delete`, token, { expectedVersion, ...c }),

  exemptions: (token: string) => get<GrantView[]>('/exemptions', token),
  grantExemption: (g: { userId: string; module: string; action: string; maxScope: Scope }, c: Confirmed, token: string) =>
    send<GrantView>('POST', '/exemptions', token, { ...g, ...c }),
  revokeExemption: (id: string, c: Confirmed, token: string) => send<null>('POST', `/exemptions/${id}/revoke`, token, c),

  delegations: (token: string) => get<GrantView[]>('/delegations', token),
  grantDelegation: (g: { userId: string; module: string; action: string; maxScope: Scope }, c: Confirmed, token: string) =>
    send<GrantView>('POST', '/delegations', token, { ...g, ...c }),
  revokeDelegation: (id: string, c: Confirmed, token: string) => send<null>('POST', `/delegations/${id}/revoke`, token, c),

  events: (token: string, filter: { type?: string; outcome?: string; page?: number; size?: number } = {}) => {
    const q = new URLSearchParams();
    if (filter.type) q.set('type', filter.type);
    if (filter.outcome) q.set('outcome', filter.outcome);
    q.set('page', String(filter.page ?? 0));
    q.set('size', String(filter.size ?? 50));
    return get<Page<EventView>>(`/events?${q}`, token);
  },
  permissions: (token: string) => get<PermissionOption[]>('/permissions', token),
  users: (token: string) => get<UserOption[]>('/users', token),
};
