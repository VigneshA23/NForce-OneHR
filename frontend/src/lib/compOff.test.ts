import { describe, expect, it } from 'vitest';
import { creditFormula, dayOptions, defaultDetectRange, detectRangeProblem, localIso, showsCompOff, undecidedDays } from './compOff';
import type { CompOffClaim, MyCompOff } from '../api/compOff';

const claim = (over: Partial<CompOffClaim> = {}): CompOffClaim => ({
  id: 'c1', employeeUserId: 'e1', employeeCode: null, employeeName: 'Asha', workDate: '2026-12-05', dayType: 'WEEKLY_OFF',
  workedMinutes: 500, eligibleMinutes: 500, creditDays: 1, choice: 'PENDING', creditStatus: null, expiresOn: null,
  overtimeBlocked: null, compOffBlocked: null, ...over,
});
const mine = (over: Partial<MyCompOff> = {}): MyCompOff => ({
  policy: { overtimeEnabled: true, compOffEnabled: true, allowPartialDay: true },
  balance: { earned: 0, available: 0, utilized: 0, pending: 0, expired: 0, adjusted: 0 },
  claims: [], credits: [], history: [], ...over,
});

describe('defaultDetectRange', () => {
  it('is accepted by the detection on every day of the year', () => {
    for (let i = 0; i < 366; i++) {
      const { from, to } = defaultDetectRange(new Date(2027, 0, 1 + i, 3, 0));
      expect(detectRangeProblem(from, to)).toBeNull();
    }
  });

  it('uses the local day, also just after midnight', () => {
    expect(localIso(new Date(2026, 11, 24, 0, 5))).toBe('2026-12-24');
    expect(defaultDetectRange(new Date(2026, 11, 1, 0, 5))).toEqual({ from: '2026-10-01', to: '2026-12-01' });
    expect(defaultDetectRange(new Date(2026, 11, 24, 12, 0))).toEqual({ from: '2026-10-23', to: '2026-12-24' });
  });
});

describe('detectRangeProblem', () => {
  it('explains a range the server would refuse', () => {
    expect(detectRangeProblem('2026-10-01', '2026-12-24')).toMatch(/62 days/);
    expect(detectRangeProblem('2026-12-02', '2026-12-01')).toMatch(/before the first/);
    expect(detectRangeProblem('', '2026-12-01')).toMatch(/both dates/);
  });
});

describe('creditFormula', () => {
  it('says longer work earns more than one day', () => {
    const text = creditFormula({ minMinutesFullDay: 480, minMinutesHalfDay: 240 });
    expect(text).toContain('12 h earns 1.5 days');
    expect(text).toContain('16 h earns 2 days');
    expect(text).toContain('Less than 4 h earns nothing');
  });
});

describe('undecided days', () => {
  it('lists the days waiting for a choice, only while Comp-Off is on', () => {
    const claims = [claim(), claim({ id: 'c2', choice: 'OT' })];
    expect(undecidedDays(mine({ claims })).map(c => c.id)).toEqual(['c1']);
    expect(undecidedDays(mine({ claims, policy: { overtimeEnabled: true, compOffEnabled: false, allowPartialDay: true } }))).toEqual([]);
  });

  it('offers both options and carries the reason one is closed', () => {
    const policy = { overtimeEnabled: true, compOffEnabled: true, allowPartialDay: true };
    expect(dayOptions(policy, claim()).map(o => [o.choice, o.blocked])).toEqual([['COMP_OFF', null], ['OT', null]]);
    expect(dayOptions(policy, claim({ overtimeBlocked: 'Payroll is closed' }))[1].blocked).toBe('Payroll is closed');
    expect(dayOptions({ ...policy, overtimeEnabled: false }, claim()).map(o => o.choice)).toEqual(['COMP_OFF']);
  });
});

describe('showsCompOff', () => {
  it('stays hidden where Comp-Off was never used', () => {
    const off = { overtimeEnabled: true, compOffEnabled: false, allowPartialDay: true };
    expect(showsCompOff(mine({ policy: off }))).toBe(false);
    expect(showsCompOff(mine())).toBe(true);
    expect(showsCompOff(mine({ policy: off, history: [{ id: 'h', event: 'CREDIT_EXPIRED', days: 1, note: null, actorName: null, createdAt: '2026-01-01T00:00:00' }] }))).toBe(true);
  });
});
