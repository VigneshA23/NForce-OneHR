import { useEffect, useState } from 'react';
import { exitApi, type ExitCaseDetail, type NoticeSettlement } from '../../api/exit';
import { useAuthStore } from '../../store/authStore';
import { useToast } from '../../context/ToastContext';
import { btn, card, Field, fmt, input, labelStyle } from './shared';

export const money = (n: number | null | undefined) =>
  n == null ? '—' : `₹${n.toLocaleString('en-IN', { minimumFractionDigits: 2, maximumFractionDigits: 2 })}`;

const days = (n: number) => `${n} day${n === 1 ? '' : 's'}`;

/** The numbers behind the notice settlement; used by the saved card and the live preview on the approval form. */
export function NoticeRows({ n }: { n: NoticeSettlement }) {
  const rows: [string, string][] = [
    ['Policy notice', days(n.policyNoticeDays)],
    ['Notice served', days(n.servedDays)],
    ['Shortfall', days(n.shortfallDays)],
  ];
  if (n.shortfallDays > 0) {
    if (n.leaveAdjustedDays > 0) rows.push(['Adjusted against leave', days(n.leaveAdjustedDays)]);
    rows.push(['Remaining shortfall', days(n.netShortfallDays)]);
    rows.push([`Per-day pay (${n.basis === 'GROSS' ? 'Gross' : 'Basic'})`, money(n.perDayPay)]);
  }
  return (
    <div style={{ display: 'grid', gap: 4, fontSize: 13 }}>
      {rows.map(([k, v]) => (
        <div key={k} style={{ display: 'flex', justifyContent: 'space-between' }}><span style={{ color: 'var(--txt-mut)' }}>{k}</span><span>{v}</span></div>
      ))}
      <div style={{ display: 'flex', justifyContent: 'space-between', fontWeight: 700, borderTop: '1px solid var(--line2)', paddingTop: 6, marginTop: 4 }}>
        <span>Recovery in final settlement</span><span>{n.shortfallDays === 0 ? 'None' : money(n.recoveryAmount)}</span>
      </div>
      {n.waived && (
        <div style={{ fontSize: 12, color: '#E0A93B' }}>
          Shortfall waived{n.waivedBy ? ` by ${n.waivedBy}` : ''}{n.waivedAt ? ` on ${fmt(n.waivedAt.slice(0, 10))}` : ''}: {n.waiverReason}
        </div>
      )}
      {n.payMissing && (
        <div style={{ fontSize: 12, color: '#E5534B' }}>No salary structure is assigned to this employee, so the recovery amount could not be calculated.</div>
      )}
    </div>
  );
}

/** Live preview of the settlement for the last working day / decision HR is about to approve. */
export function useNoticePreview(caseId: string, lwd: string, decision: string, adjustLeave: boolean) {
  const token = useAuthStore((s) => s.token)!;
  const [preview, setPreview] = useState<NoticeSettlement | null>(null);
  useEffect(() => {
    if (!lwd) return;
    const t = setTimeout(() => {
      exitApi.noticePreview(token, caseId, { lwd, decision: decision || undefined, adjustLeave }).then(setPreview).catch(() => setPreview(null));
    }, 250);
    return () => clearTimeout(t);
  }, [token, caseId, lwd, decision, adjustLeave]);
  return preview;
}

/** The saved calculation on an approved case; HR with approve rights can waive or re-apply it. */
export function NoticeCard({ detail, editable, onDone }: { detail: ExitCaseDetail; editable: boolean; onDone: (d: ExitCaseDetail) => void }) {
  const token = useAuthStore((s) => s.token)!;
  const { showToast } = useToast();
  const c = detail.exitCase;
  const n = c.notice;
  const [waive, setWaive] = useState(false);
  const [reason, setReason] = useState('');
  const [adjustLeave, setAdjustLeave] = useState(true);
  const [error, setError] = useState('');
  const [busy, setBusy] = useState(false);
  if (!n) return null;

  const apply = async () => {
    if (waive && !reason.trim()) { setError('A reason is required to waive the shortfall'); return; }
    setError('');
    setBusy(true);
    try {
      const d = await exitApi.updateShortfall(token, c.id, { decision: waive ? 'WAIVE' : 'RECOVER', waiverReason: reason.trim() || undefined, adjustLeave });
      showToast('success', waive ? 'Shortfall waived' : 'Notice settlement recalculated');
      onDone(d);
    } catch (e) {
      showToast('error', e instanceof Error ? e.message : 'Could not update the shortfall');
    } finally { setBusy(false); }
  };

  return (
    <div style={{ ...card, display: 'grid', gap: 12 }}>
      <div style={labelStyle}>Notice period &amp; shortfall</div>
      <NoticeRows n={n} />
      {editable && n.shortfallDays > 0 && (
        <div style={{ display: 'grid', gap: 10, borderTop: '1px solid var(--line2)', paddingTop: 12 }}>
          <label style={{ fontSize: 13, display: 'flex', gap: 8, alignItems: 'center' }}>
            <input type="checkbox" checked={waive} onChange={(e) => { setWaive(e.target.checked); setError(''); }} /> Waive the shortfall
          </label>
          {waive && (
            <Field label="Waiver reason" error={error}>
              <input style={input} maxLength={1000} value={reason} onChange={(e) => { setReason(e.target.value); setError(''); }} />
            </Field>
          )}
          {!waive && (
            <label style={{ fontSize: 13, display: 'flex', gap: 8, alignItems: 'center' }}>
              <input type="checkbox" checked={adjustLeave} onChange={(e) => setAdjustLeave(e.target.checked)} /> Use available leave first (when the policy allows)
            </label>
          )}
          <div><button style={btn} disabled={busy} onClick={apply}>{waive ? 'Waive shortfall' : 'Recalculate'}</button></div>
        </div>
      )}
    </div>
  );
}
