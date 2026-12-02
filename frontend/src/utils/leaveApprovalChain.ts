import type { LeaveApprovalStep } from '../api/leave';
import type { ApprovalRuleLevel } from '../api/workflowRules';

/** LV-12: helpers for multi-level leave approval (Workflow Studio LEAVE rules) and its display. */

export const LEVEL_TYPE_LABEL: Record<ApprovalRuleLevel['approverType'], string> = {
  REPORTING_MANAGER: 'Reporting manager',
  SKIP_LEVEL_MANAGER: 'Skip-level manager',
  HR: 'HR',
  USER: 'Named user',
};

export const MAX_LEAVE_LEVELS = 5;
export const MAX_SLA_HOURS = 720;

/** The level whose turn it is, if any. */
export function currentStep(steps: LeaveApprovalStep[] | null | undefined): LeaveApprovalStep | null {
  return steps?.find(s => s.status === 'PENDING') ?? null;
}

/** Who a level is: the person's name, else its kind ("HR", "Reporting manager"). */
export function stepWho(step: LeaveApprovalStep): string {
  return step.approverName ?? step.approverLabel;
}

/** "4 Dec, 14:00" — short local date and time for SLA due times. */
export function formatDue(iso: string): string {
  return new Date(iso).toLocaleString(undefined, { day: 'numeric', month: 'short', hour: '2-digit', minute: '2-digit' });
}

/** "Level 2 of 3 · with Ravi Kumar" (+ " · due 4 Dec, 14:00" / " · overdue") for a pending multi-level request; null otherwise. */
export function approvalProgressLine(steps: LeaveApprovalStep[] | null | undefined, now: Date = new Date()): string | null {
  const cur = currentStep(steps);
  if (!cur || !steps) return null;
  let line = `Level ${cur.level} of ${steps.length} · with ${stepWho(cur)}`;
  if (cur.dueAt) line += new Date(cur.dueAt) < now ? ' · overdue' : ` · due ${formatDue(cur.dueAt)}`;
  return line;
}

/** What happened at a level, in words. */
export function stepStatusText(step: LeaveApprovalStep): string {
  const by = step.actedByName ? ` by ${step.actedByName}${step.onBehalfOfName ? ` (for ${step.onBehalfOfName})` : ''}` : '';
  switch (step.status) {
    case 'APPROVED': return step.note?.startsWith('Already approved') ? step.note : `Approved${by}`;
    case 'REJECTED': return `Rejected${by}`;
    case 'ESCALATED': return step.note ?? 'Escalated';
    case 'SKIPPED': return step.note ?? 'Skipped';
    case 'CLOSED': return step.note ?? 'Closed';
    case 'PENDING': return step.note ?? 'Waiting for a decision';
    default: return 'Not yet';
  }
}

export type LeaveStepTone = 'ok' | 'risk' | 'warn' | 'info' | 'dim';

export function stepTone(step: LeaveApprovalStep): LeaveStepTone {
  switch (step.status) {
    case 'APPROVED': return 'ok';
    case 'REJECTED': return 'risk';
    case 'ESCALATED': return 'warn';
    case 'PENDING': return 'info';
    default: return 'dim';
  }
}

/** A LEAVE rule's levels as text: "Reporting manager (48h) → HR". */
export function levelsSummary(levels: ApprovalRuleLevel[] | null | undefined): string {
  return (levels ?? []).map(l => {
    const who = l.approverType === 'USER' ? (l.approverName ?? l.label ?? 'Named user') : (l.label ?? LEVEL_TYPE_LABEL[l.approverType]);
    return l.slaHours ? `${who} (${l.slaHours}h)` : who;
  }).join(' → ');
}

export interface LeaveRuleFormValues {
  ruleName: string;
  /** '' = every leave type. */
  leaveTypeId: string;
  operator: string;
  days: string;
  priority: string;
  levels: { approverType: ApprovalRuleLevel['approverType']; approverUserId: string; slaHours: string }[];
}

export const EMPTY_LEAVE_RULE: LeaveRuleFormValues = {
  ruleName: '', leaveTypeId: '', operator: '>', days: '5', priority: '100',
  levels: [
    { approverType: 'REPORTING_MANAGER', approverUserId: '', slaHours: '48' },
    { approverType: 'HR', approverUserId: '', slaHours: '' },
  ],
};

/** Client-side mirror of ApprovalRuleService's LEAVE checks (the backend stays authoritative). */
export function validateLeaveRule(v: LeaveRuleFormValues): string[] {
  const errors: string[] = [];
  if (!v.ruleName.trim()) errors.push('Rule name is required');
  const days = Number(v.days.trim());
  if (!v.days.trim() || Number.isNaN(days)) errors.push('Number of days must be a number');
  else if (days < 0 || days > 366) errors.push('Number of days must be between 0 and 366');
  if (v.priority.trim()) {
    const p = Number(v.priority);
    if (!Number.isInteger(p) || p < 1 || p > 999) errors.push('Priority must be a whole number from 1 to 999');
  }
  if (v.levels.length === 0) errors.push('Add at least one approval level');
  if (v.levels.length > MAX_LEAVE_LEVELS) errors.push(`At most ${MAX_LEAVE_LEVELS} levels`);
  const seen = new Set<string>();
  v.levels.forEach((l, i) => {
    const at = `Level ${i + 1}: `;
    if (l.approverType === 'USER' && !l.approverUserId) errors.push(`${at}choose the user who approves`);
    if (l.slaHours.trim()) {
      const h = Number(l.slaHours);
      if (!Number.isInteger(h) || h < 1 || h > MAX_SLA_HOURS) errors.push(`${at}the SLA must be 1 to ${MAX_SLA_HOURS} hours`);
    }
    const key = `${l.approverType}:${l.approverType === 'USER' ? l.approverUserId : ''}`;
    if (seen.has(key)) errors.push(`${at}the same approver is already a level`);
    seen.add(key);
  });
  return errors;
}

/** The form's levels as the API takes them. */
export function levelsFromForm(v: LeaveRuleFormValues): ApprovalRuleLevel[] {
  return v.levels.map(l => ({
    approverType: l.approverType,
    approverUserId: l.approverType === 'USER' ? l.approverUserId : null,
    slaHours: l.slaHours.trim() ? Number(l.slaHours) : null,
  }));
}
