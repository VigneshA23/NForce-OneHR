/**
 * ============================================================================
 *  MOCK / VISUAL PREVIEW - NOT CONNECTED TO ANY BACKEND
 * ============================================================================
 *  Renders the REAL AttendancePage with `forcePreview` (the page's own uiPreview mock-data mode)
 *  inside a bare frame, so it needs no login, session or API. The authenticated Shell is
 *  intentionally not used. A role switcher on the same screen shows the page as each role sees it
 *  (title/subtitle, approver lists in the request tabs, and the team / organization roster).
 *
 *    /attendance-ui-preview                                  → Employee, Attendance Log tab
 *    /attendance-ui-preview?tab=calendar                     → Calendar tab
 *    /attendance-ui-preview?tab=penalties                    → My Penalties tab (PN-01)
 *    /attendance-ui-preview?role=manager|hr|superadmin       → that role's view
 *  The "Theme" swatches use the app's real accent-color setting (lib/accentColor), so everything
 *  that follows --brand recolors exactly as it does in the real app; the choice is remembered.
 *
 *  Mock dates are relative to today; use the calendar's "<" arrow for the previous month.
 *  Approve / Reject / submit actions are not wired to anything in this preview.
 * ============================================================================
 */
import { useEffect } from 'react';
import { useSearchParams } from 'react-router-dom';
import AttendancePage from '../AttendancePage';
import { PreviewModeContext } from '../../lib/previewMode';
import type { Role } from '../../lib/nav.config';
import { useAccentColor, ACCENT_SWATCHES, type AccentColor } from '../../lib/accentColor';

const ROLES: { param: string; role: Role; label: string }[] = [
  { param: 'employee', role: 'Employee', label: 'Employee' },
  { param: 'manager', role: 'Manager', label: 'Manager' },
  { param: 'hr', role: 'HR Admin', label: 'HR Admin' },
  { param: 'superadmin', role: 'Super Admin', label: 'Super Admin' },
];

/** Mock only: the Attendance Policy popup reads the employee's real resolved policy, so give it a sample one here. */
const SAMPLE_POLICY = {
  id: 'p1', policyId: 'p1', version: 1, effectiveFrom: '2026-01-01', effectiveTo: null, createdBy: 'mock', createdAt: '2026-01-01T00:00:00',
  basicInfo: { deductionMethod: 'PAID_LEAVE', leavePriorityOrder: ['Casual Leave', 'Earned Leave'], bufferPeriodDays: 3, noticePeriodForcesLopEnabled: false },
  noAttendance: { enabled: true, deductionDays: 1, noShowEnabled: false, noShowThresholdHours: null, adjoiningHolidayEnabled: false, adjoiningHolidayCondition: null, adjoiningHolidayCalendarDayThreshold: null, adjoiningHolidayIgnoreHalfDayLeave: false, adjoiningWeekoffEnabled: false, adjoiningWeekoffCondition: null, adjoiningWeekoffCalendarDayThreshold: null, adjoiningWeekoffIgnoreHalfDayLeave: false },
  lateArrival: { enabled: true, basis: 'NUMBER_OF_INCIDENTS', gracePeriodMinutes: 10, exemptCount: 3, exemptPeriod: 'MONTH', deductionDays: 0.5, deductionPerShifts: 3, ignoreWhenEffectiveHoursMetEnabled: true, allowedHours: null, lateHoursTiers: [], combinedRuleBehavior: 'BOTH', penaliseWhenCausedByMissingLogEnabled: false },
  workHoursShortage: { enabled: true, deductionBasis: 'EFFECTIVE_HOURS', deductionPeriod: 'DAY', tiers: [{ thresholdPercent: 50, deductionDays: 1 }, { thresholdPercent: 75, deductionDays: 0.5 }], applyPenaltyForShortageEnabled: true, applyPenaltyForLateArrivalEnabled: false, excludeHoursOutsideShiftEnabled: false, penalizeShortageCausedByMissingLogsEnabled: false },
  missingLogs: { enabled: true, exemptDays: 2, exemptPeriod: 'MONTH', deductionMode: 'PER_SHIFT', deductionDays: 0.5, deductionPerShifts: 1, ignoreRuleEnabled: false, ignoreRuleThresholdPercent: null },
};

