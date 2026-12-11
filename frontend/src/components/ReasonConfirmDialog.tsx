import { useEffect, useRef, useState, type ReactNode } from 'react';
import { AlertTriangle, X } from 'lucide-react';
import { MAX_REASON, MIN_REASON, kindLabel, reasonProblem, type HighRiskItem } from '../lib/highRisk';

/** Longest list of affected items shown before collapsing the rest into "and N more". */
const MAX_LISTED = 8;

/**
 * A confirmation that needs a written reason (10–500 characters): high-risk access changes, governance
 * changes and record reversals. The reason is validated here for quick feedback and again by the backend.
 * `onConfirm` may be async: the dialog shows progress, and a thrown error is shown inline (the dialog stays
 * open so the person can correct and retry).
 */
export default function ReasonConfirmDialog({
  title, message, items, children, confirmLabel = 'Confirm', danger = true, initialReason = '', confirmDisabled = false, maxWidth = 520,
  onConfirm, onClose,
}: {
  title: string;
  message?: ReactNode;
  /** What the change touches, as returned by the backend's 428 response. */
  items?: HighRiskItem[];
  children?: ReactNode;
  confirmLabel?: string;
  danger?: boolean;
  initialReason?: string;
  /** Keeps the confirm button off (e.g. while a preview loads, or when it found blockers). */
  confirmDisabled?: boolean;
  maxWidth?: number;
  onConfirm: (reason: string) => void | Promise<void>;
  onClose: () => void;
}) {
  const [reason, setReason] = useState(initialReason);
  const [touched, setTouched] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const ref = useRef<HTMLTextAreaElement>(null);

  useEffect(() => { ref.current?.focus(); }, []);
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => { if (e.key === 'Escape' && !busy) onClose(); };
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, [busy, onClose]);

  const problem = reasonProblem(reason);

  async function submit() {
    setTouched(true);
    if (problem || confirmDisabled) return;
    setBusy(true);
    setError(null);
    try {
      await onConfirm(reason.trim());
    } catch (e) {
      setError((e as Error).message || 'Something went wrong.');
    } finally {
      setBusy(false);
    }
  }

  const accent = danger ? 'var(--risk)' : 'var(--brand)';
  return (
    <div className="nf-modal-overlay-in" role="presentation"
      style={{ position: 'fixed', inset: 0, background: 'rgba(0,0,0,.6)', display: 'flex', alignItems: 'center', justifyContent: 'center', zIndex: 900, padding: 16 }}>
      <div role="dialog" aria-modal="true" aria-labelledby="reason-confirm-title" className="nf-modal-panel-in"
        style={{ background: 'var(--panel)', border: '1px solid var(--line)', borderRadius: 14, width: '100%', maxWidth,
          maxHeight: '90vh', overflowY: 'auto', boxShadow: '0 24px 64px rgba(0,0,0,.5)' }}>
        <div style={{ display: 'flex', alignItems: 'flex-start', gap: 12, padding: '18px 20px 10px' }}>
          <span style={{ color: accent, flexShrink: 0, marginTop: 2 }}><AlertTriangle size={20} /></span>
          <div style={{ flex: 1 }}>
            <div id="reason-confirm-title" style={{ fontWeight: 700, fontSize: 16, color: 'var(--txt)' }}>{title}</div>
            {message && <div style={{ fontSize: 13, color: 'var(--txt-mut)', marginTop: 4, lineHeight: 1.5 }}>{message}</div>}
          </div>
          <button onClick={onClose} disabled={busy} aria-label="Close"
            style={{ background: 'none', border: 'none', color: 'var(--txt-mut)', cursor: 'pointer', padding: 4 }}><X size={16} /></button>
        </div>
        <div style={{ padding: '0 20px 18px' }}>
          {items && items.length > 0 && (
            <ul style={{ listStyle: 'none', margin: '6px 0 14px', padding: 0, border: '1px solid var(--line)', borderRadius: 10, overflow: 'hidden' }}>
              {items.slice(0, MAX_LISTED).map(i => (
                <li key={i.key} style={{ display: 'flex', justifyContent: 'space-between', gap: 12, padding: '8px 12px', fontSize: 13,
                  borderBottom: '1px solid var(--line)', color: 'var(--txt)' }}>
                  <span>{i.label}</span>
                  <span style={{ fontSize: 11, fontWeight: 700, color: i.kind === 'HIGH_SENSITIVITY' ? 'var(--warn)' : 'var(--risk)', whiteSpace: 'nowrap' }}>
                    {kindLabel(i.kind)}
                  </span>
                </li>
              ))}
              {items.length > MAX_LISTED && (
                <li style={{ padding: '8px 12px', fontSize: 12.5, color: 'var(--txt-mut)' }}>
                  and {items.length - MAX_LISTED} more high-risk permission{items.length - MAX_LISTED === 1 ? '' : 's'}
                </li>
              )}
            </ul>
          )}
          {children}
          <label htmlFor="reason-confirm-text" style={{ display: 'block', fontSize: 11, fontWeight: 600, color: 'var(--txt-mut)', margin: '4px 0 5px',
            textTransform: 'uppercase', letterSpacing: '.06em' }}>Reason (required)</label>
          <textarea id="reason-confirm-text" ref={ref} rows={3} maxLength={MAX_REASON} value={reason} disabled={busy}
            onChange={e => setReason(e.target.value)} onBlur={() => setTouched(true)}
            placeholder={`Why is this change needed? At least ${MIN_REASON} characters.`}
            style={{ width: '100%', boxSizing: 'border-box', resize: 'vertical', background: 'var(--panel)', border: '1px solid var(--line2)',
              borderRadius: 10, padding: '10px 12px', color: 'var(--txt)', fontSize: 13.5, fontFamily: 'inherit' }} />
          <div style={{ display: 'flex', justifyContent: 'space-between', fontSize: 11.5, marginTop: 4 }}>
            <span role={touched && problem ? 'alert' : undefined} style={{ color: 'var(--risk)' }}>{touched && problem ? problem : ''}</span>
            <span style={{ color: 'var(--txt-dim)' }}>{reason.trim().length}/{MAX_REASON}</span>
          </div>
          {error && <div role="alert" style={{ marginTop: 10, padding: '8px 12px', borderRadius: 8, fontSize: 13,
            background: 'color-mix(in srgb, var(--risk) 12%, transparent)', color: 'var(--risk)' }}>{error}</div>}
          <div style={{ display: 'flex', justifyContent: 'flex-end', gap: 8, marginTop: 16 }}>
            <button onClick={onClose} disabled={busy}
              style={{ padding: '9px 16px', borderRadius: 9, border: '1px solid var(--line2)', background: 'transparent', color: 'var(--txt)',
                cursor: 'pointer', fontWeight: 600, fontSize: 13 }}>Cancel</button>
            <button onClick={submit} disabled={busy || confirmDisabled || (touched && !!problem)}
              style={{ padding: '9px 16px', borderRadius: 9, border: 'none', background: accent, color: '#fff', cursor: busy ? 'wait' : 'pointer',
                fontWeight: 700, fontSize: 13, opacity: busy || confirmDisabled || (touched && problem) ? 0.6 : 1 }}>
              {busy ? 'Working…' : confirmLabel}
            </button>
          </div>
        </div>
      </div>
    </div>
  );
}
