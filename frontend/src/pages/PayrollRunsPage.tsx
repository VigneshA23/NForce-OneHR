import { useEffect, useMemo, useState } from 'react';
import { useNavigate } from 'react-router-dom';
import { Wallet, Lock, CheckCircle2, Clock, CalendarClock, Loader2, ListChecks, IndianRupee, Hourglass, ChevronLeft, ChevronRight } from 'lucide-react';
import DashTile from '../components/DashTile';
import PageTitleBlock from '../components/PageTitleBlock';
import { usePaged } from '../components/usePaged';
import { TablePagination } from '../components/TablePagination';
import { useAuthStore } from '../store/authStore';
import { hasPermission } from '../lib/permissions';
import { useToast } from '../context/ToastContext';
import { initialPayGroupId, payGroupLabel } from '../lib/payGroups';
import { payrollApi, type PayGroupResponse, type PayrollRunResponse } from '../api/payroll';
import {
  panelStyle, thStyle, tdStyle, fmtCurrency, fmtDate, fmtCycle, StatusBadge, EmptyRow, SectionHead,
  labelStyle, inputStyle,
} from './payroll/payrollShared';
import './payroll/payroll.css';

type MonthTileStatus = 'COMPLETED' | 'CURRENT' | 'UPCOMING';

interface MonthTile {
  key: string;
  label: string;
  cycleStart: Date;
  cycleEnd: Date;
  /** e.g. "26 NOV – 25 DEC" */
  range: string;
  run: PayrollRunResponse | null;
  status: MonthTileStatus;
}

function toDateOnly(iso: string) {
  const [y, m, d] = iso.split('-').map(Number);
  return new Date(y, m - 1, d);
}

function sameDay(a: Date, b: Date) {
  return a.getFullYear() === b.getFullYear() && a.getMonth() === b.getMonth() && a.getDate() === b.getDate();
}

const shortDay = (d: Date) => `${d.getDate()} ${d.toLocaleDateString('en-IN', { month: 'short' }).toUpperCase().slice(0, 3)}`;

/** The financial year (Apr-Mar, identified by its starting calendar year) that holds the pay cycle "today" falls in. */
export function currentFyStart(payGroup: PayGroupResponse, today: Date): number {
  // A cycle that wraps the month boundary (e.g. 26th-25th) ends next calendar month once we're past cycleEndDay.
  const end = new Date(today.getFullYear(), today.getMonth(), 1);
  if (today.getDate() > payGroup.cycleEndDay) end.setMonth(end.getMonth() + 1);
  return end.getMonth() >= 3 ? end.getFullYear() : end.getFullYear() - 1;
}

/** PRK-01 cycle strip: the 12 pay cycles of financial year `fyStart`-`fyStart+1` (cycle ending in Apr ... Mar), matched
 * against any run already opened. One status per tile: Completed (run is LOCKED), Upcoming (cycle hasn't started) or
 * Current (everything else). Pure so the month-boundary math and classification are unit-testable; `today` is a parameter. */
export function buildMonthStrip(payGroup: PayGroupResponse, runs: PayrollRunResponse[], today: Date, fyStart: number = currentFyStart(payGroup, today)): MonthTile[] {
  const tiles: MonthTile[] = [];
  for (let i = 0; i < 12; i++) {
    const endMonth = new Date(fyStart, 3 + i, 1);
    const cycleEnd = new Date(endMonth.getFullYear(), endMonth.getMonth(), payGroup.cycleEndDay);
    const cycleStart = new Date(endMonth.getFullYear(), endMonth.getMonth() - 1, payGroup.cycleStartDay);
    const run = runs.find(r => sameDay(toDateOnly(r.cycleStart), cycleStart) && sameDay(toDateOnly(r.cycleEnd), cycleEnd)) ?? null;

    let status: MonthTileStatus;
    if (run?.status === 'LOCKED') status = 'COMPLETED';
    else if (!run && cycleStart > today) status = 'UPCOMING';
    else status = 'CURRENT';

    tiles.push({
      key: `${endMonth.getFullYear()}-${endMonth.getMonth()}`,
      label: endMonth.toLocaleDateString('en-IN', { month: 'short', year: 'numeric' }),
      range: `${shortDay(cycleStart)} – ${shortDay(cycleEnd)}`,
      cycleStart, cycleEnd, run, status,
    });
  }
  return tiles;
}

const TILE_TONE: Record<MonthTileStatus, string> = {
  COMPLETED: 'var(--ok)',
  CURRENT: 'var(--brand)',
  UPCOMING: 'var(--txt-dim)',
};

