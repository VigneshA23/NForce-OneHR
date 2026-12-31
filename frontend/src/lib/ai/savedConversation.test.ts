import { beforeEach, describe, expect, it, vi } from 'vitest';
import { forgetConversation, saveConversationId, savedConversationId } from './savedConversation';

describe('saved assistant conversation', () => {
  beforeEach(() => {
    const data = new Map<string, string>();
    vi.stubGlobal('localStorage', {
      getItem: (k: string) => data.get(k) ?? null,
      setItem: (k: string, v: string) => { data.set(k, v); },
      removeItem: (k: string) => { data.delete(k); },
    });
  });

  it('is returned only to the person who had it', () => {
    saveConversationId('a@x.com', 'c1');
    expect(savedConversationId('a@x.com')).toBe('c1');
    expect(savedConversationId('b@x.com')).toBeNull();
  });
  it('is gone once forgotten', () => {
    saveConversationId('a@x.com', 'c1');
    forgetConversation();
    expect(savedConversationId('a@x.com')).toBeNull();
  });
});
