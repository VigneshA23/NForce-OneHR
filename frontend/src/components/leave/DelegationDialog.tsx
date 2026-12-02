import { useEffect, useState } from 'react';
import { createPortal } from 'react-dom';
import { X } from 'lucide-react';
import { leaveApi, type LeaveDelegation, type MyLeaveDelegations } from '../../api/leave';
import { useToast } from '../../context/ToastContext';

const overlay: React.CSSProperties = { position: 'fixed', inset: 0, background: 'rgba(0,0,0,.6)', display: 'flex', alignItems: 'center', justifyContent: 'center', zIndex: 600, padding: 16 };
const card: React.CSSProperties = { background: 'var(--panel)', border: '1px solid var(--line)', borderRadius: 12, width: '100%', maxWidth: 560, maxHeight: '90vh', display: 'flex', flexDirection: 'column', boxShadow: '0 24px 64px rgba(0,0,0,.5)' };
const btn: React.CSSProperties = { padding: '7px 12px', borderRadius: 7, fontSize: 12.5, fontWeight: 600, cursor: 'pointer', border: '1px solid var(--line2)', background: 'var(--raised)', color: 'var(--txt)' };
const input: React.CSSProperties = { width: '100%', padding: '8px 10px', borderRadius: 6, border: '1px solid var(--line2)', background: 'var(--shell)', color: 'var(--txt)', fontSize: 13, fontFamily: 'inherit', boxSizing: 'border-box' };
const label: React.CSSProperties = { display: 'block', fontSize: 11, fontWeight: 600, color: 'var(--txt-mut)', marginBottom: 4, textTransform: 'uppercase', letterSpacing: '.04em' };

function localToday(): string {
  return new Date().toLocaleDateString('en-CA');
}

function range(d: LeaveDelegation) {
  return d.startDate === d.endDate ? d.startDate : `${d.startDate} to ${d.endDate}`;
}

/**
 * LV-12: an approver hands their leave approvals to someone who also approves leave, for a date range (e.g. while
 * they are on leave). Shows the caller's current and upcoming delegations, both given and received.
 */
