/**
 * ============================================================================
 *  MOCK / VISUAL PREVIEW - NOT CONNECTED TO ANY BACKEND
 * ============================================================================
 *  WFH-06: Work From Home blackout dates.
 *   - HR side: the REAL "Blackout dates" panel. Add a blackout for the whole organisation, a location or a department
 *     with a reason. Try dates that cover the sample approved days to see them flagged.
 *   - Manager side: the REAL Approval Center card listing approved days that now fall on a blackout. They are
 *     flagged, never cancelled. A manager sees their own team, HR sees everyone.
 *   - Employee side: the REAL request form on /attendance-ui-preview ("Work From Home"). A blackout date cannot be
 *     picked and shows its reason, and a range that touches one is refused with a clear message.
 *    /wfh-blackout-preview
 *  Theme colour and Light/Dark follow the app's real settings (see PreviewChrome).
 */
import { useEffect, useRef, useState } from 'react';
import { CalendarOff, Flag, ShieldOff, Building2, Layers } from 'lucide-react';
import WfhBlackoutPanel from './WfhBlackoutPanel';
import WfhBlackoutFlagCard from './WfhBlackoutFlagCard';
import { PreviewChrome, PreviewSection } from '../penalization/PreviewChrome';
import type { AnchorScopes } from '../../api/wfhAnchor';
import type { BlackoutScopeType, WfhBlackout, WfhBlackoutFlag } from '../../api/wfhBlackout';

const card: React.CSSProperties = { background: 'var(--panel)', border: '1px solid var(--line)', borderRadius: 16, boxShadow: '0 1px 2px rgba(0,0,0,.05), 0 12px 28px -18px rgba(0,0,0,.28)' };

const STEPS = [
  { icon: Building2, title: 'Org, location or department', text: 'HR blocks a date range with a reason for everyone, for one location or for one department.' },
  { icon: ShieldOff, title: 'Dates cannot be requested', text: 'The request form will not take a blackout date and shows the reason. The server refuses it too, with a clear message.' },
  { icon: Flag, title: 'Already approved? Flagged', text: 'Approved days that fall on a new blackout are flagged to the manager. They are not cancelled automatically.' },
  { icon: Layers, title: 'Several can overlap', text: 'A date is blocked if any blackout covers the person and the day, and the first reason is shown.' },
];

const SCOPES: AnchorScopes = {
  teams: [], canSetOrgWide: true,
  departments: [{ id: 'd-eng', name: 'Engineering', memberCount: 5 }, { id: 'd-ops', name: 'Operations', memberCount: 2 }],
  locations: [{ id: 'l-pune', name: 'Pune', memberCount: 5 }, { id: 'l-goa', name: 'Goa', memberCount: 2 }],
};
const SCOPE_NAME: Record<string, string> = { 'd-eng': 'Engineering', 'd-ops': 'Operations', 'l-pune': 'Pune', 'l-goa': 'Goa' };

const pad = (n: number) => String(n).padStart(2, '0');
const iso = (d: Date) => `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}`;
const plus = (n: number) => { const d = new Date(); d.setDate(d.getDate() + n); return iso(d); };
/** n days out, moved forward to a weekday so the samples look like real WFH days. */
const weekday = (n: number) => { const d = new Date(); d.setDate(d.getDate() + n); while (d.getDay() === 0 || d.getDay() === 6) d.setDate(d.getDate() + 1); return iso(d); };

interface Sample { id: string; name: string; dept: string; loc: string; mine: boolean; date: string; mode: string }
const SAMPLES: Sample[] = [
  { id: 's1', name: 'Asha Rao', dept: 'd-eng', loc: 'l-pune', mine: true, date: weekday(10), mode: 'FULL_DAY' },
  { id: 's2', name: 'Dev Patel', dept: 'd-eng', loc: 'l-pune', mine: true, date: weekday(11), mode: 'FIRST_HALF' },
  { id: 's3', name: 'Ben Carter', dept: 'd-ops', loc: 'l-goa', mine: false, date: weekday(11), mode: 'FULL_DAY' },
  { id: 's4', name: 'Gita Menon', dept: 'd-ops', loc: 'l-goa', mine: false, date: weekday(13), mode: 'FULL_DAY' },
];

interface Row { id: string; startDate: string; endDate: string; reason: string; scopeType: BlackoutScopeType; scopeId: string | null }

