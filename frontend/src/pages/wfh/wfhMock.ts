/**
 * MOCK ONLY (design review, not used by the real app): an in-memory stand-in for the Work From Home
 * policy and assignment endpoints, following the server's rules: names unique, one default, safe
 * deletion, no overlapping assignments, an individual assignment over a rule over the default, and
 * resolution by date. Edits last until the page is reloaded.
 */
import type { WfhPolicy } from '../../api/attendanceRequests';

export interface MockEmployee { id: string; code: string; name: string; dept: string; location: string; shift: string; type: string; grade: string }
interface MockAllocation { id: string; employeeUserId: string; policyId: string; effectiveFrom: string; effectiveTo: string | null; createdAt: string }
interface MockRule {
  id: string; name: string; priority: number; targetId: string; active: boolean;
  departmentId: string | null; locationId: string | null; shiftId: string | null; employmentType: string | null; grade: string | null;
}
interface MockStint { employeeUserId: string; policyId: string; ruleName: string; effectiveFrom: string; effectiveTo: string | null }

const iso = (d: Date) => `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`;
const plus = (n: number) => { const d = new Date(); d.setDate(d.getDate() + n); return iso(d); };
export const today = () => iso(new Date());

export const DEPARTMENTS = [{ id: 'd-eng', name: 'Engineering', active: true }, { id: 'd-sup', name: 'Customer Support', active: true }, { id: 'd-fin', name: 'Finance', active: true }];
export const LOCATIONS = [{ id: 'l-hyd', name: 'Hyderabad', active: true }, { id: 'l-blr', name: 'Bangalore', active: true }, { id: 'l-lon', name: 'London', active: true }];
export const SHIFTS = [{ id: 's-gen', name: 'General Shift' }, { id: 's-night', name: 'Night Shift' }];

export const EMPLOYEES: MockEmployee[] = [
  { id: 'e1', code: 'NF-101', name: 'Asha Rao', dept: 'd-eng', location: 'l-hyd', shift: 's-gen', type: 'FULL_TIME', grade: 'G6' },
  { id: 'e2', code: 'NF-102', name: 'Ravi Kumar', dept: 'd-eng', location: 'l-blr', shift: 's-gen', type: 'FULL_TIME', grade: 'G5' },
  { id: 'e3', code: 'NF-103', name: 'Meera Nair', dept: 'd-sup', location: 'l-hyd', shift: 's-night', type: 'FULL_TIME', grade: 'G5' },
  { id: 'e4', code: 'NF-104', name: 'Vikram Singh', dept: 'd-sup', location: 'l-blr', shift: 's-night', type: 'CONTRACT', grade: 'G4' },
  { id: 'e5', code: 'NF-105', name: 'Priya Shah', dept: 'd-fin', location: 'l-lon', shift: 's-gen', type: 'FULL_TIME', grade: 'G6' },
  { id: 'e6', code: 'NF-106', name: 'Karan Mehta', dept: 'd-eng', location: 'l-hyd', shift: 's-gen', type: 'CONTRACT', grade: 'G5' },
  { id: 'e7', code: 'NF-107', name: 'Divya Iyer', dept: 'd-eng', location: 'l-hyd', shift: 's-gen', type: 'FULL_TIME', grade: 'G5' },
  { id: 'e8', code: 'NF-108', name: 'Rohit Jain', dept: 'd-fin', location: 'l-blr', shift: 's-gen', type: 'INTERN', grade: 'G3' },
];

const base = (): Omit<WfhPolicy, 'id' | 'name'> => ({
  limitPerWeek: null, limitPerMonth: 2, limitPerYear: null, noticeDays: 2, noticeDayType: 'CALENDAR', backDatedDays: 0,
  allowedModes: ['FULL_DAY', 'FIRST_HALF', 'SECOND_HALF'], approvalMode: 'MANAGER_APPROVAL', restrictedWeekdays: [],
  restrictDayBeforeHoliday: false, restrictDayAfterHoliday: false, overLimitBehaviour: 'BLOCK',
  partialDayMonthlyMinutes: 120, partialDayAllowedModes: ['LATE_ARRIVE', 'INTERVENING_TIMEOFF', 'LEAVING_EARLY'], partialDayNoticeDays: 0,
});

