import { API_ORIGIN } from './config';
import type { WfhPolicy } from './attendanceRequests';

const POLICIES = `${API_ORIGIN}/api/wfh-policies`;
const ASSIGN = `${API_ORIGIN}/api/wfh-policy-assignments`;

function authHeaders(token: string) {
  return { 'Content-Type': 'application/json', Authorization: `Bearer ${token}` };
}

async function handle<T>(res: Response): Promise<T> {
  let body: { message?: string } = {};
  try { body = await res.json(); } catch { /* empty body (DELETE) */ }
  if (!res.ok) throw new Error(body.message ?? `Request failed (${res.status})`);
  return body as T;
}

/** A policy as the list shows it: with how many employees are on it today. */
export type WfhPolicyListItem = WfhPolicy & { employeeCount?: number | null };

/** WFH-01 / WFH-02: HR keeps several Work From Home policies, one of them the org default. */
export const wfhPolicyApi = {
  list: (token: string) => fetch(POLICIES, { headers: authHeaders(token) }).then(r => handle<WfhPolicyListItem[]>(r)),
  get: (id: string, token: string) => fetch(`${POLICIES}/${id}`, { headers: authHeaders(token) }).then(r => handle<WfhPolicy>(r)),
  create: (policy: WfhPolicy, token: string) =>
    fetch(POLICIES, { method: 'POST', headers: authHeaders(token), body: JSON.stringify(policy) }).then(r => handle<WfhPolicy>(r)),
  update: (id: string, policy: WfhPolicy, token: string) =>
    fetch(`${POLICIES}/${id}`, { method: 'PUT', headers: authHeaders(token), body: JSON.stringify(policy) }).then(r => handle<WfhPolicy>(r)),
  makeDefault: (id: string, token: string) =>
    fetch(`${POLICIES}/${id}/default`, { method: 'POST', headers: authHeaders(token) }).then(r => handle<WfhPolicy>(r)),
  remove: (id: string, token: string) =>
    fetch(`${POLICIES}/${id}`, { method: 'DELETE', headers: authHeaders(token) }).then(r => handle<void>(r)),
};

// ── WFH-02: assignment ───────────────────────────────────────────────────────────────────────

/** How an employee ended up on a policy: assigned to them, by a rule, or the org default. */
export type WfhAssignmentSource = 'ALLOCATION' | 'RULE' | 'DEFAULT';
export type WfhAllocationStatus = 'CURRENT' | 'FUTURE' | 'HISTORICAL';

export interface WfhAllocation {
  id: string;
  employeeUserId: string;
  policyId: string;
  policyName: string;
  effectiveFrom: string;
  effectiveTo: string | null;
  status: WfhAllocationStatus;
  createdAt: string;
}

export interface WfhEmployeeRow {
  employeeUserId: string;
  employeeCode: string | null;
  fullName: string;
  active: boolean;
  departmentId: string | null;
  departmentName: string | null;
  locationId: string | null;
  locationName: string | null;
  policyId: string | null;
  policyName: string | null;
  source: WfhAssignmentSource | null;
  ruleName: string | null;
  currentAllocation: WfhAllocation | null;
  upcomingAllocation: WfhAllocation | null;
}

export interface WfhRuleStint {
  policyId: string;
  policyName: string;
  ruleName: string;
  effectiveFrom: string;
  effectiveTo: string | null;
}

export interface WfhEmployeeDetail {
  employee: WfhEmployeeRow;
  history: WfhAllocation[];
  ruleHistory: WfhRuleStint[];
}

export interface WfhResolution {
  date: string;
  policyId: string;
  policyName: string;
  source: WfhAssignmentSource;
  ruleName: string | null;
}

export interface WfhBulkResult {
  succeededIds: string[];
  failed: { employeeUserId: string; reason: string }[];
}

export interface WfhAllocationInput { policyId: string; effectiveFrom: string; effectiveTo: string | null }

export const wfhAssignmentApi = {
  employees: (token: string) => fetch(`${ASSIGN}/employees`, { headers: authHeaders(token) }).then(r => handle<WfhEmployeeRow[]>(r)),
  employee: (id: string, token: string) => fetch(`${ASSIGN}/employees/${id}`, { headers: authHeaders(token) }).then(r => handle<WfhEmployeeDetail>(r)),
  /** The policy that applies to the employee on a date, and why. */
  resolve: (id: string, date: string, token: string) =>
    fetch(`${ASSIGN}/employees/${id}/resolve?date=${date}`, { headers: authHeaders(token) }).then(r => handle<WfhResolution>(r)),
  allocate: (employeeUserId: string, input: WfhAllocationInput, token: string) =>
    fetch(`${ASSIGN}/allocations`, { method: 'POST', headers: authHeaders(token), body: JSON.stringify({ employeeUserId, ...input }) }).then(r => handle<WfhAllocation>(r)),
  update: (id: string, input: WfhAllocationInput, token: string) =>
    fetch(`${ASSIGN}/allocations/${id}`, { method: 'PUT', headers: authHeaders(token), body: JSON.stringify(input) }).then(r => handle<WfhAllocation>(r)),
  remove: (id: string, token: string) =>
    fetch(`${ASSIGN}/allocations/${id}`, { method: 'DELETE', headers: authHeaders(token) }).then(r => handle<void>(r)),
  bulkAllocate: (employeeUserIds: string[], input: WfhAllocationInput, token: string) =>
    fetch(`${ASSIGN}/allocations/bulk`, { method: 'POST', headers: authHeaders(token), body: JSON.stringify({ employeeUserIds, ...input }) }).then(r => handle<WfhBulkResult>(r)),
  bulkRemove: (employeeUserIds: string[], token: string) =>
    fetch(`${ASSIGN}/allocations/bulk-remove`, { method: 'POST', headers: authHeaders(token), body: JSON.stringify({ employeeUserIds }) }).then(r => handle<WfhBulkResult>(r)),
  checkConflicts: (employeeUserIds: string[], effectiveFrom: string, effectiveTo: string | null, token: string) =>
    fetch(`${ASSIGN}/allocations/check-conflicts`, { method: 'POST', headers: authHeaders(token), body: JSON.stringify({ employeeUserIds, effectiveFrom, effectiveTo }) })
      .then(r => handle<Record<string, WfhAllocation>>(r)),
};
