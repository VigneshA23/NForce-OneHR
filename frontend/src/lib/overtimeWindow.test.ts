import { describe, expect, it } from 'vitest';
import { overtimeNotOpenReason } from './overtimeWindow';

const time = (iso: string) => iso.slice(11, 16);
const day = (iso: string) => iso;
const reason = (dates: string[], waiting: { workDate: string; shiftEndAt: string }[]) =>
  overtimeNotOpenReason(dates, { today: '2026-12-24', waiting }, time, day);

describe('overtimeNotOpenReason', () => {
  const dayShift = [{ workDate: '2026-12-24', shiftEndAt: '2026-12-24T18:30:00' }];

  it('blocks today until the shift ends, also inside a longer range', () => {
    const text = 'You can request overtime for today after your shift ends at 18:30.';
    expect(reason(['2026-12-24'], dayShift)).toBe(text);
    expect(reason(['2026-12-22', '2026-12-23', '2026-12-24'], dayShift)).toBe(text);
  });

  it('allows past days while today is still waiting, and today once nothing is waiting', () => {
    expect(reason(['2026-12-23'], dayShift)).toBeNull();
    expect(reason(['2026-12-24'], [])).toBeNull();
  });

  it('blocks future dates', () => {
    expect(reason(['2026-12-24', '2026-12-25'], [])).toBe('Overtime cannot be requested for a future date.');
  });

  it('names the day a night shift belongs to and the day it ends', () => {
    expect(reason(['2026-12-24'], [{ workDate: '2026-12-24', shiftEndAt: '2026-12-25T06:00:00' }]))
      .toBe('You can request overtime for today after your shift ends at 06:00 on 2026-12-25.');
    expect(reason(['2026-12-23'], [{ workDate: '2026-12-23', shiftEndAt: '2026-12-24T06:00:00' }]))
      .toBe('You can request overtime for 2026-12-23 after your shift ends at 06:00.');
  });

  it('blocks nothing while the window is unknown', () => {
    expect(overtimeNotOpenReason(['2026-12-24'], null, time, day)).toBeNull();
  });
});
