import { useCallback, useEffect, useState } from 'react';
import { attendanceRequestApi, type AttendanceRequestRecord, type WfhCancelActivity } from '../../api/attendanceRequests';

/**
 * WFH-04, Approval Center: WFH / Partial Day requests that were withdrawn or cancelled (an approver sees the ones
 * assigned to them, HR sees all), and for HR the approved requests that can still be cancelled, past dates included.
 * Layout is a wrapping list of cards, so it holds at any width and zoom.
 */
const TYPE = { WFH: 'Work From Home', PARTIAL_DAY: 'Partial Day' } as const;

function fmt(s?: string | null) {
  if (!s) return '-';
  const d = s.includes('T') ? new Date(s) : (([y, m, day]) => new Date(y, m - 1, day))(s.split('-').map(Number));
  return d.toLocaleDateString('en-IN', { day: 'numeric', month: 'short', year: 'numeric' });
}

const card: React.CSSProperties = { border: '1px solid var(--line2, #2a3342)', borderRadius: 10, padding: '10px 12px', background: 'var(--raised, transparent)', minWidth: 0 };
const grid: React.CSSProperties = { display: 'grid', gridTemplateColumns: 'repeat(auto-fill, minmax(260px, 1fr))', gap: 10 };

export default function WfhCancelActivityCard({ token }: { token: string }) {
  const [data, setData] = useState<WfhCancelActivity | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [target, setTarget] = useState<AttendanceRequestRecord | null>(null);
  const [reason, setReason] = useState('');
  const [busy, setBusy] = useState(false);
  const [formError, setFormError] = useState<string | null>(null);

  const load = useCallback(() => {
    attendanceRequestApi.cancelActivity(token).then(setData).catch(e => setError(e instanceof Error ? e.message : 'Could not load.'));
  }, [token]);
  useEffect(() => { load(); }, [load]);

  if (error || !data) return null;
  if (data.cancelled.length === 0 && data.cancellable.length === 0) return null;

  const confirm = async () => {
    if (!target) return;
    if (!reason.trim()) { setFormError('Add a reason to cancel this request.'); return; }
    setBusy(true); setFormError(null);
    try {
      await attendanceRequestApi.cancel(target.id, reason.trim(), token);
      setTarget(null); setReason(''); load();
    } catch (e) {
      setFormError(e instanceof Error ? e.message : 'Could not cancel.');
    } finally { setBusy(false); }
  };

  return (
    <section data-testid="wfh-cancel-activity" aria-label="Withdrawn and cancelled requests" style={{ marginTop: 18, display: 'flex', flexDirection: 'column', gap: 16 }}>
      {data.cancelled.length > 0 && (
        <div>
          <h2 style={{ fontSize: 14, fontWeight: 700, margin: '0 0 8px' }}>Withdrawn and cancelled (last 60 days)</h2>
          <div style={grid}>
            {data.cancelled.map(r => (
              <div key={r.id} style={card} data-testid="wfh-cancelled-row">
                <div style={{ fontSize: 13, fontWeight: 600, overflowWrap: 'anywhere' }}>{r.employeeName}</div>
                <div style={{ fontSize: 13 }}>{TYPE[r.requestType]} on {fmt(r.requestDate)}</div>
                <div style={{ fontSize: 12, opacity: 0.75, marginTop: 4 }}>
                  {r.status === 'WITHDRAWN' ? 'Withdrawn' : 'Cancelled'}
                  {r.statusBeforeCancel === 'APPROVED' ? ' after approval' : ' before review'} by {r.cancelledByName ?? 'unknown'} on {fmt(r.cancelledAt)}
                </div>
                {r.cancelReason && <div style={{ fontSize: 12, marginTop: 4, overflowWrap: 'anywhere' }}>Reason: {r.cancelReason}</div>}
              </div>
            ))}
          </div>
        </div>
      )}

      {data.canCancelPast && data.cancellable.length > 0 && (
        <div>
          <h2 style={{ fontSize: 14, fontWeight: 700, margin: '0 0 8px' }}>Approved requests HR can cancel</h2>
          <div style={grid}>
            {data.cancellable.map(r => (
              <div key={r.id} style={card} data-testid="wfh-cancellable-row">
                <div style={{ fontSize: 13, fontWeight: 600, overflowWrap: 'anywhere' }}>{r.employeeName}</div>
                <div style={{ fontSize: 13 }}>{TYPE[r.requestType]} on {fmt(r.requestDate)}</div>
                <button type="button" className="apv-btn" data-testid="wfh-hr-cancel" style={{ marginTop: 8 }}
                  onClick={() => { setTarget(r); setReason(''); setFormError(null); }}>
                  Cancel
                </button>
              </div>
            ))}
          </div>
        </div>
      )}

      {target && (
        <div role="dialog" aria-modal="true" aria-label="Cancel request" data-testid="wfh-hr-cancel-dialog"
          style={{ position: 'fixed', inset: 0, zIndex: 1000, background: 'rgba(0,0,0,.5)', display: 'flex', alignItems: 'center', justifyContent: 'center', padding: 16 }}>
          <div style={{ ...card, background: 'var(--panel, #111827)', width: '100%', maxWidth: 440, padding: 16 }}>
            <div style={{ fontSize: 14, fontWeight: 700, marginBottom: 6 }}>Cancel {target.employeeName}'s request</div>
            <div style={{ fontSize: 13, marginBottom: 10, lineHeight: 1.5 }}>{TYPE[target.requestType]} on {fmt(target.requestDate)}. The employee and their manager are told, and the quota is restored.</div>
            <label htmlFor="wfh-hr-reason" style={{ fontSize: 12, fontWeight: 600, cursor: 'pointer' }}>Reason (required)</label>
            <textarea id="wfh-hr-reason" value={reason} onChange={e => setReason(e.target.value)} rows={3}
              style={{ width: '100%', marginTop: 4, fontFamily: 'inherit', fontSize: 13, padding: '8px 10px', borderRadius: 8, border: '1px solid var(--line2)', background: 'var(--raised)', color: 'var(--txt)', resize: 'vertical', boxSizing: 'border-box' }} />
            {formError && <div role="alert" style={{ color: '#e5484d', fontSize: 13, marginTop: 6 }}>{formError}</div>}
            <div style={{ display: 'flex', gap: 8, justifyContent: 'flex-end', marginTop: 12, flexWrap: 'wrap' }}>
              <button type="button" className="apv-btn" onClick={() => setTarget(null)} disabled={busy}>Keep request</button>
              <button type="button" className="apv-btn" data-testid="wfh-hr-cancel-confirm" onClick={confirm} disabled={busy}>{busy ? 'Working…' : 'Cancel request'}</button>
            </div>
          </div>
        </div>
      )}
    </section>
  );
}
