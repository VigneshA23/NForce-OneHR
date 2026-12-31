/**
 * ============================================================================
 *  MOCK / VISUAL PREVIEW - NOT CONNECTED TO ANY BACKEND
 * ============================================================================
 *  WFH-01 and WFH-02: (1) the REAL Work From Home policies screen HR uses (policies, assignment rules,
 *  employees with individual assignments and history), fed by an in-memory stand-in for the endpoints
 *  that follows the server's rules; (2) a "try a request" checker that picks an employee and a date,
 *  finds the policy in effect that day (an individual assignment over a rule over the default), and
 *  applies it to a sample request the way the server does.
 *    /wfh-policy-preview
 *  The employee request form is previewed on /attendance-ui-preview (open "Work From Home").
 *  Theme colour and Light/Dark follow the app's real settings (see PreviewChrome).
 */
import { useEffect, useMemo, useState } from 'react';
import { Home, ListChecks, Scale, UserCheck, Users } from 'lucide-react';
import WfhPoliciesArea from './WfhPoliciesArea';
import { PreviewChrome, PreviewSection } from '../penalization/PreviewChrome';
import { EMPLOYEES, mockHandle, onMockChange, resolveFor } from './wfhMock';
import type { WfhDayMode, WfhPolicy } from '../../api/attendanceRequests';
import { openPicker } from '../../utils/openPicker';

const card: React.CSSProperties = { background: 'var(--panel)', border: '1px solid var(--line)', borderRadius: 16, boxShadow: '0 1px 2px rgba(0,0,0,.05), 0 12px 28px -18px rgba(0,0,0,.28)' };
const field: React.CSSProperties = { background: 'var(--raised)', border: '1px solid var(--line2)', borderRadius: 8, padding: '8px 10px', fontSize: 13, color: 'var(--txt)', width: '100%', boxSizing: 'border-box', outline: 'none' };
const lab: React.CSSProperties = { fontSize: 11.5, fontWeight: 600, color: 'var(--txt-mut)', display: 'block', marginBottom: 5 };

const STEPS = [
  { icon: ListChecks, title: 'Several policies', text: 'Contractors can have unlimited work from home while full-time staff get 2 days a month. One policy is the default.' },
  { icon: Users, title: 'Assigned by rule or individually', text: 'A rule matches department, location, employment type or grade. An individual assignment with dates overrides any rule.' },
  { icon: Scale, title: 'Checked by date', text: 'A request is checked against the policy in effect on the day it is for, and the history of who was on what is kept.' },
  { icon: UserCheck, title: 'One engine', text: 'Rules use the same assignment engine as leave plans and penalization policies. It is built once.' },
];

const iso = (d: Date) => `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`;
const addDays = (d: Date, n: number) => { const x = new Date(d); x.setDate(x.getDate() + n); return x; };
const WEEKDAY = ['SUNDAY', 'MONDAY', 'TUESDAY', 'WEDNESDAY', 'THURSDAY', 'FRIDAY', 'SATURDAY'];
const trim = (n: number) => String(Math.round(n * 100) / 100);

type Outcome = { kind: 'ALLOWED' | 'JUSTIFY' | 'BLOCKED'; reasons: string[]; approval: string };

