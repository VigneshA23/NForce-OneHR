import { useEffect, useMemo, useState } from 'react';
import { TrendingUp, Users, Gauge, CalendarRange } from 'lucide-react';
import { Bar, CartesianGrid, ComposedChart, Legend, Line, ResponsiveContainer, Tooltip, XAxis, YAxis } from 'recharts';
import { utilizationApi, type UtilizationGranularity, type UtilizationReportPoint } from '../../api/projectAllocations';
import { ChipGroup } from '../../components/TabBar';
import DashTile from '../../components/DashTile';
import { useToast } from '../../context/ToastContext';
import { autoSizeColumns } from '../../lib/xlsxColumns';

const panel: React.CSSProperties = { background: 'var(--panel)', border: '1px solid var(--line)', borderRadius: 18, overflow: 'hidden', boxShadow: '0 4px 14px rgba(16, 24, 40, .05)' };
const head: React.CSSProperties = { padding: '14px 20px', borderBottom: '1px solid var(--line)', background: 'linear-gradient(135deg, color-mix(in srgb, var(--brand) 9%, var(--panel)), var(--panel))', display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 10, flexWrap: 'wrap' };
const title: React.CSSProperties = { fontFamily: '"Space Grotesk", Inter, sans-serif', fontWeight: 700, fontSize: 15, letterSpacing: '-.01em', color: 'var(--txt)' };
const field: React.CSSProperties = { background: 'var(--raised)', color: 'var(--txt)', border: '1px solid var(--line2)', borderRadius: 7, padding: '6px 9px', fontSize: 12.5, outline: 'none' };
const label: React.CSSProperties = { fontSize: 11.5, fontWeight: 600, color: 'var(--txt-mut)' };
const th: React.CSSProperties = { padding: '9px 12px', textAlign: 'left', fontSize: 10.5, fontWeight: 700, letterSpacing: '.06em', textTransform: 'uppercase', color: 'var(--txt-dim)', background: 'transparent', borderBottom: '1px solid var(--line)', whiteSpace: 'nowrap' };
const td: React.CSSProperties = { padding: '11px 12px', fontSize: 12.5, color: 'var(--txt-mut)', borderBottom: '1px solid var(--line)', verticalAlign: 'middle' };

const isoToday = () => new Date().toISOString().slice(0, 10);
/** First of the month N months before today, so the default range (6 months) always includes the current, in-progress month. */
const isoMonthsAgo = (n: number) => {
  const d = new Date();
  d.setMonth(d.getMonth() - n, 1);
  return d.toISOString().slice(0, 10);
};

function downloadWorkbook(points: UtilizationReportPoint[], granularity: UtilizationGranularity, from: string, to: string, filename: string) {
  // Loaded on demand: SheetJS is large and only needed when someone exports.
  return import('xlsx').then((XLSX) => {
    const rows = points.map((p) => ({
      Period: p.periodLabel, 'Period start': p.periodStart, 'Period end': p.periodEnd,
      'Total allocation %': p.totalAllocationPercent, 'Employees counted': p.employeeCount,
      'Average utilization %': p.averageUtilizationPercent,
    }));
    const sheets: { name: string; rows: Record<string, unknown>[] }[] = [
      { name: 'Summary', rows: [
        { Measure: 'From', Value: from }, { Measure: 'To', Value: to },
        { Measure: 'Granularity', Value: granularity === 'MONTH' ? 'Monthly' : 'Weekly' },
        { Measure: 'Periods', Value: points.length },
      ] },
      { name: 'Utilization', rows },
    ];
    const wb = XLSX.utils.book_new();
    for (const sheet of sheets) {
      const ws = XLSX.utils.json_to_sheet(sheet.rows);
      if (sheet.rows.length > 0) autoSizeColumns(ws, sheet.rows, Object.keys(sheet.rows[0]));
      XLSX.utils.book_append_sheet(wb, ws, sheet.name);
    }
    XLSX.writeFile(wb, filename);
  });
}

/**
 * HR-only: organization-wide utilization over time (sum of committed allocation % across every
 * non-bench employee, bucketed by week or month) — tracks overall deployment health rather than
 * any one manager's team. Mirrors PenaltyAnalyticsTab's layout/export conventions.
 */
