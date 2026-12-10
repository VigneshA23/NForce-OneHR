import type { LeavePlanVersionSummary, PlanVersionImpact } from '../../api/leave';

/** Saving a plan's rules: change the version viewed in place, or start a new version from a date. */
export type VersionSaveAction = 'UPDATE' | 'CREATE';
type Status = LeavePlanVersionSummary['status'];
type Fmt = (iso: string) => string;

/** Past versions are history: they can't be updated (a new version from a past date changes those dates). */
export function canUpdate(status: Status): boolean {
  return status !== 'PAST';
}

/** Only a version that hasn't started yet can be deleted. */
export function canDelete(status: Status): boolean {
  return status === 'SCHEDULED';
}

/**
 * What Save does by default for the version viewed: a scheduled version is updated; for the version in effect (or a past
 * one) a new version is started, so nothing changes backwards unless HR chooses to.
 */
export function defaultAction(status: Status): VersionSaveAction {
  return status === 'SCHEDULED' ? 'UPDATE' : 'CREATE';
}

/** "12 Nov 2026 onwards" / "1 Jan 2026 – 11 Nov 2026". */
export function rangeLabel(from: string, to: string | null, fmt: Fmt): string {
  return to ? `${fmt(from)} – ${fmt(to)}` : `${fmt(from)} onwards`;
}

/** The radio label of "Update this version". */
export function updateLabel(v: LeavePlanVersionSummary, fmt: Fmt): string {
  return `Update v${v.version} — changes apply from ${fmt(v.effectiveFrom)}${v.effectiveTo ? ` to ${fmt(v.effectiveTo)}` : ''}`;
}

/** Why "Update this version" can't be chosen, else null. */
export function updateBlockedReason(v: LeavePlanVersionSummary): string | null {
  return canUpdate(v.status) ? null
    : `v${v.version} is in the past and kept as history. To change those dates, start a new version from the date the change should apply.`;
}

/** The confirm screen's first line: what the save does and for which dates. */
export function impactHeadline(i: PlanVersionImpact, fmt: Fmt): string {
  const dates = rangeLabel(i.effectiveFrom, i.effectiveTo, fmt);
  return i.action === 'UPDATE'
    ? `Update v${i.version}: its rules change for ${dates}.`
    : `New version: the rules change for ${dates}.`;
}

/** The employees and leave the change concerns, and that leave already requested is not recalculated. */
export function impactPeopleLine(i: PlanVersionImpact): string {
  const people = `${i.employees} employee${i.employees === 1 ? '' : 's'} ${i.employees === 1 ? 'is' : 'are'} on this plan in these dates.`;
  const leave = i.pendingLeave + i.approvedLeave;
  if (leave === 0) return people;
  return `${people} ${i.approvedLeave} approved and ${i.pendingLeave} pending request${leave === 1 ? '' : 's'} of the changed leave types fall in them; `
    + 'they keep the days they were counted with (they are not recalculated).';
}