/** The server's rules (WfhRequestRules) over one sample request. Working days are counted Monday to Friday here. */
function evaluate(p: WfhPolicy, req: { date: string; mode: WfhDayMode; usedWeek: number; usedMonth: number; usedYear: number; holidayNext: boolean; holidayPrev: boolean }): Outcome {
  const blocked = (reason: string): Outcome => ({ kind: 'BLOCKED', reasons: [reason], approval: '' });
  const today = new Date(iso(new Date()) + 'T00:00:00');
  const date = new Date(req.date + 'T00:00:00');
  const fraction = req.mode === 'FULL_DAY' ? 1 : 0.5;

  if (!p.allowedModes.includes(req.mode)) return blocked(`Your Work From Home policy does not allow a ${req.mode === 'FIRST_HALF' ? 'first half' : req.mode === 'SECOND_HALF' ? 'second half' : 'full day'} request.`);

  const noticeText = `WFH request requires ${p.noticeDays} ${p.noticeDayType === 'WORKING' ? 'working day(s)' : 'day(s)'} of prior notice.`;
  if (date < today) {
    if (p.backDatedDays > 0) {
      if (date < addDays(today, -p.backDatedDays)) return blocked(`A Work From Home request can be dated at most ${p.backDatedDays} day(s) back.`);
    } else return blocked(p.noticeDays > 0 ? noticeText : 'A Work From Home request cannot be dated in the past.');
  } else if (p.noticeDays > 0) {
    let enough: boolean;
    if (p.noticeDayType === 'WORKING') {
      let n = 0;
      for (let d = addDays(today, 1); d <= date; d = addDays(d, 1)) if (d.getDay() !== 0 && d.getDay() !== 6) n++;
      enough = n >= p.noticeDays;
    } else enough = date >= addDays(today, p.noticeDays);
    if (!enough) return blocked(noticeText);
  }

  const dow = WEEKDAY[date.getDay()];
  if (p.restrictedWeekdays.includes(dow as never)) return blocked(`Work From Home is not allowed on ${dow.charAt(0)}${dow.slice(1).toLowerCase()}s.`);
  if (p.restrictDayBeforeHoliday && req.holidayNext) return blocked('Work From Home is not allowed on the day before a holiday.');
  if (p.restrictDayAfterHoliday && req.holidayPrev) return blocked('Work From Home is not allowed on the day after a holiday.');

  const over: string[] = [];
  const check = (limit: number | null, used: number, word: string) => {
    if (limit != null && used + fraction > limit) over.push(`This request exceeds your remaining Work From Home balance of ${trim(Math.max(0, limit - used))} day(s) for this ${word}.`);
  };
  check(p.limitPerWeek, req.usedWeek, 'week'); check(p.limitPerMonth, req.usedMonth, 'month'); check(p.limitPerYear, req.usedYear, 'year');
  if (over.length > 0 && p.overLimitBehaviour === 'BLOCK') return blocked(over[0]);

  const auto = p.approvalMode === 'AUTO_APPROVE' || (p.approvalMode === 'AUTO_APPROVE_WITHIN_LIMITS' && over.length === 0);
  const approval = auto ? 'Approved automatically by the policy.' : 'Goes to the manager for approval.';
  return over.length > 0 ? { kind: 'JUSTIFY', reasons: [...over, 'A justification is required and the request is flagged to HR.'], approval } : { kind: 'ALLOWED', reasons: ['The request is inside every limit and rule.'], approval };
}

const OUTCOME = {
  ALLOWED: { label: 'Allowed', color: 'var(--ok)' },
  JUSTIFY: { label: 'Allowed with a justification', color: 'var(--warn)' },
  BLOCKED: { label: 'Blocked', color: 'var(--risk)' },
} as const;

const SOURCE_TEXT = { ALLOCATION: 'assigned to this employee', RULE: 'by a rule', DEFAULT: 'the default policy' } as const;

