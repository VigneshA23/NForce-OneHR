import type { ApprovalItem } from '../api/approvalCenter';
import type { Can } from './access';

export type MyTeamTab = 'overview' | 'effort' | 'negligence' | 'penalties' | 'penalty-analytics' | 'assignments' | 'growth' | 'capacity' | 'hybrid' | 'reports';

/**
 * Whether the server answers this My Team tab for the whole organisation instead of the caller's direct
 * reports. One entry per tab whose endpoint widens for an organisation-wide permission (the same authority
 * the server checks); the other tabs are always direct reports, whoever asks. Drives both the wording that
 * says whose data is shown and which tabs somebody without direct reports still gets.
 */
export function tabCoversOrganisation(tab: MyTeamTab, can: Can): boolean {
  switch (tab) {
    case 'penalties': return can('attendance', 'VIEW') && can('attendance', 'EDIT');
    case 'penalty-analytics': return can('attendance', 'VIEW');
    case 'assignments': return can('employee_assignments', 'VIEW');
    case 'capacity': return can('project_allocations', 'VIEW');
    case 'hybrid': return can('attendance_requests', 'APPROVE');
    case 'reports': return can('reports', 'VIEW');
    default: return false;
  }
}

/**
 * My Team shows the caller's direct reports, so only their requests belong in "Needs your attention"; an HR
 * Admin's approval queue also holds everybody else's, which stay in the Approval Center.
 */
export function splitAttention(items: ApprovalItem[], directReportIds: ReadonlySet<string>): { team: ApprovalItem[]; others: number } {
  const team = items.filter(i => directReportIds.has(i.employeeUserId));
  return { team, others: items.length - team.length };
}
