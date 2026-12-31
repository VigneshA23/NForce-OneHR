import { useCallback, useEffect, useMemo, useState } from 'react';
import { Check, X } from 'lucide-react';
import { useAuthStore } from '../../store/authStore';
import { useToast } from '../../context/ToastContext';
import { payrollApi, type LeaveAppliedRow } from '../../api/payroll';
import {
  panelStyle, thStyle, tdStyle, fmtDate, StatusBadge, EmptyRow, Modal, FormRow, labelStyle,
  inputStyle, BtnPrimary, BtnGhost, SectionHead, FilterBar,
} from './payrollShared';

const STATUS_OPTIONS = ['PENDING', 'PARTIALLY_APPROVED', 'APPROVED', 'REJECTED'];

/** "12 Oct 2026", or "12 Oct 2026 – 14 Oct 2026" for a range; half days say so underneath. */
export function leaveDateLabel(r: Pick<LeaveAppliedRow, 'startDate' | 'endDate' | 'halfDay' | 'totalDays'>): { range: string; note: string | null } {
  const range = r.startDate === r.endDate ? fmtDate(r.startDate) : `${fmtDate(r.startDate)} – ${fmtDate(r.endDate)}`;
  return { range, note: r.halfDay || Number(r.totalDays) === 0.5 ? '0.5 days' : null };
}

function RejectReasonModal({ count, onClose, onConfirm }: { count: number; onClose: () => void; onConfirm: (reason: string) => Promise<void> }) {
  const [reason, setReason] = useState('');
  const [submitting, setSubmitting] = useState(false);
  async function submit() {
    if (!reason.trim()) return;
    setSubmitting(true);
    try { await onConfirm(reason.trim()); onClose(); } finally { setSubmitting(false); }
  }
  return (
    <Modal title="Reject Leave" subtitle={`${count} item(s). Rejected leave is removed from the employee's leave record and the reason is sent to them. Rejecting a penalty cancels the penalty.`} onClose={onClose}>
      <FormRow>
        <label style={labelStyle}>Reason</label>
        <textarea value={reason} onChange={e => setReason(e.target.value)} style={{ ...inputStyle, minHeight: 70, resize: 'vertical' }} />
      </FormRow>
      <div style={{ display: 'flex', gap: 10, justifyContent: 'flex-end' }}>
        <BtnGhost onClick={onClose}>Cancel</BtnGhost>
        <BtnPrimary onClick={submit} disabled={!reason.trim() || submitting}>{submitting ? 'Rejecting…' : 'Reject'}</BtnPrimary>
      </div>
    </Modal>
  );
}

const iconBtn = (tone: string): React.CSSProperties => ({
  display: 'inline-flex', alignItems: 'center', justifyContent: 'center', width: 28, height: 28, borderRadius: 8, cursor: 'pointer',
  border: `1px solid color-mix(in srgb, ${tone} 40%, var(--line))`, background: `color-mix(in srgb, ${tone} 12%, transparent)`, color: tone,
});

