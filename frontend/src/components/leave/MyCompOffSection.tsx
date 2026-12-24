import { useCallback, useEffect, useRef, useState } from 'react';
import { useLocation, useSearchParams } from 'react-router-dom';
import { CalendarClock } from 'lucide-react';
import { compOffApi, type CompOffClaim, type MyCompOff } from '../../api/compOff';
import { useToast } from '../../context/ToastContext';
import { CREDIT_STATUS_LABEL, dayOptions, showsCompOff, undecidedDays } from '../../lib/compOff';

const th: React.CSSProperties = { textAlign: 'left', fontSize: 11, fontWeight: 700, color: 'var(--txt-mut)', textTransform: 'uppercase', letterSpacing: '.05em', padding: '9px 14px', borderBottom: '1px solid var(--line)', whiteSpace: 'nowrap' };
const td: React.CSSProperties = { padding: '10px 14px', fontSize: 13, color: 'var(--txt)', borderBottom: '1px solid var(--line)', whiteSpace: 'nowrap' };
const card: React.CSSProperties = { background: 'var(--panel)', border: '1px solid var(--line)', borderRadius: 12, overflow: 'hidden', marginBottom: 12 };
const h3: React.CSSProperties = { fontSize: 13.5, fontWeight: 700, color: 'var(--txt)', margin: 0, padding: '12px 14px 0' };
const note: React.CSSProperties = { fontSize: 12.5, color: 'var(--txt-mut)', margin: 0, padding: '6px 14px 10px' };

const DAY_LABEL: Record<CompOffClaim['dayType'], string> = { WEEKDAY: 'Working day', WEEKLY_OFF: 'Weekly off', HOLIDAY: 'Holiday' };
const EVENT_LABEL: Record<string, string> = {
  CREDIT_GENERATED: 'Earned', CREDIT_APPROVED: 'Approved', CREDIT_REJECTED: 'Not approved',
  CREDIT_UTILIZED: 'Used for leave', CREDIT_RESTORED: 'Returned (leave cancelled)', CREDIT_EXPIRED: 'Expired',
  ADJUSTED_ADD: 'Added by HR', ADJUSTED_DEDUCT: 'Deducted by HR', OT_SELECTED: 'Overtime pay chosen',
};

const num = (n: number) => Number(n.toFixed(2)).toString();
const day = (iso: string | null) => iso ? new Date(`${iso.slice(0, 10)}T00:00:00`).toLocaleDateString('en-IN', { day: 'numeric', month: 'short', year: 'numeric' }) : '–';

/**
 * The employee's own Comp-Off on the Leave page: days waiting for "overtime or Comp-Off", credits with their expiry
 * and the history. Notifications link here with ?section=comp-off. `refreshKey`: reload when it changes (a Comp-Off
 * leave booked or cancelled); `onSettled`: a choice may have changed the leave balance.
 */
