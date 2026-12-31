/** Pure helpers for the Assets & Expenses page and My Profile's Assets tab. */

export type PersonalAssetsTab = 'assets' | 'requests' | 'claims';

/** The tab of a person's own assets, requests and claims that a link like /assets?tab=claims asks for. */
export function personalAssetsTab(tab: string | null | undefined): PersonalAssetsTab | null {
  return tab === 'assets' || tab === 'requests' || tab === 'claims' ? tab : null;
}

/** Whether to show someone's own view: always for an employee, otherwise when they switched to it or followed a link about their own items. */
export function showsPersonalAssets(view: 'hr' | 'manager' | 'employee', params: { view: string | null; tab: string | null }): boolean {
  return view === 'employee' || params.view === 'mine' || personalAssetsTab(params.tab) !== null;
}

/** Your own request can be taken back until an asset has been handed over (AssetService.withdrawRequest). */
export function canWithdrawAssetRequest(status: string): boolean {
  return status === 'PENDING' || status === 'APPROVED';
}

/** A claim above the amount needs a receipt, so 0 means every claim does. */
export function receiptRuleLabel(requiresReceiptAbove: number, format: (n: number) => string): string {
  return requiresReceiptAbove > 0 ? format(requiresReceiptAbove) : 'Always required';
}

/** Blank or 0 means the category has no daily limit (ExpenseService.requireWithinDailyLimit). */
export function dailyLimitLabel(dailyLimit: number | null, format: (n: number) => string): string {
  return dailyLimit != null && dailyLimit > 0 ? format(dailyLimit) : 'No limit';
}

/** Blank leaves it to the approval rules; 0 means every claim in the category gets a second approval. */
export function secondApprovalLabel(secondApprovalAbove: number | null, format: (n: number) => string): string {
  if (secondApprovalAbove == null) return 'As per approval rules';
  return secondApprovalAbove > 0 ? format(secondApprovalAbove) : 'Every claim';
}
