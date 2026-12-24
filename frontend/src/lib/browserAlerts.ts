import type { NotificationItem } from '../api/notifications';
import { userScopedKey } from './userScopedStorageKey';

/**
 * Browser alerts for new notifications while OneHR is open in a background tab. The choice is kept per
 * person in this browser, because the browser's own permission is per browser too. Shell passes in what
 * its regular check finds; nothing is shown while the tab is in front, where the in-app popup shows it.
 */
const STORAGE_KEY = 'onehr.notif.browser';
const MAX_SEPARATE = 3;

export type AlertPermission = NotificationPermission | 'unsupported';

export function alertPermission(): AlertPermission {
  return typeof window !== 'undefined' && 'Notification' in window ? window.Notification.permission : 'unsupported';
}

function wanted(): boolean {
  try { return window.localStorage.getItem(userScopedKey(STORAGE_KEY)) === 'true'; } catch { return false; }
}

export function browserAlertsOn(): boolean {
  return wanted() && alertPermission() === 'granted';
}

/** Turns alerts on (asking the browser for permission first) or off. Returns whether they are on afterwards. */
export async function setBrowserAlerts(on: boolean): Promise<boolean> {
  if (on && alertPermission() === 'default') await window.Notification.requestPermission();
  const effective = on && alertPermission() === 'granted';
  try { window.localStorage.setItem(userScopedKey(STORAGE_KEY), String(effective)); } catch { /* best effort */ }
  return effective;
}

export interface BrowserAlert { title: string; body: string; linkPath: string | null }

/** What to show for newly arrived notifications: one each for a few, one summary for a burst. */
export function alertsFor(items: Pick<NotificationItem, 'title' | 'message' | 'linkPath'>[], enabled: boolean, tabHidden: boolean): BrowserAlert[] {
  if (!enabled || !tabHidden || items.length === 0) return [];
  if (items.length > MAX_SEPARATE) {
    return [{ title: `${items.length} new notifications`, body: items[0].title, linkPath: '/notifications' }];
  }
  return items.map((n) => ({ title: n.title, body: n.message, linkPath: n.linkPath }));
}

export function showBrowserAlerts(items: NotificationItem[], open: (path: string) => void): void {
  for (const a of alertsFor(items, browserAlertsOn(), document.hidden)) {
    try {
      const alert = new window.Notification(a.title, { body: a.body });
      alert.onclick = () => { window.focus(); if (a.linkPath) open(a.linkPath); alert.close(); };
    } catch { /* some mobile browsers only allow alerts from a service worker */ }
  }
}
