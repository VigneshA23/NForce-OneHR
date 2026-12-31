import { describe, expect, it } from 'vitest';
import { lockedUntil, parseLocks, withLock, withoutLock } from './accountLock';

const NOW = Date.parse('2026-12-24T10:00:00Z');
const LATER = '2026-12-24T14:00:00Z';

describe('sign-in lock notice', () => {
  it('applies to the locked account only, whoever else uses the browser', () => {
    const locks = withLock({}, 'Asha@nforceone.com', LATER);
    expect(lockedUntil(locks, ' asha@NFORCEONE.com ', NOW)).toBe(LATER);
    expect(lockedUntil(locks, 'ravi@nforceone.com', NOW)).toBeNull();
    expect(lockedUntil(locks, '', NOW)).toBeNull();
  });
  it('keeps two locked accounts apart, and drops only the one that signs in', () => {
    const locks = withLock(withLock({}, 'a@x.com', LATER), 'b@x.com', LATER);
    expect(Object.keys(withoutLock(locks, 'A@x.com'))).toEqual(['b@x.com']);
  });
  it('ends when the time is up', () => {
    expect(lockedUntil(withLock({}, 'a@x.com', LATER), 'a@x.com', Date.parse(LATER))).toBeNull();
    expect(parseLocks(JSON.stringify({ 'a@x.com': LATER }), Date.parse(LATER) + 1)).toEqual({});
  });
  it('reads what earlier versions stored, and ignores rubbish', () => {
    expect(parseLocks(JSON.stringify({ email: 'A@x.com', lockedUntil: LATER }), NOW)).toEqual({ 'a@x.com': LATER });
    for (const raw of [null, '', 'nope', '[]', '"x"', '{"a@x.com":5}']) expect(parseLocks(raw, NOW)).toEqual({});
  });
});
