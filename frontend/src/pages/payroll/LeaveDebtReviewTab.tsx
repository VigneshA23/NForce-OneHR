import { useEffect, useState } from 'react';
import { PersonCellById } from '../../components/PersonCell';
import { useAuthStore } from '../../store/authStore';
import { useToast } from '../../context/ToastContext';
import { payrollApi, type PayrollRunReviewItemResponse } from '../../api/payroll';
import {
  panelStyle, thStyle, tdStyle, StatusBadge, EmptyRow, Modal, FormRow, labelStyle,
  inputStyle, BtnPrimary, BtnGhost, SectionHead, FilterBar,
} from './payrollShared';

type Decision = 'MARK_LOP' | 'WAIVE';

const days = (n: number) => `${Math.round(Number(n) * 100) / 100} day${Number(n) === 1 ? '' : 's'}`;

function DecideModal({ item, onClose, onConfirm }: {
  item: PayrollRunReviewItemResponse;
  onClose: () => void;
  onConfirm: (decision: Decision, comment?: string) => Promise<void>;
}) {
  const [decision, setDecision] = useState<Decision>(item.decision === 'WAIVE' ? 'WAIVE' : 'MARK_LOP');
  const [comment, setComment] = useState(item.comment ?? '');
  const [submitting, setSubmitting] = useState(false);
  const valid = decision === 'MARK_LOP' || !!comment.trim();

  async function submit() {
    if (!valid) return;
    setSubmitting(true);
    try {
      await onConfirm(decision, comment.trim() || undefined);
      onClose();
    } finally {
      setSubmitting(false);
    }
  }

  return (
    <Modal
      title="Decide Leave Debt"
      subtitle={`${item.employeeName}: ${days(item.days)} of ${item.leaveTypeName ?? 'paid leave'} taken beyond credits that will never arrive.`}
      onClose={onClose}
    >
      <FormRow>
        <label style={labelStyle}>Decision</label>
        <select value={decision} onChange={e => setDecision(e.target.value as Decision)} style={inputStyle} aria-label="Leave debt decision">
          <option value="MARK_LOP">Mark LOP (deduct from this run's salary)</option>
          <option value="WAIVE">Waive (no deduction)</option>
        </select>
      </FormRow>
      <FormRow>
        <label style={labelStyle}>{decision === 'WAIVE' ? 'Reason *' : 'Comment'}</label>
        <textarea value={comment} onChange={e => setComment(e.target.value)} aria-label="Leave debt comment"
          style={{ ...inputStyle, minHeight: 70, resize: 'vertical' }} />
      </FormRow>
      <p style={{ fontSize: 12, color: 'var(--txt-dim)', margin: '0 0 12px' }}>
        Process the payroll again after deciding so the payslips include it. The leave balance gets the days back when the run is locked.
      </p>
      <div style={{ display: 'flex', gap: 10, justifyContent: 'flex-end' }}>
        <BtnGhost onClick={onClose}>Cancel</BtnGhost>
        <BtnPrimary onClick={submit} disabled={!valid || submitting}>{submitting ? 'Saving…' : 'Save Decision'}</BtnPrimary>
      </div>
    </Modal>
  );
}

/** V365: leave taken in advance whose credits will never arrive — HR marks it loss of pay or waives it. */
export function LeaveDebtReviewTab({ runId, canConfigure }: { runId: string; canConfigure: boolean }) {
  const token = useAuthStore(s => s.token)!;
  const { showToast } = useToast();
  const [items, setItems] = useState<PayrollRunReviewItemResponse[]>([]);
  const [deciding, setDeciding] = useState<PayrollRunReviewItemResponse | null>(null);
  const [search, setSearch] = useState('');

  function reload() {
    payrollApi.listLeaveDebtReview(runId, token).then(setItems).catch(() => showToast('error', 'Failed to load leave debts'));
  }

  useEffect(reload, [runId, token]);

  const filtered = items.filter(i => i.employeeName.toLowerCase().includes(search.trim().toLowerCase()));

  async function decide(decision: Decision, comment?: string) {
    if (!deciding) return;
    try {
      await payrollApi.decideLeaveDebt(runId, deciding.id, { decision, comment }, token);
      showToast('success', 'Decision saved. Process the payroll again to include it.');
      reload();
    } catch (e) {
      showToast('error', e instanceof Error ? e.message : 'Decision failed');
    }
  }

  return (
    <div>
      <SectionHead title="Leave Debts" />
      <FilterBar search={search} onSearchChange={setSearch} />
      <div style={panelStyle}>
        <table className="nf-pr-center nf-pr-table" style={{ width: '100%', borderCollapse: 'collapse' }}>
          <thead>
            <tr>
              {['Employee', 'Leave type', 'Days', 'Decision', 'Comment', canConfigure ? 'Action' : ''].map(h => <th key={h} style={thStyle}>{h}</th>)}
            </tr>
          </thead>
          <tbody>
            {filtered.map(item => (
              <tr key={item.id}>
                <td style={tdStyle}><PersonCellById userId={item.employeeId} name={item.employeeName} /></td>
                <td style={tdStyle}>{item.leaveTypeName ?? '–'}</td>
                <td style={tdStyle}>{days(item.days)}</td>
                <td style={tdStyle}><StatusBadge status={item.decision} /></td>
                <td style={tdStyle}>{item.comment ?? '–'}</td>
                {canConfigure && (
                  <td style={tdStyle}>
                    <BtnGhost onClick={() => setDeciding(item)}>{item.decision === 'PENDING' ? 'Decide' : 'Change'}</BtnGhost>
                  </td>
                )}
              </tr>
            ))}
            {filtered.length === 0 && (
              <EmptyRow cols={canConfigure ? 6 : 5} msg={items.length === 0 ? 'No leave debts for this run.' : 'No matches for your search.'} />
            )}
          </tbody>
        </table>
      </div>
      {deciding && <DecideModal item={deciding} onClose={() => setDeciding(null)} onConfirm={decide} />}
    </div>
  );
}