function Checker({ version }: { version: number }) {
  const [employeeId, setEmployeeId] = useState(EMPLOYEES[0].id);
  const [date, setDate] = useState(() => iso(addDays(new Date(), 3)));
  const [mode, setMode] = useState<WfhDayMode>('FULL_DAY');
  const [usedWeek, setUsedWeek] = useState(0);
  const [usedMonth, setUsedMonth] = useState(0);
  const [usedYear, setUsedYear] = useState(0);
  const [holidayNext, setHolidayNext] = useState(false);
  const [holidayPrev, setHolidayPrev] = useState(false);
  // Re-resolved whenever the policies, rules or assignments change (version) or the employee or date does.
  const resolved = useMemo(() => resolveFor(employeeId, date), [employeeId, date, version]); // eslint-disable-line react-hooks/exhaustive-deps
  const out = useMemo(() => evaluate(resolved.policy, { date, mode, usedWeek, usedMonth, usedYear, holidayNext, holidayPrev }), [resolved, date, mode, usedWeek, usedMonth, usedYear, holidayNext, holidayPrev]);
  const o = OUTCOME[out.kind];
  const n = (set: (v: number) => void) => (e: React.ChangeEvent<HTMLInputElement>) => set(Math.max(0, Number(e.target.value) || 0));
  return (
    <div data-testid="checker" style={{ ...card, padding: 18, display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(min(300px, 100%), 1fr))', gap: 18, alignItems: 'start' }}>
      <div style={{ display: 'flex', flexDirection: 'column', gap: 12, minWidth: 0 }}>
        <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(min(150px, 100%), 1fr))', gap: 10 }}>
          <div><span style={lab}>Employee</span>
            <select aria-label="Employee" style={field} value={employeeId} onChange={(e) => setEmployeeId(e.target.value)}>
              {EMPLOYEES.map((e) => <option key={e.id} value={e.id}>{e.name} ({e.type.replace('_', ' ').toLowerCase()})</option>)}
            </select>
          </div>
          <div><span style={lab}>Request date</span><input aria-label="Request date" type="date" onClick={openPicker} style={field} value={date} onChange={(e) => setDate(e.target.value)} /></div>
          <div><span style={lab}>Duration</span>
            <select aria-label="Duration" style={field} value={mode} onChange={(e) => setMode(e.target.value as WfhDayMode)}>
              <option value="FULL_DAY">Full day</option><option value="FIRST_HALF">First half</option><option value="SECOND_HALF">Second half</option>
            </select>
          </div>
        </div>
        <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(min(100px, 100%), 1fr))', gap: 10 }}>
          <div><span style={lab}>Used this week</span><input aria-label="Used this week" type="number" min={0} step={0.5} style={field} value={usedWeek} onChange={n(setUsedWeek)} /></div>
          <div><span style={lab}>Used this month</span><input aria-label="Used this month" type="number" min={0} step={0.5} style={field} value={usedMonth} onChange={n(setUsedMonth)} /></div>
          <div><span style={lab}>Used this year</span><input aria-label="Used this year" type="number" min={0} step={0.5} style={field} value={usedYear} onChange={n(setUsedYear)} /></div>
        </div>
        <label style={{ display: 'flex', gap: 8, alignItems: 'center', fontSize: 13, color: 'var(--txt)' }}>
          <input type="checkbox" checked={holidayNext} onChange={(e) => setHolidayNext(e.target.checked)} /> A holiday falls the day after
        </label>
        <label style={{ display: 'flex', gap: 8, alignItems: 'center', fontSize: 13, color: 'var(--txt)' }}>
          <input type="checkbox" checked={holidayPrev} onChange={(e) => setHolidayPrev(e.target.checked)} /> A holiday was the day before
        </label>
      </div>
      <div style={{ minWidth: 0, display: 'flex', flexDirection: 'column', gap: 10 }}>
        <div data-testid="policy-in-effect" style={{ fontSize: 13, color: 'var(--txt)', lineHeight: 1.5 }}>
          On this date the employee is on <b>{resolved.policy.name}</b>
          <span style={{ color: 'var(--txt-mut)' }}> ({SOURCE_TEXT[resolved.source]}{resolved.source === 'RULE' && resolved.ruleName ? `: ${resolved.ruleName}` : ''}).</span>
        </div>
        <span data-testid="outcome" style={{ alignSelf: 'flex-start', display: 'inline-flex', alignItems: 'center', padding: '5px 13px', borderRadius: 999, fontSize: 13, fontWeight: 700, color: o.color,
          background: `color-mix(in srgb, ${o.color} 12%, var(--panel))`, border: `1px solid color-mix(in srgb, ${o.color} 32%, var(--line))` }}>{o.label}</span>
        <div data-testid="reasons" style={{ display: 'flex', flexDirection: 'column', gap: 6 }}>
          {out.reasons.map((r) => <div key={r} style={{ fontSize: 13, color: 'var(--txt)', lineHeight: 1.5 }}>{r}</div>)}
        </div>
        {out.approval && <div data-testid="approval" style={{ fontSize: 12.5, color: 'var(--txt-mut)' }}>{out.approval}</div>}
      </div>
    </div>
  );
}

