import { useEffect, useMemo, useState } from 'react';
import { Link } from 'react-router-dom';
import { exitApi, type ExitAnalytics, type ExitReport, type ExitTile, type ReportFilter } from '../../api/exit';
import { useAuthStore } from '../../store/authStore';
import { useToast } from '../../context/ToastContext';
import { InterviewAnalytics } from './InterviewViews';
import { btn, btnGhost, card, EXIT_TYPE_LABEL, fmt, input, labelStyle, STATUS_LABEL, StatusBadge, td, th } from './shared';

const TILES: [ExitTile, string, keyof ExitReport['tiles']][] = [
  ['ACTIVE', 'Active exits', 'active'], ['PENDING_APPROVAL', 'Pending approval', 'pendingApproval'], ['SERVING_NOTICE', 'Serving notice', 'servingNotice'],
  ['CLEARANCE_PENDING', 'Clearance pending', 'clearancePending'], ['FNF_PENDING', 'F&F pending', 'fnfPending'], ['EXITED_THIS_MONTH', 'Exited this month', 'exitedThisMonth'],
];

function Bars({ title, data, color = '#5B8DEF' }: { title: string; data: { label: string; count: number }[]; color?: string }) {
  const max = Math.max(1, ...data.map((d) => d.count));
  return (
    <div style={{ ...card, flex: '1 1 260px', minWidth: 240 }}>
      <div style={labelStyle}>{title}</div>
      {data.length === 0 ? <div style={{ fontSize: 13, color: 'var(--txt-mut)' }}>No exits</div> : data.map((d) => (
        <div key={d.label} style={{ display: 'flex', alignItems: 'center', gap: 8, fontSize: 12, marginTop: 5 }}>
          <span style={{ width: 110, overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }} title={d.label}>{d.label}</span>
          <div style={{ flex: 1, height: 10, background: 'var(--line2)', borderRadius: 5, overflow: 'hidden' }}>
            <div style={{ width: `${(d.count / max) * 100}%`, height: '100%', background: color }} />
          </div>
          <span style={{ width: 24, textAlign: 'right' }}>{d.count}</span>
        </div>
      ))}
    </div>
  );
}

