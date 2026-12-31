import { describe, expect, it } from 'vitest';
import { announcementState, scheduleChange, toLocalInput } from './announcementSchedule';

const NOW = Date.parse('2026-12-24T10:00:00Z');

describe('announcement schedule', () => {
  it('tells scheduled from draft and published', () => {
    expect(announcementState({ published: false, scheduledFor: '2026-12-25T10:00:00Z' }, NOW)).toBe('scheduled');
    expect(announcementState({ published: false, scheduledFor: '2026-12-24T09:58:00Z' }, NOW)).toBe('scheduled');
    expect(announcementState({ published: false, scheduledFor: '2026-12-01T10:00:00Z' }, NOW)).toBe('draft');
    expect(announcementState({ published: false, scheduledFor: null }, NOW)).toBe('draft');
    expect(announcementState({ published: true, scheduledFor: '2026-12-25T10:00:00Z' }, NOW)).toBe('published');
  });

  it('sends the schedule only when it was changed', () => {
    const before = '2026-12-25T10:00:00.000Z';
    expect(scheduleChange(before, toLocalInput(before))).toEqual({});
    expect(scheduleChange(before, '')).toEqual({ clearSchedule: true });
    expect(scheduleChange(null, '')).toEqual({});
    expect(scheduleChange(null, toLocalInput(before))).toEqual({ scheduledFor: before });
  });
});
