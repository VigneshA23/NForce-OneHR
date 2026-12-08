import { useEffect, useState } from 'react';
import { createPortal } from 'react-dom';
import { Undo2, X } from 'lucide-react';
import type { LeaveRequestRecord } from '../../api/leave';

const overlay: React.CSSProperties = { position: 'fixed', inset: 0, background: 'rgba(0,0,0,.6)', display: 'flex', alignItems: 'center', justifyContent: 'center', zIndex: 600, padding: 16 };
const card: React.CSSProperties = { background: 'var(--panel)', border: '1px solid var(--line)', borderRadius: 12, width: '100%', maxWidth: 420, maxHeight: '90vh', overflowY: 'auto', boxShadow: '0 24px 64px rgba(0,0,0,.5)' };
const btn: React.CSSProperties = { padding: '8px 14px', borderRadius: 7, fontSize: 13, fontWeight: 600, cursor: 'pointer', border: '1px solid var(--line2)', background: 'var(--raised)', color: 'var(--txt)' };

/**
 * Confirms withdrawing the employee's own pending leave request (LV-08), in the app's own dialog rather than the
 * browser's native confirm. {@code onConfirm} withdraws it; the dialog stays open, busy, until that settles.
 */
export function WithdrawLeaveDialog({ request, onClose, onConfirm }: {
  request: LeaveRequestRecord; onClose(): void; onConfirm(): Promise<void>;
}) {
  const [busy, setBusy] = useState(false);
  const dates = `${request.startDate}${request.endDate !== request.startDate ? ` to ${request.endDate}` : ''}`;

  useEffect(() => {
    function onKey(e: KeyboardEvent) { if (e.key === 'Escape' && !busy) onClose(); }
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, [busy, onClose]);

  async function confirm() {
    setBusy(true);
    try { await onConfirm(); } finally { setBusy(false); }
  }

  return createPortal(
    <div style={overlay} role="dialog" aria-modal="true" aria-labelledby="withdraw-leave-title"
      onClick={e => { if (e.target === e.currentTarget && !busy) onClose(); }}>
      <div style={card}>
        <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', padding: '14px 18px', borderBottom: '1px solid var(--line)' }}>
          <div style={{ display: 'flex', alignItems: 'center', gap: 10 }}>
            <span className="nf-opp-ico"><Undo2 size={16} /></span>
            <div id="withdraw-leave-title" style={{ fontSize: 15, fontWeight: 700 }}>Withdraw leave request</div>
          </div>
          <button type="button" aria-label="Close" onClick={onClose} disabled={busy} style={{ ...btn, padding: 6, border: 'none', background: 'none' }}><X size={16} /></button>
        </div>
        <div style={{ padding: 18, display: 'grid', gap: 14 }}>
          <p style={{ margin: 0, fontSize: 13, color: 'var(--txt-mut)', lineHeight: 1.55 }}>
            Withdraw your <b style={{ color: 'var(--txt)' }}>{request.leaveTypeName}</b> request for{' '}
            <b style={{ color: 'var(--txt)' }}>{dates}</b> ({request.totalDays} day{request.totalDays === 1 ? '' : 's'})?
            It is taken off your manager&apos;s approval list and any days it reserved go back to your balance.
          </p>
          <div style={{ display: 'flex', justifyContent: 'flex-end', gap: 8 }}>
            <button type="button" style={btn} onClick={onClose} disabled={busy}>Cancel</button>
            <button type="button" autoFocus style={{ ...btn, background: 'var(--risk)', borderColor: 'var(--risk)', color: '#fff' }} onClick={confirm} disabled={busy}>
              {busy ? 'Withdrawing…' : 'Confirm'}
            </button>
          </div>
        </div>
      </div>
    </div>,
    document.body,
  );
}
