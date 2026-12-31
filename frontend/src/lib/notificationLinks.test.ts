import { describe, expect, it } from 'vitest';
import type { MyPermissionsResponse } from '../api/me';
import { notificationLink } from './notificationLinks';

const perms = (permissions: MyPermissionsResponse['permissions']): MyPermissionsResponse => ({ primaryRole: 'X', roles: [], permissions });
const employee = perms({});
const hr = perms({ documents: { VIEW: ['ALL'] } });

describe('notificationLink', () => {
  it('sends document notifications to the page the employee can open', () => {
    expect(notificationLink('DOCUMENT_REJECTED', '/documents', employee)).toBe('/my-documents');
    expect(notificationLink('DOCUMENT_EXPIRY', '/documents?doc=abc', employee)).toBe('/my-documents?doc=abc');
    // HR people have documents of their own too: these types are always about the reader's own document.
    expect(notificationLink('DOCUMENT_VERIFIED', '/documents', hr)).toBe('/my-documents');
  });

  it('keeps the HR page for a revert notice when the reader can open it', () => {
    expect(notificationLink('REVERT', '/documents', hr)).toBe('/documents');
    expect(notificationLink('REVERT', '/documents', employee)).toBe('/my-documents');
  });

  it('leaves every other link alone', () => {
    expect(notificationLink('LEAVE_APPROVED', '/leave', employee)).toBe('/leave');
    expect(notificationLink('DOCUMENT_VERIFIED', '/my-documents', employee)).toBe('/my-documents');
    expect(notificationLink('X', '/documents-archive', employee)).toBe('/documents-archive');
    expect(notificationLink('X', null, employee)).toBeNull();
  });
});
