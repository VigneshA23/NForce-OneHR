import { describe, expect, it } from 'vitest';
import type { AllocationPreview, BalanceChangeLine } from '../../api/leave';
import { changeText, goesNegative, lineDetail, monthRuleText, monthsSummary } from './allocationPreview';

const line = (over: Partial<BalanceChangeLine>): BalanceChangeLine => ({
  kind: 'RECREDIT', leaveTypeId: 't', leaveTypeName: 'Casual Leave', yearLabel: '2026', creditedBefore: 12, creditedAfter: 6,
  leftBefore: 2, leftAfter: -4, months: [], nextRunBefore: null, nextRunAfter: null, ...over,
});

describe('allocation preview text', () => {
  it('shows before → after with the signed difference', () => {
    expect(changeText(12, 6)).toBe('12 → 6 (−6)');
    expect(changeText(6, 7.5)).toBe('6 → 7.5 (+1.5)');
    expect(changeText(4, 4)).toBe('4 → 4');
    expect(changeText(null, 3)).toBe('0 → 3 (+3)');
  });

  it('collapses consecutive months, across a year end too', () => {
    expect(monthsSummary(['Jul 2026', 'Aug 2026', 'Sep 2026', 'Oct 2026', 'Nov 2026', 'Dec 2026'])).toBe('Jul–Dec 2026');
    expect(monthsSummary(['Nov 2026', 'Dec 2026', 'Jan 2027'])).toBe('Nov 2026 – Jan 2027');
    expect(monthsSummary(['Mar 2026', 'May 2026'])).toBe('Mar 2026, May 2026');
    expect(monthsSummary(['Jun 2026'])).toBe('Jun 2026');
  });

  it('says which month stays on the current plan for a mid-month From', () => {
    const p = { planName: 'Senior Plan', firstMonth: 'Jul 2026', keptMonth: 'Jun 2026' } as AllocationPreview;
    expect(monthRuleText(p)).toBe('Jun 2026 stays on the current plan (a month goes by the plan on its 1st). '
      + 'From Jul 2026, months already credited are re-credited under "Senior Plan" as soon as you assign.');
    expect(monthRuleText({ ...p, keptMonth: null, firstMonth: 'Jun 2026' }))
      .toBe('From Jun 2026, months already credited are re-credited under "Senior Plan" as soon as you assign.');
  });

  it('describes re-credits and next-run credits, and flags a negative balance', () => {
    expect(lineDetail(line({ months: [{ month: 'Jul 2026', before: 1, after: 0 }, { month: 'Aug 2026', before: 1, after: 0 }] })))
      .toBe('Re-credited: Jul–Aug 2026');
    expect(lineDetail(line({ kind: 'NEXT_RUN', nextRunBefore: 0, nextRunAfter: 3 })))
      .toBe('Next crediting run: 0 → 3 (+3) day(s) (not credited yet)');
    expect(goesNegative(line({}))).toBe(true);
    expect(goesNegative(line({ leftAfter: 0 }))).toBe(false);
    expect(goesNegative(line({ kind: 'NEXT_RUN', leftAfter: null }))).toBe(false);
  });
});
