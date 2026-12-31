import { describe, expect, it } from 'vitest';
import type { MyPermissionsResponse } from '../api/me';
import { FINANCE_TABS, canEditBankDetails, canViewBankDetails, employeeTabs, tabFromAddress } from './financeConsole';

const holding = (permissions: Record<string, Record<string, string[]>>) => ({ permissions } as unknown as MyPermissionsResponse);

describe('Employee Finances', () => {
  it('leaves bank details out for someone with only the Employee Finances permission', () => {
    const p = holding({ finance: { CONFIGURE: ['ALL'] } });
    expect(canViewBankDetails(p)).toBe(false);
    expect(canEditBankDetails(p)).toBe(false);
    expect(employeeTabs(false)[0].label).toBe('Tax Regime');
  });
  it('shows them read-only with Payroll view, and editable with Payroll configure', () => {
    const view = holding({ payroll: { VIEW: ['ALL'] } });
    expect(canViewBankDetails(view)).toBe(true);
    expect(canEditBankDetails(view)).toBe(false);
    expect(canEditBankDetails(holding({ payroll: { CONFIGURE: ['ALL'] } }))).toBe(true);
    expect(employeeTabs(true)[0].label).toBe('Bank & Statutory');
  });
  it('opens the tab named in a notification link, and the first one otherwise', () => {
    expect(tabFromAddress(FINANCE_TABS, 'proofs')).toBe('proofs');
    expect(tabFromAddress(FINANCE_TABS, 'nope')).toBe('employee');
    expect(tabFromAddress(FINANCE_TABS, null)).toBe('employee');
    expect(tabFromAddress(employeeTabs(true), 'previous')).toBe('previous');
  });
});
