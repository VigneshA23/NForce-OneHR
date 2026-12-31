import { describe, expect, it } from 'vitest';
import type { AttendanceRequestRecord } from '../api/attendanceRequests';
import { groupWfhRequests, wfhGroupStatus } from './wfhGroups';

function row(date: string, over: Partial<AttendanceRequestRecord> = {}): AttendanceRequestRecord {
  return {
    id: 'r-' + date, employeeUserId: 'emp-1', employeeName: 'Asha', employeeEmail: 'a@x.com', departmentName: null,
    requestType: 'WFH', requestDate: date, partialDayHours: null, partialDayMode: 'FULL_DAY', wfhDayFraction: 1,
    reason: 'Working from home', status: 'PENDING', assignedApproverId: null, assignedApproverName: null,
    notifyUserId: null, notifyUserName: null, reviewedByName: null, reviewedAt: null, reviewComment: null,
    createdAt: '2026-12-01T08:00:00+05:30', ...over,
  };
}

describe('groupWfhRequests', () => {
  it('shows one request that spans a weekend as ONE entry', () => {
    // Mon 7 to Mon 14 Dec 2026: Saturday and Sunday are not requested, so the dates have a gap.
    const dates = ['2026-12-07', '2026-12-08', '2026-12-09', '2026-12-10', '2026-12-11', '2026-12-14'];
    const groups = groupWfhRequests(dates.map(d => row(d, { requestGroupId: 'g-1' })));
    expect(groups).toHaveLength(1);
    expect(groups[0].map(r => r.requestDate)).toEqual(dates);
  });

  it('still keeps two different requests apart', () => {
    const rows = [
      row('2026-12-07', { requestGroupId: 'g-1' }), row('2026-12-08', { requestGroupId: 'g-1' }),
      row('2026-12-09', { requestGroupId: 'g-2' }),
    ];
    expect(groupWfhRequests(rows).map(g => g.length)).toEqual([2, 1]);
  });

  it('does not mix two employees who share a group id', () => {
    const rows = [row('2026-12-07', { requestGroupId: 'g-1' }), row('2026-12-08', { requestGroupId: 'g-1', employeeUserId: 'emp-2' })];
    expect(groupWfhRequests(rows)).toHaveLength(2);
  });

  it('keeps grouping older rows with no group id by back-to-back dates, reason and time', () => {
    const groups = groupWfhRequests([row('2026-12-07'), row('2026-12-08'), row('2026-12-10')]);
    expect(groups.map(g => g.length)).toEqual([2, 1]);
  });

  it('orders the entries by employee and first date', () => {
    const rows = [row('2026-12-15', { requestGroupId: 'g-2' }), row('2026-12-07', { requestGroupId: 'g-1' })];
    expect(groupWfhRequests(rows).map(g => g[0].requestDate)).toEqual(['2026-12-07', '2026-12-15']);
  });
});

describe('wfhGroupStatus', () => {
  const g = (...st: AttendanceRequestRecord['status'][]) => st.map((status, i) => row(`2026-12-0${i + 1}`, { status, requestGroupId: 'g' }));

  it('is Partially Approved when some days were approved and the rest rejected', () => {
    expect(wfhGroupStatus(g('APPROVED', 'REJECTED', 'REJECTED', 'APPROVED'))).toBe('PARTIALLY_APPROVED');
  });
  it('is Approved only when every day is, and Rejected only when every day is', () => {
    expect(wfhGroupStatus(g('APPROVED', 'APPROVED'))).toBe('APPROVED');
    expect(wfhGroupStatus(g('REJECTED', 'REJECTED'))).toBe('REJECTED');
  });
  it('stays Pending while any day is still pending', () => {
    expect(wfhGroupStatus(g('APPROVED', 'PENDING'))).toBe('PENDING');
  });
  it('ignores a day the employee cancelled when the rest were approved', () => {
    expect(wfhGroupStatus(g('APPROVED', 'CANCELLED', 'APPROVED'))).toBe('APPROVED');
    expect(wfhGroupStatus(g('WITHDRAWN', 'WITHDRAWN'))).toBe('WITHDRAWN');
  });
});
