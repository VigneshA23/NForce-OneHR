import { describe, expect, it } from 'vitest';
import { canWithdrawAssetRequest, dailyLimitLabel, personalAssetsTab, receiptRuleLabel, secondApprovalLabel, showsPersonalAssets } from './assetsExpenses';

const rupees = (n: number) => `Rs ${n}`;

describe('personal view', () => {
  it('is what an employee always gets, and what managers and HR get when they ask for it', () => {
    expect(showsPersonalAssets('employee', { view: null, tab: null })).toBe(true);
    expect(showsPersonalAssets('hr', { view: null, tab: null })).toBe(false);
    expect(showsPersonalAssets('manager', { view: 'mine', tab: null })).toBe(true);
  });

  it('opens from a notification about their own claim or request', () => {
    expect(showsPersonalAssets('hr', { view: null, tab: 'claims' })).toBe(true);
    expect(showsPersonalAssets('manager', { view: null, tab: 'requests' })).toBe(true);
    expect(showsPersonalAssets('hr', { view: null, tab: 'inventory' })).toBe(false);
    expect(personalAssetsTab('payroll')).toBeNull();
  });
});

describe('withdrawing a request', () => {
  it('is offered until an asset was handed over', () => {
    expect(['PENDING', 'APPROVED', 'REJECTED', 'FULFILLED', 'WITHDRAWN'].filter(canWithdrawAssetRequest)).toEqual(['PENDING', 'APPROVED']);
  });
});

describe('category rule labels', () => {
  it('say what 0 and blank really do', () => {
    expect(receiptRuleLabel(0, rupees)).toBe('Always required');
    expect(receiptRuleLabel(500, rupees)).toBe('Rs 500');
    expect(dailyLimitLabel(0, rupees)).toBe('No limit');
    expect(dailyLimitLabel(null, rupees)).toBe('No limit');
    expect(dailyLimitLabel(100, rupees)).toBe('Rs 100');
    expect(secondApprovalLabel(null, rupees)).toBe('As per approval rules');
    expect(secondApprovalLabel(0, rupees)).toBe('Every claim');
    expect(secondApprovalLabel(100, rupees)).toBe('Rs 100');
  });
});
