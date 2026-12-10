import { useEffect, useState } from 'react';
import { createPortal } from 'react-dom';
import { Split, X } from 'lucide-react';
import type { LeaveSplitProposal } from '../../api/leave';
import { daysText, defaultSplitOption, splitPartLabel } from '../../utils/leaveSplit';

const overlay: React.CSSProperties = { position: 'fixed', inset: 0, background: 'rgba(0,0,0,.6)', display: 'flex', alignItems: 'center', justifyContent: 'center', zIndex: 600, padding: 16 };
const card: React.CSSProperties = { background: 'var(--panel)', border: '1px solid var(--line)', borderRadius: 12, width: '100%', maxWidth: 500, maxHeight: '90vh', overflowY: 'auto', boxShadow: '0 24px 64px rgba(0,0,0,.5)' };
const btn: React.CSSProperties = { padding: '8px 14px', borderRadius: 7, fontSize: 13, fontWeight: 600, cursor: 'pointer', border: '1px solid var(--line2)', background: 'var(--raised)', color: 'var(--txt)' };
const box: React.CSSProperties = { border: '1px solid var(--line)', borderRadius: 9, padding: '10px 12px', background: 'var(--raised)', display: 'grid', gap: 4 };
const step: React.CSSProperties = { fontSize: 11, fontWeight: 700, letterSpacing: '.04em', textTransform: 'uppercase', color: 'var(--txt-mut)' };

/**
 * Not enough balance of the type applied for: tells the employee the system will raise two separate requests (the
 * balance they have left, and the rest as Unpaid Leave), lets them pick another type for the rest, or cancel the
 * whole request. {@code onConfirm} raises both with the chosen type; the dialog stays open, busy, until it settles.
 * Closing it (X / Escape) goes back to the form; "Cancel request" drops the request altogether.
 */
