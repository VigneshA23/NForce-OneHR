/**
 * ============================================================================
 *  MOCK / VISUAL PREVIEW - NOT CONNECTED TO ANY BACKEND
 * ============================================================================
 *  WFH-05: hybrid roster and office (anchor) days.
 *   - The roster below is the REAL "Hybrid Roster" screen (My Team), fed by an in-memory stand-in for the
 *     endpoints that follows the server's rules: the most specific rule wins (team, then department, then
 *     location) and REMOTE work mode employees are exempt. Switch between Manager (own team only) and HR
 *     (any team, department or location), tick the office days, save, and watch the week change.
 *   - The employee side is the REAL request form: open /attendance-ui-preview, press "Work From Home" and pick a
 *     Tuesday or Thursday. A reason box appears and the request cannot be sent without it.
 *   - The approver side is the REAL review window, shown here with an office day request, flagged with its reason.
 *    /wfh-roster-preview
 *  Theme colour and Light/Dark follow the app's real settings (see PreviewChrome).
 */
import { useEffect, useMemo, useRef, useState } from 'react';
import { CalendarDays, Flag, Layers, UserX, Users } from 'lucide-react';
import WfhRosterTab from './WfhRosterTab';
import { ReviewModal } from '../ApprovalsPage';
import { PreviewChrome, PreviewSection } from '../penalization/PreviewChrome';
import type { ApprovalItem } from '../../api/approvalCenter';
import type { AnchorRule, AnchorScopeType, RosterStatus, WeekDay } from '../../api/wfhAnchor';

const card: React.CSSProperties = { background: 'var(--panel)', border: '1px solid var(--line)', borderRadius: 16, boxShadow: '0 1px 2px rgba(0,0,0,.05), 0 12px 28px -18px rgba(0,0,0,.28)' };

const STEPS = [
  { icon: CalendarDays, title: 'Office days per group', text: 'HR or a manager picks the days a team, department or location is in the office, for example Tuesday and Thursday.' },
  { icon: Flag, title: 'Exceptions are flagged', text: 'WFH on an office day needs a reason and is shown to the approver as a flagged exception. It is never approved automatically.' },
  { icon: Users, title: 'A weekly view', text: 'See each person and day as office, WFH, leave, off or remote, with the planned headcount for every day.' },
  { icon: UserX, title: 'Work mode decides', text: 'REMOTE employees are exempt from office days. ONSITE and HYBRID employees follow the rule that applies to them.' },
];

const DAYS: WeekDay[] = ['MONDAY', 'TUESDAY', 'WEDNESDAY', 'THURSDAY', 'FRIDAY', 'SATURDAY', 'SUNDAY'];
const pad = (n: number) => String(n).padStart(2, '0');
const iso = (d: Date) => `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}`;
const parse = (s: string) => { const [y, m, d] = s.split('-').map(Number); return new Date(y, m - 1, d); };
const addDays = (s: string, n: number) => { const d = parse(s); d.setDate(d.getDate() + n); return iso(d); };
const monday = (s: string) => { const d = parse(s); d.setDate(d.getDate() - ((d.getDay() + 6) % 7)); return iso(d); };

interface Person { id: string; name: string; code: string; mode: 'HYBRID' | 'ONSITE' | 'REMOTE'; dept: string; loc: string; mgr: string }
const PEOPLE: Person[] = [
  { id: 'u1', name: 'Asha Rao', code: 'E101', mode: 'HYBRID', dept: 'd-eng', loc: 'l-pune', mgr: 'm-priya' },
  { id: 'u2', name: 'Ben Carter', code: 'E102', mode: 'ONSITE', dept: 'd-eng', loc: 'l-pune', mgr: 'm-priya' },
  { id: 'u3', name: 'Chitra Iyer', code: 'E103', mode: 'REMOTE', dept: 'd-eng', loc: 'l-pune', mgr: 'm-priya' },
  { id: 'u4', name: 'Dev Patel', code: 'E104', mode: 'HYBRID', dept: 'd-eng', loc: 'l-pune', mgr: 'm-priya' },
  { id: 'u5', name: 'Esha Gupta', code: 'E105', mode: 'HYBRID', dept: 'd-eng', loc: 'l-pune', mgr: 'm-priya' },
  { id: 'u6', name: 'Farah Khan', code: 'E201', mode: 'HYBRID', dept: 'd-ops', loc: 'l-pune', mgr: 'm-rohan' },
  { id: 'u7', name: 'Gita Menon', code: 'E202', mode: 'ONSITE', dept: 'd-ops', loc: 'l-pune', mgr: 'm-rohan' },
];
const TEAMS = [{ id: 'm-priya', name: "Priya Nair's team" }, { id: 'm-rohan', name: "Rohan Mehta's team" }];
const DEPTS = [{ id: 'd-eng', name: 'Engineering' }, { id: 'd-ops', name: 'Operations' }];
const LOCS = [{ id: 'l-pune', name: 'Pune' }];

