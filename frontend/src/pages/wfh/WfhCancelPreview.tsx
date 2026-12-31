/**
 * ============================================================================
 *  MOCK / VISUAL PREVIEW - NOT CONNECTED TO ANY BACKEND
 * ============================================================================
 *  WFH-04: withdraw or cancel a WFH / Partial Day request.
 *   - "Employee" shows the REAL My Requests page. A pending request has Withdraw, an approved one that is still
 *     ahead has Cancel, and one whose date has passed says "Only HR can cancel".
 *   - "Manager" and "HR" show the REAL Approval Center card: what was withdrawn or cancelled, and for HR the
 *     approved requests that can still be cancelled (past dates too), with a required reason.
 *   - The quota line above counts pending and approved WFH days of this month, so you can watch it come back.
 *    /wfh-cancel-preview
 *  Theme colour and Light/Dark follow the app's real settings (see PreviewChrome).
 */
import { useEffect, useRef, useState } from 'react';
import { Ban, Gauge, UserRound } from 'lucide-react';
import MyRequestsPage from '../MyRequestsPage';
import WfhCancelActivityCard from './WfhCancelActivityCard';
import { PreviewChrome, PreviewSection } from '../penalization/PreviewChrome';

type Status = 'PENDING' | 'APPROVED' | 'REJECTED' | 'WITHDRAWN' | 'CANCELLED';
interface Row {
  id: string; type: 'WFH' | 'PARTIAL_DAY'; date: string; status: Status; fraction: number;
  before?: 'PENDING' | 'APPROVED'; by?: string; at?: string; reason?: string; created: string;
}
type View = 'EMPLOYEE' | 'MANAGER' | 'HR';

const iso = (d: Date) => `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`;
const plus = (n: number) => { const d = new Date(); d.setDate(d.getDate() + n); return iso(d); };
const LIMIT = 8;

function sample(): Row[] {
  const c = (n: number) => new Date(Date.now() - n * 86400000).toISOString();
  return [
    { id: 'r1', type: 'WFH', date: plus(6), status: 'PENDING', fraction: 1, created: c(1) },
    { id: 'r2', type: 'WFH', date: plus(9), status: 'APPROVED', fraction: 1, created: c(2) },
    { id: 'r3', type: 'PARTIAL_DAY', date: plus(7), status: 'PENDING', fraction: 0, created: c(1) },
    { id: 'r4', type: 'PARTIAL_DAY', date: plus(10), status: 'APPROVED', fraction: 0, created: c(3) },
    { id: 'r5', type: 'WFH', date: plus(-4), status: 'APPROVED', fraction: 1, created: c(9) },
    { id: 'r6', type: 'WFH', date: plus(-8), status: 'APPROVED', fraction: 0.5, created: c(14) },
  ];
}

const live = (s: Status) => s === 'PENDING' || s === 'APPROVED';
const action = (r: Row) => !live(r.status) ? null : r.date < iso(new Date()) ? 'HR_ONLY' : r.status === 'PENDING' ? 'WITHDRAW' : 'CANCEL';

