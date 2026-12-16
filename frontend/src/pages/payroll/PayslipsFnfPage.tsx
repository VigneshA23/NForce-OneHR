import { useCallback, useEffect, useMemo, useState } from 'react';
import { useNavigate, useParams } from 'react-router-dom';
import { ArrowLeft, Eye, EyeOff, Unlock } from 'lucide-react';
import { ActionDock } from '../../components/ActionDock';
import { useAuthStore } from '../../store/authStore';
import { hasPermission } from '../../lib/permissions';
import { useToast } from '../../context/ToastContext';
import {
  payrollApi, type BulkDownloadRow, type OutcomeFilter, type OutcomeFnfRow, type OutcomePayslipList, type OutcomePayslipRow,
} from '../../api/payroll';
import {
  panelStyle, thStyle, tdStyle, inputStyle, fmtCurrency, fmtDate, fmtDateTime, EmptyRow, BtnPrimary, BtnGhost, FilterBar,
} from './payrollShared';
import './payroll.css';

type Tab = 'payslips' | 'fnf' | 'history';
const TABS: { key: Tab; label: string }[] = [
  { key: 'payslips', label: 'Payslip List' }, { key: 'fnf', label: 'F&F Statements' }, { key: 'history', label: 'Bulk Download History' },
];

function useSelection(ids: string[]) {
  const [sel, setSel] = useState<Set<string>>(new Set());
  useEffect(() => { setSel(s => new Set([...s].filter(x => ids.includes(x)))); }, [ids.join(',')]); // eslint-disable-line react-hooks/exhaustive-deps
  const all = ids.length > 0 && ids.every(i => sel.has(i));
  return {
    sel, all, count: sel.size, list: [...sel],
    toggle: (id: string) => setSel(s => { const n = new Set(s); if (n.has(id)) n.delete(id); else n.add(id); return n; }),
    toggleAll: () => setSel(all ? new Set() : new Set(ids)),
    clear: () => setSel(new Set()),
  };
}

/** PRK-07 - Payslips and F&F Statements of a LOCKED run: Payslip List, F&F Statements, Bulk Download History. */
export default function PayslipsFnfPage() {
  const { runId } = useParams<{ runId: string }>();
  const navigate = useNavigate();
  const [tab, setTab] = useState<Tab>('payslips');
  if (!runId) return null;
  return (
    <div style={{ padding: '24px 28px' }}>
      <button onClick={() => navigate(`/payroll-runs/${runId}`)} style={{ display: 'flex', alignItems: 'center', gap: 6, background: 'none', border: 'none', color: 'var(--txt-mut)', fontSize: 13, cursor: 'pointer', padding: 0, marginBottom: 14 }}>
        <ArrowLeft size={15} /> Back to the run
      </button>
      <h1 style={{ margin: '0 0 14px', fontSize: 22, fontWeight: 800, color: 'var(--txt)' }}>Payslips and F&amp;F Statements</h1>
      <div role="tablist" style={{ display: 'flex', gap: 6, borderBottom: '1px solid var(--line)', marginBottom: 16 }}>
        {TABS.map(t => (
          <button key={t.key} role="tab" aria-selected={tab === t.key} onClick={() => setTab(t.key)}
            style={{ background: 'none', border: 'none', padding: '10px 14px', cursor: 'pointer', fontWeight: 700, fontSize: 13.5, color: tab === t.key ? 'var(--brand)' : 'var(--txt-mut)', borderBottom: tab === t.key ? '2px solid var(--brand)' : '2px solid transparent' }}>
            {t.label}
          </button>
        ))}
      </div>
      {tab === 'payslips' && <PayslipListTab runId={runId} />}
      {tab === 'fnf' && <FnfTab runId={runId} />}
      {tab === 'history' && <HistoryTab runId={runId} />}
    </div>
  );
}

