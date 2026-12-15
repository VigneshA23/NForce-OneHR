import { describe, expect, it } from 'vitest';
import type { AccrualPreviewLine } from '../../api/leave';
import { groupCreditingLines } from './creditingPreviewGroups';

const line = (over: Partial<AccrualPreviewLine>): AccrualPreviewLine => ({
  employeeUserId: 'u1', employeeName: 'Asha Rao', employeeCode: 'NF001', leaveTypeId: 'paid', leaveTypeName: 'Paid Leave',
  year: 2027, months: [1, 2, 3], days: 3.75, creditDate: '2027-03-01', firstCreditDate: '2027-01-01', frequency: 'MONTHLY',
  status: 'CREDIT', reason: null, period: 'Jan – Mar 2027', balanceNow: 2, balanceAfter: 5.75, ...over,
});
const periodOf = (l: AccrualPreviewLine) => l.period ?? '';

describe('groupCreditingLines', () => {
  it('adds a monthly and a yearly type of one employee into one total row', () => {
    const groups = groupCreditingLines([
      line({}),
      line({ leaveTypeId: 'bday', leaveTypeName: 'Birthday Leave', months: [1], days: 1, creditDate: '2027-01-01',
        firstCreditDate: null, frequency: 'YEARLY', period: 'Jan 2027', balanceNow: 0, balanceAfter: 1 }),
    ], periodOf);
    expect(groups).toHaveLength(1);
    const g = groups[0];
    expect(g.lines.map(l => l.leaveTypeName)).toEqual(['Paid Leave', 'Birthday Leave']);
    expect(g.days).toBe(4.75);
    expect(g.balanceNow).toBe(2);
    expect(g.balanceAfter).toBe(6.75);
    expect(g.firstCreditDate).toBe('2027-01-01');
    expect(g.lastCreditDate).toBe('2027-03-01');
    expect(g.periods).toEqual(['Jan – Mar 2027', 'Jan 2027']);
    expect(g.status).toBe('CREDIT');
  });

  it('keeps employees and leave years apart, in the order they first appear', () => {
    const groups = groupCreditingLines([
      line({ employeeUserId: 'u2', employeeName: 'Ben' }),
      line({}),
      line({ year: 2026, period: 'Dec 2026' }),
      line({ employeeUserId: 'u2', employeeName: 'Ben', leaveTypeId: 'x' }),
    ], periodOf);
    expect(groups.map(g => `${g.employeeName} ${g.year} ${g.lines.length}`)).toEqual(['Ben 2027 2', 'Asha Rao 2027 1', 'Asha Rao 2026 1']);
  });

  it('sums only the balances that exist, null when none does', () => {
    expect(groupCreditingLines([line({ balanceNow: null }), line({ balanceNow: 1.5 })], periodOf)[0].balanceNow).toBe(1.5);
    expect(groupCreditingLines([line({ balanceAfter: null }), line({ balanceAfter: null })], periodOf)[0].balanceAfter).toBeNull();
  });

  it('is paused only when every type is paused, partly paused when some are', () => {
    expect(groupCreditingLines([line({ status: 'PAUSED' }), line({ status: 'PAUSED' })], periodOf)[0].status).toBe('PAUSED');
    expect(groupCreditingLines([line({ status: 'PAUSED' }), line({})], periodOf)[0].status).toBe('PARTLY_PAUSED');
    expect(groupCreditingLines([line({ status: 'PARTLY_PAUSED' })], periodOf)[0].status).toBe('PARTLY_PAUSED');
  });
});
