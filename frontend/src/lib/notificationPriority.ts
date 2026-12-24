import type { NotificationItem } from '../api/notifications';

export type NotificationPriority = 'HIGH' | 'MEDIUM' | 'LOW';

/** The names the server files notifications under (NotificationCategories); also the page's category filter. */
export const ALL_CATEGORIES = [
  'Leave & Attendance',
  'Expense & Assets',
  'Payroll & Tax',
  'Documents & Policies',
  'Helpdesk',
  'Projects & Skills',
  'Onboarding & Exit',
  'Recognition',
  'Account & Security',
  'General',
] as const;

export type NotificationCategory = typeof ALL_CATEGORIES[number];

export function getCategory(n: NotificationItem): NotificationCategory {
  return ALL_CATEGORIES.find(c => c === n.category) ?? 'General';
}

export function getPriority(n: NotificationItem): NotificationPriority {
  const p = n.priority as NotificationPriority;
  if (p === 'HIGH' || p === 'MEDIUM' || p === 'LOW') return p;
  return 'MEDIUM';
}