let policies: WfhPolicy[] = [];
let allocations: MockAllocation[] = [];
let rules: MockRule[] = [];
let stints: MockStint[] = [];
let seq = 100;
const listeners = new Set<() => void>();
export const onMockChange = (cb: () => void) => { listeners.add(cb); return () => { listeners.delete(cb); }; };
const changed = () => listeners.forEach((cb) => cb());

export function resetMock() {
  policies = [
    { id: 'p-default', name: 'Default WFH policy', defaultPolicy: true, updatedAt: new Date().toISOString(), ...base() },
    { id: 'p-contractor', name: 'Contractors', defaultPolicy: false, updatedAt: new Date().toISOString(), ...base(), limitPerMonth: null, noticeDays: 0, backDatedDays: 2, approvalMode: 'AUTO_APPROVE', partialDayMonthlyMinutes: 240, partialDayNoticeDays: 0 },
    { id: 'p-india', name: 'Full-time India', defaultPolicy: false, updatedAt: new Date().toISOString(), ...base(), limitPerMonth: 2, limitPerWeek: 1, restrictedWeekdays: ['MONDAY'], overLimitBehaviour: 'ALLOW_WITH_JUSTIFICATION', partialDayMonthlyMinutes: 90, partialDayAllowedModes: ['LATE_ARRIVE', 'LEAVING_EARLY'], partialDayNoticeDays: 1 },
  ];
  rules = [
    { id: 'r1', name: 'Contractors', priority: 10, targetId: 'p-contractor', active: true, departmentId: null, locationId: null, shiftId: null, employmentType: 'CONTRACT', grade: null },
    { id: 'r2', name: 'Full-time India', priority: 20, targetId: 'p-india', active: true, departmentId: null, locationId: 'l-hyd', shiftId: null, employmentType: 'FULL_TIME', grade: null },
  ];
  // Asha is assigned the contractor policy for a stretch, and Ravi is booked onto the India policy from next month.
  allocations = [
    { id: 'a1', employeeUserId: 'e1', policyId: 'p-contractor', effectiveFrom: plus(-10), effectiveTo: plus(20), createdAt: new Date().toISOString() },
    { id: 'a2', employeeUserId: 'e2', policyId: 'p-india', effectiveFrom: plus(15), effectiveTo: null, createdAt: new Date().toISOString() },
    { id: 'a3', employeeUserId: 'e1', policyId: 'p-india', effectiveFrom: plus(-90), effectiveTo: plus(-40), createdAt: new Date().toISOString() },
  ];
  stints = [{ employeeUserId: 'e3', policyId: 'p-default', ruleName: 'Earlier rule', effectiveFrom: plus(-200), effectiveTo: plus(-100) }];
}
resetMock();

// ── rules, resolution ───────────────────────────────────────────────────────────────────────

function ruleFor(e: MockEmployee): MockRule | undefined {
  return [...rules].sort((a, b) => a.priority - b.priority).filter((r) => r.active && policies.some((p) => p.id === r.targetId))
    .find((r) => (!r.departmentId || r.departmentId === e.dept) && (!r.locationId || r.locationId === e.location)
      && (!r.shiftId || r.shiftId === e.shift) && (!r.employmentType || r.employmentType === e.type) && (!r.grade || r.grade === e.grade));
}
const covers = (a: MockAllocation, date: string) => a.effectiveFrom <= date && (!a.effectiveTo || a.effectiveTo >= date);
const defaultPolicy = () => policies.find((p) => p.defaultPolicy) as WfhPolicy;
const policyName = (id: string) => policies.find((p) => p.id === id)?.name ?? 'Unknown policy';
const status = (a: MockAllocation) => (a.effectiveTo && a.effectiveTo < today() ? 'HISTORICAL' : a.effectiveFrom > today() ? 'FUTURE' : 'CURRENT');

