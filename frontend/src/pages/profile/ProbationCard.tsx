import { useCallback, useEffect, useState } from 'react';
import { Hourglass } from 'lucide-react';
import { SectionHeader, ReadField } from './shared';
import {
  probationApi, PROBATION_STATUS_LABEL, PROBATION_STATUS_TONE,
  type ProbationDetail, type ProbationEvent, type ProbationStatus,
} from '../../api/probation';
import { useToast } from '../../context/ToastContext';
import { businessTodayIsoDate } from '../../utils/businessDate';

const fmt = (iso: string | null | undefined) =>
  iso ? new Date(`${iso.slice(0, 10)}T00:00:00`).toLocaleDateString('en-GB', { day: 'numeric', month: 'short', year: 'numeric' }) : null;

function addDays(iso: string, days: number) {
  const d = new Date(`${iso}T00:00:00`);
  d.setDate(d.getDate() + days);
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`;
}

export function StatusPill({ status }: { status: ProbationStatus }) {
  const tone = PROBATION_STATUS_TONE[status];
  return (
    <span style={{
      display: 'inline-block', fontSize: 11.5, fontWeight: 700, padding: '3px 10px', borderRadius: 20,
      color: tone, background: `color-mix(in srgb, ${tone} 12%, transparent)`, border: `1px solid color-mix(in srgb, ${tone} 35%, transparent)`,
      whiteSpace: 'nowrap',
    }}>
      {PROBATION_STATUS_LABEL[status]}
    </span>
  );
}

const EVENT_LABEL: Record<ProbationEvent['event'], string> = {
  SET: 'Probation set', REVISED: 'End date changed', EXTENDED: 'Probation extended',
  CONFIRMED: 'Confirmed', AUTO_CONFIRMED: 'Auto-confirmed', REMOVED: 'Probation removed',
};

function eventText(e: ProbationEvent) {
  if (e.event === 'CONFIRMED' || e.event === 'AUTO_CONFIRMED') return `effective ${fmt(e.confirmationDate)}`;
  if (e.event === 'REMOVED') return `was ending ${fmt(e.oldEndDate)}`;
  if (e.oldEndDate && e.newEndDate) return `${fmt(e.oldEndDate)} → ${fmt(e.newEndDate)}`;
  return e.newEndDate ? `ends ${fmt(e.newEndDate)}` : '';
}

type Action = 'confirm' | 'extend' | 'edit' | null;

const inputCss: React.CSSProperties = {
  width: '100%', background: 'var(--shell)', border: '1px solid var(--line2)', borderRadius: 8,
  padding: '8px 10px', color: 'var(--txt)', fontSize: 13, boxSizing: 'border-box',
};
const btn = (primary: boolean): React.CSSProperties => ({
  background: primary ? 'var(--brand)' : 'var(--raised2)', color: primary ? '#fff' : 'var(--txt)',
  border: primary ? 'none' : '1px solid var(--line2)', borderRadius: 8, padding: '7px 14px', fontSize: 12.5,
  fontWeight: 600, cursor: 'pointer',
});

/**
 * Self view (no `manage`): status and dates from the profile only.
 * HR view (`manage`): loads /api/probation/employees/{id} for history and offers Confirm / Extend /
 * Change end date, each audited server-side (ProbationService).
 */
export function ProbationCard({ userId, token, manage, fallback }: {
  userId: string; token: string; manage: boolean;
  /** Profile fields used when the HR detail isn't loaded (self view). */
  fallback: { status?: ProbationStatus; probationEndDate: string | null; confirmationDate: string | null; joiningDate: string | null; extensionCount?: number };
}) {
  const { showToast } = useToast();
  const [detail, setDetail] = useState<ProbationDetail | null>(null);
  const [action, setAction] = useState<Action>(null);
  const [date, setDate] = useState('');
  const [note, setNote] = useState('');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);

  const load = useCallback(() => {
    if (!manage) return;
    probationApi.detail(userId, token).then(setDetail).catch(() => setDetail(null));
  }, [manage, userId, token]);
  useEffect(() => { load(); }, [load]);

  const p = detail?.probation;
  const status: ProbationStatus = p?.status ?? fallback.status ?? 'NOT_APPLICABLE';
  const endDate = p ? p.probationEndDate : fallback.probationEndDate;
  const confirmationDate = p ? p.confirmationDate : fallback.confirmationDate;
  const joiningDate = p?.joiningDate ?? fallback.joiningDate;
  const extensions = p?.extensionCount ?? fallback.extensionCount ?? 0;
  const confirmed = !!confirmationDate;
  const canExtend = !!detail && !confirmed && !!endDate && extensions < detail.maxExtensions;

  function open(a: Action) {
    setError(null); setNote('');
    const today = businessTodayIsoDate();
    if (a === 'confirm') setDate(endDate && addDays(endDate, 1) <= today ? addDays(endDate, 1) : today);
    if (a === 'extend') setDate(endDate ? addDays(endDate, 30) : '');
    if (a === 'edit') setDate(endDate ?? '');
    setAction(a);
  }

  async function submit(removeProbation = false) {
    setBusy(true); setError(null);
    try {
      let next: ProbationDetail;
      if (action === 'confirm') next = await probationApi.confirm(userId, date, note.trim() || undefined, token);
      else if (action === 'extend') {
        if (!note.trim()) { setError('A reason is required to extend probation.'); setBusy(false); return; }
        next = await probationApi.extend(userId, date, note.trim(), token);
      } else next = await probationApi.setEndDate(userId, removeProbation ? null : (date || null), note.trim() || undefined, token);
      setDetail(next);
      setAction(null);
      showToast('success', action === 'confirm' ? 'Employee confirmed' : action === 'extend' ? 'Probation extended' : 'Probation updated');
    } catch (e) {
      setError(e instanceof Error ? e.message : 'Something went wrong');
    } finally { setBusy(false); }
  }

  return (
    <div className="nf-profile-card" style={{ background: 'var(--panel)', border: '1px solid var(--line)', borderRadius: 10, padding: '20px 24px' }}>
      <div style={{ display: 'flex', alignItems: 'flex-start', justifyContent: 'space-between', gap: 12, flexWrap: 'wrap' }}>
        <SectionHeader title="Probation" icon={Hourglass} />
        <StatusPill status={status} />
      </div>

      <div style={{ display: 'grid', gridTemplateColumns: '1fr 1fr 1fr', gap: 16 }} className="nf-grid-2col-collapse">
        <ReadField label="Probation start" value={endDate || confirmed ? fmt(joiningDate) : null} />
        <ReadField label="Probation end date" value={fmt(endDate)} />
        <ReadField label="Confirmation date" value={fmt(confirmationDate)} />
        {extensions > 0 && <ReadField label="Extensions" value={String(extensions)} />}
        {p?.daysRemaining != null && !confirmed && (
          <ReadField label={p.daysRemaining >= 0 ? 'Days remaining' : 'Days overdue'} value={String(Math.abs(p.daysRemaining))} />
        )}
      </div>

      {manage && detail && !confirmed && action === null && (
        <div style={{ display: 'flex', gap: 8, flexWrap: 'wrap', marginTop: 18 }}>
          {endDate && <button type="button" style={btn(true)} onClick={() => open('confirm')}>Confirm employee</button>}
          {endDate && (
            <button type="button" style={{ ...btn(false), opacity: canExtend ? 1 : .5, cursor: canExtend ? 'pointer' : 'not-allowed' }}
              disabled={!canExtend} onClick={() => open('extend')}
              title={canExtend ? undefined : `Already extended ${extensions} time(s), the policy maximum`}>
              Extend probation
            </button>
          )}
          <button type="button" style={btn(!endDate)} onClick={() => open('edit')}>
            {endDate ? 'Change end date' : 'Put on probation'}
          </button>
        </div>
      )}

      {action && (
        <div style={{ marginTop: 18, padding: 16, borderRadius: 10, background: 'var(--raised)', border: '1px solid var(--line2)', display: 'grid', gap: 12 }}>
          <div style={{ fontSize: 13, fontWeight: 700, color: 'var(--txt)' }}>
            {action === 'confirm' ? 'Confirm employment' : action === 'extend' ? `Extend probation (${extensions + 1} of ${detail?.maxExtensions ?? '-'})` : endDate ? 'Change probation end date' : 'Put on probation'}
          </div>
          <label style={{ display: 'grid', gap: 6, fontSize: 12, color: 'var(--txt-mut)' }}>
            {action === 'confirm' ? 'Confirmed with effect from' : action === 'extend' ? 'New end date' : 'Probation end date'}
            <input type="date" style={inputCss} value={date} min={action === 'extend' && endDate ? addDays(endDate, 1) : joiningDate ?? undefined}
              onChange={e => setDate(e.target.value)} />
          </label>
          <label style={{ display: 'grid', gap: 6, fontSize: 12, color: 'var(--txt-mut)' }}>
            {action === 'extend' ? 'Reason (shared with the employee) *' : 'Note (optional)'}
            <textarea style={{ ...inputCss, minHeight: 60, resize: 'vertical' }} maxLength={500} value={note} onChange={e => setNote(e.target.value)} />
          </label>
          {error && <div role="alert" style={{ fontSize: 12.5, color: 'var(--risk)' }}>{error}</div>}
          <div style={{ display: 'flex', gap: 8, flexWrap: 'wrap' }}>
            <button type="button" style={btn(true)} disabled={busy || !date} onClick={() => submit()}>{busy ? 'Saving…' : 'Save'}</button>
            <button type="button" style={btn(false)} disabled={busy} onClick={() => setAction(null)}>Cancel</button>
            {action === 'edit' && endDate && (
              <button type="button" style={{ ...btn(false), marginLeft: 'auto', color: 'var(--risk)' }} disabled={busy} onClick={() => submit(true)}>
                Remove probation
              </button>
            )}
          </div>
        </div>
      )}

      {manage && detail && detail.history.length > 0 && (
        <div style={{ marginTop: 20 }}>
          <div className="nf-ps-label" style={{ marginBottom: 8 }}>History</div>
          <div style={{ display: 'grid', gap: 8 }}>
            {detail.history.map(h => (
              <div key={h.id} style={{ fontSize: 12.5, color: 'var(--txt)', borderLeft: '2px solid var(--line2)', paddingLeft: 10 }}>
                <strong>{EVENT_LABEL[h.event]}</strong> {eventText(h)}
                <span style={{ color: 'var(--txt-mut)' }}> · {h.actorName ?? 'Unknown'} · {fmt(h.createdAt)}</span>
                {h.note && <div style={{ color: 'var(--txt-mut)', marginTop: 2 }}>{h.note}</div>}
              </div>
            ))}
          </div>
        </div>
      )}
    </div>
  );
}