/** A rolling sample plan, the same every week: weekday index (0 = Monday) to status. */
const PLAN: Record<string, Record<number, { s: RosterStatus; f?: number }>> = {
  u1: { 2: { s: 'WFH' }, 3: { s: 'WFH_PENDING' } },
  u2: { 4: { s: 'WFH', f: 0.5 } },
  u4: { 0: { s: 'WFH' }, 1: { s: 'LEAVE' } },
  u6: { 1: { s: 'WFH' } },
};

function makeBackend() {
  const state = { role: 'MANAGER' as 'MANAGER' | 'HR', rules: [
    { id: 'r1', scopeType: 'TEAM' as AnchorScopeType, scopeId: 'm-priya', days: ['TUESDAY', 'THURSDAY'] as WeekDay[] },
    { id: 'r2', scopeType: 'DEPARTMENT' as AnchorScopeType, scopeId: 'd-eng', days: ['WEDNESDAY'] as WeekDay[] },
    { id: 'r3', scopeType: 'LOCATION' as AnchorScopeType, scopeId: 'l-pune', days: ['MONDAY'] as WeekDay[] },
  ] };
  const nameOf = (t: string, id: string) => t === 'TEAM' ? TEAMS.find(x => x.id === id)?.name ?? 'Team' : t === 'DEPARTMENT' ? DEPTS.find(x => x.id === id)?.name ?? 'Department' : LOCS.find(x => x.id === id)?.name ?? 'Location';
  const covers = (r: { scopeType: string; scopeId: string }, p: Person) => r.scopeType === 'TEAM' ? p.mgr === r.scopeId : r.scopeType === 'DEPARTMENT' ? p.dept === r.scopeId : p.loc === r.scopeId;
  const resolve = (p: Person): WeekDay[] => {
    if (p.mode === 'REMOTE') return [];
    for (const t of ['TEAM', 'DEPARTMENT', 'LOCATION']) {
      const r = state.rules.find(x => x.scopeType === t && covers(x, p));
      if (r && r.days.length) return r.days;
    }
    return [];
  };
  const ruleDto = (r: typeof state.rules[number]): AnchorRule => ({ id: r.id, scopeType: r.scopeType, scopeId: r.scopeId, scopeName: nameOf(r.scopeType, r.scopeId), days: [...r.days].sort((a, b) => DAYS.indexOf(a) - DAYS.indexOf(b)), memberCount: PEOPLE.filter(p => covers(r, p)).length, updatedAt: null });
  const count = (list: { id: string; name: string }[], key: 'mgr' | 'dept' | 'loc') => list.map(o => ({ id: o.id, name: o.name, memberCount: PEOPLE.filter(p => p[key] === o.id).length }));

  function roster(weekStart: string, type: string, id: string | null) {
    const ws = monday(weekStart);
    const members = PEOPLE.filter(p => type === 'TEAM' ? p.mgr === id : type === 'DEPARTMENT' ? p.dept === id : type === 'LOCATION' ? p.loc === id : true);
    const out = members.map(p => {
      const days = resolve(p);
      return {
        userId: p.id, name: p.name, code: p.code, workMode: p.mode,
        cells: Array.from({ length: 7 }, (_, i) => {
          const date = addDays(ws, i);
          const working = i < 5;
          const plan = PLAN[p.id]?.[i];
          const status: RosterStatus = !working ? 'OFF' : plan ? plan.s : p.mode === 'REMOTE' ? 'REMOTE' : 'OFFICE';
          return { date, status, anchor: working && days.includes(DAYS[i]), fraction: plan?.f ?? 1 };
        }),
      };
    });
    const union = new Set<WeekDay>(); members.forEach(p => resolve(p).forEach(d => union.add(d)));
    const dayRows = Array.from({ length: 7 }, (_, i) => ({ date: addDays(ws, i), dayName: ['Mon', 'Tue', 'Wed', 'Thu', 'Fri', 'Sat', 'Sun'][i], anchor: out.some(m => m.cells[i].anchor) }));
    const occupancy = Array.from({ length: 7 }, (_, i) => {
      let office = 0, wfh = 0, leave = 0, off = 0, remote = 0;
      out.forEach(m => { const c = m.cells[i]; if (c.status === 'OFFICE' || c.status === 'WFH_PENDING') office += 1; else if (c.status === 'WFH') { wfh += c.fraction; office += 1 - c.fraction; } else if (c.status === 'LEAVE') leave++; else if (c.status === 'REMOTE') remote++; else off++; });
      return { date: addDays(ws, i), office, wfh, leave, off, remote, total: out.length };
    });
    return { weekStart: ws, weekEnd: addDays(ws, 6), scopeType: type, scopeId: id, scopeName: type === 'ALL' ? 'Everyone' : nameOf(type, id ?? ''), anchorDays: [...union].sort((a, b) => DAYS.indexOf(a) - DAYS.indexOf(b)), days: dayRows, members: out, occupancy };
  }

  function handle(url: string, method: string, body: string | undefined): Response | null {
    const m = url.match(/\/api\/wfh-anchor\/([a-z]+)(?:\/([^/?]+))?(?:\?(.*))?$/);
    if (!m) return null;
    const json = (b: unknown, status = 200) => new Response(JSON.stringify(b), { status, headers: { 'Content-Type': 'application/json' } });
    const hr = state.role === 'HR';
    if (m[1] === 'scopes') {
      return json(hr
        ? { teams: count(TEAMS, 'mgr'), departments: count(DEPTS, 'dept'), locations: count(LOCS, 'loc'), canSetOrgWide: true }
        : { teams: count(TEAMS.slice(0, 1), 'mgr'), departments: [], locations: [], canSetOrgWide: false });
    }
    if (m[1] === 'rules' && method === 'GET') return json(state.rules.filter(r => hr || (r.scopeType === 'TEAM' && r.scopeId === 'm-priya')).map(ruleDto));
    if (m[1] === 'rules' && method === 'PUT') {
      const b = JSON.parse(body ?? '{}') as { scopeType: AnchorScopeType; scopeId: string; days: WeekDay[] };
      if (!hr && !(b.scopeType === 'TEAM' && b.scopeId === 'm-priya')) return json({ message: 'You can set office days for your own team only. Ask HR for a department or location.' }, 400);
      if (!b.days.length) return json({ message: 'Pick at least one office day.' }, 400);
      let r = state.rules.find(x => x.scopeType === b.scopeType && x.scopeId === b.scopeId);
      if (r) r.days = b.days; else { r = { id: 'r' + Math.random().toString(36).slice(2, 7), ...b }; state.rules.push(r); }
      return json(ruleDto(r));
    }
    if (m[1] === 'rules' && method === 'DELETE') { state.rules = state.rules.filter(r => r.id !== m[2]); return new Response(null, { status: 204 }); }
    if (m[1] === 'roster') {
      const q = new URLSearchParams(m[3] ?? '');
      const type = q.get('scopeType') ?? (hr ? 'ALL' : 'TEAM');
      if (!hr && !(type === 'TEAM' && (q.get('scopeId') ?? 'm-priya') === 'm-priya')) return json({ message: 'You can see the roster of your own team only.' }, 400);
      return json(roster(q.get('weekStart') ?? iso(new Date()), type, type === 'ALL' ? null : (q.get('scopeId') ?? 'm-priya')));
    }
    return null;
  }
  return { state, handle };
}