/** US-E16: tiles, filterable table with Excel export, attrition trend and anonymised exit-interview insights. */
export default function ExitDashboard() {
  const token = useAuthStore((s) => s.token)!;
  const { showToast } = useToast();
  const [filter, setFilter] = useState<ReportFilter>({});
  const [report, setReport] = useState<ExitReport | null>(null);
  const [options, setOptions] = useState<{ departments: string[]; locations: string[] }>({ departments: [], locations: [] });
  const [analytics, setAnalytics] = useState<ExitAnalytics | null>(null);
  const [year, setYear] = useState(new Date().getFullYear());

  // Department / location choices come from the unfiltered data once.
  useEffect(() => {
    exitApi.report(token, {}).then((r) => setOptions({
      departments: [...new Set(r.rows.map((x) => x.department).filter((x): x is string => !!x))].sort(),
      locations: [...new Set(r.rows.map((x) => x.location).filter((x): x is string => !!x))].sort(),
    })).catch(() => undefined);
  }, [token]);
  useEffect(() => {
    exitApi.report(token, filter).then(setReport).catch((e) => showToast('error', e instanceof Error ? e.message : 'Could not load the report'));
  }, [token, filter, showToast]);
  useEffect(() => { exitApi.analytics(token, year).then(setAnalytics).catch(() => setAnalytics(null)); }, [token, year]);

  const set = (patch: Partial<ReportFilter>) => setFilter((f) => ({ ...f, ...patch }));
  const maxAttr = useMemo(() => Math.max(0.01, ...(analytics?.byMonth.map((m) => m.attritionPercent) ?? [0])), [analytics]);

  return (
    <div style={{ display: 'grid', gap: 16 }}>
      <div style={{ display: 'flex', flexWrap: 'wrap', gap: 12 }}>
        {TILES.map(([tile, label, key]) => {
          const active = filter.tile === tile;
          return (
            <button key={tile} onClick={() => set({ tile: active ? undefined : tile })}
              style={{ ...card, flex: '1 1 150px', minWidth: 150, textAlign: 'left', cursor: 'pointer', borderColor: active ? 'var(--accent, #3b82f6)' : undefined, outline: active ? '1px solid var(--accent, #3b82f6)' : 'none' }}>
              <div style={labelStyle}>{label}</div>
              <div style={{ fontSize: 26, fontWeight: 700, color: 'var(--txt)' }}>{report ? report.tiles[key] : '—'}</div>
            </button>
          );
        })}
      </div>

      <div style={{ ...card, display: 'grid', gap: 12 }}>
        <div style={{ display: 'flex', flexWrap: 'wrap', gap: 10, alignItems: 'end' }}>
          <div><label style={labelStyle}>Department</label>
            <select style={{ ...input, width: 170 }} value={filter.department ?? ''} onChange={(e) => set({ department: e.target.value || undefined })}>
              <option value="">All</option>{options.departments.map((d) => <option key={d}>{d}</option>)}
            </select></div>
          <div><label style={labelStyle}>Location</label>
            <select style={{ ...input, width: 170 }} value={filter.location ?? ''} onChange={(e) => set({ location: e.target.value || undefined })}>
              <option value="">All</option>{options.locations.map((d) => <option key={d}>{d}</option>)}
            </select></div>
          <div><label style={labelStyle}>Exit type</label>
            <select style={{ ...input, width: 150 }} value={filter.exitType ?? ''} onChange={(e) => set({ exitType: e.target.value || undefined })}>
              <option value="">All</option>{Object.entries(EXIT_TYPE_LABEL).map(([k, v]) => <option key={k} value={k}>{v}</option>)}
            </select></div>
          <div><label style={labelStyle}>Status</label>
            <select style={{ ...input, width: 210 }} value={filter.status ?? ''} onChange={(e) => set({ status: e.target.value || undefined })}>
              <option value="">All</option>{Object.entries(STATUS_LABEL).map(([k, v]) => <option key={k} value={k}>{v}</option>)}
            </select></div>
          <div><label style={labelStyle}>LWD from</label><input type="date" style={{ ...input, width: 150 }} value={filter.from ?? ''} onChange={(e) => set({ from: e.target.value || undefined })} /></div>
          <div><label style={labelStyle}>LWD to</label><input type="date" style={{ ...input, width: 150 }} value={filter.to ?? ''} onChange={(e) => set({ to: e.target.value || undefined })} /></div>
          <button style={btnGhost} onClick={() => setFilter({})}>Clear</button>
          <button style={btn} onClick={() => exitApi.exportReport(token, filter).catch((e) => showToast('error', e instanceof Error ? e.message : 'Export failed'))}>Export to Excel</button>
        </div>
        {report ? (
          <div style={{ overflowX: 'auto' }}>
            <table style={{ width: '100%', borderCollapse: 'collapse' }}>
              <thead><tr><th style={th}>Employee</th><th style={th}>Department</th><th style={th}>Location</th><th style={th}>Type</th><th style={th}>Status</th>
                <th style={th}>Reason</th><th style={th}>LWD</th><th style={th}>Clearance</th><th style={th}>F&amp;F</th></tr></thead>
              <tbody>
                {report.rows.length === 0 && <tr><td style={td} colSpan={9}>No exits match these filters.</td></tr>}
                {report.rows.map((r) => (
                  <tr key={r.id}>
                    <td style={td}><Link to={`/exit/org/${r.id}`} style={{ color: 'var(--accent, #3b82f6)' }}>{r.employeeName}</Link> <span style={{ color: 'var(--txt-mut)' }}>{r.employeeCode}</span></td>
                    <td style={td}>{r.department ?? '—'}</td><td style={td}>{r.location ?? '—'}</td><td style={td}>{EXIT_TYPE_LABEL[r.exitType]}</td>
                    <td style={td}><StatusBadge status={r.status} /></td><td style={td}>{r.reason ?? '—'}</td><td style={td}>{fmt(r.lastWorkingDay)}</td>
                    <td style={td}>{r.clearanceTotal ? `${r.clearanceCleared}/${r.clearanceTotal}` : '—'}</td>
                    <td style={td}>{r.fnfStatus === 'FINALIZED' ? 'Finalized' : r.fnfStatus === 'DRAFT' ? 'Draft' : '—'}</td>
                  </tr>
                ))}
              </tbody>
            </table>
            <div style={{ fontSize: 12, color: 'var(--txt-mut)', marginTop: 6 }}>{report.rows.length} row{report.rows.length === 1 ? '' : 's'}</div>
          </div>
        ) : <div style={{ color: 'var(--txt-mut)' }}>Loading…</div>}
      </div>

      <div style={{ display: 'flex', alignItems: 'center', gap: 10 }}>
        <div style={labelStyle}>Attrition</div>
        <input type="number" style={{ ...input, width: 90 }} value={year} min={2000} max={2100} onChange={(e) => setYear(Number(e.target.value))} />
      </div>
      {analytics && (
        <>
          <div style={card}>
            <div style={labelStyle}>Monthly attrition % (exits ÷ average headcount × 100)</div>
            <div style={{ display: 'flex', alignItems: 'end', gap: 8, height: 150, marginTop: 8 }}>
              {analytics.byMonth.map((m) => (
                <div key={m.month} style={{ flex: 1, display: 'flex', flexDirection: 'column', alignItems: 'center', justifyContent: 'end', height: '100%' }}
                  title={`${m.month}: ${m.exits} exit(s), average headcount ${m.averageHeadcount}, attrition ${m.attritionPercent}%`}>
                  <span style={{ fontSize: 10, color: 'var(--txt-mut)' }}>{m.attritionPercent}%</span>
                  <div style={{ width: '70%', height: `${(m.attritionPercent / maxAttr) * 100}px`, minHeight: 2, background: '#5B8DEF', borderRadius: 3 }} />
                  <span style={{ fontSize: 11 }}>{m.month}</span>
                </div>
              ))}
            </div>
          </div>
          <div style={{ display: 'flex', gap: 12, flexWrap: 'wrap' }}>
            <Bars title="Exits by department" data={analytics.byDepartment} />
            <Bars title="Exits by reason" data={analytics.byReason} color="#E0A93B" />
            <Bars title="Exits by type" data={analytics.byType} color="#3FB27F" />
          </div>
        </>
      )}
      <div style={labelStyle}>Exit interview insights</div>
      <InterviewAnalytics />
    </div>
  );
}
