import { useEffect, useState } from 'react';
import { useAuthStore } from '../../store/authStore';
import { useToast } from '../../context/ToastContext';
import { payrollApi, type LopSummaryRow } from '../../api/payroll';
import { panelStyle, thStyle, tdStyle, fmtDateTime, EmptyRow, SectionHead, FilterBar } from './payrollShared';

const days = (n: number | null | undefined) => (n == null ? '-' : String(Number(n)));

/** PRK-03 - LOP Summary: per employee, LOP from unpaid leave / penalties / no attendance, the final LOP days, and any override. */
export function LopSummaryTab({ runId }: { runId: string }) {
  const token = useAuthStore(s => s.token)!;
  const { showToast } = useToast();
  const [rows, setRows] = useState<LopSummaryRow[] | null>(null);
  const [search, setSearch] = useState('');

  useEffect(() => {
    const t = setTimeout(() => {
      payrollApi.listLopSummary(runId, search.trim() || undefined, token)
        .then(setRows).catch(() => { setRows([]); showToast('error', 'Failed to load the LOP summary'); });
    }, 250);
    return () => clearTimeout(t);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [runId, token, search]);

  return (
    <div>
      <SectionHead title="LOP Summary" />
      <FilterBar search={search} onSearchChange={setSearch} placeholder="Search name or employee number" />
      <div style={panelStyle}>
        <table className="nf-pr-center nf-pr-table" style={{ width: '100%', borderCollapse: 'collapse' }}>
          <thead>
            <tr>
              {['Employee', 'Unpaid Leave', 'Penalties', 'No Attendance', 'Final LOP Days', 'Override'].map(h => <th key={h} style={thStyle}>{h}</th>)}
            </tr>
          </thead>
          <tbody>
            {rows === null && <EmptyRow cols={6} msg="Loading…" />}
            {rows?.length === 0 && <EmptyRow cols={6} msg={search ? 'No matches for your search.' : 'No LOP figures for this run yet.'} />}
            {rows?.map(r => {
              const overridden = r.overrideLopDays != null;
              return (
                <tr key={r.employeeId}>
                  <td style={tdStyle}>{r.employeeName}{r.employeeCode && <div style={{ fontSize: 11.5, color: 'var(--txt-dim)' }}>{r.employeeCode}</div>}</td>
                  <td style={tdStyle}>{days(r.unpaidLeaveDays)}</td>
                  <td style={tdStyle}>{days(r.penaltyLopDays)}</td>
                  <td style={tdStyle}>{days(r.noAttendanceLopDays)}</td>
                  <td style={{ ...tdStyle, fontWeight: 700 }}>{days(r.finalLopDays)}</td>
                  <td style={tdStyle}>
                    {overridden ? (
                      <div style={{ fontSize: 12.5 }}>
                        <b>{days(r.overrideLopDays)}</b> <span style={{ color: 'var(--txt-dim)' }}>(computed {days(r.computedLopDays)})</span>
                        <div style={{ color: 'var(--txt-mut)' }}>By {r.overriddenByName ?? '-'}{r.overriddenAt ? ` · ${fmtDateTime(r.overriddenAt)}` : ''}</div>
                        {r.overrideReason && <div style={{ color: 'var(--txt-mut)' }}>Reason: {r.overrideReason}</div>}
                      </div>
                    ) : '-'}
                  </td>
                </tr>
              );
            })}
          </tbody>
        </table>
      </div>
    </div>
  );
}
