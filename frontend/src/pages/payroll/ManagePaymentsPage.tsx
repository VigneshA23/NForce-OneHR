import { useCallback, useEffect, useMemo, useState } from 'react';
import { useNavigate, useParams } from 'react-router-dom';
import { AlertTriangle, ArrowLeft, Download } from 'lucide-react';
import { useAuthStore } from '../../store/authStore';
import { hasPermission } from '../../lib/permissions';
import { useToast } from '../../context/ToastContext';
import { payrollApi, type BankTransferLeftOut, type OutcomePayments, type PaymentMode, type PaymentRow } from '../../api/payroll';
import { panelStyle, thStyle, tdStyle, inputStyle, fmtCurrency, fmtDateTime, EmptyRow, BtnPrimary, BtnGhost, SectionHead } from './payrollShared';
import './payroll.css';

const MODES: { key: PaymentMode; label: string }[] = [
  { key: 'BANK_TRANSFER', label: 'Bank transfer' }, { key: 'CHEQUE', label: 'Cheque' }, { key: 'CASH', label: 'Cash' },
];

/** PRK-07 - Manage payments: employees to be paid, grouped by payment mode; bank transfer file; Mark as paid. Payout holds are left out. */
export default function ManagePaymentsPage() {
  const { runId } = useParams<{ runId: string }>();
  const navigate = useNavigate();
  const token = useAuthStore(s => s.token)!;
  const permissions = useAuthStore(s => s.permissions);
  const canConfigure = hasPermission(permissions, 'payroll', 'CONFIGURE', 'ALL');
  const { showToast } = useToast();
  const [data, setData] = useState<OutcomePayments | null>(null);
  const [sel, setSel] = useState<Set<string>>(new Set());
  const [leftOut, setLeftOut] = useState<BankTransferLeftOut[]>([]);
  const [busy, setBusy] = useState(false);
  const [mode, setMode] = useState<PaymentMode>('CHEQUE');

  const load = useCallback(() => {
    if (!runId) return;
    payrollApi.outcomePayments(runId, token).then(d => { setData(d); setSel(new Set()); })
      .catch(e => { setData({ rows: [], onHold: 0 }); showToast('error', e instanceof Error ? e.message : 'Failed to load payments'); });
    payrollApi.bankTransferLeftOut(runId, token).then(setLeftOut).catch(() => setLeftOut([]));
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [runId, token]);
  useEffect(() => { load(); }, [load]);

  const groups = useMemo(() => MODES.map(m => ({ ...m, rows: (data?.rows ?? []).filter(r => r.mode === m.key) })), [data]);
  if (!runId) return null;
  const toggle = (id: string) => setSel(s => { const n = new Set(s); if (n.has(id)) n.delete(id); else n.add(id); return n; });
  const toggleGroup = (rows: PaymentRow[]) => setSel(s => {
    const n = new Set(s);
    const all = rows.length > 0 && rows.every(r => n.has(r.employeeId));
    rows.forEach(r => (all ? n.delete(r.employeeId) : n.add(r.employeeId)));
    return n;
  });

  async function act(fn: () => Promise<{ message: string }>) {
    setBusy(true);
    try { showToast('success', (await fn()).message); load(); } catch (e) { showToast('error', e instanceof Error ? e.message : 'Action failed'); } finally { setBusy(false); }
  }

  return (
    <div style={{ padding: '24px 28px' }}>
      <button onClick={() => navigate(`/payroll-runs/${runId}`)} style={{ display: 'flex', alignItems: 'center', gap: 6, background: 'none', border: 'none', color: 'var(--txt-mut)', fontSize: 13, cursor: 'pointer', padding: 0, marginBottom: 14 }}>
        <ArrowLeft size={15} /> Back to the run
      </button>
      <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', gap: 12, flexWrap: 'wrap', marginBottom: 6 }}>
        <h1 style={{ margin: 0, fontSize: 22, fontWeight: 800, color: 'var(--txt)' }}>Manage payments</h1>
        <BtnGhost onClick={() => payrollApi.downloadBankTransfer(runId, token).catch(e => showToast('error', e instanceof Error ? e.message : 'Download failed'))}>
          <Download size={14} style={{ marginRight: 6, verticalAlign: 'text-bottom' }} />Download bank transfer file
        </BtnGhost>
      </div>
      {data && data.onHold > 0 && <div style={{ fontSize: 13, color: 'var(--txt-mut)', marginBottom: 12 }}>{data.onHold} employee{data.onHold === 1 ? ' is' : 's are'} on a payout hold and not listed until the hold is released.</div>}
      {leftOut.length > 0 && (
        <div className="nf-pr-infobanner is-warn" role="note">
          <AlertTriangle size={16} />
          <details>
            <summary style={{ cursor: 'pointer' }}>{leftOut.length} employee{leftOut.length === 1 ? ' is' : 's are'} not in the bank transfer file</summary>
            <ul style={{ margin: '6px 0 0', paddingLeft: 18 }}>
              {leftOut.map(l => <li key={l.employeeId}>{l.employeeName}{l.employeeCode ? ` (${l.employeeCode})` : ''}, {fmtCurrency(l.netPay)}: {l.reason}</li>)}
            </ul>
          </details>
        </div>
      )}
      {canConfigure && (
        <div style={{ display: 'flex', gap: 10, alignItems: 'center', flexWrap: 'wrap', margin: '12px 0' }}>
          <span style={{ fontSize: 13, color: 'var(--txt-mut)' }}>{sel.size} selected</span>
          <BtnPrimary disabled={busy || sel.size === 0} onClick={() => act(() => payrollApi.outcomeAction(runId, 'payments/mark-paid', [...sel], token))}>Mark as paid</BtnPrimary>
          <select aria-label="Payment mode" value={mode} onChange={e => setMode(e.target.value as PaymentMode)} style={{ ...inputStyle, width: 'auto' }}>
            {MODES.map(m => <option key={m.key} value={m.key}>{m.label}</option>)}
          </select>
          <BtnGhost disabled={busy || sel.size === 0} onClick={() => act(() => payrollApi.setOutcomePaymentMode(runId, [...sel], mode, token))}>Change payment mode</BtnGhost>
        </div>
      )}
      {data === null && <div style={{ color: 'var(--txt-mut)' }}>Loading…</div>}
      {data && groups.map(g => (
        <div key={g.key} style={{ marginBottom: 18 }}>
          <SectionHead title={`${g.label} (${g.rows.length})`} />
          <div style={{ ...panelStyle, overflowX: 'auto' }}>
            <table className="nf-pr-table" style={{ width: '100%', borderCollapse: 'collapse' }}>
              <thead><tr>
                <th style={thStyle}><input type="checkbox" aria-label={`Select all ${g.label}`} checked={g.rows.length > 0 && g.rows.every(r => sel.has(r.employeeId))} onChange={() => toggleGroup(g.rows)} /></th>
                {['Employee No.', 'Name', 'Net Pay', 'Bank', 'Account', 'Paid'].map(h => <th key={h} style={thStyle}>{h}</th>)}
              </tr></thead>
              <tbody>
                {g.rows.length === 0 && <EmptyRow cols={7} msg="Nobody to pay this way." />}
                {g.rows.map(r => (
                  <tr key={r.employeeId}>
                    <td style={tdStyle}><input type="checkbox" aria-label={`Select ${r.employeeName}`} checked={sel.has(r.employeeId)} onChange={() => toggle(r.employeeId)} /></td>
                    <td style={tdStyle}>{r.employeeCode ?? '\u2014'}</td>
                    <td style={tdStyle}>{r.employeeName}</td>
                    <td style={tdStyle}>{fmtCurrency(r.netPay)}</td>
                    <td style={tdStyle}>{r.bankName ?? '\u2014'}</td>
                    <td style={tdStyle}>{r.accountLast4 ? `\u2022\u2022\u2022\u2022 ${r.accountLast4}` : '\u2014'}</td>
                    <td style={tdStyle}>
                      {r.paid ? `Paid ${fmtDateTime(r.paidAt)}` : 'Not paid'}
                      {r.paid && r.paidAmount != null && r.paidAmount !== r.netPay && (
                        <div style={{ fontSize: 12, color: 'var(--warn)' }}>{fmtCurrency(r.paidAmount)} was paid; the payslip was recalculated since</div>
                      )}
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        </div>
      ))}
    </div>
  );
}