function PayslipListTab({ runId }: { runId: string }) {
  const token = useAuthStore(s => s.token)!;
  const permissions = useAuthStore(s => s.permissions);
  const canConfigure = hasPermission(permissions, 'payroll', 'CONFIGURE', 'ALL');
  const { showToast } = useToast();
  const [filter, setFilter] = useState<OutcomeFilter>({});
  const [search, setSearch] = useState('');
  const [data, setData] = useState<OutcomePayslipList | null>(null);
  const [busy, setBusy] = useState(false);

  const load = useCallback(() => {
    payrollApi.outcomePayslips(runId, { ...filter, q: search.trim() || undefined }, token).then(setData)
      .catch(e => { setData({ rows: [], options: { workerTypes: [], jobTitles: [], businessUnits: [], departments: [], locations: [] } }); showToast('error', e instanceof Error ? e.message : 'Failed to load payslips'); });
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [runId, token, filter, search]);
  useEffect(() => { const t = setTimeout(load, 250); return () => clearTimeout(t); }, [load]);

  const ids = useMemo(() => (data?.rows ?? []).map(r => r.employeeId), [data]);
  const sel = useSelection(ids);
  const o = data?.options;
  const set = (k: keyof OutcomeFilter, v: string) => setFilter(f => ({ ...f, [k]: v || undefined }));

  async function run(action: 'payslips/release' | 'payslips/hold-back' | 'payslips/send-email', employeeIds: string[]) {
    setBusy(true);
    try {
      const r = await payrollApi.outcomeAction(runId, action, employeeIds, token);
      showToast('success', r.message);
      load();
    } catch (e) {
      showToast('error', e instanceof Error ? e.message : 'Action failed');
    } finally {
      setBusy(false);
    }
  }
  async function download() {
    setBusy(true);
    try { await payrollApi.downloadOutcomePayslips(runId, sel.list, token); } catch (e) { showToast('error', e instanceof Error ? e.message : 'Download failed'); } finally { setBusy(false); }
  }

  const row = (r: OutcomePayslipRow) => (
    <tr key={r.employeeId}>
      <td style={tdStyle}><input type="checkbox" aria-label={`Select ${r.employeeName}`} checked={sel.sel.has(r.employeeId)} onChange={() => sel.toggle(r.employeeId)} /></td>
      <td style={tdStyle}>{r.employeeCode ?? '\u2014'}</td>
      <td style={tdStyle}>{r.employeeName}</td>
      <td style={tdStyle}>{r.businessUnit ?? '\u2014'}</td>
      <td style={tdStyle}>{r.department ?? '\u2014'}</td>
      <td style={tdStyle}>{r.subDepartment ?? '\u2014'}</td>
      <td style={tdStyle}>{r.location ?? '\u2014'}</td>
      <td style={tdStyle}>{r.month}</td>
      <td style={tdStyle}>{r.payrollType}</td>
      <td style={tdStyle}>{r.released ? `Yes, on ${fmtDate(r.releasedAt)}` : 'No'}</td>
      <td style={tdStyle}>{r.emailSentAt ? fmtDateTime(r.emailSentAt) : '\u2014'}</td>
      <td style={tdStyle}>
        <ActionDock items={[
          { label: 'View payslip', icon: Eye, onClick: () => payrollApi.viewPayslipPdf(runId, r.employeeId, token).catch(e => showToast('error', e instanceof Error ? e.message : 'Failed to open the payslip')) },
          ...(canConfigure ? [r.released
            ? { label: 'Hold back', icon: EyeOff, onClick: () => run('payslips/hold-back', [r.employeeId]) }
            : { label: 'Release', icon: Unlock, onClick: () => run('payslips/release', [r.employeeId]) }] : []),
        ]} />
      </td>
    </tr>
  );

  return (
    <div>
      <FilterBar search={search} onSearchChange={setSearch} placeholder="Search name or employee number">
        <Sel label="Job Title" value={filter.jobTitle} onChange={v => set('jobTitle', v)} options={(o?.jobTitles ?? []).map(t => ({ id: t, name: t }))} />
        <Sel label="Worker Type" value={filter.workerType} onChange={v => set('workerType', v)} options={(o?.workerTypes ?? []).map(t => ({ id: t, name: t.replace('_', ' ') }))} />
        <Sel label="Business Unit" value={filter.businessUnitId} onChange={v => set('businessUnitId', v)} options={o?.businessUnits ?? []} />
        <Sel label="Department" value={filter.departmentId} onChange={v => set('departmentId', v)} options={o?.departments ?? []} />
        <Sel label="Location" value={filter.locationId} onChange={v => set('locationId', v)} options={o?.locations ?? []} />
      </FilterBar>
      <div style={{ display: 'flex', gap: 10, flexWrap: 'wrap', alignItems: 'center', margin: '12px 0' }}>
        <span style={{ fontSize: 13, color: 'var(--txt-mut)' }}>{sel.count} selected</span>
        {canConfigure && <BtnPrimary disabled={busy || sel.count === 0} onClick={() => run('payslips/release', sel.list)}>Release Payslips</BtnPrimary>}
        {canConfigure && <BtnGhost disabled={busy || sel.count === 0} onClick={() => run('payslips/hold-back', sel.list)}>Hold Back Payslips</BtnGhost>}
        {canConfigure && <BtnGhost disabled={busy || sel.count === 0} onClick={() => run('payslips/send-email', sel.list)}>Send Payslips by email</BtnGhost>}
        <BtnGhost disabled={busy || sel.count === 0} onClick={download}>Download Payslips</BtnGhost>
      </div>
      <div style={{ ...panelStyle, overflowX: 'auto' }}>
        <table className="nf-pr-table" style={{ width: '100%', borderCollapse: 'collapse' }}>
          <thead><tr>
            <th style={thStyle}><input type="checkbox" aria-label="Select all" checked={sel.all} onChange={sel.toggleAll} /></th>
            {['Employee No.', 'Name', 'Business Unit', 'Department', 'Sub-department', 'Location', 'Month', 'Payroll Type', 'Payslip Released', 'Email Sent', ''].map(h => <th key={h || 'x'} style={thStyle}>{h}</th>)}
          </tr></thead>
          <tbody>
            {data === null && <EmptyRow cols={12} msg="Loading…" />}
            {data?.rows.length === 0 && <EmptyRow cols={12} msg="No payslips match." />}
            {data?.rows.map(row)}
          </tbody>
        </table>
      </div>
    </div>
  );
}

function FnfTab({ runId }: { runId: string }) {
  const token = useAuthStore(s => s.token)!;
  const permissions = useAuthStore(s => s.permissions);
  const canConfigure = hasPermission(permissions, 'payroll', 'CONFIGURE', 'ALL');
  const { showToast } = useToast();
  const [rows, setRows] = useState<OutcomeFnfRow[] | null>(null);
  const [busy, setBusy] = useState(false);
  const load = useCallback(() => {
    payrollApi.outcomeFnf(runId, token).then(setRows).catch(e => { setRows([]); showToast('error', e instanceof Error ? e.message : 'Failed to load F&F statements'); });
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [runId, token]);
  useEffect(() => { load(); }, [load]);
  const sel = useSelection((rows ?? []).map(r => r.caseId));

  async function send() {
    setBusy(true);
    try {
      const r = await payrollApi.sendOutcomeFnf(runId, sel.list, token);
      showToast(r.skipped > 0 && r.done === 0 ? 'error' : 'success', r.message);
      sel.clear();
      load();
    } catch (e) {
      showToast('error', e instanceof Error ? e.message : 'Send failed');
    } finally {
      setBusy(false);
    }
  }

  return (
    <div>
      {canConfigure && <div style={{ marginBottom: 12 }}><BtnPrimary disabled={busy || sel.count === 0} onClick={send}>Send by email</BtnPrimary> <span style={{ fontSize: 13, color: 'var(--txt-mut)', marginLeft: 8 }}>{sel.count} selected</span></div>}
      <div style={{ ...panelStyle, overflowX: 'auto' }}>
        <table className="nf-pr-table" style={{ width: '100%', borderCollapse: 'collapse' }}>
          <thead><tr>
            <th style={thStyle}><input type="checkbox" aria-label="Select all" checked={sel.all} onChange={sel.toggleAll} /></th>
            {['Employee No.', 'Name', 'Business Unit', 'Department', 'Location', 'Last Working Day', 'Settlement Amount', 'Email Sent'].map(h => <th key={h} style={thStyle}>{h}</th>)}
          </tr></thead>
          <tbody>
            {rows === null && <EmptyRow cols={9} msg="Loading…" />}
            {rows?.length === 0 && <EmptyRow cols={9} msg="No finalised F&F settlements were paid in this run." />}
            {rows?.map(r => (
              <tr key={r.caseId}>
                <td style={tdStyle}><input type="checkbox" aria-label={`Select ${r.employeeName}`} checked={sel.sel.has(r.caseId)} onChange={() => sel.toggle(r.caseId)} /></td>
                <td style={tdStyle}>{r.employeeCode ?? '\u2014'}</td>
                <td style={tdStyle}>{r.employeeName}</td>
                <td style={tdStyle}>{r.businessUnit ?? '\u2014'}</td>
                <td style={tdStyle}>{r.department ?? '\u2014'}</td>
                <td style={tdStyle}>{r.location ?? '\u2014'}</td>
                <td style={tdStyle}>{fmtDate(r.lastWorkingDay)}</td>
                <td style={tdStyle}>{fmtCurrency(r.settlementAmount)}</td>
                <td style={tdStyle}>{r.emailSentAt ? fmtDateTime(r.emailSentAt) : '\u2014'}</td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
    </div>
  );
}

function HistoryTab({ runId }: { runId: string }) {
  const token = useAuthStore(s => s.token)!;
  const { showToast } = useToast();
  const [rows, setRows] = useState<BulkDownloadRow[] | null>(null);
  useEffect(() => {
    payrollApi.outcomeBulkDownloads(runId, token).then(setRows).catch(e => { setRows([]); showToast('error', e instanceof Error ? e.message : 'Failed to load the history'); });
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [runId, token]);
  return (
    <div style={{ ...panelStyle, overflowX: 'auto' }}>
      <table className="nf-pr-table" style={{ width: '100%', borderCollapse: 'collapse' }}>
        <thead><tr>{['Downloaded by', 'Date and time', 'No. of files', 'File', ''].map(h => <th key={h || 'x'} style={thStyle}>{h}</th>)}</tr></thead>
        <tbody>
          {rows === null && <EmptyRow cols={5} msg="Loading…" />}
          {rows?.length === 0 && <EmptyRow cols={5} msg="No bulk downloads yet." />}
          {rows?.map(r => (
            <tr key={r.id}>
              <td style={tdStyle}>{r.requestedBy}</td>
              <td style={tdStyle}>{fmtDateTime(r.requestedAt)}</td>
              <td style={tdStyle}>{r.fileCount}</td>
              <td style={tdStyle}>{r.fileName}</td>
              <td style={tdStyle}><BtnGhost onClick={() => payrollApi.redownloadOutcomeBulk(runId, r.id, token).catch(e => showToast('error', e instanceof Error ? e.message : 'Download failed'))}>Download</BtnGhost></td>
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  );
}

function Sel({ label, value, onChange, options }: { label: string; value?: string; onChange: (v: string) => void; options: { id: string; name: string }[] }) {
  return (
    <select aria-label={label} value={value ?? ''} onChange={e => onChange(e.target.value)} style={{ ...inputStyle, width: 'auto', minWidth: 140 }}>
      <option value="">{label}: All</option>
      {options.map(o => <option key={o.id} value={o.id}>{o.name}</option>)}
    </select>
  );
}