export function MyCompOffSection({ token, refreshKey, onSettled }: { token: string; refreshKey: unknown; onSettled: () => void }) {
  const { showToast } = useToast();
  const [data, setData] = useState<MyCompOff | null>(null);
  const [busy, setBusy] = useState(false);
  const [showHistory, setShowHistory] = useState(false);
  const ref = useRef<HTMLElement>(null);
  const [searchParams] = useSearchParams();
  const linked = searchParams.get('section') === 'comp-off';
  const { key: visit } = useLocation();

  const load = useCallback(() => compOffApi.mine(token).then(setData).catch(() => setData(null)), [token]);
  useEffect(() => { void load(); }, [load, refreshKey]);
  const ready = data !== null;
  useEffect(() => { if (linked && ready) ref.current?.scrollIntoView({ behavior: 'smooth', block: 'start' }); }, [linked, ready, visit]);

  if (!data || !showsCompOff(data)) return null;

  async function choose(c: CompOffClaim, choice: 'OT' | 'COMP_OFF') {
    const what = choice === 'OT' ? 'overtime pay' : `${num(c.creditDays)} day(s) of Comp-Off`;
    if (!window.confirm(`Take ${what} for ${day(c.workDate)}? This can't be changed afterwards.`)) return;
    setBusy(true);
    try {
      const done = await compOffApi.choose(token, c.id, choice);
      showToast('success', choice === 'OT' ? 'Overtime pay chosen'
        : done.creditStatus === 'PENDING_APPROVAL' ? 'Comp-Off chosen; it can be used once it is approved' : 'Comp-Off added to your balance');
      onSettled();
    } catch (e) {
      showToast('error', e instanceof Error ? e.message : 'Something went wrong');
    } finally {
      setBusy(false);
      void load();
    }
  }

  const undecided = undecidedDays(data);
  const b = data.balance;
  return (
    <section ref={ref} id="comp-off" data-testid="my-comp-off" style={{ marginBottom: 22, scrollMarginTop: 80 }}>
      <div style={{ display: 'flex', alignItems: 'center', gap: 12, marginBottom: 12, flexWrap: 'wrap' }}>
        <span className="nf-opp-ico"><CalendarClock size={18} /></span>
        <h2 style={{ fontSize: 18, fontWeight: 800, letterSpacing: '-.01em', color: 'var(--txt)', margin: 0 }}>My Comp-Off</h2>
        <span style={{ fontSize: 12.5, color: 'var(--txt-mut)' }}>
          {num(b.available)} available · {num(b.pending)} waiting for approval · {num(b.utilized)} used · {num(b.expired)} expired
        </span>
      </div>

      {undecided.length > 0 && (
        <div style={{ ...card, borderColor: 'var(--warn)' }}>
          <h3 style={h3}>Choose overtime pay or Comp-Off</h3>
          <p style={note}>You worked extra on these days. Choose one for each day; the choice is final.</p>
          <div style={{ overflowX: 'auto' }}>
            <table style={{ width: '100%', borderCollapse: 'collapse' }}>
              <thead><tr>{['Date', 'Day', 'Eligible hours', 'Comp-Off it earns', 'Your choice'].map(x => <th key={x} style={th}>{x}</th>)}</tr></thead>
              <tbody>{undecided.map(c => {
                const options = dayOptions(data.policy, c);
                return (
                  <tr key={c.id}>
                    <td style={td}>{day(c.workDate)}</td>
                    <td style={td}>{DAY_LABEL[c.dayType]}</td>
                    <td style={td}>{num(c.eligibleMinutes / 60)} h</td>
                    <td style={td}>{num(c.creditDays)} day{c.creditDays === 1 ? '' : 's'}</td>
                    <td style={td}>
                      <div style={{ display: 'flex', gap: 8, flexWrap: 'wrap' }}>
                        {options.filter(o => !o.blocked).map(o => (
                          <button key={o.choice} type="button" className="nf-act-btn" disabled={busy} onClick={() => void choose(c, o.choice)}>{o.label}</button>
                        ))}
                      </div>
                      {options.filter(o => o.blocked).map(o => (
                        <div key={o.choice} style={{ fontSize: 11.5, color: 'var(--txt-dim)', marginTop: 4, whiteSpace: 'normal' }}>{o.blocked}</div>
                      ))}
                    </td>
                  </tr>
                );
              })}</tbody>
            </table>
          </div>
        </div>
      )}

      <div style={card}>
        {data.credits.length === 0 ? (
          <p style={{ ...note, padding: 14 }}>No Comp-Off earned yet. Eligible extra work, for example on a weekly off or holiday, shows here once it is recorded.</p>
        ) : (
          <div style={{ overflowX: 'auto' }}>
            <table style={{ width: '100%', borderCollapse: 'collapse' }}>
              <thead><tr>{['Worked on', 'Credit', 'Used', 'Left', 'Use by', 'Status', 'Note'].map(x => <th key={x} style={th}>{x}</th>)}</tr></thead>
              <tbody>{data.credits.map(c => (
                <tr key={c.id}>
                  <td style={td}>{c.workDate ? day(c.workDate) : `Added by HR on ${day(c.earnedOn)}`}</td>
                  <td style={td}>{num(c.creditDays)}</td>
                  <td style={td}>{num(c.usedDays + c.deductedDays)}</td>
                  <td style={td}>{c.status === 'AVAILABLE' ? num(c.remainingDays) : '–'}</td>
                  <td style={td}>{c.expiresOn ? day(c.expiresOn) : c.status === 'PENDING_APPROVAL' ? 'Set when approved' : '–'}</td>
                  <td style={{ ...td, fontWeight: 600, color: c.status === 'AVAILABLE' ? 'var(--ok)' : c.status === 'PENDING_APPROVAL' ? 'var(--warn)' : 'var(--txt-mut)' }}>{CREDIT_STATUS_LABEL[c.status]}</td>
                  <td style={{ ...td, whiteSpace: 'normal' }}>{c.reviewComment ?? c.reason ?? '–'}</td>
                </tr>
              ))}</tbody>
            </table>
          </div>
        )}
        {data.history.length > 0 && (
          <div style={{ padding: '8px 14px' }}>
            <button type="button" className="nf-act-btn" aria-expanded={showHistory} onClick={() => setShowHistory(s => !s)}>
              {showHistory ? 'Hide history' : 'Show history'}
            </button>
          </div>
        )}
        {showHistory && (
          <div style={{ overflowX: 'auto' }}>
            <table style={{ width: '100%', borderCollapse: 'collapse' }}>
              <thead><tr>{['Date', 'What happened', 'Days', 'Note', 'By'].map(x => <th key={x} style={th}>{x}</th>)}</tr></thead>
              <tbody>{data.history.map(h => (
                <tr key={h.id}>
                  <td style={td}>{day(h.createdAt)}</td>
                  <td style={td}>{EVENT_LABEL[h.event] ?? h.event.replace(/_/g, ' ').toLowerCase()}</td>
                  <td style={td}>{h.days == null ? '–' : num(h.days)}</td>
                  <td style={{ ...td, whiteSpace: 'normal' }}>{h.note ?? '–'}</td>
                  <td style={td}>{h.actorName ?? '–'}</td>
                </tr>
              ))}</tbody>
            </table>
          </div>
        )}
      </div>
    </section>
  );
}
