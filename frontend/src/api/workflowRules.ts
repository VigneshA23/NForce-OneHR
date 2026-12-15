import { API_ORIGIN } from './config';

const BASE = `${API_ORIGIN}/api/approval-rules`;

function authHeaders(token: string) {
  return { 'Content-Type': 'application/json', Authorization: `Bearer ${token}` };
}

async function handle<T>(res: Response): Promise<T> {
  let body: { message?: string } = {};
  try { body = await res.json(); } catch { /* non-json */ }
  if (!res.ok) throw new Error((body as any).message ?? `Request failed (${res.status})`);
  return body as T;
}

export interface ApprovalRule {
  id: string;
  ruleName: string;
  requestType: string;
  conditionField: string;
  operator: string;
  conditionValue: string;
  approvalStages: string[];
  active: boolean;
  /** LV-12 (LEAVE only): the leave type the rule is limited to (null = every type), its name, and order (lower first). */
  leaveTypeId?: string | null;
  leaveTypeName?: string | null;
  priority?: number | null;
  /** LV-12 (LEAVE only): the levels in order. */
  levels?: ApprovalRuleLevel[];
  createdByName: string;
  createdAt: string;
  updatedByName: string | null;
  updatedAt: string;
}

/** LV-12: one level of a LEAVE rule. */
export interface ApprovalRuleLevel {
  approverType: 'REPORTING_MANAGER' | 'SKIP_LEVEL_MANAGER' | 'HR' | 'USER';
  /** USER levels only. */
  approverUserId?: string | null;
  /** Hours the level has before the request moves to the next level (null = no SLA). */
  slaHours?: number | null;
  /** Response only. */
  approverName?: string | null;
  label?: string;
}

export interface MetadataOption { value: string; label: string }

export interface ApprovalRuleMetadata {
  requestTypes: string[];
  conditionFieldsByRequestType: Record<string, string[]>;
  operators: string[];
  approvalRoles: string[];
  /** Display name per approvalRoles code — custom roles can be stages (V236), so codes aren't presentable. */
  approvalRoleLabels?: Record<string, string>;
  /** LV-12: options for LEAVE rules — active leave types, level kinds, people who can approve leave. */
  leaveTypes?: MetadataOption[];
  leaveLevelTypes?: MetadataOption[];
  leaveApprovers?: MetadataOption[];
}

export interface ApprovalRulePayload {
  ruleName: string;
  requestType: string;
  conditionField: string;
  operator: string;
  conditionValue: string;
  approvalStages: string[];
  /** LV-12 (LEAVE only). */
  leaveTypeId?: string | null;
  priority?: number | null;
  levels?: ApprovalRuleLevel[];
}

export interface ApprovalRulePreviewPayload extends ApprovalRulePayload {
  sampleValue?: number | null;
  /** LV-12 (LEAVE only): the sample request's leave type (default: the rule's own). */
  sampleLeaveTypeId?: string | null;
}

export interface ApprovalRulePreview {
  conditionField: string;
  operator: string;
  conditionValue: string;
  sampleValue: number;
  conditionExpression: string;
  conditionResult: boolean;
  currentRouting: string[];
  newRouting: string[];
}

export const workflowRulesApi = {
  metadata: (token: string) =>
    fetch(`${BASE}/metadata`, { headers: authHeaders(token) }).then(handle<ApprovalRuleMetadata>),

  listAll: (token: string) =>
    fetch(BASE, { headers: authHeaders(token) }).then(handle<ApprovalRule[]>),

  getById: (id: string, token: string) =>
    fetch(`${BASE}/${id}`, { headers: authHeaders(token) }).then(handle<ApprovalRule>),

  create: (payload: ApprovalRulePayload, token: string) =>
    fetch(BASE, { method: 'POST', headers: authHeaders(token), body: JSON.stringify(payload) }).then(handle<ApprovalRule>),

  update: (id: string, payload: ApprovalRulePayload, token: string) =>
    fetch(`${BASE}/${id}`, { method: 'PUT', headers: authHeaders(token), body: JSON.stringify(payload) }).then(handle<ApprovalRule>),

  delete: (id: string, token: string) =>
    fetch(`${BASE}/${id}`, { method: 'DELETE', headers: authHeaders(token) }).then(res => {
      if (!res.ok) return handle(res);
      return undefined;
    }),

  activate: (id: string, token: string) =>
    fetch(`${BASE}/${id}/activate`, { method: 'POST', headers: authHeaders(token) }).then(handle<ApprovalRule>),

  deactivate: (id: string, token: string) =>
    fetch(`${BASE}/${id}/deactivate`, { method: 'POST', headers: authHeaders(token) }).then(handle<ApprovalRule>),

  preview: (payload: ApprovalRulePreviewPayload, token: string) =>
    fetch(`${BASE}/preview`, { method: 'POST', headers: authHeaders(token), body: JSON.stringify(payload) }).then(handle<ApprovalRulePreview>),
};