function flaggedItem(): ApprovalItem {
  let d = new Date(); d.setDate(d.getDate() + 8);
  while (d.getDay() !== 2) d.setDate(d.getDate() + 1);
  return {
    id: 'mock-anchor', requestType: 'WFH', employeeUserId: 'u1', employeeName: 'Asha Rao', createdAt: new Date().toISOString(), attendanceDate: iso(d),
    regularizationReason: 'Working from home', wfhDayMode: 'FULL_DAY', wfhAnchorDay: true, wfhAnchorReason: 'Plumber is coming to fix a leak in the morning',
  } as ApprovalItem;
}

export default function WfhRosterPreview() {
  const backend = useRef(makeBackend());
  const [role, setRole] = useState<'MANAGER' | 'HR'>('MANAGER');
  const [ready, setReady] = useState(false);
  const [open, setOpen] = useState(false);
  const [round, setRound] = useState(0);

  useEffect(() => {
    const prev = window.fetch;
    window.fetch = ((input: RequestInfo | URL, init?: RequestInit) => {
      const res = backend.current.handle(String(input), (init?.method ?? 'GET').toUpperCase(), typeof init?.body === 'string' ? init.body : undefined);
      return res ? Promise.resolve(res) : prev(input, init);
    }) as typeof window.fetch;
    setReady(true);
    return () => { window.fetch = prev; };
  }, []);

  useEffect(() => { backend.current.state.role = role; setRound(r => r + 1); }, [role]);
  const item = useMemo(flaggedItem, []);
  const seg = (on: boolean): React.CSSProperties => ({ border: 'none', cursor: 'pointer', padding: '7px 14px', borderRadius: 8, fontSize: 13, fontWeight: 600, background: on ? 'var(--brand)' : 'transparent', color: on ? '#fff' : 'var(--txt-mut)' });

  return (
    <PreviewChrome story="WFH-05" title="Hybrid roster and office days" icon={Layers}
      subtitle="Set the days a group is in the office, flag work from home on those days, and see who is planned where each week."
      stats={[{ label: 'Office days', value: 'Per group' }, { label: 'Exceptions', value: 'Flagged' }, { label: 'Weekly view', value: 'Per person' }, { label: 'Remote', value: 'Exempt' }]}>
      <PreviewSection n={1} title="How it works" hint="Four rules, all enforced by the server.">
        <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(min(100%, 220px), 1fr))', gap: 12 }}>
          {STEPS.map(s => (
            <div key={s.title} style={{ ...card, padding: 16 }}>
              <div style={{ width: 36, height: 36, borderRadius: 10, display: 'flex', alignItems: 'center', justifyContent: 'center', color: 'var(--brand)', background: 'color-mix(in srgb, var(--brand) 12%, var(--panel))' }}><s.icon size={18} aria-hidden /></div>
              <div style={{ fontSize: 14, fontWeight: 700, margin: '10px 0 4px' }}>{s.title}</div>
              <div style={{ fontSize: 12.5, lineHeight: 1.5, color: 'var(--txt-mut)' }}>{s.text}</div>
            </div>
          ))}
        </div>
      </PreviewSection>

      <PreviewSection n={2} title="Hybrid Roster" hint="The real screen. Pick who is looking, then change the office days.">
        <div role="group" aria-label="Who is looking" style={{ display: 'inline-flex', gap: 2, padding: 3, borderRadius: 11, background: 'var(--panel)', border: '1px solid var(--line)', marginBottom: 14 }}>
          <button type="button" style={seg(role === 'MANAGER')} onClick={() => setRole('MANAGER')}>Manager</button>
          <button type="button" style={seg(role === 'HR')} onClick={() => setRole('HR')}>HR</button>
        </div>
        {ready && <WfhRosterTab key={`${role}-${round}`} token="mock" />}
      </PreviewSection>

      <PreviewSection n={3} title="What the approver sees" hint="A request for an office day arrives flagged, with the employee's reason.">
        <button type="button" onClick={() => setOpen(true)} style={{ ...card, padding: '12px 18px', cursor: 'pointer', fontSize: 13, fontWeight: 600, color: 'var(--txt)' }}>
          Open the review window
        </button>
        {open && <ReviewModal item={item} mode="review" token="mock" onClose={() => setOpen(false)} onApproved={() => setOpen(false)} onRejected={() => setOpen(false)} />}
      </PreviewSection>
    </PreviewChrome>
  );
}
