/**
 * What a Workflow Studio rule form needs to know about each amount-based request type. The server decides
 * (ApprovalRuleService#validateCore); this keeps the form, its warnings and the activation message in step with it.
 */

const PAYROLL = 'PAYROLL_RUN';

/** The approval that always comes first: a payroll run covers a whole pay group, so it has no single manager. */
export const firstStage = (requestType: string) => (requestType === PAYROLL ? 'HR_ADMIN' : 'MANAGER');

/** The approvers that can be added after the first one. Payroll accepts only Super Admin. */
export const extraStageOptions = (requestType: string, roles: string[]) =>
  roles.filter(r => (requestType === PAYROLL ? r === 'SUPER_ADMIN' : r !== 'MANAGER'));

/** What is ticked when the form is switched to this request type. */
export const defaultExtraStages = (requestType: string) => (requestType === PAYROLL ? ['SUPER_ADMIN'] : ['HR_ADMIN']);

/** Who approves while no rule is active. */
export const defaultRouting = (requestType: string) => (requestType === PAYROLL ? 'HR Admin' : 'Manager → HR Admin');

export const PAYROLL_NO_APPROVAL_STEP = 'Payroll runs have no approval step today: a month is locked by whoever runs payroll.';
export const PAYROLL_RULE_NOTE = `${PAYROLL_NO_APPROVAL_STEP} The rule is kept and can be previewed, but it does not hold up locking.`;

/** "500 or less" for a rule on "> 500": the amounts the rule does not match. */
export function unmatchedRange(operator: string, value: string): string {
  const v = value.trim() || 'this amount';
  switch (operator) {
    case '>': return `${v} or less`;
    case '>=': return `less than ${v}`;
    case '<': return `${v} or more`;
    case '<=': return `more than ${v}`;
    default: return `any amount other than ${v}`;
  }
}

/**
 * The consequence that is easy to miss: an active expense rule also takes the second approval AWAY from every claim it
 * does not match, although those claims go to HR Admin as well when no rule is active. Null when it does not apply.
 */
export function unmatchedClaimsWarning(requestType: string, operator: string, value: string): string | null {
  if (requestType !== 'EXPENSE') return null;
  return `While this rule is active, claims for ${unmatchedRange(operator, value)} need the manager's approval only. Without a rule, every claim also goes to HR Admin.`;
}