/** Individual assignment over a rule over the default, for one employee on one date. */
export function resolveFor(employeeId: string, date: string): { policy: WfhPolicy; source: 'ALLOCATION' | 'RULE' | 'DEFAULT'; ruleName: string | null } {
  const e = EMPLOYEES.find((x) => x.id === employeeId) as MockEmployee;
  const a = allocations.find((x) => x.employeeUserId === employeeId && covers(x, date));
  if (a && policies.some((p) => p.id === a.policyId)) return { policy: policies.find((p) => p.id === a.policyId) as WfhPolicy, source: 'ALLOCATION', ruleName: null };
  const r = ruleFor(e);
  if (r) return { policy: policies.find((p) => p.id === r.targetId) as WfhPolicy, source: 'RULE', ruleName: r.name };
  return { policy: defaultPolicy(), source: 'DEFAULT', ruleName: null };
}

const allocDto = (a: MockAllocation) => ({ id: a.id, employeeUserId: a.employeeUserId, policyId: a.policyId, policyName: policyName(a.policyId), effectiveFrom: a.effectiveFrom, effectiveTo: a.effectiveTo, status: status(a), createdAt: a.createdAt });
function rowOf(e: MockEmployee) {
  const r = resolveFor(e.id, today());
  const mine = allocations.filter((a) => a.employeeUserId === e.id);
  const cur = mine.find((a) => covers(a, today()));
  const up = mine.filter((a) => a.effectiveFrom > today()).sort((a, b) => a.effectiveFrom.localeCompare(b.effectiveFrom))[0];
  return {
    employeeUserId: e.id, employeeCode: e.code, fullName: e.name, active: true,
    departmentId: e.dept, departmentName: DEPARTMENTS.find((d) => d.id === e.dept)?.name ?? null,
    locationId: e.location, locationName: LOCATIONS.find((l) => l.id === e.location)?.name ?? null,
    policyId: r.policy.id, policyName: r.policy.name, source: r.source, ruleName: r.ruleName,
    currentAllocation: cur ? allocDto(cur) : null, upcomingAllocation: up ? allocDto(up) : null,
  };
}
const empCount = (policyId: string) => EMPLOYEES.filter((e) => resolveFor(e.id, today()).policy.id === policyId).length;
const overlaps = (employeeId: string, from: string, to: string | null, exclude?: string) =>
  allocations.find((a) => a.employeeUserId === employeeId && a.id !== exclude && (!a.effectiveTo || a.effectiveTo >= from) && (!to || a.effectiveFrom <= to));

function ruleDto(r: MockRule) {
  const crit = [r.departmentId && `Department = ${DEPARTMENTS.find((d) => d.id === r.departmentId)?.name}`, r.locationId && `Location = ${LOCATIONS.find((l) => l.id === r.locationId)?.name}`,
    r.shiftId && `Shift = ${SHIFTS.find((s) => s.id === r.shiftId)?.name}`, r.employmentType && `Employment type = ${r.employmentType.replace('_', ' ').toLowerCase()}`, r.grade && `Grade = ${r.grade}`].filter(Boolean).join(' AND ');
  return {
    id: r.id, domain: 'WFH_POLICY', targetId: r.targetId, targetName: policyName(r.targetId), name: r.name, priority: r.priority,
    departmentId: r.departmentId, departmentName: DEPARTMENTS.find((d) => d.id === r.departmentId)?.name ?? null,
    locationId: r.locationId, locationName: LOCATIONS.find((l) => l.id === r.locationId)?.name ?? null,
    shiftId: r.shiftId, shiftName: SHIFTS.find((s) => s.id === r.shiftId)?.name ?? null, employmentType: r.employmentType, grade: r.grade,
    active: r.active, criteriaText: crit, assignedCount: EMPLOYEES.filter((e) => ruleFor(e)?.id === r.id).length, updatedAt: new Date().toISOString(),
  };
}

// ── request handling ────────────────────────────────────────────────────────────────────────