const TILE_ICON: Record<MonthTileStatus, typeof Lock> = {
  COMPLETED: CheckCircle2,
  CURRENT: Clock,
  UPCOMING: CalendarClock,
};

const TILE_LABEL: Record<MonthTileStatus, string> = {
  COMPLETED: 'Completed',
  CURRENT: 'Current',
  UPCOMING: 'Upcoming',
};

function MonthStrip({ payGroup, runs, canConfigure, openingKey, onOpenRun, onOpenMonth }: {
  payGroup: PayGroupResponse;
  runs: PayrollRunResponse[];
  canConfigure: boolean;
  openingKey: string | null;
  onOpenRun: (runId: string) => void;
  onOpenMonth: (tile: MonthTile) => void;
}) {
  const [fyStart, setFyStart] = useState(() => currentFyStart(payGroup, new Date()));
  const tiles = useMemo(() => buildMonthStrip(payGroup, runs, new Date(), fyStart), [payGroup, runs, fyStart]);

  function click(tile: MonthTile) {
    if (openingKey) return;
    if (tile.run) { onOpenRun(tile.run.id); return; }
    if (tile.status === 'UPCOMING' || !canConfigure) return;
    onOpenMonth(tile);
  }

  return (
    <div className="nf-pr-strip-wrap">
      <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'center', gap: 12, marginBottom: 10 }}>
        <button type="button" aria-label="Previous financial year" onClick={() => setFyStart(y => y - 1)} style={fyBtn}><ChevronLeft size={16} /></button>
        <strong style={{ color: 'var(--txt)', fontSize: 14 }}>FY {fyStart}-{String(fyStart + 1).slice(2)}</strong>
        <button type="button" aria-label="Next financial year" onClick={() => setFyStart(y => y + 1)} style={fyBtn}><ChevronRight size={16} /></button>
      </div>
      <div className="nf-pr-strip" style={{ flexWrap: 'wrap' }}>
        {tiles.map(tile => {
          const Icon = TILE_ICON[tile.status];
          const isOpening = openingKey === tile.key;
          const clickable = !openingKey && (!!tile.run || (tile.status !== 'UPCOMING' && canConfigure));
          return (
            <button
              key={tile.key}
              onClick={() => click(tile)}
              disabled={!clickable}
              className={`nf-pr-cycle${tile.status === 'CURRENT' ? ' is-current' : ''}${tile.status === 'UPCOMING' ? ' is-upcoming' : ''}`}
              style={{ ['--mk' as string]: TILE_TONE[tile.status] }}
              title={tile.run ? 'Open this run' : tile.status === 'UPCOMING' ? 'Not yet due' : 'Click to open this month (nothing is calculated until you process it)'}
            >
              <span className="nf-pr-cycle-month">{tile.label}</span>
              <span className="nf-pr-cycle-net is-empty" style={{ fontSize: 11 }}>{tile.range}</span>
              <span className="nf-pr-cycle-state">
                {isOpening ? <Loader2 size={14} className="nf-spin" /> : <Icon size={14} />}
                {isOpening ? 'Opening…' : TILE_LABEL[tile.status]}
              </span>
            </button>
          );
        })}
      </div>
    </div>
  );
}

const fyBtn = { background: 'none', border: '1px solid var(--line)', borderRadius: 6, padding: '4px 8px', cursor: 'pointer', color: 'var(--txt)', display: 'inline-flex' } as const;

