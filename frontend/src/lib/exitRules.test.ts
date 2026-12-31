import { describe, expect, it } from 'vitest';
import { localToday, noticeShortfall, reasonCodeOptions, splitReasonCodes, withdrawalNeedsApproval } from './exitRules';

describe('withdrawalNeedsApproval', () => {
  it('is true for every approved exit, including one whose clearance is complete', () => {
    expect(withdrawalNeedsApproval('APPROVED')).toBe(true);
    expect(withdrawalNeedsApproval('CLEARANCE_COMPLETED')).toBe(true);
    expect(withdrawalNeedsApproval('PENDING_HR')).toBe(false);
  });
});

describe('noticeShortfall', () => {
  it('counts both the resignation day and the last working day', () => {
    expect(noticeShortfall('2026-12-01', '2026-12-31', 60)).toBe(29);
    expect(noticeShortfall('2026-12-01', '2027-01-29', 60)).toBe(0);
    expect(noticeShortfall('2026-12-01', '2027-01-30', 60)).toBe(0);
  });
});

describe('reason codes', () => {
  it('offers the configured list and keeps a code that was taken off it', () => {
    expect(reasonCodeOptions(['PAY', 'HEALTH'], null)).toEqual(['PAY', 'HEALTH']);
    expect(reasonCodeOptions(['PAY'], 'OLD')).toEqual(['PAY', 'OLD']);
    expect(reasonCodeOptions(['PAY'], 'PAY')).toEqual(['PAY']);
  });
  it('splits what was typed in Settings', () => {
    expect(splitReasonCodes('PAY, HEALTH,, PAY ,')).toEqual(['PAY', 'HEALTH']);
  });
});

describe('localToday', () => {
  it('uses the local calendar date', () => {
    expect(localToday(new Date(2026, 11, 5, 1, 30))).toBe('2026-12-05');
  });
});
