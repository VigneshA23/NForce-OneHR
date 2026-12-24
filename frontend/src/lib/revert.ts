import type { MyPermissionsResponse } from '../api/me';
import type { OperationView, RevertModule } from '../api/revert';
import { hasPermission } from './permissions';

/**
 * HR Revert / Undo helpers: which modules exist, who may see the actions, and how journaled operations read.
 * Display only — the backend decides (and re-checks) everything.
 */

export const REVERT_MODULES: Record<RevertModule, { label: string; targetTypes: string[] }> = {
  leave: { label: 'Leave', targetTypes: ['LEAVE_REQUEST'] },
  approvals: {
    label: 'Approvals',
    targetTypes: ['LEAVE_REQUEST', 'ATTENDANCE_REQUEST', 'OVERTIME_REQUEST', 'REGULARIZATION_REQUEST', 'LEAVE_CANCELLATION',
      'ASSET_REQUEST', 'PROFILE_CHANGE_REQUEST', 'HELP_CONTENT_APPROVAL'],
  },
  attendance: { label: 'Attendance', targetTypes: ['REGULARIZATION'] },
  penalization: { label: 'Penalties', targetTypes: ['PENALTY'] },
  expenses: { label: 'Expenses', targetTypes: ['EXPENSE_CLAIM'] },
  employees: { label: 'Employee Master', targetTypes: ['EMPLOYEE'] },
  documents: { label: 'Documents', targetTypes: ['DOCUMENT'] },
  policies: { label: 'Policies', targetTypes: ['POLICY'] },
};

export const ALL_REVERT_MODULES = Object.keys(REVERT_MODULES) as RevertModule[];

/**
 * The modules whose REVERT opens the Approval Center's "Recall a decision" list (backend RevertService.DECIDED_MODULES):
 * approvals recalls to Pending; approved regularizations and expense decisions are reverted by their own module.
 */
export const APPROVAL_CENTER_REVERT_MODULES: RevertModule[] = ['approvals', 'attendance', 'expenses'];

/** The permission a module's revert actions need. EDIT or DELETE never imply it. */
export function revertAuthority(module: RevertModule): string {
  return `${module}:REVERT:ALL`;
}

export function canRevert(permissions: MyPermissionsResponse | null | undefined, module: RevertModule): boolean {
  return hasPermission(permissions, module, 'REVERT', 'ALL');
}

/** The org-wide Reversals history: audit-security viewers, or anyone holding a REVERT permission. */
export function canViewReversals(permissions: MyPermissionsResponse | null | undefined): boolean {
  return hasPermission(permissions, 'audit_security', 'VIEW', 'ALL') || ALL_REVERT_MODULES.some(m => canRevert(permissions, m));
}

const OPERATION_LABELS: Record<string, string> = {
  LEAVE_APPROVED: 'Leave approved',
  LEAVE_DECISION: 'Leave decision',
  ATTENDANCE_REQUEST_DECISION: 'WFH / partial-day decision',
  OVERTIME_DECISION: 'Overtime decision',
  REGULARIZATION_REJECTED: 'Regularization rejected',
  LEAVE_CANCELLATION_DECISION: 'Leave cancellation decision',
  ASSET_REQUEST_DECISION: 'Asset request decision',
  PROFILE_CHANGE_DECISION: 'Bank / ID change decision',
  HELP_CONTENT_DECISION: 'FAQ / guide decision',
  REGULARIZATION_APPROVED: 'Regularization approved',
  PENALTY_APPLIED: 'Penalty applied',
  PENALTY_CANCELLED: 'Penalty cancelled',
  EXPENSE_DECISION: 'Expense decision',
  EMPLOYEE_FIELDS_UPDATED: 'Employee details edited',
  EMPLOYEE_DEACTIVATED: 'Employee deactivated',
  EMPLOYEE_DELETED: 'Employee deleted',
  DOCUMENT_DECISION: 'Document verified / rejected',
  DOCUMENT_WITHDRAWN: 'Document withdrawn',
  DOCUMENT_VERSION_REPLACED: 'Document replaced',
  POLICY_ARCHIVED: 'Policy deleted (archived)',
  POLICY_EDITED: 'Policy edited',
  POLICY_VERSION_PUBLISHED: 'Policy version published',
  POLICY_DEACTIVATED: 'Policy deactivated',
  POLICY_REACTIVATED: 'Policy reactivated',
};

export function operationLabel(type: string | null | undefined): string {
  if (!type) return 'Operation';
  return OPERATION_LABELS[type] ?? type.toLowerCase().replace(/_/g, ' ').replace(/^./, c => c.toUpperCase());
}

/** What the primary action is called for a module: Approvals sends a decision back to Pending. */
export function revertVerb(module: RevertModule): string {
  return module === 'approvals' ? 'Recall to Pending' : 'Revert';
}

export function statusLabel(op: Pick<OperationView, 'status' | 'redoable'>): string {
  if (op.status === 'ACTIVE') return 'In effect';
  if (op.status === 'REDONE') return 'Redone';
  return op.redoable ? 'Reverted (redo available)' : 'Reverted';
}

const ISO_TIME = /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}/;
const ISO_DATE = /^\d{4}-\d{2}-\d{2}$/;
const UUID_RE = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

/** A recorded value as text: blanks as an em dash, flags as Yes/No, times in local time, bare ids shortened. */
export function formatValue(v: unknown): string {
  if (v === null || v === undefined || v === '') return '—';
  if (typeof v === 'boolean') return v ? 'Yes' : 'No';
  if (typeof v === 'number') return String(v);
  if (typeof v === 'string') {
    if (ISO_TIME.test(v)) {
      const d = new Date(v.length === 19 ? `${v}` : v);
      if (!Number.isNaN(d.getTime())) return d.toLocaleString(undefined, { dateStyle: 'medium', timeStyle: 'short' });
    }
    if (ISO_DATE.test(v)) {
      const d = new Date(`${v}T00:00:00`);
      if (!Number.isNaN(d.getTime())) return d.toLocaleDateString(undefined, { dateStyle: 'medium' });
    }
    if (UUID_RE.test(v)) return `ID …${v.slice(-6)}`;
    if (/^[A-Z][A-Z0-9_]+$/.test(v)) return v.toLowerCase().replace(/_/g, ' ').replace(/^./, c => c.toUpperCase());
    return v;
  }
  if (Array.isArray(v)) return v.map(formatValue).join(', ');
  try { return JSON.stringify(v); } catch { return String(v); }
}

/** Per record id: does it have something HR can act on now (revert or redo)? Drives the row action. */
export function actionableTargets(ops: OperationView[]): Set<string> {
  return new Set(ops.filter(o => o.revertable || o.redoable).map(o => o.targetId));
}