export function SplitLeaveDialog({ split, onBack, onCancelRequest, onConfirm }: {
  split: LeaveSplitProposal; onBack(): void; onCancelRequest(): void; onConfirm(secondTypeCode: string): Promise<void>;
}) {
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [secondType, setSecondType] = useState<string | null>(() => defaultSplitOption(split.options));
  const chosen = split.options.find(o => o.leaveTypeCode === secondType) ?? null;
  const unpaid = split.options.find(o => o.classification === 'UNPAID');
  const firstDays = split.first.days ?? 0;
  const canRaise = !busy && !split.first.problem && !!chosen && !chosen.problem;

  useEffect(() => {
    function onKey(e: KeyboardEvent) { if (e.key === 'Escape' && !busy) onBack(); }
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, [busy, onBack]);

  async function confirm() {
    if (!secondType) return;
    setBusy(true); setError(null);
    try { await onConfirm(secondType); } catch (err) {
      setError(err instanceof Error ? err.message : 'The requests could not be raised.');
    } finally { setBusy(false); }
  }

  return createPortal(
    <div style={overlay} role="dialog" aria-modal="true" aria-labelledby="split-leave-title" data-testid="split-leave-dialog"
      onClick={e => { if (e.target === e.currentTarget && !busy) onBack(); }}>
      <div style={card}>
        <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', padding: '14px 18px', borderBottom: '1px solid var(--line)' }}>
          <div style={{ display: 'flex', alignItems: 'center', gap: 10 }}>
            <span className="nf-opp-ico"><Split size={16} /></span>
            <div id="split-leave-title" style={{ fontSize: 15, fontWeight: 700 }}>Not enough {split.leaveTypeName}</div>
          </div>
          <button type="button" aria-label="Back to the form" onClick={onBack} disabled={busy} style={{ ...btn, padding: 6, border: 'none', background: 'none' }}><X size={16} /></button>
        </div>
        <div style={{ padding: 18, display: 'grid', gap: 14 }}>
          <p style={{ margin: 0, fontSize: 13, color: 'var(--txt-mut)', lineHeight: 1.55 }}>
            Your {split.leaveTypeName} balance doesn&apos;t cover all of these dates, so the system will raise{' '}
            <b style={{ color: 'var(--txt)' }}>two separate requests</b>: one for the{' '}
            <b style={{ color: 'var(--txt)' }}>{daysText(firstDays)}</b> of {split.leaveTypeName} you have left, and one for the
            remaining days as {chosen?.leaveTypeName ?? unpaid?.leaveTypeName ?? 'another leave type'}.
            Each is approved, rejected, withdrawn or cancelled on its own.
          </p>

          {error && <div className="nf-lv-err" role="alert">{error}</div>}

          <div style={box} data-testid="split-first">
            <span style={step}>Request 1 · {split.leaveTypeName}</span>
            <span style={{ fontSize: 13, fontWeight: 600 }}>{splitPartLabel(split.first)}</span>
            <span style={{ fontSize: 12, color: 'var(--txt-mut)' }}>{daysText(firstDays)} · uses your remaining balance</span>
            {split.first.problem && <span className="nf-lv-warn" style={{ margin: 0 }}>{split.first.problem}</span>}
          </div>

          <div style={box} data-testid="split-second">
            <span style={step}>Request 2 · the remaining days</span>
            <span style={{ fontSize: 13, fontWeight: 600 }}>{splitPartLabel(split.second)}</span>
            <span style={{ fontSize: 12, color: 'var(--txt-mut)', marginTop: 4 }}>Take these days as:</span>
            <div role="radiogroup" aria-label="Leave type for the remaining days" style={{ display: 'grid', gap: 6 }}>
              {split.options.map(o => {
                const disabled = !!o.problem || busy;
                const selected = o.leaveTypeCode === secondType;
                return (
                  <label key={o.leaveTypeCode} data-testid={`split-option-${o.leaveTypeCode}`}
                    style={{ display: 'flex', gap: 8, alignItems: 'flex-start', padding: '7px 9px', borderRadius: 7,
                      border: `1px solid ${selected ? 'var(--brand)' : 'var(--line2)'}`, background: 'var(--panel)',
                      cursor: disabled ? 'not-allowed' : 'pointer', opacity: o.problem ? 0.6 : 1 }}>
                    <input type="radio" name="split-second-type" value={o.leaveTypeCode} checked={selected} disabled={disabled}
                      onChange={() => setSecondType(o.leaveTypeCode)} style={{ marginTop: 2 }} />
                    <span style={{ display: 'grid', gap: 2, fontSize: 13 }}>
                      <span>
                        <b>{o.leaveTypeName}</b>{o.classification === 'UNPAID' ? ' (Unpaid)' : ''}
                        {!o.problem && o.days != null && <span style={{ color: 'var(--txt-mut)' }}> · {daysText(o.days)}</span>}
                      </span>
                      {o.problem && <span style={{ fontSize: 12, color: 'var(--txt-mut)' }}>{o.problem}</span>}
                    </span>
                  </label>
                );
              })}
            </div>
            {!chosen && <span className="nf-lv-warn" style={{ margin: 0 }}>None of your leave types can take the remaining days. Change the dates or cancel the request.</span>}
          </div>

          <div style={{ display: 'flex', justifyContent: 'flex-end', gap: 8, flexWrap: 'wrap' }}>
            <button type="button" style={btn} onClick={onCancelRequest} disabled={busy}>Cancel request</button>
            <button type="button" autoFocus data-testid="split-confirm"
              style={{ ...btn, background: 'var(--brand)', borderColor: 'var(--brand)', color: '#fff', opacity: canRaise ? 1 : 0.6, cursor: canRaise ? 'pointer' : 'not-allowed' }}
              onClick={confirm} disabled={!canRaise}>
              {busy ? 'Raising…' : 'Yes, raise 2 requests'}
            </button>
          </div>
        </div>
      </div>
    </div>,
    document.body,
  );
}