function makeBackend() {
  const state = { role: 'MANAGER' as 'MANAGER' | 'HR', rows: [{ id: 'b0', startDate: plus(30), endDate: plus(34), reason: 'Quarter close, everyone in the office', scopeType: 'ORGANISATION' as BlackoutScopeType, scopeId: null }] as Row[] };
  const covers = (b: Row, s: Sample) => s.date >= b.startDate && s.date <= b.endDate
    && (b.scopeType === 'ORGANISATION' || (b.scopeType === 'DEPARTMENT' ? b.scopeId === s.dept : b.scopeId === s.loc));
  const name = (b: Row) => b.scopeType === 'ORGANISATION' ? 'Whole organisation' : SCOPE_NAME[b.scopeId ?? ''] ?? '';
  const dto = (b: Row): WfhBlackout => ({ ...b, scopeName: name(b), flaggedCount: SAMPLES.filter(s => covers(b, s)).length, updatedAt: null });
  const flags = (): WfhBlackoutFlag[] => SAMPLES.filter(s => state.role === 'HR' || s.mine).flatMap(s => {
    const b = state.rows.find(r => covers(r, s));
    return b ? [{ requestId: s.id, employeeUserId: s.id, employeeName: s.name, date: s.date, mode: s.mode, status: 'APPROVED', blackoutId: b.id, reason: b.reason, scopeName: name(b) }] : [];
  }).sort((a, b) => a.date.localeCompare(b.date));

  function handle(url: string, method: string, body?: string): Response | null {
    const m = url.match(/\/api\/wfh-blackouts(?:\/([^/?]+))?(?:\?.*)?$/);
    if (!m) return null;
    const json = (b: unknown, status = 200) => new Response(JSON.stringify(b), { status, headers: { 'Content-Type': 'application/json' } });
    if (m[1] === 'flagged') return json(flags());
    if (m[1] === 'mine') return json(state.rows.map(r => ({ ...r, scopeName: name(r) })));
    const check = (p: Partial<Row>) => {
      if (!p.reason?.trim()) return 'Give a reason, so people know why Work From Home is blocked.';
      if (!p.startDate || !p.endDate || p.endDate < p.startDate) return 'The end date cannot be before the start date.';
      if (p.endDate < iso(new Date())) return 'A blackout has to end today or later.';
      return null;
    };
    if (!m[1] && method === 'GET') return json([...state.rows].sort((a, b) => a.startDate.localeCompare(b.startDate)).map(dto));
    if (!m[1] && method === 'POST') {
      const p = JSON.parse(body ?? '{}') as Row; const err = check(p); if (err) return json({ message: err }, 400);
      const row: Row = { id: 'b' + Math.random().toString(36).slice(2, 7), startDate: p.startDate, endDate: p.endDate, reason: p.reason.trim(), scopeType: p.scopeType, scopeId: p.scopeType === 'ORGANISATION' ? null : p.scopeId };
      state.rows.push(row); return json(dto(row), 201);
    }
    if (m[1] && method === 'PUT') {
      const p = JSON.parse(body ?? '{}') as Row; const err = check(p); if (err) return json({ message: err }, 400);
      state.rows = state.rows.map(r => r.id === m[1] ? { ...r, startDate: p.startDate, endDate: p.endDate, reason: p.reason.trim(), scopeType: p.scopeType, scopeId: p.scopeType === 'ORGANISATION' ? null : p.scopeId } : r);
      return json(dto(state.rows.find(r => r.id === m[1])!));
    }
    if (m[1] && method === 'DELETE') { state.rows = state.rows.filter(r => r.id !== m[1]); return new Response(null, { status: 204 }); }
    return null;
  }
  return { state, handle };
}

export default function WfhBlackoutPreview() {
  const backend = useRef(makeBackend());
  const [role, setRole] = useState<'MANAGER' | 'HR'>('HR');
  const [ready, setReady] = useState(false);
  const [version, setVersion] = useState(0);

  useEffect(() => {
    const prev = window.fetch;
    window.fetch = ((input: RequestInfo | URL, init?: RequestInit) => {
      const method = (init?.method ?? 'GET').toUpperCase();
      const res = backend.current.handle(String(input), method, typeof init?.body === 'string' ? init.body : undefined);
      if (res && method !== 'GET') setTimeout(() => setVersion(v => v + 1), 50);
      return res ? Promise.resolve(res) : prev(input, init);
    }) as typeof window.fetch;
    setReady(true);
    return () => { window.fetch = prev; };
  }, []);
  useEffect(() => { backend.current.state.role = role; setVersion(v => v + 1); }, [role]);

  const seg = (on: boolean): React.CSSProperties => ({ border: 'none', cursor: 'pointer', padding: '7px 14px', borderRadius: 8, fontSize: 13, fontWeight: 600, background: on ? 'var(--brand)' : 'transparent', color: on ? '#fff' : 'var(--txt-mut)' });

  return (
    <PreviewChrome story="WFH-06" title="Work From Home blackout dates" icon={CalendarOff}
      subtitle="Block Work From Home when everyone has to be in the office, and flag approved days that fall on a new blackout."
      stats={[{ label: 'Scope', value: 'Org, location, department' }, { label: 'Request form', value: 'Date blocked' }, { label: 'Server', value: 'Refuses' }, { label: 'Approved days', value: 'Flagged' }]}>
      <PreviewSection n={1} title="How it works" hint="Four rules, enforced by the server.">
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

      <PreviewSection n={2} title="HR: blackout dates" hint="The real panel. Sample approved days sit 10 to 13 days from today; add a blackout over them.">
        <div style={{ container: 'wr / inline-size' } as React.CSSProperties}>
          {ready && <div className="wr-wrap"><WfhBlackoutPanel key={`p-${version}`} token="mock" scopes={SCOPES} /></div>}
        </div>
      </PreviewSection>

      <PreviewSection n={3} title="Manager and HR: flagged approved days" hint="The real Approval Center card. Pick who is looking.">
        <div role="group" aria-label="Who is looking" style={{ display: 'inline-flex', gap: 2, padding: 3, borderRadius: 11, background: 'var(--panel)', border: '1px solid var(--line)', marginBottom: 6 }}>
          <button type="button" style={seg(role === 'MANAGER')} onClick={() => setRole('MANAGER')}>Manager (own team)</button>
          <button type="button" style={seg(role === 'HR')} onClick={() => setRole('HR')}>HR (everyone)</button>
        </div>
        {ready && <WfhBlackoutFlagCard key={`f-${role}-${version}`} token="mock" />}
        <p style={{ fontSize: 12.5, color: 'var(--txt-mut)', marginTop: 8 }}>Nothing shows until a blackout covers one of the sample approved days.</p>
      </PreviewSection>

      <PreviewSection n={4} title="Employee: the request form" hint="Open /attendance-ui-preview and press Work From Home. Its sample blackout is next week.">
        <a href="/attendance-ui-preview" style={{ ...card, padding: '12px 18px', display: 'inline-block', fontSize: 13, fontWeight: 600, color: 'var(--brand)', textDecoration: 'none' }}>Open the request form preview</a>
      </PreviewSection>
    </PreviewChrome>
  );
}
