import type { MyPermissionsResponse } from '../api/me';
import { hasPermission } from './permissions';

/**
 * Employee Finances opens with the Employee Finances permission, but bank and statutory details are payroll data:
 * the server asks for Payroll VIEW to read them (and the missing list) and Payroll CONFIGURE to save them.
 */
export const canViewBankDetails = (p: MyPermissionsResponse | null | undefined) => hasPermission(p, 'payroll', 'VIEW', 'ALL');
export const canEditBankDetails = (p: MyPermissionsResponse | null | undefined) => hasPermission(p, 'payroll', 'CONFIGURE', 'ALL');

export const FINANCE_TABS = [
  { key: 'employee', label: 'Employee Finances' }, { key: 'proofs', label: 'Proof Queue' },
  { key: 'config', label: 'Configuration' }, { key: 'audit', label: 'Audit Log' },
];

/** The first tab holds the tax regime as well, so without payroll access it stays, under that name. */
export function employeeTabs(bankVisible: boolean) {
  return [
    { key: 'summary', label: bankVisible ? 'Bank & Statutory' : 'Tax Regime' }, { key: 'salary', label: 'My Salary' }, { key: 'payslips', label: 'Payslips' },
    { key: 'income-tax', label: 'Income Tax' }, { key: 'declaration', label: 'Declarations' }, { key: 'previous', label: 'Previous Income' }, { key: 'forms', label: 'Forms' },
  ];
}

/** A tab named in the address (notifications link to one), or the first tab when it is missing or unknown. */
export const tabFromAddress = (tabs: { key: string }[], wanted: string | null) =>
  tabs.some(t => t.key === wanted) ? wanted! : tabs[0].key;
