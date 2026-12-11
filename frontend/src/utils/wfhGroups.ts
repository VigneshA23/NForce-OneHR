import type { AttendanceRequestRecord } from '../api/attendanceRequests';

/** ISO date N days after a given ISO date. */
function isoDaysAfter(iso: string, n: number): string {
  const [y, m, d] = iso.split('-').map(Number);
  const date = new Date(y, m - 1, d + n);
  const pad = (v: number) => String(v).padStart(2, '0');
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())}`;
}

const byEmployeeThenDate = (a: AttendanceRequestRecord, b: AttendanceRequestRecord) => {
  if (a.employeeUserId !== b.employeeUserId) return a.employeeUserId < b.employeeUserId ? -1 : 1;
  return a.requestDate < b.requestDate ? -1 : a.requestDate > b.requestDate ? 1 : 0;
};

/**
 * Work From Home requests are stored one row per working date. This puts the rows of one submission back together
 * for display, so a range that crosses a weekly off or a holiday still shows as ONE request.
 *
 * - Rows that carry a request group id (every multi-day request since WFH-03) are grouped by it, however far apart
 *   their dates are (a weekend or holiday in the middle leaves a gap).
 * - Older rows have no group id. They are grouped as before: same employee, same reason, back-to-back calendar
 *   dates, created within 10 minutes of each other.
 *
 * Grouping is for display only; every date keeps its own status and its own approve or reject.
 */
export function groupWfhRequests(rows: AttendanceRequestRecord[]): AttendanceRequestRecord[][] {
  const grouped = new Map<string, AttendanceRequestRecord[]>();
  const legacy: AttendanceRequestRecord[] = [];
  for (const r of rows) {
    if (r.requestGroupId) {
      const key = `${r.employeeUserId}|${r.requestGroupId}`;
      const list = grouped.get(key);
      if (list) list.push(r); else grouped.set(key, [r]);
    } else {
      legacy.push(r);
    }
  }

  const groups: AttendanceRequestRecord[][] = [...grouped.values()].map(g => [...g].sort(byEmployeeThenDate));
  const sorted = [...legacy].sort(byEmployeeThenDate);
  const legacyGroups: AttendanceRequestRecord[][] = [];
  for (const r of sorted) {
    const prevGroup = legacyGroups[legacyGroups.length - 1];
    const prev = prevGroup?.[prevGroup.length - 1];
    const sameBatch = !!prev
      && prev.employeeUserId === r.employeeUserId
      && prev.reason === r.reason
      && isoDaysAfter(prev.requestDate, 1) === r.requestDate
      && Math.abs(new Date(prev.createdAt).getTime() - new Date(r.createdAt).getTime()) <= 10 * 60 * 1000;
    if (sameBatch && prevGroup) prevGroup.push(r);
    else legacyGroups.push([r]);
  }
  groups.push(...legacyGroups);
  return groups.sort((a, b) => byEmployeeThenDate(a[0], b[0]));
}

/** What a whole multi-day request is shown as. A mix of approved and rejected days is PARTIALLY_APPROVED. */
export type WfhGroupStatus = 'PENDING' | 'APPROVED' | 'PARTIALLY_APPROVED' | 'REJECTED' | 'WITHDRAWN' | 'CANCELLED';

/**
 * - any date still pending: PENDING (the request still needs action)
 * - every date approved: APPROVED; every date rejected: REJECTED
 * - some approved and some rejected: PARTIALLY_APPROVED (never "Rejected", the approved days are real)
 * - dates the employee withdrew or cancelled are left out of the above; if all of them were, that is the status
 */
export function wfhGroupStatus(group: AttendanceRequestRecord[]): WfhGroupStatus {
  const live = group.filter(r => r.status !== 'WITHDRAWN' && r.status !== 'CANCELLED');
  if (live.length === 0) return (group[0]?.status === 'WITHDRAWN' ? 'WITHDRAWN' : 'CANCELLED');
  if (live.some(r => r.status === 'PENDING')) return 'PENDING';
  const approved = live.filter(r => r.status === 'APPROVED').length;
  if (approved === live.length) return 'APPROVED';
  if (approved === 0) return 'REJECTED';
  return 'PARTIALLY_APPROVED';
}
