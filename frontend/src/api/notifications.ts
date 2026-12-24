import { API_ORIGIN } from './config';
import { notificationLink } from '../lib/notificationLinks';
import { useAuthStore } from '../store/authStore';
const BASE = `${API_ORIGIN}/api/notifications`;

export interface NotificationItem {
  id: number;
  type: string;
  /** What the server files it under (see lib/notificationPriority). */
  category?: string;
  title: string;
  message: string;
  linkPath: string | null;
  read: boolean;
  priority: string;
  createdAt: string;
}

export interface PagedNotifications {
  content: NotificationItem[];
  totalElements: number;
  totalPages: number;
  number: number;
  size: number;
}

async function handle<T>(res: Response): Promise<T> {
  let body: unknown = {};
  try { body = await res.json(); } catch { /* non-JSON */ }
  if (!res.ok) throw new Error((body as { message?: string }).message ?? 'Request failed');
  return body as T;
}

/** Filters of the Notifications page, applied by the server across every page of the list. */
export interface NotificationFilters {
  search?: string;
  category?: string;
  priority?: string;
  read?: boolean;
  oldestFirst?: boolean;
}

/** The signed-in person's switches; the server honours them when it creates notifications and email copies. */
export interface NotificationPreferences {
  emailCopies: boolean;
  hrAnnouncements: boolean;
  leaveUpdates: boolean;
  approvalUpdates: boolean;
  documentReminders: boolean;
}

export function notificationQuery(page: number, size: number, f: NotificationFilters = {}): string {
  const q = new URLSearchParams({ page: String(page), size: String(size) });
  if (f.search?.trim()) q.set('search', f.search.trim());
  if (f.category) q.set('category', f.category);
  if (f.priority) q.set('priority', f.priority);
  if (f.read !== undefined) q.set('read', String(f.read));
  if (f.oldestFirst) q.set('oldestFirst', 'true');
  return q.toString();
}

/** Every reader of notifications gets links they can open (see lib/notificationLinks). */
function withOpenableLinks(page: PagedNotifications): PagedNotifications {
  const { permissions } = useAuthStore.getState();
  return { ...page, content: page.content.map(n => ({ ...n, linkPath: notificationLink(n.type, n.linkPath, permissions) })) };
}

export const notificationsApi = {
  preferences: (token: string) =>
    fetch(`${BASE}/preferences`, { headers: { Authorization: `Bearer ${token}` } }).then(handle<NotificationPreferences>),

  savePreferences: (token: string, prefs: NotificationPreferences) =>
    fetch(`${BASE}/preferences`, {
      method: 'PUT',
      headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${token}` },
      body: JSON.stringify(prefs),
    }).then(handle<NotificationPreferences>),

  list: (token: string, page = 0, size = 20, filters: NotificationFilters = {}) =>
    fetch(`${BASE}?${notificationQuery(page, size, filters)}`, {
      headers: { Authorization: `Bearer ${token}` },
    }).then(handle<PagedNotifications>).then(withOpenableLinks),

  unread: (token: string, page = 0, size = 8) =>
    fetch(`${BASE}/unread?page=${page}&size=${size}`, {
      headers: { Authorization: `Bearer ${token}` },
    }).then(handle<PagedNotifications>).then(withOpenableLinks),

  unreadCount: (token: string) =>
    fetch(`${BASE}/unread-count`, {
      headers: { Authorization: `Bearer ${token}` },
    }).then(handle<{ count: number }>),

  markRead: (token: string, id: number) =>
    fetch(`${BASE}/${id}/read`, {
      method: 'PATCH',
      headers: { Authorization: `Bearer ${token}` },
    }),

  markAllRead: (token: string) =>
    fetch(`${BASE}/read-all`, {
      method: 'PATCH',
      headers: { Authorization: `Bearer ${token}` },
    }),
};