export function DelegationDialog({ token, onClose }: { token: string; onClose(): void }) {
  const { showToast } = useToast();
  const [data, setData] = useState<MyLeaveDelegations | null>(null);
  const [error, setError] = useState('');
  const [delegateUserId, setDelegateUserId] = useState('');
  const [startDate, setStartDate] = useState(localToday());
  const [endDate, setEndDate] = useState(localToday());
  const [reason, setReason] = useState('');
  const [busy, setBusy] = useState(false);

  function load() {
    leaveApi.myDelegations(token).then(setData).catch(e => setError(e instanceof Error ? e.message : String(e)));
  }
  useEffect(load, [token]);

  async function save() {
    if (!delegateUserId) { showToast('error', 'Choose who approves for you'); return; }
    if (endDate < startDate) { showToast('error', 'End date cannot be before start date'); return; }
    setBusy(true);
    try {
      await leaveApi.delegate({ delegateUserId, startDate, endDate, reason: reason.trim() || undefined }, token);
      showToast('success', 'Your leave approvals are handed over for those dates');
      setDelegateUserId(''); setReason('');
      load();
    } catch (e) {
      showToast('error', e instanceof Error ? e.message : 'Could not save the delegation');
    } finally {
      setBusy(false);
    }
  }

  async function revoke(d: LeaveDelegation) {
    setBusy(true);
    try {
      await leaveApi.revokeDelegation(d.id, token);
      showToast('success', `${d.delegateName} no longer approves for you`);
      load();
    } catch (e) {
      showToast('error', e instanceof Error ? e.message : 'Could not revoke');
    } finally {
      setBusy(false);
    }
  }

  return createPortal(
    <div style={overlay} role="dialog" aria-modal="true" aria-label="Delegate leave approvals">
      <div style={card}>
        <div style={{ display: 'flex', alignItems: 'center', gap: 10, padding: '14px 18px', borderBottom: '1px solid var(--line)' }}>
          <div style={{ fontSize: 15, fontWeight: 700, flex: 1 }}>Delegate leave approvals</div>
          <button type="button" aria-label="Close" onClick={onClose} style={{ ...btn, border: 'none', background: 'none', padding: 6 }}><X size={16} /></button>
        </div>
        <div style={{ padding: 18, overflowY: 'auto', display: 'grid', gap: 18 }}>
          <p style={{ margin: 0, fontSize: 12.5, color: 'var(--txt-mut)', lineHeight: 1.5 }}>
            While you are away, the person you choose can approve or reject the leave requests waiting for you: your team's
            requests and approval levels that name you. HR levels are not handed over.
          </p>
          {error && <div style={{ color: 'var(--risk)', fontSize: 13 }}>{error}</div>}
          {!data && !error && <div style={{ color: 'var(--txt-dim)', fontSize: 13 }}>Loading…</div>}
          {data && (
            <>
              <section style={{ display: 'grid', gap: 10 }}>
                <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(150px, 1fr))', gap: 10 }}>
                  <div style={{ gridColumn: '1 / -1' }}>
                    <label style={label} htmlFor="dlg-delegate">Approves for me</label>
                    <select id="dlg-delegate" style={input} value={delegateUserId} onChange={e => setDelegateUserId(e.target.value)}>
                      <option value="">Choose a person…</option>
                      {data.candidates.map(c => (
                        <option key={c.userId} value={c.userId}>{c.name}{c.employeeCode ? ` (${c.employeeCode})` : ''}</option>
                      ))}
                    </select>
                  </div>
                  <div>
                    <label style={label} htmlFor="dlg-from">From</label>
                    <input id="dlg-from" type="date" style={input} value={startDate} min={localToday()} onChange={e => setStartDate(e.target.value)} />
                  </div>
                  <div>
                    <label style={label} htmlFor="dlg-to">To</label>
                    <input id="dlg-to" type="date" style={input} value={endDate} min={startDate} onChange={e => setEndDate(e.target.value)} />
                  </div>
                  <div style={{ gridColumn: '1 / -1' }}>
                    <label style={label} htmlFor="dlg-note">Note (optional)</label>
                    <input id="dlg-note" style={input} value={reason} maxLength={300} onChange={e => setReason(e.target.value)} placeholder="e.g. On leave" />
                  </div>
                </div>
                <div>
                  <button type="button" style={{ ...btn, background: 'var(--brand)', color: '#fff', borderColor: 'transparent' }} disabled={busy} onClick={save}>
                    {busy ? 'Saving…' : 'Delegate'}
                  </button>
                </div>
              </section>

              <section>
                <h3 style={{ margin: '0 0 8px', fontSize: 13 }}>Handed over by me</h3>
                {data.given.length === 0 && <div style={{ fontSize: 12.5, color: 'var(--txt-dim)' }}>None.</div>}
                {data.given.map(d => (
                  <div key={d.id} style={{ display: 'flex', alignItems: 'center', gap: 10, padding: '8px 0', borderTop: '1px solid var(--line)', flexWrap: 'wrap' }}>
                    <div style={{ flex: 1, minWidth: 180, fontSize: 12.5 }}>
                      <b>{d.delegateName}</b> · {range(d)}
                      <span style={{ marginLeft: 6, fontSize: 11, fontWeight: 700, color: d.status === 'ACTIVE' ? 'var(--ok)' : 'var(--txt-dim)' }}>
                        {d.status === 'ACTIVE' ? 'Active' : 'Upcoming'}
                      </span>
                      {d.reason && <div style={{ color: 'var(--txt-dim)', fontSize: 11.5, overflowWrap: 'anywhere' }}>{d.reason}</div>}
                    </div>
                    <button type="button" style={btn} disabled={busy} onClick={() => revoke(d)}>Revoke</button>
                  </div>
                ))}
              </section>

              <section>
                <h3 style={{ margin: '0 0 8px', fontSize: 13 }}>Handed to me</h3>
                {data.received.length === 0 && <div style={{ fontSize: 12.5, color: 'var(--txt-dim)' }}>None.</div>}
                {data.received.map(d => (
                  <div key={d.id} style={{ padding: '8px 0', borderTop: '1px solid var(--line)', fontSize: 12.5 }}>
                    <b>{d.delegatorName}</b> · {range(d)}
                    <span style={{ marginLeft: 6, fontSize: 11, fontWeight: 700, color: d.status === 'ACTIVE' ? 'var(--ok)' : 'var(--txt-dim)' }}>
                      {d.status === 'ACTIVE' ? 'Active' : 'Upcoming'}
                    </span>
                  </div>
                ))}
              </section>
            </>
          )}
        </div>
      </div>
    </div>,
    document.body,
  );
}
