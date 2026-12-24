import type { PayrollRunStepResponse, PayrollStepKey } from '../../api/payroll';

/** PRK-02 - the six guided input steps of a payroll run (same order as the Run Payroll panel) and their sub-steps. */
export interface SubStepDef { key: string; label: string; info: string }
export interface StepDef { key: PayrollStepKey; slug: string; label: string; caption: string; subSteps: SubStepDef[] }

export const STEP_DEFS: StepDef[] = [
  {
    key: 'LEAVE_ATTENDANCE', slug: 'leave-attendance', label: 'Leave, Attendance & Payable Units',
    caption: 'Decide leave-applied, no-attendance and leave-debt cases; review payable units.',
    subSteps: [
      { key: 'leave-applied', label: 'Leave Applied', info: 'Every leave in this cycle: paid and unpaid, approved, pending and partially approved. Approve or reject pending leave here; it updates the leave request itself.' },
      { key: 'no-attendance', label: 'No Attendance', info: 'Days with no attendance and no leave. Deduct them from a leave balance (taken when the payroll is locked), mark them as LOP, or take no action with a comment. A decision made after processing reaches the payslip when you process payroll again; decisions are kept.' },
      { key: 'leave-debts', label: 'Leave Debts', info: 'Paid leave taken in advance whose credits will never arrive (a credit was paused, the leave plan changed, or the leave type no longer applies). Mark the days as LOP in this run or waive them with a reason. Locking the run gives the balance the days back.' },
      { key: 'lop-summary', label: 'LOP Summary', info: 'Loss-of-pay days per employee: from unpaid leave (only the days inside this cycle), from attendance penalties and from no attendance, with any override and who made it.' },
      { key: 'lop-reversal', label: 'LOP Reversal', info: 'Reverse LOP charged in an earlier month for the employees in this run. An approved reversal is paid as arrears in the employee\'s next payroll.' },
      { key: 'payable-units', label: 'Payable Units', info: 'Review each employee\'s payable days for the cycle before you process payroll.' },
    ],
  },
  {
    key: 'JOINERS_EXITS', slug: 'joiners-exits', label: 'New Joinees & Exits',
    caption: 'Employees who joined or exited within this cycle.',
    subSteps: [
      { key: 'new-joinees', label: 'New Joinees', info: 'Employees who joined during this cycle, with their prorated salary. Choose how each one is paid; it applies at the next Process Payroll.' },
      { key: 'exits', label: 'Employee in Exit Process', info: 'Employees whose last working day falls in this cycle. Choose how each one is paid; it applies at the next Process Payroll.' },
      { key: 'fnf', label: 'Full & Final Settlement', info: 'Exit cases in this cycle. Only a finalised settlement is added to the payroll, as its own payslip lines. A draft one is left out.' },
    ],
  },
  {
    key: 'BONUS_REVISIONS_OT', slug: 'bonus-revisions-overtime', label: 'Bonus, Salary Revisions & Overtime',
    caption: 'Bonuses, mid-cycle salary revisions and overtime.',
    subSteps: [
      { key: 'bonus', label: 'Bonus', info: 'One-off bonuses paid in this cycle, added one by one, to everyone, or imported from a file with payout dates. Never prorated.' },
      { key: 'salary-revision', label: 'Salary Revision', info: 'Revise an employee\'s compensation. A revision taking effect inside this cycle splits the month: the old salary for the days before it, the new salary from it. One backdated into a closed month creates arrears.' },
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
      { key: 'processing-hold', label: 'Processing Hold', info: 'Employees held back from this run entirely: no payslip is calculated for them. Releasing a hold before the lock brings them back at the next Process Payroll; after it, the pay becomes arrears in their next payroll.' },
      { key: 'payout-hold', label: 'Payout Hold', info: 'Employees whose payslip is calculated normally but whose payment is withheld.' },
      { key: 'arrears', label: 'Arrears', info: 'Arrears created by backdated revisions, LOP reversals, cancelled unpaid leave and released holds. Each is paid once, in the next payroll processed for the employee.' },
    ],
  },
  {
    key: 'OVERRIDE', slug: 'overrides', label: 'Override (PT, ESI, PF, TDS, LWF)',
    caption: 'Per-employee overrides to the computed statutory deductions.',
    subSteps: [
      { key: 'pt', label: 'PT', info: 'Replace the calculated Professional Tax for an employee this month. Overrides are kept when you process payroll again; clear one to go back to the calculated amount.' },
      { key: 'esi', label: 'ESI', info: 'Replace the calculated ESI, employee and employer share, for an employee this month. Overrides are kept when you process payroll again; clear one to go back to the calculated amount.' },
      { key: 'pf', label: 'PF', info: 'Replace the calculated PF, employee and employer share, for an employee this month. The wage ceilings and rules already set up still apply to the calculated amount.' },
      { key: 'tds', label: 'TDS', info: "The amount entered here is deducted as this month's TDS. Automatic calculation is not enabled yet." },
      { key: 'lwf', label: 'LWF', info: "The amount entered here is deducted as this month's LWF. Automatic calculation is not enabled yet." },
    ],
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
