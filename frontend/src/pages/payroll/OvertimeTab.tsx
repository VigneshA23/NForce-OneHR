import { Fragment, useEffect, useState } from 'react';
import { ChevronDown, ChevronRight, AlertTriangle } from 'lucide-react';
import { useAuthStore } from '../../store/authStore';
import { useToast } from '../../context/ToastContext';
import { overtimeManagementApi, type OtPayrollSummary } from '../../api/overtimeManagement';
import { panelStyle, thStyle, tdStyle, fmtCurrency, fmtDate, EmptyRow, SectionHead, StatTile } from './payrollShared';
import { IndianRupee } from 'lucide-react';

/** Overtime for the run, from the overtime payroll summary: approved OT per employee against what is on the payslip. */
export function OvertimeTab({ runId }: { runId: string }) {
  const token = useAuthStore(s => s.token)!;
  const { showToast } = useToast();
  const [summary, setSummary] = useState<OtPayrollSummary | null>(null);
  const [open, setOpen] = useState<Set<string>>(new Set());

  useEffect(() => {
    overtimeManagementApi.payrollSummary(token, runId).then(setSummary)
      .catch(() => showToast('error', 'Failed to load the overtime summary'));
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [runId, token]);

  const toggle = (id: string) => setOpen(prev => { const n = new Set(prev); if (n.has(id)) n.delete(id); else n.add(id); return n; });
  const employees = summary?.employees ?? [];

  return (
    <div>
      <SectionHead title="Overtime" />
      {summary && (
        <div className="nf-pr-tiles" style={{ marginBottom: 16 }}>
          <StatTile tone="var(--brand)" icon={<IndianRupee size={20} />} label="Approved in cycle" value={fmtCurrency(summary.totalApprovedInCycle)} hint="Approved overtime for this cycle" />
          <StatTile tone="var(--ok)" icon={<IndianRupee size={20} />} label="On payslips" value={fmtCurrency(summary.totalTransferred)} hint="Transferred to this run's payslips" />
        </div>
      )}
      <div style={panelStyle}>
        <table className="nf-pr-center nf-pr-table" style={{ width: '100%', borderCollapse: 'collapse' }}>
          <thead><tr>{['', 'Employee', 'Approved OT', 'On payslip', 'Check'].map(h => <th key={h} style={thStyle}>{h}</th>)}</tr></thead>
          <tbody>
            {employees.map(e => (
              <Fragment key={e.employeeUserId}>
                <tr onClick={() => toggle(e.employeeUserId)} style={{ cursor: 'pointer' }}>
                  <td style={tdStyle}>{open.has(e.employeeUserId) ? <ChevronDown size={14} /> : <ChevronRight size={14} />}</td>
                  <td style={tdStyle}>{e.employeeName}{e.employeeCode ? ` (${e.employeeCode})` : ''}</td>
                  <td style={tdStyle}>{fmtCurrency(e.approvedAmount)}</td>
                  <td style={tdStyle}>{fmtCurrency(e.payslipAmount)}</td>
                  <td style={tdStyle}>{e.discrepancy
                    ? <span style={{ color: 'var(--warn)', display: 'inline-flex', alignItems: 'center', gap: 4 }}><AlertTriangle size={13} />Differs</span>
                    : <span style={{ color: 'var(--ok)' }}>Matches</span>}</td>
                </tr>
                {open.has(e.employeeUserId) && e.rows.map((r, i) => (
                  <tr key={`${e.employeeUserId}-${i}`}>
                    <td style={tdStyle} />
                    <td style={{ ...tdStyle, color: 'var(--txt-mut)' }}>{fmtDate(r.workDate)}</td>
                    <td style={{ ...tdStyle, color: 'var(--txt-mut)' }}>{r.hours} h × {fmtCurrency(r.hourlyRate)} × {r.multiplier}</td>
                    <td style={{ ...tdStyle, color: 'var(--txt-mut)' }}>{fmtCurrency(r.amount)}</td>
                    <td style={tdStyle} />
                  </tr>
                ))}
              </Fragment>
            ))}
            {employees.length === 0 && <EmptyRow cols={5} msg={summary ? 'No overtime for this cycle.' : 'Loading…'} />}
          </tbody>
        </table>
      </div>
    </div>
  );
}
