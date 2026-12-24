/**
 * ============================================================================
 *  MOCK / VISUAL PREVIEW - NOT CONNECTED TO ANY BACKEND
 * ============================================================================
 *  WFH-03: one Work From Home request for a date range.
 *   - The employee side is the REAL request form: open /attendance-ui-preview and press "Work From Home",
 *     then pick a From and a To date (week-offs and a holiday are skipped, and limits are checked across the range).
 *   - The manager side here is the REAL review window, fed one sample request for a week. Tick the days to
 *     approve; the rest are rejected with a reason. A stand-in for the endpoint records each day's status, and the
 *     calendar below shows each date individually, as the team calendar and the "WFH / On duty" card do.
 *    /wfh-range-preview
 *  Theme colour and Light/Dark follow the app's real settings (see PreviewChrome).
 */
import { useEffect, useState } from 'react';
import { CalendarRange, CalendarCheck, CalendarX, ListChecks, ShieldCheck } from 'lucide-react';
import { ReviewModal } from '../ApprovalsPage';
import { PreviewChrome, PreviewSection } from '../penalization/PreviewChrome';
import type { ApprovalItem } from '../../api/approvalCenter';

const card: React.CSSProperties = { background: 'var(--panel)', border: '1px solid var(--line)', borderRadius: 16, boxShadow: '0 1px 2px rgba(0,0,0,.05), 0 12px 28px -18px rgba(0,0,0,.28)' };
const iso = (d: Date) => `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`;
const addDays = (d: Date, n: number) => { const x = new Date(d); x.setDate(x.getDate() + n); return x; };
const label = (date: string) => new Date(date + 'T00:00:00').toLocaleDateString('en-IN', { weekday: 'short', day: 'numeric', month: 'short' });

const STEPS = [
  { icon: CalendarRange, title: 'One request, N dates', text: 'The employee picks a start and an end date. One request covers every working day in between.' },
  { icon: ListChecks, title: 'Non-working days skipped', text: 'Week-offs and holidays are left out automatically, and the limit is checked across the whole range with a clear message.' },
  { icon: ShieldCheck, title: 'Approve all or some', text: 'The manager can approve every day, or tick only some. The days left out are rejected with a reason.' },
  { icon: CalendarCheck, title: 'Each date on the calendar', text: 'Every day keeps its own record, so the team calendar and the WFH / On duty card show each approved date.' },
];

type Status = 'PENDING' | 'APPROVED' | 'REJECTED';
interface Day { id: string; date: string; mode: string; status: Status; comment: string | null }

/** Monday of next week, so the sample week is always in the future. */
function sampleWeek(): Day[] {
  let mon = addDays(new Date(), 8);
  while (mon.getDay() !== 1) mon = addDays(mon, 1);
  return Array.from({ length: 5 }, (_, i) => ({ id: `day-${i}`, date: iso(addDays(mon, i)), mode: i === 4 ? 'FIRST_HALF' : 'FULL_DAY', status: 'PENDING' as Status, comment: null }));
}

function itemOf(days: Day[]): ApprovalItem {
  const pending = days.filter((d) => d.status === 'PENDING');
  return {
    id: 'mock-group', requestType: 'WFH', employeeUserId: 'e1', employeeName: 'Asha Rao', createdAt: new Date().toISOString(),
    attendanceDate: pending[0]?.date ?? days[0].date, regularizationReason: 'Client offsite week, working from home',
    wfhGroupId: 'mock-group', wfhDays: pending.map((d) => ({ id: d.id, date: d.date, mode: d.mode, fraction: d.mode === 'FULL_DAY' ? 1 : 0.5 })),
  } as ApprovalItem;
}