export default function WfhPolicyPreview() {
  const [ready, setReady] = useState(false);
  const [version, setVersion] = useState(0);

  useEffect(() => {
    const prev = window.fetch;
    window.fetch = ((input: RequestInfo | URL, init?: RequestInit) => {
      const raw = String(input);
      if (/\/api\/(wfh-policies|wfh-policy-assignments|assignment-rules|org\/(departments|locations|shifts|designations))/.test(raw)) {
        const url = new URL(raw, window.location.origin);
        const reply = mockHandle((init?.method ?? 'GET').toUpperCase(), url.pathname, url.searchParams, String(init?.body ?? ''));
        if (reply) {
          return Promise.resolve(new Response(reply.status === 204 ? null : JSON.stringify(reply.body), { status: reply.status, headers: { 'Content-Type': 'application/json' } }));
        }
      }
      return prev(input, init);
    }) as typeof window.fetch;
    const off = onMockChange(() => setVersion((v) => v + 1));
    setReady(true);
    return () => { window.fetch = prev; off(); };
  }, []);

  return (
    <PreviewChrome
      story="WFH-01 and WFH-02" icon={Home} title="Work From Home policies for employee groups"
      subtitle="HR sets the Work From Home rules instead of them being fixed in code, keeps several policies for different groups, and assigns them by rule or individually, with dates and history."
      stats={[{ label: 'Policies', value: 'Several, one default' }, { label: 'Assigned', value: 'By rule or individually' }, { label: 'Checked', value: 'By the date of the request' }, { label: 'Starting point', value: '2 days a month, 2 days notice' }]}
    >
      <PreviewSection n={1} title="How it works" hint="One engine, one assignment model.">
        <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(min(100%, 200px), 1fr))', gap: 14 }}>
          {STEPS.map((st, i) => (
            <div key={st.title} style={{ ...card, padding: '16px 18px' }}>
              <div style={{ display: 'flex', alignItems: 'center', gap: 10, marginBottom: 8 }}>
                <span style={{ width: 34, height: 34, borderRadius: 10, display: 'inline-flex', alignItems: 'center', justifyContent: 'center', color: 'var(--brand)', background: 'color-mix(in srgb, var(--brand) 12%, var(--panel))' }}><st.icon size={17} /></span>
                <b style={{ fontSize: 14 }}>{st.title}</b>
                <span style={{ marginLeft: 'auto', fontSize: 11, fontWeight: 800, color: 'var(--txt-dim)' }}>0{i + 1}</span>
              </div>
              <p style={{ margin: 0, fontSize: 12.5, lineHeight: 1.55, color: 'var(--txt-mut)' }}>{st.text}</p>
            </div>
          ))}
        </div>
      </PreviewSection>

      <PreviewSection n={2} title="The policy screen" hint="The real screen in Organization Masters, Attendance. Try the Policies, Assignment rules and Employees views.">
        <div style={{ ...card, borderTop: '3px solid var(--brand)', overflow: 'hidden' }}>
          {ready && <WfhPoliciesArea token="mock" canConfigure forceEditable />}
        </div>
      </PreviewSection>

      <PreviewSection n={3} title="Try a request" hint="Pick an employee and a date. The policy in effect that day is found and applied, so changes above show up here.">
        <Checker version={version} />
      </PreviewSection>
    </PreviewChrome>
  );
}
