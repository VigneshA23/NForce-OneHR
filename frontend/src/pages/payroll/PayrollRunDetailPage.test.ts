import { describe, expect, it } from 'vitest';
import { availableActions, canLock, runTitle } from './PayrollRunDetailPage';

describe('availableActions', () => {
  it('OPEN offers process, with lock present but not yet allowed', () => {
    expect(availableActions('OPEN')).toEqual(['process', 'lock']);
    expect(canLock('OPEN')).toBe(false);
  });

  it('PROCESSED can be processed again and locked', () => {
    expect(availableActions('PROCESSED')).toEqual(['process', 'lock']);
    expect(canLock('PROCESSED')).toBe(true);
  });

  it('LOCKED hides Process Payroll and offers only unlock', () => {
    expect(availableActions('LOCKED')).toEqual(['unlock']);
    expect(canLock('LOCKED')).toBe(false);
  });
});

describe('runTitle', () => {
  it('formats the header like DEC-2026 (NOV 26 – DEC 25, 30 days)', () => {
    expect(runTitle('2026-11-26', '2026-12-25', 30)).toBe('DEC-2026 (NOV 26 – DEC 25, 30 days)');
  });
});