export default function WfhRangePreview() {
  const [days, setDays] = useState<Day[]>(sampleWeek);
  const [open, setOpen] = useState(false);
  const [version, setVersion] = useState(0);

  useEffect(() => {
    const prev = window.fetch;
    window.fetch = ((input: RequestInfo | URL, init?: RequestInit) => {
      const url = String(input);
      const m = url.match(/\/api\/attendance\/requests\/wfh-range\/([^/]+)\/decide$/);
      if (m && (init?.method ?? 'GET').toUpperCase() === 'POST') {
        const body = JSON.parse(String(init?.body ?? '{}')) as { approvedRequestIds: string[]; comment?: string };
        const approvedIds = new Set(body.approvedRequestIds);
        const pending = days.filter((d) => d.status === 'PENDING');
        const rejected = pending.filter((d) => !approvedIds.has(d.id));
        const json = (b: unknown, status = 200) => Promise.resolve(new Response(JSON.stringify(b), { status, headers: { 'Content-Type': 'application/json' } }));
        if (rejected.length > 0 && !(body.comment ?? '').trim()) return json({ message: 'Add a reason for the days that are not approved' }, 400);
        setDays((all) => all.map((d) => d.status !== 'PENDING' ? d : approvedIds.has(d.id) ? { ...d, status: 'APPROVED', comment: body.comment ?? null } : { ...d, status: 'REJECTED', comment: body.comment ?? null }));
        return json({ groupId: m[1], approved: pending.length - rejected.length, rejected: rejected.length, requests: [] });
      }
      return prev(input, init);
    }) as typeof window.fetch;
    return () => { window.fetch = prev; };
  }, [days]);

  const pendingCount = days.filter((d) => d.status === 'PENDING').length;
  const approved = days.filter((d) => d.status === 'APPROVED');
  const rejected = days.filter((d) => d.status === 'REJECTED');
  const statusColor = (s: Status) => (s === 'APPROVED' ? 'var(--ok)' : s === 'REJECTED' ? 'var(--risk)' : 'var(--warn)');
  const statusText = (s: Status) => (s === 'APPROVED' ? 'Approved' : s === 'REJECTED' ? 'Not approved' : 'Waiting');

  return (
    <PreviewChrome
      story="WFH-03" icon={CalendarRange} title="Work From Home for a date range"
      subtitle="Request a whole week in one go. Weekends and holidays are skipped, the limit is checked across the whole range, and the manager can approve all of it or only some days."
      stats={[{ label: 'One request', value: 'Covers N dates' }, { label: 'Skipped', value: 'Week-offs and holidays' }, { label: 'Limit', value: 'Checked across the range' }, { label: 'Manager', value: 'Approves all or some days' }]}
    >
      <PreviewSection n={1} title="How it works" hint="Each day still has its own record, so nothing else in the app had to change.">
        <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(230px, 1fr))', gap: 14 }}>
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

      <PreviewSection n={2} title="The employee requests a range" hint="This is the real request form, on the attendance preview page.">
        <div style={{ ...card, padding: '16px 18px', display: 'flex', flexDirection: 'column', gap: 8 }}>
          <a href="/attendance-ui-preview" data-testid="open-request-form" style={{ alignSelf: 'flex-start', padding: '8px 14px', borderRadius: 8, fontSize: 13, fontWeight: 600, color: '#fff', background: 'var(--brand)', textDecoration: 'none' }}>
            Open the request form
          </a>
          <div style={{ fontSize: 12.5, color: 'var(--txt-mut)', lineHeight: 1.6 }}>
            Press <b style={{ color: 'var(--txt)' }}>Work From Home</b>, then choose a From and a To date, for example Monday to Sunday of next week.
            You will see the working days counted, the weekend and a holiday skipped, and a clear message if the range goes over the limit
            (the sample allows 8 days a month, with 2.5 already used). One request is submitted for the whole range.
          </div>
        </div>
      </PreviewSection>

      <PreviewSection n={3} title="The manager decides" hint="One approval item for the week. Open it, untick the days you do not approve, give a reason, and approve.">
        <div style={{ ...card, padding: 0, overflow: 'hidden' }}>
          <div data-testid="approval-item" style={{ display: 'flex', alignItems: 'center', gap: 14, padding: '14px 18px', flexWrap: 'wrap' }}>
            <div style={{ flex: '1 1 260px', minWidth: 0 }}>
              <div style={{ fontSize: 14, fontWeight: 700 }}>Asha Rao <span style={{ fontWeight: 500, color: 'var(--txt-mut)' }}>· Work From Home</span></div>
              <div style={{ fontSize: 12.5, color: 'var(--txt-mut)', marginTop: 3 }}>
                {pendingCount > 0 ? `${label(days[0].date)} to ${label(days[days.length - 1].date)} (${pendingCount} day${pendingCount === 1 ? '' : 's'} waiting)` : 'Decided'}
              </div>
            </div>
            <button type="button" data-testid="review" disabled={pendingCount === 0} onClick={() => setOpen(true)}
              style={{ padding: '8px 16px', borderRadius: 8, fontSize: 13, fontWeight: 600, border: 'none', color: '#fff', background: 'var(--brand)', cursor: pendingCount === 0 ? 'not-allowed' : 'pointer', opacity: pendingCount === 0 ? 0.5 : 1 }}>Review</button>
            <button type="button" onClick={() => { setDays(sampleWeek()); setVersion((v) => v + 1); }}
              style={{ padding: '8px 14px', borderRadius: 8, fontSize: 13, fontWeight: 600, background: 'var(--raised)', color: 'var(--txt-mut)', border: '1px solid var(--line2)', cursor: 'pointer' }}>Start over</button>
          </div>
        </div>
      </PreviewSection>

      <PreviewSection n={4} title="What the employee and the team see" hint="Each date keeps its own status. Only approved dates reach the team calendar and the WFH / On duty card.">
        <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(300px, 1fr))', gap: 16, alignItems: 'start' }}>
          <div data-testid="employee-view" style={{ ...card, padding: '16px 18px' }}>
            <div style={{ fontSize: 14, fontWeight: 700, marginBottom: 10 }}>The employee's request</div>
            <div style={{ display: 'flex', flexDirection: 'column', gap: 8 }}>
              {days.map((d) => (
                <div key={d.id} data-testid="day-status" style={{ display: 'flex', alignItems: 'center', gap: 10, fontSize: 13, flexWrap: 'wrap' }}>
                  <span style={{ minWidth: 92, fontWeight: 600 }}>{label(d.date)}</span>
                  <span style={{ color: 'var(--txt-mut)', minWidth: 74 }}>{d.mode === 'FIRST_HALF' ? 'First half' : d.mode === 'SECOND_HALF' ? 'Second half' : 'Full day'}</span>
                  <span style={{ padding: '2px 10px', borderRadius: 999, fontSize: 11.5, fontWeight: 700, color: statusColor(d.status), border: `1px solid color-mix(in srgb, ${statusColor(d.status)} 35%, var(--line))`, background: `color-mix(in srgb, ${statusColor(d.status)} 10%, var(--panel))` }}>{statusText(d.status)}</span>
                </div>
              ))}
            </div>
            {rejected.length > 0 && <div style={{ marginTop: 12, fontSize: 12.5, color: 'var(--txt-mut)', lineHeight: 1.5 }}>Reason given: {rejected[0].comment}</div>}
          </div>
          <div data-testid="team-calendar" style={{ ...card, padding: '16px 18px' }}>
            <div style={{ fontSize: 14, fontWeight: 700, marginBottom: 10 }}>Team calendar and WFH / On duty</div>
            <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(64px, 1fr))', gap: 8 }}>
              {days.map((d) => (
                <div key={d.id} data-testid="calendar-cell" data-status={d.status} style={{ padding: '10px 6px', borderRadius: 10, textAlign: 'center', fontSize: 12,
                  background: d.status === 'APPROVED' ? 'color-mix(in srgb, var(--ok) 14%, var(--panel))' : 'var(--raised)', border: '1px solid ' + (d.status === 'APPROVED' ? 'color-mix(in srgb, var(--ok) 40%, var(--line))' : 'var(--line2)'),
                  color: d.status === 'APPROVED' ? 'var(--txt)' : 'var(--txt-dim)' }}>
                  <div style={{ fontWeight: 700 }}>{label(d.date).split(' ')[0]}</div>
                  <div>{label(d.date).split(' ').slice(1).join(' ')}</div>
                  <div style={{ marginTop: 4, display: 'flex', justifyContent: 'center' }}>{d.status === 'APPROVED' ? <CalendarCheck size={14} color="var(--ok)" /> : d.status === 'REJECTED' ? <CalendarX size={14} color="var(--risk)" /> : <span style={{ fontSize: 10.5 }}>waiting</span>}</div>
                </div>
              ))}
            </div>
            <div style={{ marginTop: 12, fontSize: 12.5, color: 'var(--txt-mut)', lineHeight: 1.5 }}>
              {approved.length === 0 ? 'Nothing is on the calendar until a day is approved.' : `${approved.length} approved date${approved.length === 1 ? '' : 's'} on the calendar: ${approved.map((d) => label(d.date)).join(', ')}.`}
            </div>
          </div>
        </div>
      </PreviewSection>

      {open && pendingCount > 0 && (
        <ReviewModal key={version} item={itemOf(days)} mode="review" token="mock" onClose={() => setOpen(false)} onApproved={() => setOpen(false)} onRejected={() => setOpen(false)} />
      )}
    </PreviewChrome>
  );
}
