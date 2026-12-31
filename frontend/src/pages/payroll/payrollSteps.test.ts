import { describe, expect, it } from 'vitest';
import type { PayrollRunStepResponse } from '../../api/payroll';
import { STEP_DEFS, completedCount, incompleteSteps, stepDefBySlug, stepStatusLine } from './payrollSteps';

const step = (over: Partial<PayrollRunStepResponse>): PayrollRunStepResponse => ({
  stepKey: 'LEAVE_ATTENDANCE', label: 'Leave', status: 'NOT_STARTED', lastChangedAt: null, lastChangedBy: null, lastChangedByName: null,
  completedAt: null, completedBy: null, completedByName: null, ...over,
});

describe('STEP_DEFS', () => {
  it('has exactly the six steps in the Keka order, each with its own slug', () => {
    expect(STEP_DEFS.map(d => d.key)).toEqual(['LEAVE_ATTENDANCE', 'JOINERS_EXITS', 'BONUS_REVISIONS_OT', 'REIMBURSEMENT_ADHOC', 'HOLDS_ARREARS', 'OVERRIDE']);
    expect(STEP_DEFS.map(d => d.slug)).toEqual(['leave-attendance', 'joiners-exits', 'bonus-revisions-overtime', 'reimbursement-adhoc', 'holds-arrears', 'overrides']);
  });

  it('defines the sub-steps of each step', () => {
    const subs = (slug: string) => stepDefBySlug(slug)!.subSteps.map(s => s.label);
    expect(subs('leave-attendance')).toEqual(['Leave Applied', 'No Attendance', 'Leave Debts', 'LOP Summary', 'LOP Reversal', 'Payable Units']);
    expect(subs('bonus-revisions-overtime')).toEqual(['Bonus', 'Salary Revision', 'Overtime']);
    expect(subs('reimbursement-adhoc')).toEqual(['Claims / Expenses', 'Adhoc Payments', 'Adhoc Deductions']);
    expect(subs('holds-arrears')).toEqual(['Processing Hold', 'Payout Hold', 'Arrears']);
    expect(subs('joiners-exits')).toEqual(['New Joinees', 'Employee in Exit Process', 'Full & Final Settlement']);
    expect(subs('overrides')).toEqual(['PT', 'ESI', 'PF', 'TDS', 'LWF']);
  });

  it('does not treat Payslips or Cost Report as steps', () => {
    expect(stepDefBySlug('review')).toBeUndefined();
    expect(stepDefBySlug('cost-report')).toBeUndefined();
  });
});

describe('stepStatusLine', () => {
  it('says "No Action taken" until something has changed', () => {
    expect(stepStatusLine(step({}), () => 'x')).toBe('No Action taken');
    expect(stepStatusLine(undefined, () => 'x')).toBe('No Action taken');
  });
  it('shows when and who last changed it', () => {
    expect(stepStatusLine(step({ lastChangedAt: '2026-12-01T10:00:00', lastChangedByName: 'Asha' }), () => '1 Dec 2026, 10:00'))
      .toBe('Last Changes on 1 Dec 2026, 10:00 BY Asha');
  });
});

describe('completion helpers', () => {
  const steps = [step({ stepKey: 'LEAVE_ATTENDANCE', status: 'COMPLETED' }), step({ stepKey: 'OVERRIDE', status: 'IN_PROGRESS' }), step({ stepKey: 'HOLDS_ARREARS' })];
  it('counts completed steps', () => expect(completedCount(steps)).toBe(1));
  it('lists the steps not yet complete for the lock confirmation', () => {
    expect(incompleteSteps(steps).map(s => s.stepKey)).toEqual(['OVERRIDE', 'HOLDS_ARREARS']);
  });
});
