import { Fragment, useCallback, useEffect, useMemo, useState } from 'react';
import { useNavigate, useParams } from 'react-router-dom';
import { ArrowLeft, Columns3, Download, Eye } from 'lucide-react';
import { useAuthStore } from '../../store/authStore';
import { hasPermission } from '../../lib/permissions';
import { useToast } from '../../context/ToastContext';
import { payrollApi, type PayRegister, type PayRegisterCalculation, type RegisterFilter, type RegisterRow, type RegisterStatus } from '../../api/payroll';
import {
  panelStyle, thStyle, tdStyle, inputStyle, labelStyle, fmtCurrency, fmtDate, EmptyRow, BtnPrimary, BtnGhost, Modal, FilterBar,
} from './payrollShared';
import { OverrideLopModal, RollbackPayslipModal } from './PayslipsTab';
import './payroll.css';

const STATUS_META: Record<RegisterStatus, { label: string; color: string }> = {
  PROCESSED: { label: 'Processed', color: 'var(--ok)' },
  ON_HOLD: { label: 'On hold', color: 'var(--warn)' },
  NEEDS_ATTENTION: { label: 'Needs attention', color: 'var(--danger, #d64545)' },
};

type FixedKey = 'employeeCode' | 'name' | 'jobTitle' | 'doj' | 'dob' | 'department' | 'workerType' | 'businessUnit' | 'payable' | 'lop' | 'gross';
const FIXED: { key: FixedKey; label: string; render: (r: RegisterRow) => string; num?: boolean }[] = [
  { key: 'employeeCode', label: 'Employee No.', render: r => r.employeeCode ?? '\u2014' },
  { key: 'name', label: 'Name', render: r => r.employeeName },
  { key: 'jobTitle', label: 'Job Title', render: r => r.jobTitle ?? '\u2014' },
  { key: 'doj', label: 'Date of Joining', render: r => fmtDate(r.dateOfJoining) },
  { key: 'dob', label: 'Date of Birth', render: r => fmtDate(r.dateOfBirth) },
  { key: 'department', label: 'Department', render: r => r.department ?? '\u2014' },
  { key: 'workerType', label: 'Worker Type', render: r => (r.workerType ?? '\u2014').replace('_', ' ') },
  { key: 'businessUnit', label: 'Business Unit', render: r => r.businessUnit ?? '\u2014' },
  { key: 'payable', label: 'Payable Days', render: r => String(r.payableDays), num: true },
  { key: 'lop', label: 'LOP', render: r => String(r.lopDays), num: true },
  { key: 'gross', label: 'Gross', render: r => fmtCurrency(r.gross), num: true },
];

const money = (n: number | undefined) => (n === undefined ? '\u2014' : fmtCurrency(n));