/** PRK-03 - Leave Applied: every leave in the cycle (paid/unpaid, any status), decided here exactly as in the Leave module. */
export function LeaveAppliedReviewTab({ runId, canConfigure }: { runId: string; canConfigure: boolean }) {
  const token = useAuthStore(s => s.token)!;
  const { showToast } = useToast();
  const [rows, setRows] = useState<LeaveAppliedRow[] | null>(null);
  const [leaveType, setLeaveType] = useState('');
  const [status, setStatus] = useState('');
  const [search, setSearch] = useState('');
  const [typeOptions, setTypeOptions] = useState<string[]>([]);
  const [selected, setSelected] = useState<Set<string>>(new Set());
  const [rejecting, setRejecting] = useState<LeaveAppliedRow[] | null>(null);
  const [busy, setBusy] = useState(false);

  const load = useCallback(() => {
    payrollApi.listLeaveApplied(runId, { leaveType, status, q: search.trim() }, token)
      .then(r => {
        setRows(r);
        setTypeOptions(prev => Array.from(new Set([...prev, ...r.map(x => x.leaveType)])).sort());
        // Drop selections that are no longer visible or no longer pending.
        setSelected(prev => new Set([...prev].filter(id => r.some(x => x.id === id && x.actionable))));
      })
      .catch(() => { setRows([]); showToast('error', 'Failed to load leave for this cycle'); });
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [runId, token, leaveType, status, search]);

  useEffect(() => {
    const t = setTimeout(load, 250);
    return () => clearTimeout(t);
  }, [load]);

  const actionable = useMemo(() => (rows ?? []).filter(r => r.actionable), [rows]);
  const allSelected = actionable.length > 0 && actionable.every(r => selected.has(r.id));
  const toggleAll = () => setSelected(allSelected ? new Set() : new Set(actionable.map(r => r.id)));
  const toggleOne = (id: string) => setSelected(prev => {
    const next = new Set(prev);
    if (next.has(id)) next.delete(id); else next.add(id);
    return next;
  });

  async function decide(targets: LeaveAppliedRow[], decision: 'APPROVED' | 'REJECTED', reason?: string) {
    setBusy(true);
    try {
      const result = await payrollApi.decideLeaveApplied(runId, {
        leaveRequestIds: targets.filter(t => t.kind === 'LEAVE').map(t => t.id),
        penaltyItemIds: targets.filter(t => t.kind === 'PENALTY').map(t => t.id),
        decision, reason,
      }, token);
      if (result.failed.length > 0) {
        showToast('error', `${result.succeeded.length} ${decision.toLowerCase()}, ${result.failed.length} failed: ${result.failed[0].reason}`);
      } else {
        showToast('success', `${result.succeeded.length} item(s) ${decision.toLowerCase()}`);
      }
      setSelected(new Set());
      load();
    } catch (e) {
      showToast('error', e instanceof Error ? e.message : 'Decision failed');
    } finally {
      setBusy(false);
    }
  }

  const selectedRows = actionable.filter(r => selected.has(r.id));
  const showCheck = canConfigure && actionable.length > 0;
  const cols = 7 + (showCheck ? 1 : 0);

  return (
    <div>
      <SectionHead
        title="Leave Applied"
        action={canConfigure && selectedRows.length > 0 && (
          <div style={{ display: 'flex', gap: 10 }}>
            <BtnGhost disabled={busy} onClick={() => setRejecting(selectedRows)}>Reject Selected ({selectedRows.length})</BtnGhost>
            <BtnPrimary disabled={busy} onClick={() => decide(selectedRows, 'APPROVED')}>Approve Selected ({selectedRows.length})</BtnPrimary>
          </div>
        )}
      />
      <FilterBar search={search} onSearchChange={setSearch} placeholder="Search name or employee number">
        <select aria-label="Leave Type" value={leaveType} onChange={e => setLeaveType(e.target.value)} style={{ ...inputStyle, width: 190 }}>
          <option value="">All leave types</option>
          {typeOptions.map(t => <option key={t} value={t}>{t}</option>)}
        </select>
        <select aria-label="Status" value={status} onChange={e => setStatus(e.target.value)} style={{ ...inputStyle, width: 190 }}>
          <option value="">All statuses</option>
          {STATUS_OPTIONS.map(s => <option key={s} value={s}>{s.replace(/_/g, ' ')}</option>)}
        </select>
      </FilterBar>
      <div style={panelStyle}>
        <table className="nf-pr-center nf-pr-table" style={{ width: '100%', borderCollapse: 'collapse' }}>
          <thead>
            <tr>
              {showCheck && <th style={thStyle}><input type="checkbox" aria-label="Select all pending" checked={allSelected} onChange={toggleAll} /></th>}
              {['Employee', 'Date', 'Total Days', 'Leave Type', 'Status', 'Approver', 'Actions'].map(h => <th key={h} style={thStyle}>{h}</th>)}
            </tr>
          </thead>
          <tbody>
            {rows === null && <EmptyRow cols={cols} msg="Loading…" />}
            {rows?.length === 0 && <EmptyRow cols={cols} msg={leaveType || status || search ? 'No leave matches the filters.' : 'No leave in this cycle.'} />}
            {rows?.map(r => {
              const d = leaveDateLabel(r);
              return (
                <tr key={`${r.kind}-${r.id}`}>
                  {showCheck && <td style={tdStyle}>{r.actionable && <input type="checkbox" aria-label={`Select ${r.employeeName}`} checked={selected.has(r.id)} onChange={() => toggleOne(r.id)} />}</td>}
                  <td style={tdStyle}>{r.employeeName}{r.employeeCode && <div style={{ fontSize: 11.5, color: 'var(--txt-dim)' }}>{r.employeeCode}</div>}</td>
                  <td style={tdStyle}>{d.range}{d.note && <div style={{ fontSize: 11.5, color: 'var(--txt-dim)' }}>{d.note}</div>}</td>
                  <td style={tdStyle}>{Number(r.totalDays)}</td>
                  <td style={tdStyle}>{r.leaveType}{r.classification && <div style={{ fontSize: 11.5, color: 'var(--txt-dim)' }}>{r.classification === 'PAID' ? 'Paid' : 'Unpaid'}</div>}</td>
                  <td style={tdStyle} title={r.decisionReason ?? undefined}><StatusBadge status={r.status} /></td>
                  <td style={tdStyle}>{r.approver}</td>
                  <td style={tdStyle}>
                    {canConfigure && r.actionable && (
                      <span style={{ display: 'inline-flex', gap: 6 }}>
                        <button type="button" disabled={busy} title="Approve" aria-label={`Approve ${r.employeeName}`} style={iconBtn('var(--ok)')} onClick={() => decide([r], 'APPROVED')}><Check size={15} /></button>
                        <button type="button" disabled={busy} title="Reject" aria-label={`Reject ${r.employeeName}`} style={iconBtn('var(--risk)')} onClick={() => setRejecting([r])}><X size={15} /></button>
                      </span>
                    )}
                  </td>
                </tr>
              );
            })}
          </tbody>
        </table>
      </div>
      {rejecting && (
        <RejectReasonModal count={rejecting.length} onClose={() => setRejecting(null)} onConfirm={reason => decide(rejecting, 'REJECTED', reason)} />
      )}
    </div>
  );
}