export default function UtilizationReportTab({ token }: { token: string }) {
  const { showToast } = useToast();
  const [granularity, setGranularity] = useState<UtilizationGranularity>('MONTH');
  const [from, setFrom] = useState(() => isoMonthsAgo(5));
  const [to, setTo] = useState(isoToday);
  const [points, setPoints] = useState<UtilizationReportPoint[] | null>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const [exporting, setExporting] = useState(false);

  useEffect(() => {
    if (!from || !to || from > to) { setError('Choose a valid date range.'); setLoading(false); return; }
    let cancelled = false;
    setLoading(true); setError(null);
    utilizationApi.report(token, { startDate: from, endDate: to, granularity })
      .then((p) => { if (!cancelled) setPoints(p); })
      .catch((e: Error) => { if (!cancelled) { setPoints(null); setError(e.message || 'Could not load the utilization report.'); } })
      .finally(() => { if (!cancelled) setLoading(false); });
    return () => { cancelled = true; };
  }, [token, from, to, granularity]);

  const chartData = useMemo(() => (points ?? []).map((p) => ({
    period: p.periodLabel, 'Total allocation %': p.totalAllocationPercent, 'Avg utilization %': p.averageUtilizationPercent,
  })), [points]);

  const summary = useMemo(() => {
    if (!points || points.length === 0) return null;
    const latest = points[points.length - 1];
    const peak = points.reduce((a, b) => (b.averageUtilizationPercent > a.averageUtilizationPercent ? b : a));
    const meanUtilization = points.reduce((sum, p) => sum + p.averageUtilizationPercent, 0) / points.length;
    return { latest, peak, meanUtilization };
  }, [points]);

  async function exportExcel() {
    if (!points) return;
    setExporting(true);
    try { await downloadWorkbook(points, granularity, from, to, `Org_utilization_${from}_to_${to}.xlsx`); }
    catch (e) { showToast('error', e instanceof Error ? e.message : 'Export failed'); }
    finally { setExporting(false); }
  }

  const empty = !!points && points.length === 0;

  return (
    <div data-testid="utilization-report" style={{ display: 'flex', flexDirection: 'column', gap: 16 }}>
      <div style={panel}>
        <div style={head}>
          <span style={title}>Organization utilization</span>
          <button type="button" data-testid="export-excel" onClick={exportExcel} disabled={!points || points.length === 0 || exporting}
            style={{ ...field, cursor: !points || points.length === 0 || exporting ? 'not-allowed' : 'pointer', fontWeight: 600, background: 'var(--brand)', color: '#fff', border: 'none', opacity: !points || points.length === 0 || exporting ? 0.6 : 1 }}>
            {exporting ? 'Exporting...' : 'Export to Excel'}
          </button>
        </div>
        <div style={{ display: 'flex', gap: 14, flexWrap: 'wrap', alignItems: 'flex-end', padding: '12px 18px' }}>
          <div style={{ display: 'flex', flexDirection: 'column', gap: 4 }}>
            <span style={label}>From</span>
            <input aria-label="From date" type="date" value={from} max={to} onChange={(e) => setFrom(e.target.value)} style={field} />
          </div>
          <div style={{ display: 'flex', flexDirection: 'column', gap: 4 }}>
            <span style={label}>To</span>
            <input aria-label="To date" type="date" value={to} min={from} onChange={(e) => setTo(e.target.value)} style={field} />
          </div>
          <div style={{ display: 'flex', flexDirection: 'column', gap: 4 }}>
            <span style={label}>Granularity</span>
            <ChipGroup
              ariaLabel="Granularity"
              value={granularity}
              onChange={setGranularity}
              options={[{ key: 'WEEK', label: 'Weekly' }, { key: 'MONTH', label: 'Monthly' }]}
            />
          </div>
        </div>
      </div>

      {error && <div role="alert" style={{ background: 'color-mix(in srgb, var(--risk) 10%, var(--panel))', border: '1px solid color-mix(in srgb, var(--risk) 30%, var(--line))', borderRadius: 10, padding: '10px 14px', color: 'var(--risk)', fontSize: 13 }}>{error}</div>}
      {loading && !points && <div style={{ padding: 24, color: 'var(--txt-mut)', fontSize: 13 }}>Loading...</div>}

      {summary && (
        <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(170px, 1fr))', gap: 12, opacity: loading ? 0.6 : 1 }}>
          <DashTile icon={<Gauge size={18} />} label="Latest utilization" value={`${summary.latest.averageUtilizationPercent}%`} sub={summary.latest.periodLabel} accent="var(--brand)" />
          <DashTile icon={<TrendingUp size={18} />} label="Average utilization" value={`${Math.round(summary.meanUtilization * 10) / 10}%`} sub={`Across ${points?.length ?? 0} period${points?.length === 1 ? '' : 's'}`} accent="var(--info)" />
          <DashTile icon={<CalendarRange size={18} />} label="Peak utilization" value={`${summary.peak.averageUtilizationPercent}%`} sub={summary.peak.periodLabel} accent="var(--warn)" />
          <DashTile icon={<Users size={18} />} label="Latest headcount" value={String(summary.latest.employeeCount)} sub="Non-bench employees" accent="var(--ok)" />
        </div>
      )}

      {empty ? (
        <div style={{ ...panel, padding: '34px 20px', textAlign: 'center', color: 'var(--txt-mut)', fontSize: 13.5 }}>
          No periods in this date range.
        </div>
      ) : points && (
        <>
          <div style={panel}>
            <div style={head}><span style={title}>Utilization over time</span><span style={{ fontSize: 12, color: 'var(--txt-dim)' }}>Total committed capacity vs. average per non-bench employee</span></div>
            <div data-testid="utilization-chart" style={{ width: '100%', height: 280, padding: '14px 8px 6px' }}>
              <ResponsiveContainer width="100%" height="100%">
                <ComposedChart data={chartData} margin={{ top: 8, right: 16, bottom: 0, left: 0 }}>
                  <CartesianGrid strokeDasharray="3 3" stroke="var(--line)" vertical={false} />
                  <XAxis dataKey="period" tick={{ fontSize: 11, fill: 'var(--txt-dim)' }} tickLine={false} axisLine={{ stroke: 'var(--line)' }} />
                  <YAxis yAxisId="total" allowDecimals={false} tick={{ fontSize: 11, fill: 'var(--txt-dim)' }} tickLine={false} axisLine={false} width={40} />
                  <YAxis yAxisId="avg" orientation="right" tick={{ fontSize: 11, fill: 'var(--txt-dim)' }} tickLine={false} axisLine={false} width={40} />
                  <Tooltip contentStyle={{ background: 'var(--panel)', border: '1px solid var(--line)', borderRadius: 8, fontSize: 12 }} />
                  <Legend wrapperStyle={{ fontSize: 12 }} />
                  <Bar yAxisId="total" dataKey="Total allocation %" fill="var(--brand)" radius={[4, 4, 0, 0]} />
                  <Line yAxisId="avg" type="monotone" dataKey="Avg utilization %" stroke="var(--warn)" strokeWidth={2.5} dot={{ r: 3 }} />
                </ComposedChart>
              </ResponsiveContainer>
            </div>
          </div>

          <div style={panel}>
            <div style={head}><span style={title}>By period</span></div>
            <div style={{ overflowX: 'auto', padding: '4px 10px 10px' }}>
              <table style={{ width: '100%', borderCollapse: 'collapse' }}>
                <thead>
                  <tr>{['Period', 'Total allocation %', 'Employees counted', 'Average utilization %'].map((h) => <th key={h} style={th}>{h}</th>)}</tr>
                </thead>
                <tbody>
                  {points.map((p) => (
                    <tr key={p.periodStart}>
                      <td style={{ ...td, color: 'var(--txt)', fontWeight: 600 }}>{p.periodLabel}</td>
                      <td style={td}>{p.totalAllocationPercent}%</td>
                      <td style={td}>{p.employeeCount}</td>
                      <td style={{ ...td, color: 'var(--txt)', fontWeight: 700 }}>{p.averageUtilizationPercent}%</td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          </div>
        </>
      )}
    </div>
  );
}