type Reply = { status: number; body: unknown };
const ok = (body: unknown, status = 200): Reply => ({ status, body });
const fail = (message: string, status = 400): Reply => ({ status, body: { message } });

function validate(p: WfhPolicy): string | null {
  for (const v of [p.limitPerWeek, p.limitPerMonth, p.limitPerYear]) if (v != null && (v * 2) % 1 !== 0) return 'Limits are counted in days, and a half day counts 0.5, so use whole or half days';
  if (!p.allowedModes?.length) return 'Allow at least one duration: full day, first half or second half';
  if (!p.partialDayAllowedModes?.length) return 'Allow at least one Partial Day mode: Late Arrival, Intervening Time-off or Leaving Early';
  if (p.partialDayMonthlyMinutes != null && p.partialDayMonthlyMinutes < 0) return 'Partial Day minutes cannot be negative';
  if ((p.restrictedWeekdays ?? []).length >= 7) return 'Restricting every day of the week would block all Work From Home';
  if (!p.name?.trim()) return 'Policy name is required';
  return null;
}

export function mockHandle(method: string, path: string, search: URLSearchParams, bodyText: string): Reply | null {
  const body = bodyText ? JSON.parse(bodyText) : {};
  let m: RegExpMatchArray | null;

  // org lists used by the shared rules screen
  if (method === 'GET' && /\/api\/org\/departments$/.test(path)) return ok(DEPARTMENTS);
  if (method === 'GET' && /\/api\/org\/locations$/.test(path)) return ok(LOCATIONS);
  if (method === 'GET' && /\/api\/org\/shifts$/.test(path)) return ok(SHIFTS);
  if (method === 'GET' && /\/api\/org\/designations$/.test(path)) return ok([{ grade: 'G3' }, { grade: 'G4' }, { grade: 'G5' }, { grade: 'G6' }]);

  // policies
  if (/\/api\/wfh-policies$/.test(path)) {
    if (method === 'GET') return ok([...policies].sort((a, b) => Number(b.defaultPolicy) - Number(a.defaultPolicy) || a.name.localeCompare(b.name)).map((p) => ({ ...p, employeeCount: empCount(p.id as string) })));
    if (method === 'POST') {
      const err = validate(body); if (err) return fail(err);
      if (policies.some((p) => p.name.toLowerCase() === body.name.trim().toLowerCase())) return fail(`A Work From Home policy named "${body.name.trim()}" already exists`);
      const p: WfhPolicy = { ...body, id: 'p-' + (seq++), name: body.name.trim(), defaultPolicy: false, updatedAt: new Date().toISOString() };
      policies.push(p); changed(); return ok(p, 201);
    }
  }
  if ((m = path.match(/\/api\/wfh-policies\/([^/]+)\/default$/)) && method === 'POST') {
    const next = policies.find((p) => p.id === m![1]); if (!next) return fail('Work From Home policy not found', 404);
    policies.forEach((p) => { p.defaultPolicy = false; }); next.defaultPolicy = true; changed(); return ok(next);
  }
  if ((m = path.match(/\/api\/wfh-policies\/([^/]+)$/))) {
    const p = policies.find((x) => x.id === m![1]); if (!p) return fail('Work From Home policy not found', 404);
    if (method === 'GET') return ok(p);
    if (method === 'PUT') {
      const err = validate(body); if (err) return fail(err);
      if (policies.some((x) => x.id !== p.id && x.name.toLowerCase() === body.name.trim().toLowerCase())) return fail(`A Work From Home policy named "${body.name.trim()}" already exists`);
      Object.assign(p, body, { id: p.id, name: body.name.trim(), defaultPolicy: p.defaultPolicy, updatedAt: new Date().toISOString() }); changed(); return ok(p);
    }
    if (method === 'DELETE') {
      if (p.defaultPolicy) return fail('The default policy cannot be deleted. Make another policy the default first.', 409);
      const n = allocations.filter((a) => a.policyId === p.id).length;
      if (n > 0) return fail(`This policy has ${n} individual assignment(s). End or move them before deleting it.`, 409);
      if (rules.some((r) => r.targetId === p.id)) return fail('An assignment rule points at this policy. Change or delete the rule first.', 409);
      if (stints.some((s) => s.policyId === p.id)) return fail('Employees were assigned to this policy by a rule, and that history is kept. It cannot be deleted.', 409);
      policies = policies.filter((x) => x.id !== p.id); changed(); return ok(null, 204);
    }
  }

  // assignment: employees, history, resolution
  if (method === 'GET' && /\/api\/wfh-policy-assignments\/employees$/.test(path)) return ok(EMPLOYEES.map(rowOf));
  if ((m = path.match(/\/api\/wfh-policy-assignments\/employees\/([^/]+)\/resolve$/)) && method === 'GET') {
    const r = resolveFor(m[1], search.get('date') ?? today());
    return ok({ date: search.get('date'), policyId: r.policy.id, policyName: r.policy.name, source: r.source, ruleName: r.ruleName });
  }
  if ((m = path.match(/\/api\/wfh-policy-assignments\/employees\/([^/]+)$/)) && method === 'GET') {
    const e = EMPLOYEES.find((x) => x.id === m![1]); if (!e) return fail('Employee not found', 404);
    const open = ruleFor(e);
    const ruleHistory = [
      ...(open ? [{ policyId: open.targetId, policyName: policyName(open.targetId), ruleName: open.name, effectiveFrom: plus(-90), effectiveTo: null }] : []),
      ...stints.filter((s) => s.employeeUserId === e.id).map((s) => ({ policyId: s.policyId, policyName: policyName(s.policyId), ruleName: s.ruleName, effectiveFrom: s.effectiveFrom, effectiveTo: s.effectiveTo })),
    ];
    return ok({ employee: rowOf(e), history: allocations.filter((a) => a.employeeUserId === e.id).sort((a, b) => b.effectiveFrom.localeCompare(a.effectiveFrom)).map(allocDto), ruleHistory });
  }

  // assignment: individual allocations
  if (/\/api\/wfh-policy-assignments\/allocations\/check-conflicts$/.test(path) && method === 'POST') {
    const out: Record<string, unknown> = {};
    for (const id of body.employeeUserIds as string[]) { const c = overlaps(id, body.effectiveFrom, body.effectiveTo ?? null, body.excludeAllocationId); if (c) out[id] = allocDto(c); }
    return ok(out);
  }
  const clash = (id: string, from: string, to: string | null, exclude?: string) => {
    const c = overlaps(id, from, to, exclude);
    return c ? `This employee already has an assignment to "${policyName(c.policyId)}" covering ${c.effectiveFrom}${c.effectiveTo ? ` to ${c.effectiveTo}` : ' onward (no end date)'}. Edit or remove that assignment first.` : null;
  };
  if (/\/api\/wfh-policy-assignments\/allocations$/.test(path) && method === 'POST') {
    if (body.effectiveTo && body.effectiveTo < body.effectiveFrom) return fail('Effective To cannot be before Effective From');
    const c = clash(body.employeeUserId, body.effectiveFrom, body.effectiveTo ?? null); if (c) return fail(c, 409);
    const a: MockAllocation = { id: 'a' + (seq++), employeeUserId: body.employeeUserId, policyId: body.policyId, effectiveFrom: body.effectiveFrom, effectiveTo: body.effectiveTo ?? null, createdAt: new Date().toISOString() };
    allocations.push(a); changed(); return ok(allocDto(a), 201);
  }
  if (/\/api\/wfh-policy-assignments\/allocations\/bulk$/.test(path) && method === 'POST') {
    const succeededIds: string[] = []; const failed: { employeeUserId: string; reason: string }[] = [];
    for (const id of body.employeeUserIds as string[]) {
      const c = clash(id, body.effectiveFrom, body.effectiveTo ?? null);
      if (c) { failed.push({ employeeUserId: id, reason: c }); continue; }
      allocations.push({ id: 'a' + (seq++), employeeUserId: id, policyId: body.policyId, effectiveFrom: body.effectiveFrom, effectiveTo: body.effectiveTo ?? null, createdAt: new Date().toISOString() });
      succeededIds.push(id);
    }
    changed(); return ok({ succeededIds, failed });
  }
  if (/\/api\/wfh-policy-assignments\/allocations\/bulk-remove$/.test(path) && method === 'POST') {
    const succeededIds: string[] = []; const failed: { employeeUserId: string; reason: string }[] = [];
    for (const id of body.employeeUserIds as string[]) {
      const cur = allocations.find((a) => a.employeeUserId === id && covers(a, today()));
      if (!cur) { failed.push({ employeeUserId: id, reason: 'No current allocation to remove' }); continue; }
      if (cur.effectiveFrom < today()) cur.effectiveTo = plus(-1); else allocations = allocations.filter((a) => a.id !== cur.id);
      succeededIds.push(id);
    }
    changed(); return ok({ succeededIds, failed });
  }
  if ((m = path.match(/\/api\/wfh-policy-assignments\/allocations\/([^/]+)$/))) {
    const a = allocations.find((x) => x.id === m![1]); if (!a) return fail('Assignment not found', 404);
    if (status(a) === 'HISTORICAL') return fail(`A historical allocation record cannot be ${method === 'PUT' ? 'edited' : 'removed'}.`, 409);
    if (method === 'PUT') {
      if (body.effectiveTo && body.effectiveTo < body.effectiveFrom) return fail('Effective To cannot be before Effective From');
      const c = clash(a.employeeUserId, body.effectiveFrom, body.effectiveTo ?? null, a.id); if (c) return fail(c, 409);
      Object.assign(a, { policyId: body.policyId, effectiveFrom: body.effectiveFrom, effectiveTo: body.effectiveTo ?? null }); changed(); return ok(allocDto(a));
    }
    if (method === 'DELETE') {
      if (a.effectiveFrom < today()) a.effectiveTo = plus(-1); else allocations = allocations.filter((x) => x.id !== a.id);
      changed(); return ok(null, 204);
    }
  }

  // the shared assignment rules (domain WFH_POLICY)
  if (/\/api\/assignment-rules$/.test(path)) {
    if (method === 'GET') return ok([...rules].sort((a, b) => a.priority - b.priority).map(ruleDto));
    if (method === 'POST') {
      const r: MockRule = { id: 'r' + (seq++), name: body.name, priority: body.priority ?? (Math.max(0, ...rules.map((x) => x.priority)) + 10), targetId: body.targetId, active: body.active ?? true,
        departmentId: body.departmentId ?? null, locationId: body.locationId ?? null, shiftId: body.shiftId ?? null, employmentType: body.employmentType ?? null, grade: body.grade ?? null };
      rules.push(r); changed(); return ok(ruleDto(r), 201);
    }
  }
  if (/\/api\/assignment-rules\/reorder$/.test(path) && method === 'POST') {
    (body.orderedRuleIds as string[]).forEach((id, i) => { const r = rules.find((x) => x.id === id); if (r) r.priority = (i + 1) * 10; });
    changed(); return ok([...rules].sort((a, b) => a.priority - b.priority).map(ruleDto));
  }
  if ((m = path.match(/\/api\/assignment-rules\/([^/]+)$/))) {
    const r = rules.find((x) => x.id === m![1]); if (!r) return fail('Rule not found', 404);
    if (method === 'PUT') {
      Object.assign(r, { name: body.name, targetId: body.targetId, active: body.active ?? true, departmentId: body.departmentId ?? null, locationId: body.locationId ?? null,
        shiftId: body.shiftId ?? null, employmentType: body.employmentType ?? null, grade: body.grade ?? null }); changed(); return ok(ruleDto(r));
    }
    if (method === 'DELETE') { rules = rules.filter((x) => x.id !== r.id); changed(); return ok(null, 204); }
  }
  return null;
}
