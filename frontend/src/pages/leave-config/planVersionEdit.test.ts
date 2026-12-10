import { describe, expect, it } from 'vitest';
import type { LeavePlanVersionSummary, PlanVersionImpact } from '../../api/leave';
import { canDelete, canUpdate, defaultAction, impactHeadline, impactPeopleLine, rangeLabel, updateBlockedReason, updateLabel } from './planVersionEdit';

const fmt = (iso: string) => iso;
const version = (status: LeavePlanVersionSummary['status'], effectiveTo: string | null = null): LeavePlanVersionSummary => ({
  id: 'v', version: 3, effectiveFrom: '2026-11-12', effectiveTo, status, createdByName: 'HR', createdAt: '2026-11-12T10:00:00',
});
const impact = (p: Partial<PlanVersionImpact>): PlanVersionImpact => ({
  action: 'UPDATE', version: 3, effectiveFrom: '2026-11-12', effectiveTo: null, nothingChanged: false, changes: [],
  laterVersions: [], employees: 4, pendingLeave: 0, approvedLeave: 0, affectsPast: true, ...p,
});

describe('planVersionEdit', () => {
  it('updates scheduled versions by default, and starts a new version from the one in effect or a past one', () => {
    expect(defaultAction('SCHEDULED')).toBe('UPDATE');
    expect(defaultAction('CURRENT')).toBe('CREATE');
    expect(defaultAction('PAST')).toBe('CREATE');
  });

  it('keeps past versions as history and deletes only scheduled ones', () => {
    expect(canUpdate('PAST')).toBe(false);
    expect(canUpdate('CURRENT')).toBe(true);
    expect(canDelete('SCHEDULED')).toBe(true);
    expect(canDelete('CURRENT')).toBe(false);
    expect(updateBlockedReason(version('PAST', '2026-12-31'))).toContain('kept as history');
    expect(updateBlockedReason(version('CURRENT'))).toBeNull();
  });

  it('says which dates an update or a new version changes', () => {
    expect(rangeLabel('2026-11-12', null, fmt)).toBe('2026-11-12 onwards');
    expect(updateLabel(version('CURRENT'), fmt)).toBe('Update v3 — changes apply from 2026-11-12');
    expect(updateLabel(version('SCHEDULED', '2027-06-30'), fmt)).toBe('Update v3 — changes apply from 2026-11-12 to 2027-06-30');
    expect(impactHeadline(impact({}), fmt)).toBe('Update v3: its rules change for 2026-11-12 onwards.');
    expect(impactHeadline(impact({ action: 'CREATE', version: null, effectiveTo: '2026-12-31' }), fmt))
      .toBe('New version: the rules change for 2026-11-12 – 2026-12-31.');
  });

  it('counts the employees, and says leave already requested is not recalculated', () => {
    expect(impactPeopleLine(impact({ employees: 1 }))).toBe('1 employee is on this plan in these dates.');
    expect(impactPeopleLine(impact({ pendingLeave: 1, approvedLeave: 2 })))
      .toBe('4 employees are on this plan in these dates. 2 approved and 1 pending requests of the changed leave types fall in them; '
        + 'they keep the days they were counted with (they are not recalculated).');
  });
});
