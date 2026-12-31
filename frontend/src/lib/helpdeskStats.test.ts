import { describe, expect, it } from 'vitest';
import { resolutionTimeLabel } from './helpdeskStats';

describe('resolutionTimeLabel', () => {
  it('uses the unit people would use', () => {
    expect(resolutionTimeLabel(null)).toBe('-');
    expect(resolutionTimeLabel(0.25)).toBe('15 min');
    expect(resolutionTimeLabel(5.04)).toBe('5 h');
    expect(resolutionTimeLabel(60)).toBe('2.5 days');
  });
});
