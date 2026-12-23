import { useState } from 'react';
import { createPortal } from 'react-dom';
import { X } from 'lucide-react';
import { leaveApi, type LeaveRequestRecord } from '../../api/leave';
import { checkCancelRange } from '../../utils/leaveCancel';

const overlay: React.CSSProperties = { position: 'fixed', inset: 0, background: 'rgba(0,0,0,.6)', display: 'flex', alignItems: 'center', justifyContent: 'center', zIndex: 600, padding: 16 };
const card: React.CSSProperties = { background: 'var(--panel)', border: '1px solid var(--line)', borderRadius: 12, width: '100%', maxWidth: 460, maxHeight: '90vh', overflowY: 'auto', boxShadow: '0 24px 64px rgba(0,0,0,.5)' };
const label: React.CSSProperties = { display: 'block', fontSize: 11, fontWeight: 600, color: 'var(--txt-mut)', marginBottom: 5, textTransform: 'uppercase', letterSpacing: '.06em' };
const input: React.CSSProperties = { width: '100%', background: 'var(--shell)', border: '1px solid var(--line2)', borderRadius: 6, padding: '8px 10px', color: 'var(--txt)', fontSize: 13, boxSizing: 'border-box' };
const btn: React.CSSProperties = { padding: '8px 14px', borderRadius: 7, fontSize: 13, fontWeight: 600, cursor: 'pointer', border: '1px solid var(--line2)', background: 'var(--raised)', color: 'var(--txt)' };

/**
 * LV-08: cancel approved leave — all of it, or days at its start or end. {@code asHr}: HR cancelling someone's
 * leave (applied at once, reason required); otherwise the employee's own future leave (goes to the manager unless
 * the plan approves it automatically).
 */
export function CancelLeaveDialog({ request, asHr, employeeName, token, onClose, onDone }: {
  request: LeaveRequestRecord; asHr: boolean; employeeName?: string; token: string;
  onClose(): void; onDone(updated: LeaveRequestRecord): void;
}) {
  const single = request.startDate === request.endDate || request.halfDay || request.hours != null;
  const [part, setPart] = useState(false);
  const [from, setFrom] = useState(request.startDate);
  const [to, setTo] = useState(request.endDate);
  const [reason, setReason] = useState('');
  const [error, setError] = useState('');
  const [saving, setSaving] = useState(false);

  async function submit() {
    const problem = part ? checkCancelRange(request, from, to) : null;
    if (problem) { setError(problem); return; }
    if (!reason.trim()) { setError('Give a reason.'); return; }
    setSaving(true);
    setError('');
    try {
      const updated = await leaveApi.cancel(request.id, part ? { from, to, reason: reason.trim() } : { reason: reason.trim() }, token);
      onDone(updated);
      onClose();
    } catch (e) {
      setError(e instanceof Error ? e.message : String(e));
    } finally {
      setSaving(false);
    }
  }

  return createPortal(
    <div style={overlay} role="dialog" aria-modal="true" aria-label="Cancel leave">
      <div style={card}>
        <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', padding: '14px 18px', borderBottom: '1px solid var(--line)' }}>
          <div>
            <div style={{ fontSize: 15, fontWeight: 700 }}>Cancel leave</div>
            <div style={{ fontSize: 12, color: 'var(--txt-dim)', marginTop: 2 }}>
              {employeeName ? `${employeeName} · ` : ''}{request.leaveTypeName}, {request.startDate}
              {request.endDate !== request.startDate ? ` to ${request.endDate}` : ''} ({request.totalDays} day{request.totalDays === 1 ? '' : 's'})
            </div>
          </div>
          <button type="button" aria-label="Close" onClick={onClose} style={{ ...btn, padding: 6, border: 'none', background: 'none' }}><X size={16} /></button>
        </div>
        <div style={{ padding: 18, display: 'grid', gap: 14 }}>
          {error && <div style={{ color: 'var(--risk)', fontSize: 13 }}>{error}</div>}
          {!single && (
            <div style={{ display: 'flex', gap: 16, fontSize: 13 }}>
              <label style={{ display: 'flex', gap: 6, alignItems: 'center' }}>
                <input type="radio" checked={!part} onChange={() => setPart(false)} /> All days
              </label>
              <label style={{ display: 'flex', gap: 6, alignItems: 'center' }}>
                <input type="radio" checked={part} onChange={() => setPart(true)} /> Some days
              </label>
            </div>
          )}
          {part && (
            <>
              <div style={{ display: 'flex', gap: 10 }}>
                <div style={{ flex: 1 }}>
                  <label style={label} htmlFor="cl-from">From</label>
                  <input id="cl-from" type="date" style={input} value={from} min={request.startDate} max={request.endDate} onChange={e => setFrom(e.target.value)} />
                </div>
                <div style={{ flex: 1 }}>
                  <label style={label} htmlFor="cl-to">To</label>
                  <input id="cl-to" type="date" style={input} value={to} min={request.startDate} max={request.endDate} onChange={e => setTo(e.target.value)} />
                </div>
              </div>
              <p style={{ margin: 0, fontSize: 12, color: 'var(--txt-dim)' }}>
                Cancel days at the start or the end of the leave; the rest stays approved.
              </p>
            </>
          )}
          <div>
            <label style={label} htmlFor="cl-reason">Reason</label>
            <textarea id="cl-reason" rows={3} style={{ ...input, resize: 'vertical' }} value={reason} maxLength={1000} onChange={e => setReason(e.target.value)} />
          </div>
          <p style={{ margin: 0, fontSize: 12, color: 'var(--txt-dim)' }}>
            {asHr
              ? 'The leave is cancelled now and the days go back to the balance. If payroll for those days is already approved, unpaid leave is paid back as arrears in the next payroll.'
              : 'Your manager approves the cancellation (some leave plans approve it straight away). The leave stays booked until then.'}
          </p>
          <div style={{ display: 'flex', justifyContent: 'flex-end', gap: 8 }}>
            <button type="button" style={btn} onClick={onClose} disabled={saving}>Keep leave</button>
            <button type="button" style={{ ...btn, background: 'var(--risk)', borderColor: 'var(--risk)', color: '#fff' }} onClick={submit} disabled={saving}>
              {saving ? 'Cancelling…' : asHr ? 'Cancel leave' : 'Request cancellation'}
            </button>
          </div>
        </div>
      </div>
    </div>,
    document.body,
  );
}