/** PRK-06 - the Pay Register of a processed run: totals for the current filters, every component, View Calculation, column chooser, Excel. */
export default function PayRegisterPage() {
  const { runId } = useParams<{ runId: string }>();
  const navigate = useNavigate();
  const token = useAuthStore(s => s.token)!;
  const permissions = useAuthStore(s => s.permissions);
  const canConfigure = hasPermission(permissions, 'payroll', 'CONFIGURE', 'ALL');
  const { showToast } = useToast();

  const [data, setData] = useState<PayRegister | null>(null);
  const [draft, setDraft] = useState<RegisterFilter>({});
  const [applied, setApplied] = useState<RegisterFilter>({});
  const [search, setSearch] = useState('');
  const [hidden, setHidden] = useState<Set<string>>(new Set());
  const [chooser, setChooser] = useState(false);
  const [calcFor, setCalcFor] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);

  const load = useCallback((f: RegisterFilter) => {
    if (!runId) return;
    payrollApi.payRegisterView(runId, f, token).then(d => { setData(d); setError(null); })
      .catch(e => setError(e instanceof Error ? e.message : 'Failed to load the pay register'));
  }, [runId, token]);
  useEffect(() => { load(applied); }, [load, applied]);

  const rows = useMemo(() => {
    const q = search.trim().toLowerCase();
    return (data?.rows ?? []).filter(r => !q || r.employeeName.toLowerCase().includes(q) || (r.employeeCode ?? '').toLowerCase().includes(q));
  }, [data, search]);

  if (error) return <div style={{ padding: '24px 28px', color: 'var(--txt-mut)' }}>{error}</div>;
  if (!data || !runId) return <div style={{ padding: '24px 28px', color: 'var(--txt-mut)' }}>Loading…</div>;

  const t = data.totals;
  const o = data.options;
  const visible = (k: string) => !hidden.has(k);
  const toggle = (k: string) => setHidden(h => { const n = new Set(h); if (n.has(k)) n.delete(k); else n.add(k); return n; });
  const colCount = 3 + FIXED.filter(c => visible(c.key)).length + data.columns.filter(c => visible(`c:${c.name}`)).length + (visible('net') ? 1 : 0);
  const set = (k: keyof RegisterFilter, v: string) => setDraft(d => ({ ...d, [k]: v || undefined }));

  return (
    <div style={{ padding: '24px 28px' }}>
      <button onClick={() => navigate(`/payroll-runs/${runId}`)} style={{ display: 'flex', alignItems: 'center', gap: 6, background: 'none', border: 'none', color: 'var(--txt-mut)', fontSize: 13, cursor: 'pointer', padding: 0, marginBottom: 14 }}>
        <ArrowLeft size={15} /> Back to the run
      </button>
      <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 12, flexWrap: 'wrap', marginBottom: 14 }}>
        <h1 style={{ margin: 0, fontSize: 22, fontWeight: 800, color: 'var(--txt)' }}>Pay Register – {data.monthLabel}</h1>
        <div style={{ display: 'flex', gap: 10, position: 'relative' }}>
          <BtnGhost onClick={() => setChooser(c => !c)}><Columns3 size={14} style={{ marginRight: 6, verticalAlign: 'text-bottom' }} />Columns</BtnGhost>
          <BtnGhost onClick={() => payrollApi.downloadPayRegisterView(runId, applied, token).catch(e => showToast('error', e instanceof Error ? e.message : 'Download failed'))}>
            <Download size={14} style={{ marginRight: 6, verticalAlign: 'text-bottom' }} />Download Excel
          </BtnGhost>
          {chooser && (
            <div style={{ ...panelStyle, position: 'absolute', top: 42, right: 0, zIndex: 20, padding: 12, width: 260, maxHeight: 340, overflowY: 'auto' }}>
              {[...FIXED.map(c => ({ key: c.key as string, label: c.label })), ...data.columns.map(c => ({ key: `c:${c.name}`, label: c.name })), { key: 'net', label: 'Net Pay' }].map(c => (
                <label key={c.key} style={{ display: 'flex', gap: 8, padding: '4px 2px', fontSize: 13, color: 'var(--txt)' }}>
                  <input type="checkbox" checked={visible(c.key)} onChange={() => toggle(c.key)} />{c.label}
                </label>
              ))}
            </div>
          )}
        </div>
      </div>

      <FilterBar search={search} onSearchChange={setSearch} placeholder="Search name or employee number">
        <Select label="Worker Type" value={draft.workerType} onChange={v => set('workerType', v)} options={o.workerTypes.map(w => ({ id: w, name: w.replace('_', ' ') }))} />
        <Select label="Status" value={draft.status} onChange={v => set('status', v)} options={(Object.keys(STATUS_META) as RegisterStatus[]).map(s => ({ id: s, name: STATUS_META[s].label }))} />
        <Select label="Business Unit" value={draft.businessUnitId} onChange={v => set('businessUnitId', v)} options={o.businessUnits} />
        <Select label="Department" value={draft.departmentId} onChange={v => set('departmentId', v)} options={o.departments} />
        <Select label="Location" value={draft.locationId} onChange={v => set('locationId', v)} options={o.locations} />
        <BtnGhost onClick={() => { setDraft({}); setApplied({}); }}>Reset</BtnGhost>
        <BtnPrimary onClick={() => setApplied({ ...draft })}>Run</BtnPrimary>
      </FilterBar>

      <div className="nf-pr-tiles" style={{ margin: '14px 0' }} aria-label="Payroll cost">
        {([['Employee Deposit', t.employeeDeposit, '+'], ['Total Deductions', t.totalDeductions, '+'], ['Total Contributions', t.totalContributions, '='], ['Total Payroll Cost', t.totalPayrollCost, '']] as const).map(([label, v, op]) => (
          <div key={label} style={{ ...panelStyle, padding: '14px 18px', display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 10 }}>
            <div>
              <div style={labelStyle}>{label}</div>
              <div style={{ fontSize: 20, fontWeight: 800, color: 'var(--txt)' }}>{fmtCurrency(v)}</div>
            </div>
            <span style={{ fontSize: 22, color: 'var(--txt-mut)' }}>{op}</span>
          </div>
        ))}
      </div>
      <div style={{ fontSize: 12.5, color: 'var(--txt-mut)', marginBottom: 8 }}>{t.employees} employee{t.employees === 1 ? '' : 's'} · totals follow the filters</div>

      <div style={{ ...panelStyle, overflowX: 'auto' }}>
        <table className="nf-pr-table" style={{ width: 'max-content', minWidth: '100%', borderCollapse: 'collapse' }}>
          <thead>
            <tr>
              <th style={thStyle} aria-label="Status" />
              {FIXED.filter(c => visible(c.key)).map(c => <th key={c.key} style={thStyle}>{c.label}</th>)}
              {data.columns.filter(c => visible(`c:${c.name}`)).map(c => <th key={c.name} style={thStyle}>{c.name}</th>)}
              {visible('net') && <th style={thStyle}>Net Pay</th>}
              <th style={thStyle}>Calculation</th>
            </tr>
          </thead>
          <tbody>
            {rows.length === 0 && <EmptyRow cols={colCount} msg="No employees match." />}
            {rows.map(r => (
              <tr key={r.employeeId}>
                <td style={tdStyle}>
                  <span title={`${STATUS_META[r.status].label}${r.reasons.length ? ': ' + r.reasons.join(', ') : ''}`} aria-label={STATUS_META[r.status].label}
                    style={{ display: 'inline-block', width: 10, height: 10, borderRadius: '50%', background: STATUS_META[r.status].color }} />
                </td>
                {FIXED.filter(c => visible(c.key)).map(c => <td key={c.key} style={{ ...tdStyle, textAlign: c.num ? 'right' : undefined, whiteSpace: 'nowrap' }}>{c.render(r)}</td>)}
                {data.columns.filter(c => visible(`c:${c.name}`)).map(c => <td key={c.name} style={{ ...tdStyle, textAlign: 'right', whiteSpace: 'nowrap' }}>{money(r.amounts[c.name])}</td>)}
                {visible('net') && <td style={{ ...tdStyle, textAlign: 'right', fontWeight: 700, color: 'var(--txt)' }}>{fmtCurrency(r.netPay)}</td>}
                <td style={tdStyle}><BtnGhost onClick={() => setCalcFor(r.employeeId)}><Eye size={14} style={{ marginRight: 6, verticalAlign: 'text-bottom' }} />View</BtnGhost></td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>

      {calcFor && (
        <CalculationModal runId={runId} employeeId={calcFor} canConfigure={canConfigure} onClose={() => setCalcFor(null)} onChanged={() => load(applied)} />
      )}
    </div>
  );
}

function Select({ label, value, onChange, options }: { label: string; value?: string; onChange: (v: string) => void; options: { id: string; name: string }[] }) {
  return (
    <select aria-label={label} value={value ?? ''} onChange={e => onChange(e.target.value)} style={{ ...inputStyle, width: 'auto', minWidth: 140 }}>
      <option value="">{label}: All</option>
      {options.map(o => <option key={o.id} value={o.id}>{o.name}</option>)}
    </select>
  );
}

const CATEGORY_TITLE: Record<string, string> = { SALARY: 'Salary components', ARREARS: 'Arrears', AD_HOC: 'Ad-hoc items', STATUTORY: 'Statutory', OTHER: 'Other' };

/** View Calculation: one employee's workings, with LOP recalculate / override while the run is not locked. */
function CalculationModal({ runId, employeeId, canConfigure, onClose, onChanged }: {
  runId: string; employeeId: string; canConfigure: boolean; onClose: () => void; onChanged: () => void;
}) {
  const token = useAuthStore(s => s.token)!;
  const { showToast } = useToast();
  const [calc, setCalc] = useState<PayRegisterCalculation | null>(null);
  const [override, setOverride] = useState(false);
  const [rollback, setRollback] = useState(false);

  const load = useCallback(() => {
    payrollApi.payRegisterCalculation(runId, employeeId, token).then(setCalc).catch(e => showToast('error', e instanceof Error ? e.message : 'Failed to load the calculation'));
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [runId, employeeId, token]);
  useEffect(() => { load(); }, [load]);

  async function recompute() {
    if (!calc) return;
    try {
      await payrollApi.recomputeLop({ employeeId, payGroupId: calc.payGroupId, runId }, token);
      showToast('success', 'LOP recomputed. Use Recalculate payslip, or Process Payroll again, to bring it into the pay.');
    } catch (e) {
      showToast('error', e instanceof Error ? e.message : 'Recompute failed');
    }
  }

  const groups = useMemo(() => {
    const m = new Map<string, PayRegisterCalculation['lines']>();
    (calc?.lines ?? []).forEach(l => m.set(l.category, [...(m.get(l.category) ?? []), l]));
    return ['SALARY', 'ARREARS', 'AD_HOC', 'STATUTORY', 'OTHER'].filter(k => m.has(k)).map(k => [k, m.get(k)!] as const);
  }, [calc]);

  return (
    <Modal title="View Calculation" subtitle={calc ? `${calc.employeeName}${calc.employeeCode ? ' · ' + calc.employeeCode : ''}` : undefined} onClose={onClose} wide>
      {!calc ? <div style={{ color: 'var(--txt-mut)' }}>Loading…</div> : (
        <>
          <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(130px, 1fr))', gap: 12, marginBottom: 16 }}>
            {([['Cycle days', calc.cycleDays], ['Days employed', calc.employedDays], ['LOP days', calc.lopDays], ['Payable days', calc.payableDays],
              ['Proration factor', Number(calc.prorationFactor).toFixed(4)], ['Statutory base (Basic)', fmtCurrency(calc.statutoryBaseBasic)], ['Statutory base (Gross)', fmtCurrency(calc.statutoryBaseGross)]] as const).map(([l, v]) => (
              <div key={l}><div style={labelStyle}>{l}</div><div style={{ color: 'var(--txt)', fontWeight: 600 }}>{v}</div></div>
            ))}
          </div>
          <table style={{ width: '100%', borderCollapse: 'collapse', marginBottom: 14 }}>
            <thead><tr>{['Component', 'Structure amount', 'This month', ''].map(h => <th key={h} style={thStyle}>{h}</th>)}</tr></thead>
            <tbody>
              {groups.map(([cat, lines]) => (
                <Fragment key={cat}>
                  <tr><td colSpan={4} style={{ ...tdStyle, fontWeight: 800, color: 'var(--brand)', background: 'var(--raised)' }}>{CATEGORY_TITLE[cat]}</td></tr>
                  {lines.map(l => (
                    <tr key={`${cat}-${l.name}`}>
                      <td style={tdStyle}>{l.name}{l.group === 'DEDUCTION' ? ' (deduction)' : l.group === 'CONTRIBUTION' ? ' (employer)' : ''}</td>
                      <td style={{ ...tdStyle, textAlign: 'right' }}>{l.structureAmount == null ? '\u2014' : fmtCurrency(l.structureAmount)}</td>
                      <td style={{ ...tdStyle, textAlign: 'right', color: 'var(--txt)' }}>{fmtCurrency(l.amount)}{l.prorated ? ' (prorated)' : ''}</td>
                      <td style={tdStyle}>{l.overridden && <span style={{ fontSize: 11, fontWeight: 700, color: 'var(--warn)' }}>OVERRIDDEN</span>}</td>
                    </tr>
                  ))}
                </Fragment>
              ))}
            </tbody>
          </table>
          <div style={{ display: 'flex', gap: 24, justifyContent: 'flex-end', marginBottom: 16, color: 'var(--txt)' }}>
            <span>Gross <strong>{fmtCurrency(calc.gross)}</strong></span>
            <span>Deductions <strong>{fmtCurrency(calc.totalDeductions)}</strong></span>
            <span>Net pay <strong>{fmtCurrency(calc.netPay)}</strong></span>
          </div>
          {canConfigure && calc.editable ? (
            <div style={{ display: 'flex', gap: 10, flexWrap: 'wrap' }}>
              <BtnGhost onClick={recompute}>Recompute LOP</BtnGhost>
              <BtnGhost onClick={() => setOverride(true)}>Override LOP</BtnGhost>
              {calc.runStatus === 'PROCESSED' && <BtnGhost onClick={() => setRollback(true)}>Recalculate payslip</BtnGhost>}
            </div>
          ) : <div style={{ fontSize: 12.5, color: 'var(--txt-mut)' }}>{calc.editable ? '' : 'This run is locked, so LOP cannot be changed here.'}</div>}
          {override && <OverrideLopModal payGroupId={calc.payGroupId} employeeId={employeeId} cycleStart={calc.cycleStart} onClose={() => setOverride(false)} onDone={() => { load(); onChanged(); }} />}
          {rollback && (
            <RollbackPayslipModal onClose={() => setRollback(false)} onConfirm={async reason => {
              await payrollApi.rollbackEmployeePayslip(runId, employeeId, reason, token);
              showToast('success', 'Payslip recalculated');
              setRollback(false);
              load();
              onChanged();
            }} />
          )}
        </>
      )}
    </Modal>
  );
}
