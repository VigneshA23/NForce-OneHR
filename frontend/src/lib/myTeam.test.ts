import { describe, expect, it } from 'vitest';
import type { ApprovalItem } from '../api/approvalCenter';
import { splitAttention, tabCoversOrganisation, type MyTeamTab } from './myTeam';

const TABS: MyTeamTab[] = ['overview', 'effort', 'negligence', 'penalties', 'penalty-analytics', 'assignments', 'growth', 'capacity', 'hybrid', 'reports'];
const canOnly = (...granted: string[]) => (m: string, a: string, s = 'ALL') => granted.includes(`${m}:${a}:${s}`);

describe('whose data a My Team tab shows', () => {
  it('nothing is organisation-wide without an organisation-wide permission', () => {
    const can = canOnly('attendance:VIEW:TEAM', 'attendance:EDIT:TEAM', 'reports:VIEW:TEAM');
    expect(TABS.filter((t) => tabCoversOrganisation(t, can))).toEqual([]);
  });

  it('each tab follows the permission its own data is checked against', () => {
    expect(TABS.filter((t) => tabCoversOrganisation(t, canOnly('attendance:VIEW:ALL')))).toEqual(['penalty-analytics']);
    expect(TABS.filter((t) => tabCoversOrganisation(t, canOnly('attendance:VIEW:ALL', 'attendance:EDIT:ALL')))).toEqual(['penalties', 'penalty-analytics']);
    expect(TABS.filter((t) => tabCoversOrganisation(t, canOnly('reports:VIEW:ALL')))).toEqual(['reports']);
  });

  it('overview, effort, negligence and growth are always direct reports', () => {
    const everything = () => true;
    for (const t of ['overview', 'effort', 'negligence', 'growth'] as const) expect(tabCoversOrganisation(t, everything)).toBe(false);
  });
});

it("needs-attention keeps the caller's own reports and only counts the rest", () => {
  const items = ['a', 'b', 'c', 'a'].map((employeeUserId) => ({ employeeUserId }) as ApprovalItem);
  const { team, others } = splitAttention(items, new Set(['a']));
  expect(team).toHaveLength(2);
  expect(others).toBe(2);
});
