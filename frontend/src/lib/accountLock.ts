// The sign-in page remembers which accounts the server said are locked, so a refresh still shows the notice.
// Only a notice: the server decides every attempt, so nothing here ever stops one from being sent. That is what
// lets someone else sign in on the same browser, and lets a person sign in as soon as an admin unlocks them.

export const LOCK_STORAGE_KEY = 'onehr:accountLock';

/** Lower-cased email -> when the lock ends (ISO). */
export type AccountLocks = Record<string, string>;

const key = (email: string) => email.trim().toLowerCase();

/** Locks still running. Also reads the earlier single `{ email, lockedUntil }` form; anything unreadable is dropped. */
export function parseLocks(raw: string | null, now: number): AccountLocks {
  if (!raw) return {};
  let stored: unknown;
  try { stored = JSON.parse(raw); } catch { return {}; }
  if (!stored || typeof stored !== 'object' || Array.isArray(stored)) return {};
  const s = stored as Record<string, unknown>;
  const all = typeof s.email === 'string' && typeof s.lockedUntil === 'string' ? { [key(s.email)]: s.lockedUntil } : s;
  return Object.fromEntries(Object.entries(all).filter(([, until]) => typeof until === 'string' && Date.parse(until) > now)) as AccountLocks;
}

export function withLock(locks: AccountLocks, email: string, lockedUntil: string): AccountLocks {
  return { ...locks, [key(email)]: lockedUntil };
}

export function withoutLock(locks: AccountLocks, email: string): AccountLocks {
  const { [key(email)]: _gone, ...rest } = locks;
  return rest;
}

/** When this account's lock ends, or null when it isn't locked. */
export function lockedUntil(locks: AccountLocks, email: string, now: number): string | null {
  const until = locks[key(email)];
  return until && Date.parse(until) > now ? until : null;
}