export default function WfhCancelPreview() {
  const [rows, setRows] = useState<Row[]>(sample);
  const [view, setView] = useState<View>('EMPLOYEE');
  const [version, setVersion] = useState(0);
  // The page below fetches as soon as it mounts, so it is shown only after the stand-in backend is installed.
  const [ready, setReady] = useState(false);
  const rowsRef = useRef(rows); rowsRef.current = rows;
  const viewRef = useRef(view); viewRef.current = view;

  useEffect(() => {
    const prev = window.fetch;
    const json = (b: unknown, status = 200) => Promise.resolve(new Response(JSON.stringify(b), { status, headers: { 'Content-Type': 'application/json' } }));
    const record = (r: Row) => ({
      id: r.id, employeeUserId: 'e1', employeeName: 'Asha Rao', employeeEmail: 'asha@example.com', departmentName: 'Engineering', requestType: r.type, requestDate: r.date,
      partialDayHours: r.type === 'PARTIAL_DAY' ? 2 : null, partialDayMode: r.type === 'WFH' ? 'FULL_DAY' : 'LATE_ARRIVE', wfhDayFraction: r.type === 'WFH' ? r.fraction : null,
      reason: 'Plans', status: r.status, assignedApproverId: 'm1', assignedApproverName: 'Priya Nair', createdAt: r.created,
      cancelledByName: r.by ?? null, cancelledAt: r.at ?? null, cancelReason: r.reason ?? null, statusBeforeCancel: r.before ?? null, cancelAction: action(r),
    });
    window.fetch = ((input: RequestInfo | URL, init?: RequestInit) => {
      const url = String(input); const method = (init?.method ?? 'GET').toUpperCase();
      if (method === 'GET' && /\/api\/my-requests$/.test(url)) {
        return json(rowsRef.current.map((r) => ({
          id: r.id, requestType: r.type, employeeUserId: 'e1', employeeName: 'Asha Rao', createdAt: r.created, status: r.status,
          decisionReason: r.reason, decidedByName: r.by, decidedAt: r.at, attendanceDate: r.date, partialDayHours: r.type === 'PARTIAL_DAY' ? 2 : undefined,
          regularizationReason: 'Plans', cancelAction: action(r), statusBeforeCancel: r.before,
        })));
      }
      if (method === 'GET' && /\/api\/attendance\/requests\/cancel-activity$/.test(url)) {
        const hr = viewRef.current === 'HR';
        return json({ cancelled: rowsRef.current.filter((r) => !live(r.status) && r.by).map(record), cancellable: hr ? rowsRef.current.filter((r) => r.status === 'APPROVED').map(record) : [], canCancelPast: hr });
      }
      const m = url.match(/\/api\/attendance\/requests\/([^/]+)\/cancel$/);
      if (m && method === 'POST') {
        const body = JSON.parse(String(init?.body ?? '{}')) as { reason?: string };
        const row = rowsRef.current.find((r) => r.id === m[1]);
        const hr = viewRef.current === 'HR'; const reason = (body.reason ?? '').trim();
        if (!row || !live(row.status)) return json({ message: 'Only a pending or approved request can be withdrawn or cancelled.' }, 400);
        const past = row.date < iso(new Date());
        if (past && !hr) return json({ message: 'This request is for a date that has passed. Only HR can cancel it; please contact HR.' }, 400);
        if (past && !reason) return json({ message: 'Add a reason to cancel a request for a past date.' }, 400);
        const pending = row.status === 'PENDING';
        setRows((all) => all.map((r) => r.id !== row.id ? r : { ...r, status: pending ? 'WITHDRAWN' : 'CANCELLED', before: r.status as 'PENDING' | 'APPROVED', by: hr ? 'Meera Shah (HR)' : 'Asha Rao', at: new Date().toISOString(), reason: reason || undefined }));
        return json(record({ ...row, status: pending ? 'WITHDRAWN' : 'CANCELLED' }));
      }
      return prev(input, init);
    }) as typeof window.fetch;
    setReady(true);
    return () => { window.fetch = prev; };
  }, []);

  const thisMonth = (r: Row) => r.date.slice(0, 7) === iso(new Date()).slice(0, 7);
  const used = rows.filter((r) => r.type === 'WFH' && live(r.status) && thisMonth(r)).reduce((a, r) => a + r.fraction, 0);
  const tab = (v: View, text: string) => (
    <button type="button" data-testid={`view-${v}`} onClick={() => { setView(v); setVersion((x) => x + 1); }}
      style={{ padding: '7px 14px', borderRadius: 8, fontSize: 13, fontWeight: 600, cursor: 'pointer', border: '1px solid var(--line2)',
        background: view === v ? 'var(--brand)' : 'var(--raised)', color: view === v ? '#fff' : 'var(--txt-mut)' }}>{text}</button>
  );

  return (
    <PreviewChrome
      story="WFH-04" icon={Ban} title="Withdraw or cancel a request"
      subtitle="Pending: withdraw at once. Approved and still ahead: cancel. Past date: only HR, with a reason. The monthly quota comes back each time."
      stats={[{ label: 'Pending', value: 'Withdraw at once' }, { label: 'Approved, future', value: 'Employee cancels' }, { label: 'Past date', value: 'HR only, with a reason' }, { label: 'Quota', value: 'Restored' }]}
    >
      <PreviewSection n={1} title="Pick who is looking" hint="Employee sees My Requests. Manager and HR see the Approval Center card.">
        <div style={{ display: 'flex', gap: 8, flexWrap: 'wrap', alignItems: 'center' }}>
          {tab('EMPLOYEE', 'Employee')}{tab('MANAGER', 'Manager')}{tab('HR', 'HR')}
          <button type="button" onClick={() => { setRows(sample()); setVersion((x) => x + 1); }}
            style={{ padding: '7px 14px', borderRadius: 8, fontSize: 13, fontWeight: 600, background: 'var(--raised)', color: 'var(--txt-mut)', border: '1px solid var(--line2)', cursor: 'pointer' }}>Start over</button>
        </div>
        <div data-testid="quota" style={{ marginTop: 12, display: 'inline-flex', alignItems: 'center', gap: 8, fontSize: 13, color: 'var(--txt-mut)' }}>
          <Gauge size={16} /> WFH used this month: <b style={{ color: 'var(--txt)' }} data-testid="quota-used">{used}</b> of {LIMIT} days
        </div>
      </PreviewSection>

      <PreviewSection n={2} title={view === 'EMPLOYEE' ? 'My Requests' : 'Approval Center'} hint={view === 'EMPLOYEE' ? 'The real page. Try Withdraw, Cancel, and the past request.' : 'The real card. HR can cancel an approved request, past dates included.'}>
        {!ready ? null : view === 'EMPLOYEE'
          ? <MyRequestsPage key={version} />
          : <div key={version} style={{ display: 'flex', flexDirection: 'column', gap: 6 }}>
              <span style={{ fontSize: 12.5, color: 'var(--txt-mut)', display: 'inline-flex', alignItems: 'center', gap: 6 }}><UserRound size={14} /> Viewing as {view === 'HR' ? 'HR' : 'a manager'}</span>
              <WfhCancelActivityCard token="mock" />
            </div>}
      </PreviewSection>
    </PreviewChrome>
  );
}
