import { describe, expect, it } from 'vitest';
import { formatHhmmInput } from './hhmmInput';

describe('formatHhmmInput', () => {
  it('adds the colon after the hours', () => {
    expect(['0', '01', '013', '0130'].map(formatHhmmInput)).toEqual(['0', '01', '01:3', '01:30']);
  });
  it('keeps only hh:mm', () => {
    expect(formatHhmmInput('01:30')).toBe('01:30');
    expect(formatHhmmInput('013045')).toBe('01:30');
    expect(formatHhmmInput('ab')).toBe('');
  });
  it('reads a colon typed after one digit', () => {
    expect(formatHhmmInput('1:')).toBe('01:');
    expect(formatHhmmInput('1:30')).toBe('01:30');
  });
});