export default function AttendancePreviewShell() {
  const [params, setParams] = useSearchParams();
  useEffect(() => {
    const prevFetch = window.fetch;
    window.fetch = ((input: RequestInfo | URL, init?: RequestInit) => {
      if (String(input).split('?')[0].endsWith('/api/penalization-policy/my-current')) {
        return Promise.resolve(new Response(JSON.stringify(SAMPLE_POLICY), { status: 200, headers: { 'Content-Type': 'application/json' } }));
      }
      // Mock only: the Regularize form (opened from a penalty row) must never reach a backend.
      const path = String(input).split('?')[0];
      const reg = path.match(/\/api\/attendance\/regularization(\/[a-z-]+)?$/);
      if (reg) {
        const json = (body: unknown) => Promise.resolve(new Response(JSON.stringify(body), { status: 200, headers: { 'Content-Type': 'application/json' } }));
        const method = (init?.method ?? 'GET').toUpperCase();
        if (method === 'POST') {
          let sent: Record<string, unknown> = {};
          try { sent = JSON.parse(String(init?.body ?? '{}')); } catch { /* sample only */ }
          return json({ id: 'mock-reg-1', employeeUserId: 'mock', employeeName: 'Rahul Verma', employeeEmail: 'rahul@example.com', departmentName: null, status: 'PENDING', assignedApproverId: null, assignedApproverName: 'Priya Nair', totalMinutes: null, ...sent });
        }
        if (reg[1] === '/balance') return json({ usedCount: 2, limitCount: 5, remainingCount: 3, unlimited: false });
        return json([]);
      }
      // Mock only (WFH-01): the WFH / Partial Day request form reads the employee's Work From Home policy and
      // submits a request. Sample policy: 1 day a week, 3 a month (2.5 used), 2 days' notice, a 1 day back-dated
      // window, no Mondays, approved automatically inside the limits, and over-limit allowed with a justification.
      // Mock only (WFH-06): the blackout dates that apply to this employee, so the form can block them.
      if (path.endsWith('/api/wfh-blackouts/mine')) {
        const at = (n: number) => { const d = new Date(); d.setDate(d.getDate() + n); return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`; };
        return Promise.resolve(new Response(JSON.stringify([{ id: 'bo1', startDate: at(21), endDate: at(25), reason: 'Audit week, everyone in the office', scopeType: 'ORGANISATION', scopeName: 'Whole organisation' }]), { status: 200, headers: { 'Content-Type': 'application/json' } }));
      }
      const reqRoute = path.match(/\/api\/attendance\/requests(\/[a-z-]+(?:\/[a-z-]+)?)?$/);
      if (reqRoute) {
        const json = (body: unknown, status = 200) => Promise.resolve(new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json' } }));
        const method = (init?.method ?? 'GET').toUpperCase();
        const iso = (d: Date) => `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`;
        const plus = (n: number) => { const d = new Date(); d.setDate(d.getDate() + n); return d; };
        if (method === 'GET' && reqRoute[1] === '/wfh-policy') {
          return json({
            policy: {
              id: 'p-india', name: 'Full-time India', defaultPolicy: false, limitPerWeek: 5, limitPerMonth: 8, limitPerYear: null, noticeDays: 2, noticeDayType: 'CALENDAR', backDatedDays: 1,
              allowedModes: ['FULL_DAY', 'FIRST_HALF', 'SECOND_HALF'], approvalMode: 'MANAGER_APPROVAL', restrictedWeekdays: [],
              partialDayMonthlyMinutes: 90, partialDayAllowedModes: ['LATE_ARRIVE', 'LEAVING_EARLY'], partialDayNoticeDays: 0,
              restrictDayBeforeHoliday: false, restrictDayAfterHoliday: false, overLimitBehaviour: 'ALLOW_WITH_JUSTIFICATION',
            },
            source: 'RULE', ruleName: 'Full-time India',
            earliestDate: iso(plus(2)), earliestBackDate: iso(plus(-1)),
            usedThisWeek: 0, usedThisMonth: 2.5, usedThisYear: 6, remainingThisWeek: 5, remainingThisMonth: 5.5, remainingThisYear: null,
          });
        }
        // WFH-03: a date range as one request. The sample skips Saturdays and Sundays and one holiday, takes 2.5 days as
        // already used this month (limit 8) and 5 a week, and applies the 2 days' notice rule.
        // The sample holiday is the first Wednesday at least 6 days out, so a normal week next week includes it.
        const HOLIDAY = (() => { const d = plus(6); while (d.getDay() !== 3) d.setDate(d.getDate() + 1); return iso(d); })();
        const plan = (b: Record<string, unknown>) => {
          const from = new Date(String(b.fromDate) + 'T00:00:00'); const to = new Date(String(b.toDate) + 'T00:00:00');
          const days: { date: string; mode: string; fraction: number }[] = []; const skipped: { date: string; reason: string }[] = [];
          if (to < from) return { error: 'The end date cannot be before the start date.', days, skipped };
          for (let d = new Date(from); d <= to; d.setDate(d.getDate() + 1)) {
            const k = iso(d);
            if (d.getDay() === 0 || d.getDay() === 6) skipped.push({ date: k, reason: 'NON_WORKING' });
            else if (k === HOLIDAY) skipped.push({ date: k, reason: 'HOLIDAY' });
            else {
              const mode = from.getTime() === to.getTime() ? String(b.mode ?? 'FULL_DAY') : d.getTime() === from.getTime() ? String(b.firstDayMode ?? b.mode ?? 'FULL_DAY') : d.getTime() === to.getTime() ? String(b.lastDayMode ?? b.mode ?? 'FULL_DAY') : String(b.mode ?? 'FULL_DAY');
              days.push({ date: k, mode, fraction: mode === 'FULL_DAY' ? 1 : 0.5 });
            }
          }
          if (days.length === 0) return { error: 'There is no working day in this range: every date is a week-off or a holiday.', days, skipped };
          const earliest = iso(plus(2));
          const early = days.find((x) => x.date < earliest);
          if (early) return { error: days.length > 1 ? `${early.date}: WFH request requires 2 day(s) of prior notice.` : 'WFH request requires 2 day(s) of prior notice.', days: [], skipped };
          const total = days.reduce((a, x) => a + x.fraction, 0);
          const left = 8 - 2.5;
          const reasons: string[] = [];
          if (total > left) reasons.push(`This request is for ${total} day(s), but only ${left} day(s) are left for this month (limit 8).`);
          return { days, skipped, total, reasons };
        };
        const blackoutFor = (dates: string[]) => dates.filter((d) => d >= iso(plus(21)) && d <= iso(plus(25)));
        if (method === 'POST' && reqRoute[1] === '/wfh-range/preview') {
          const p = plan(JSON.parse(String(init?.body ?? '{}')));
          const hit = 'days' in p ? blackoutFor(p.days.map((d) => d.date)) : [];
          if (hit.length > 0) return json({ days: [], skipped: p.skipped, totalDays: 0, error: `Work From Home is not allowed on ${hit.map((d) => new Date(d + 'T00:00:00').toLocaleDateString('en-GB', { day: 'numeric', month: 'short', year: 'numeric' })).join(', ')} (Audit week, everyone in the office). Everyone is expected in the office then.`, overLimit: false, overLimitReasons: [], requiresJustification: false, autoApproved: false });
          if ('error' in p && p.error) return json({ days: [], skipped: p.skipped, totalDays: 0, error: p.error, overLimit: false, overLimitReasons: [], requiresJustification: false, autoApproved: false });
          const reasons = (p as { reasons: string[] }).reasons;
          // WFH-05 sample: this team is in the office on Tuesday and Thursday.
          const anchors = p.days.map(d => d.date).filter(d => [2, 4].includes(new Date(d + 'T00:00:00').getDay()));
          return json({ days: p.days, skipped: p.skipped, totalDays: (p as { total: number }).total, error: null, overLimit: reasons.length > 0, overLimitReasons: reasons, requiresJustification: reasons.length > 0, autoApproved: false,
            anchorDates: anchors, anchorDayNames: anchors.length ? 'Tuesday, Thursday' : null });
        }
        if (method === 'POST' && reqRoute[1] === '/wfh-range') {
          const body = JSON.parse(String(init?.body ?? '{}')); const p = plan(body);
          if ('error' in p && p.error) return json({ message: p.error }, 400);
          const reasons = (p as { reasons: string[] }).reasons;
          if (reasons.length > 0 && !body.overLimitJustification) return json({ message: `This request goes over your Work From Home limit (${reasons[0]}). Add a justification to submit it; HR will be notified.` }, 400);
          const anchorDates = p.days.map(d => d.date).filter(d => [2, 4].includes(new Date(d + 'T00:00:00').getDay()));
          if (anchorDates.length > 0 && !String(body.anchorExceptionReason ?? '').trim()) return json({ message: 'Your team is in the office on Tuesday, Thursday. Add a reason to request Work From Home on it; your approver will see it flagged.' }, 400);
          const groupId = 'mock-group-' + Math.random().toString(36).slice(2, 8);
          return json({ groupId, skipped: p.skipped, autoApproved: false, requests: p.days.map((d, i) => ({
            id: groupId + '-' + i, employeeUserId: 'mock', employeeName: 'Rahul Verma', employeeEmail: 'rahul@example.com', departmentName: 'Engineering', requestType: 'WFH', requestDate: d.date,
            partialDayHours: null, partialDayMode: d.mode, wfhDayFraction: d.fraction, reason: body.reason, status: 'PENDING', assignedApproverId: null, assignedApproverName: 'Priya Nair',
            notifyUserId: null, notifyUserName: null, reviewedByName: null, reviewedAt: null, reviewComment: null, createdAt: new Date().toISOString(),
            overLimit: reasons.length > 0, overLimitJustification: body.overLimitJustification ?? null, autoApproved: false, requestGroupId: groupId,
            anchorDay: anchorDates.includes(d.date), anchorExceptionReason: anchorDates.includes(d.date) ? body.anchorExceptionReason : null })) }, 201);
        }
        if (method === 'GET' && reqRoute[1] === '/partial-day-balance') return json({ usedHours: 0.5, limitHours: 1.5, remainingHours: 1, allowedModes: ['LATE_ARRIVE', 'LEAVING_EARLY'], noticeDays: 0 });
        if (method === 'GET' && reqRoute[1] === '/mine') return json([]);
        if (method === 'POST' && !reqRoute[1]) {
          let sent: Record<string, unknown> = {};
          try { sent = JSON.parse(String(init?.body ?? '{}')); } catch { /* sample only */ }
          const over = !!sent.overLimitJustification;
          return json({
            id: 'mock-req-' + Math.random().toString(36).slice(2, 8), employeeUserId: 'mock', employeeName: 'Rahul Verma', employeeEmail: 'rahul@example.com', departmentName: 'Engineering',
            requestType: sent.requestType, requestDate: sent.requestDate, partialDayHours: null, partialDayMode: sent.partialDayMode ?? null, wfhDayFraction: sent.partialDayMode === 'FULL_DAY' ? 1 : 0.5,
            reason: sent.reason, status: over ? 'PENDING' : 'APPROVED', assignedApproverId: null, assignedApproverName: 'Priya Nair', notifyUserId: null, notifyUserName: null,
            reviewedByName: null, reviewedAt: null, reviewComment: null, createdAt: new Date().toISOString(),
            overLimit: over, overLimitJustification: sent.overLimitJustification ?? null, autoApproved: !over,
          });
        }
      }
      return prevFetch(input, init);
    }) as typeof window.fetch;
    return () => { window.fetch = prevFetch; };
  }, []);
  const { accent, setAccent } = useAccentColor();
  const active = ROLES.find((r) => r.param === params.get('role')) ?? ROLES[0];

  function pick(param: string) {
    const next = new URLSearchParams(params);
    next.set('role', param);
    setParams(next, { replace: true });
  }

  return (
    <div style={{ minHeight: '100vh', background: 'var(--shell)', color: 'var(--txt)', fontFamily: 'Inter, sans-serif' }}>
      <main style={{ maxWidth: 1480, margin: '0 auto', padding: '16px 28px 48px' }}>
        <div style={{ display: 'flex', flexWrap: 'wrap', alignItems: 'center', gap: 12, marginBottom: 18 }}>
        <div role="tablist" aria-label="Preview role" style={{ display: 'inline-flex', gap: 4, padding: 4, borderRadius: 10, background: 'var(--panel)', border: '1px solid var(--line)' }}>
          <span style={{ alignSelf: 'center', padding: '0 10px', fontSize: 10.5, fontWeight: 700, letterSpacing: '.06em', textTransform: 'uppercase', color: 'var(--txt-dim)' }}>View as</span>
          {ROLES.map((r) => {
            const on = r.param === active.param;
            return (
              <button
                key={r.param}
                role="tab"
                aria-selected={on}
                onClick={() => pick(r.param)}
                style={{ border: 'none', cursor: 'pointer', padding: '7px 14px', borderRadius: 7, fontSize: 12.5, fontWeight: 600, background: on ? 'var(--brand)' : 'transparent', color: on ? '#fff' : 'var(--txt-mut)' }}
              >
                {r.label}
              </button>
            );
          })}
        </div>
        <div role="radiogroup" aria-label="Theme color" style={{ display: 'inline-flex', alignItems: 'center', gap: 8, padding: '4px 12px', borderRadius: 10, background: 'var(--panel)', border: '1px solid var(--line)', height: 40, boxSizing: 'border-box' }}>
          <span style={{ fontSize: 10.5, fontWeight: 700, letterSpacing: '.06em', textTransform: 'uppercase', color: 'var(--txt-dim)', marginRight: 2 }}>Theme</span>
          {(Object.keys(ACCENT_SWATCHES) as AccentColor[]).map((key) => {
            const sw = ACCENT_SWATCHES[key];
            const on = key === accent;
            return (
              <button
                key={key}
                role="radio"
                aria-checked={on}
                aria-label={sw.label}
                title={sw.label}
                onClick={() => setAccent(key)}
                style={{
                  width: 22, height: 22, borderRadius: '50%', cursor: 'pointer', padding: 0,
                  background: `linear-gradient(135deg, ${sw.brandBright}, ${sw.brand})`,
                  border: on ? '2px solid var(--panel)' : '2px solid transparent',
                  boxShadow: on ? `0 0 0 2px ${sw.brandBright}` : 'none',
                }}
              />
            );
          })}
        </div>
        </div>
        {/* key: remount on role change so every section reloads its role-specific data */}
        <PreviewModeContext.Provider value>
          <AttendancePage key={active.param} forcePreview previewRole={active.role} />
        </PreviewModeContext.Provider>
      </main>
    </div>
  );
}
