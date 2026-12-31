import type { MyPermissionsResponse } from '../api/me';
import { hasPermission } from './permissions';

/** Sent only to the employee a document belongs to, so they always open their own documents page. */
const OWN_DOCUMENT_TYPES = new Set([
  'DOCUMENT_VERIFIED', 'DOCUMENT_REJECTED', 'DOCUMENT_REMINDER', 'DOCUMENT_EXPIRY', 'ONBOARDING_STARTED',
]);

/**
 * Where a notification opens. Older document notifications were saved with /documents, the HR verification page,
 * which an employee cannot open; they lead to the employee's own documents instead.
 */
export function notificationLink(
  type: string, linkPath: string | null, permissions: MyPermissionsResponse | null | undefined,
): string | null {
  if (!linkPath || !/^\/documents(?=$|[/?#])/.test(linkPath)) return linkPath;
  if (!OWN_DOCUMENT_TYPES.has(type) && hasPermission(permissions, 'documents', 'VIEW', 'ALL')) return linkPath;
  return linkPath.replace(/^\/documents/, '/my-documents');
}
