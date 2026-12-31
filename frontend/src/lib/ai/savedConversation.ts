/**
 * Which assistant conversation to reopen after the panel is closed or the page refreshed. Only the
 * id is kept in the browser; the messages stay on the server, which only returns them to their owner.
 * Cleared at sign-in and sign-out (see authStore).
 */
const KEY = 'onehr-assistant-conversation';

export function savedConversationId(email: string | undefined): string | null {
  try {
    const saved = JSON.parse(localStorage.getItem(KEY) ?? 'null') as { email?: string; id?: string } | null;
    return email && saved?.email === email ? saved.id ?? null : null;
  } catch {
    return null; // storage unavailable or unreadable: just start a new conversation
  }
}

export function saveConversationId(email: string | undefined, id: string | null | undefined): void {
  if (!email || !id) return;
  try { localStorage.setItem(KEY, JSON.stringify({ email, id })); } catch { /* storage unavailable */ }
}

export function forgetConversation(): void {
  try { localStorage.removeItem(KEY); } catch { /* storage unavailable */ }
}
