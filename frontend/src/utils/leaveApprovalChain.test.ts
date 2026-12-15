import { describe, expect, it } from 'vitest';
import type { LeaveApprovalStep } from '../api/leave';
import {
  approvalProgressLine, currentStep, EMPTY_LEAVE_RULE, levelsFromForm, levelsSummary, stepStatusText, validateLeaveRule,
} from './leaveApprovalChain';

function step(level: number, status: LeaveApprovalStep['status'], extra: Partial<LeaveApprovalStep> = {}): LeaveApprovalStep {
  return {
    level, approverType: 'REPORTING_MANAGER', approverLabel: 'Reporting manager', approverName: 'Ravi', status,
    slaHours: null, activatedAt: null, dueAt: null, actedByName: null, actedAt: null, onBehalfOfName: null, note: null, ...extra,
  };
}

describe('approvalProgressLine', () => {
  it('names the current level and who has it', () => {
    const steps = [step(1, 'APPROVED'), { ...step(2, 'PENDING'), approverType: 'HR' as const, approverLabel: 'HR', approverName: null }];
    expect(currentStep(steps)?.level).toBe(2);
    expect(approvalProgressLine(steps)).toBe('Level 2 of 2 · with HR');
  });

  it('says when the level is overdue', () => {
    const steps = [step(1, 'PENDING', { dueAt: '2026-01-01T00:00:00Z' }), step(2, 'WAITING')];
    expect(approvalProgressLine(steps, new Date('2026-01-02T00:00:00Z'))).toBe('Level 1 of 2 · with Ravi · overdue');
  });

  it('is nothing for a single-level or decided request', () => {
    expect(approvalProgressLine([])).toBeNull();
    expect(approvalProgressLine(undefined)).toBeNull();
    expect(approvalProgressLine([step(1, 'APPROVED')])).toBeNull();
  });
});

describe('stepStatusText', () => {
  it('says who acted, and for whom when a delegate did', () => {
    expect(stepStatusText(step(1, 'APPROVED', { actedByName: 'Asha', onBehalfOfName: 'Ravi' }))).toBe('Approved by Asha (for Ravi)');
    expect(stepStatusText(step(1, 'REJECTED', { actedByName: 'Ravi' }))).toBe('Rejected by Ravi');
    expect(stepStatusText(step(2, 'APPROVED', { actedByName: 'Ravi', note: 'Already approved at level 1' }))).toBe('Already approved at level 1');
    expect(stepStatusText(step(1, 'ESCALATED', { note: 'Not acted on within 48h' }))).toBe('Not acted on within 48h');
    expect(stepStatusText(step(3, 'WAITING'))).toBe('Not yet');
  });
});

describe('leave rule form', () => {
  it('summarises levels with their SLA', () => {
    expect(levelsSummary([
      { approverType: 'REPORTING_MANAGER', slaHours: 48, label: 'Reporting manager' },
      { approverType: 'USER', approverName: 'Meera', slaHours: null },
    ])).toBe('Reporting manager (48h) → Meera');
  });

  it('accepts the default form once named', () => {
    expect(validateLeaveRule({ ...EMPTY_LEAVE_RULE, ruleName: 'Long leave' })).toEqual([]);
  });

  it('flags a named-user level without a user, a bad SLA and a repeated approver', () => {
    const errors = validateLeaveRule({
      ...EMPTY_LEAVE_RULE, ruleName: 'x', levels: [
        { approverType: 'USER', approverUserId: '', slaHours: '' },
        { approverType: 'HR', approverUserId: '', slaHours: '1000' },
        { approverType: 'HR', approverUserId: '', slaHours: '' },
      ],
    });
    expect(errors).toEqual([
      'Level 1: choose the user who approves',
      'Level 2: the SLA must be 1 to 720 hours',
      'Level 3: the same approver is already a level',
    ]);
  });

  it('sends a user only for named-user levels, and an empty SLA as none', () => {
    expect(levelsFromForm({
      ...EMPTY_LEAVE_RULE, levels: [
        { approverType: 'REPORTING_MANAGER', approverUserId: 'stale', slaHours: '24' },
        { approverType: 'USER', approverUserId: 'u1', slaHours: '' },
      ],
    })).toEqual([
      { approverType: 'REPORTING_MANAGER', approverUserId: null, slaHours: 24 },
      { approverType: 'USER', approverUserId: 'u1', slaHours: null },
    ]);
  });
});
