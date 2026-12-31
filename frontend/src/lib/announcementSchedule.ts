import type { Announcement } from '../api/policies';

/** The server leaves an announcement as a draft when its publishing time was missed by more than this. */
const MISSED_AFTER_MS = 2 * 24 * 60 * 60 * 1000;

export type AnnouncementState = 'published' | 'scheduled' | 'draft';

export function announcementState(a: Pick<Announcement, 'published' | 'scheduledFor'>, now = Date.now()): AnnouncementState {
  if (a.published) return 'published';
  if (!a.scheduledFor) return 'draft';
  return new Date(a.scheduledFor).getTime() > now - MISSED_AFTER_MS ? 'scheduled' : 'draft';
}

/** An instant as the value of a datetime-local field, in the reader's own time zone. */
export function toLocalInput(iso: string | null | undefined): string {
  if (!iso) return '';
  const d = new Date(iso);
  const p = (n: number) => String(n).padStart(2, '0');
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())}T${p(d.getHours())}:${p(d.getMinutes())}`;
}

/** The schedule part of an edit: only what changed, so an untouched time is never sent back and refused as past. */
export function scheduleChange(before: string | null, input: string): { scheduledFor?: string; clearSchedule?: boolean } {
  if (input === toLocalInput(before)) return {};
  return input ? { scheduledFor: new Date(input).toISOString() } : { clearSchedule: true };
}
