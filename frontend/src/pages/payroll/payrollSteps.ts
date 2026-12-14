import type { PayrollRunStepResponse, PayrollStepKey } from '../../api/payroll';

/** PRK-02 - the six guided input steps of a payroll run (same order as the Run Payroll panel) and their sub-steps. */
export interface SubStepDef { key: string; label: string; info: string }
export interface StepDef { key: PayrollStepKey; slug: string; label: string; caption: string; subSteps: SubStepDef[] }

export const STEP_DEFS: StepDef[] = [
  {
    key: 'LEAVE_ATTENDANCE', slug: 'leave-attendance', label: 'Leave, Attendance & Payable Units',
    caption: 'Decide leave-applied and no-attendance cases; review payable units.',
    subSteps: [
      { key: 'leave-applied', label: 'Leave Applied', info: 'Leave taken in this cycle that counts as loss of pay. Approve it or reject it so the employee is not charged LOP.' },
      { key: 'no-attendance', label: 'No Attendance', info: 'Days with no attendance and no leave. Deduct them from a leave balance, mark them as LOP, or take no action with a comment.' },
      { key: 'payable-units', label: 'Payable Units', info: 'Review each employee\'s payable days for the cycle before you process payroll.' },
    ],
  },
  {
    key: 'JOINERS_EXITS', slug: 'joiners-exits', label: 'New Joinees & Exits',
    caption: 'Employees who joined or exited within this cycle.',
    subSteps: [{ key: 'joiners-exits', label: 'New Joinees & Exits', info: 'Employees who joined or left during this cycle. Their pay is prorated for the days they were employed.' }],
  },
  {
    key: 'BONUS_REVISIONS_OT', slug: 'bonus-revisions-overtime', label: 'Bonus, Salary Revisions & Overtime',
    caption: 'Bonuses, mid-cycle salary revisions and overtime.',
    subSteps: [
      { key: 'bonus', label: 'Bonus', info: 'One-off bonuses paid in this cycle, added one by one, to everyone, or imported from a file with payout dates. Never prorated.' },
      { key: 'salary-revision', label: 'Salary Revision', info: 'Revise an employee\'s compensation. A revision backdated into a closed month creates arrears.' },
      { key: 'overtime', label: 'Overtime', info: 'Approved overtime for the cycle, with any difference between approved overtime and what is on the payslip flagged.' },
    ],
  },
  {
    key: 'REIMBURSEMENT_ADHOC', slug: 'reimbursement-adhoc', label: 'Reimbursement, Adhoc Payment, Deduction',
    caption: 'Cleared expense claims, ad-hoc payments and deductions.',
    subSteps: [
      { key: 'claims', label: 'Claims / Expenses', info: 'Expense claims already cleared for payroll in the Expenses module. For visibility only.' },
      { key: 'adhoc-payments', label: 'Adhoc Payments', info: 'One-off payments for this cycle other than bonuses, e.g. referral or relocation. Added at face value.' },
      { key: 'adhoc-deductions', label: 'Adhoc Deductions', info: 'Recoveries taken as installments over the coming runs until the total is recovered.' },
    ],
  },
  {
    key: 'HOLDS_ARREARS', slug: 'holds-arrears', label: 'Salaries on Hold & Arrears',
    caption: 'Employees excluded from processing or payout, and pending arrears.',
    subSteps: [
      { key: 'processing-hold', label: 'Processing Hold', info: 'Employees held back from this run entirely: no payslip is calculated for them.' },
      { key: 'payout-hold', label: 'Payout Hold', info: 'Employees whose payslip is calculated normally but whose payment is withheld.' },
      { key: 'arrears', label: 'Arrears', info: 'Arrears created by backdated revisions, LOP reversals and released holds that the next processing picks up.' },
    ],
  },
  {
    key: 'OVERRIDE', slug: 'overrides', label: 'Override (PT, ESI, PF, TDS, LWF)',
    caption: 'Per-employee overrides to the computed statutory deductions.',
    subSteps: [{ key: 'overrides', label: 'Override (PT, ESI, PF, TDS, LWF)', info: 'Replace a computed statutory deduction for one employee in this cycle. Applied the next time payroll is processed.' }],
  },
];

export const stepDefBySlug = (slug: string | undefined) => STEP_DEFS.find(d => d.slug === slug);

export const completedCount = (steps: PayrollRunStepResponse[]) => steps.filter(s => s.status === 'COMPLETED').length;

/** "No Action taken", or "Last Changes on {date time} BY {user}". */
export function stepStatusLine(step: Pick<PayrollRunStepResponse, 'lastChangedAt' | 'lastChangedByName'> | undefined, fmt: (iso: string) => string): string {
  if (!step?.lastChangedAt) return 'No Action taken';
  return `Last Changes on ${fmt(step.lastChangedAt)} BY ${step.lastChangedByName ?? '-'}`;
}

/** Steps for the Lock confirmation: everything not marked complete, in panel order. */
export function incompleteSteps(steps: PayrollRunStepResponse[]): PayrollRunStepResponse[] {
  return steps.filter(s => s.status !== 'COMPLETED');
}

export const STEP_STATUS_LABEL: Record<PayrollRunStepResponse['status'], string> = {
  NOT_STARTED: 'Not started', IN_PROGRESS: 'In progress', COMPLETED: 'Completed',
};