export default function PayrollRunsPage() {
  const token = useAuthStore(s => s.token)!;
  const permissions = useAuthStore(s => s.permissions);
  const canConfigure = hasPermission(permissions, 'payroll', 'CONFIGURE', 'ALL');
  const navigate = useNavigate();
  const { showToast } = useToast();

  const [payGroups, setPayGroups] = useState<PayGroupResponse[]>([]);
  const [payGroupId, setPayGroupId] = useState('');
  const [runs, setRuns] = useState<PayrollRunResponse[]>([]);
  const [openingKey, setOpeningKey] = useState<string | null>(null);

  useEffect(() => {
    payrollApi.listPayGroups(token).then(groups => {
      setPayGroups(groups);
      setPayGroupId(initialPayGroupId(groups));
    }).catch(() => {});
  }, [token]);

  useEffect(() => {
    if (!payGroupId) return;
    payrollApi.listRuns(payGroupId, token).then(setRuns).catch(() => showToast('error', 'Failed to load payroll runs'));
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [payGroupId, token]);

  const { pageRows, pagerProps } = usePaged(runs, [payGroupId]);
  const selectedPayGroup = payGroups.find(pg => pg.id === payGroupId) ?? null;

  // PRK-01: clicking an unopened month only opens it (status OPEN, no payslips calculated); Process Payroll is a separate step.
  async function openMonth(tile: MonthTile) {
    if (!payGroupId) return;
    setOpeningKey(tile.key);
    try {
      const run = await payrollApi.openRun({ payGroupId, referenceDate: tile.cycleEnd.toISOString().slice(0, 10) }, token);
      setRuns(prev => [run, ...prev.filter(r => r.id !== run.id)]);
      showToast('success', 'Month opened');
      navigate(`/payroll-runs/${run.id}`);
    } catch (e) {
      showToast('error', e instanceof Error ? e.message : 'Failed to open the month');
    } finally {
      setOpeningKey(null);
    }
  }

  return (
    <div style={{ padding: '24px 28px' }}>
      <div className="nf-page-hdr nf-pr-hdr nf-pr-hdr--near">
        <PageTitleBlock icon={Wallet}>
          <h1 style={{ margin: 0, fontSize: 22, fontWeight: 800, letterSpacing: '-.01em', color: 'var(--txt)' }}>Payroll Runs</h1>
          <p style={{ margin: '2px 0 0', fontSize: 13, color: 'var(--txt-mut)' }}>Open, process and lock each pay cycle.</p>
        </PageTitleBlock>
        <div className="nf-pr-hero-select">
          <label style={labelStyle}>Pay Group</label>
          <select value={payGroupId} onChange={e => setPayGroupId(e.target.value)} style={inputStyle}>
            {payGroups.map(pg => <option key={pg.id} value={pg.id}>{payGroupLabel(pg)}</option>)}
          </select>
        </div>
      </div>

      <div className="nf-pr-tiles" style={{ marginBottom: 18 }}>
        <DashTile icon={<ListChecks size={20} />} label="Total Runs" value={String(runs.length)} sub="Pay cycles opened" accent="var(--brand)" />
        <DashTile icon={<Hourglass size={20} />} label="In Progress" value={String(runs.filter(r => r.status !== 'LOCKED').length)} sub="Open or processed" accent="var(--warn)" />
        <DashTile icon={<Lock size={20} />} label="Locked" value={String(runs.filter(r => r.status === 'LOCKED').length)} sub="Final" accent="var(--ok)" />
        <DashTile icon={<IndianRupee size={20} />} label="Latest Net Pay" value={runs.length ? fmtCurrency([...runs].sort((a, b) => b.cycleEnd.localeCompare(a.cycleEnd))[0].totalNet) : fmtCurrency(0)} sub={runs.length ? 'Most recent cycle' : undefined} accent="var(--info)" />
      </div>

      {selectedPayGroup && (
        <MonthStrip
          payGroup={selectedPayGroup}
          runs={runs}
          canConfigure={canConfigure}
          openingKey={openingKey}
          onOpenRun={runId => navigate(`/payroll-runs/${runId}`)}
          onOpenMonth={openMonth}
        />
      )}

      <SectionHead title="All Runs" />
      <div style={panelStyle}>
        <table className="nf-pr-table nf-pr-table-clickable nf-pr-center" style={{ width: '100%', borderCollapse: 'collapse' }}>
          <thead>
            <tr>
              {['Cycle', 'Status', 'Employees', 'Gross', 'Deductions', 'Net', 'Created'].map(h => <th key={h} style={thStyle}>{h}</th>)}
            </tr>
          </thead>
          <tbody>
            {pageRows.map(run => (
              <tr key={run.id} tabIndex={0} title="Open this run" onClick={() => navigate(`/payroll-runs/${run.id}`)} onKeyDown={e => { if (e.key === 'Enter') navigate(`/payroll-runs/${run.id}`); }}>
                <td style={{ ...tdStyle, color: 'var(--txt)', fontWeight: 600 }}>{fmtCycle(run.cycleStart, run.cycleEnd)}</td>
                <td style={tdStyle}><StatusBadge status={run.status} /></td>
                <td style={tdStyle}>{run.employeeCount}</td>
                <td style={tdStyle}>{fmtCurrency(run.totalGross)}</td>
                <td style={tdStyle}>{fmtCurrency(run.totalDeductions)}</td>
                <td style={{ ...tdStyle, color: 'var(--txt)', fontWeight: 700 }}>{fmtCurrency(run.totalNet)}</td>
                <td style={tdStyle}>{fmtDate(run.createdAt)}</td>
              </tr>
            ))}
            {pageRows.length === 0 && <EmptyRow cols={7} msg={payGroupId ? 'No payroll runs for this pay group yet.' : 'No pay groups configured yet.'} />}
          </tbody>
        </table>
        <TablePagination {...pagerProps} noun="runs" />
      </div>
    </div>
  );
}
