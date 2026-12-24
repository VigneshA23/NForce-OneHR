import { useCallback, useEffect, useState } from 'react';
import { Ban, Pencil, Plus } from 'lucide-react';
import { ActionDock } from '../../components/ActionDock';
import { useAuthStore } from '../../store/authStore';
import { useToast } from '../../context/ToastContext';
import { payrollApi, type StatutoryOverrideRow, type StatutoryStepPreview, type StatutoryStepType } from '../../api/payroll';
import {
  panelStyle, thStyle, tdStyle, fmtCurrency, EmptyRow, FormRow, labelStyle, inputStyle, BtnPrimary, BtnGhost, SectionHead,
  FilterBar, Modal, ConfirmDialog, EmployeePicker, useEmployeeDirectory,
} from './payrollShared';

const TYPE_LABEL: Record<StatutoryStepType, string> = { PROFESSIONAL_TAX: 'PT', ESI: 'ESI', PF: 'PF', TDS: 'TDS', LWF: 'LWF' };
/** Employer share exists only for these. */
const HAS_EMPLOYER: StatutoryStepType[] = ['PF', 'ESI', 'LWF'];
/** Entered by hand: no calculated value yet, and the employee amount is the deduction itself. */
const MANUAL: StatutoryStepType[] = ['TDS', 'LWF'];
const PAGE_SIZE = 10;

const money = (n: number | null | undefined) => (n == null ? '\u2014' : fmtCurrency(n));
const monthLabel = (iso: string) => new Date(iso).toLocaleDateString('en-IN', { month: 'short', year: 'numeric' });

/**
 * PRK-05 - one sub-step of the Statutory override step: this month's overrides of one type, with search, + Add Employee
 * and pagination. Stored per employee and cycle (not per run), so they are kept when Process Payroll runs again.
 */
export function StatutoryOverrideTab({ runId, ruleType, canConfigure }: { runId: string; ruleType: StatutoryStepType; canConfigure: boolean }) {
  const token = useAuthStore(s => s.token)!;
  const { showToast } = useToast();
  const [rows, setRows] = useState<StatutoryOverrideRow[] | null>(null);
  const [total, setTotal] = useState(0);
  const [page, setPage] = useState(0);
  const [search, setSearch] = useState('');
  const [editing, setEditing] = useState<StatutoryOverrideRow | 'new' | null>(null);
  const [clearing, setClearing] = useState<StatutoryOverrideRow | null>(null);
  const employer = HAS_EMPLOYER.includes(ruleType);
  const label = TYPE_LABEL[ruleType];

  useEffect(() => { setPage(0); setSearch(''); }, [ruleType]);
  useEffect(() => { setPage(0); }, [search]);

  const load = useCallback(() => {
    payrollApi.listStatutoryStep(runId, ruleType, { q: search.trim() || undefined, page, size: PAGE_SIZE }, token)
      .then(r => { setRows(r.rows); setTotal(r.total); })
      .catch(() => { setRows([]); showToast('error', `Failed to load ${label} overrides`); });
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [runId, ruleType, search, page, token]);

  useEffect(() => {
    const t = setTimeout(load, 250);
    return () => clearTimeout(t);
  }, [load]);

  async function clear(r: StatutoryOverrideRow) {
    try {
      await payrollApi.clearStatutoryStep(runId, ruleType, r.employeeId, token);
      showToast('success', MANUAL.includes(ruleType) ? `${label} override cleared. It goes back to zero at the next Process Payroll.` : `${label} override cleared. The calculated amount applies at the next Process Payroll.`);
      load();
    } catch (e) {
      showToast('error', e instanceof Error ? e.message : 'Failed to clear the override');
    }
  }

  const heads = ['Employee No.', 'Name', 'Gross Salary', 'Employee (Calculated)', 'Employee (Overridden)',
    ...(employer ? ['Employer (Calculated)', 'Employer (Overridden)'] : []), 'Override Month', 'Comment', 'Action'];
  const lastPage = Math.max(0, Math.ceil(total / PAGE_SIZE) - 1);

  return (
    <div>
      <SectionHead title={`${label} Overrides`} action={canConfigure && <BtnPrimary onClick={() => setEditing('new')}><Plus size={14} style={{ marginRight: 6, verticalAlign: 'text-bottom' }} />Add Employee</BtnPrimary>} />
      <FilterBar search={search} onSearchChange={setSearch} placeholder="Search name or employee number" />
      <div style={panelStyle}>
        <table className="nf-pr-center nf-pr-table" style={{ width: '100%', borderCollapse: 'collapse' }}>
          <thead><tr>{heads.map(h => <th key={h} style={thStyle}>{h}</th>)}</tr></thead>
          <tbody>
            {rows === null && <EmptyRow cols={heads.length} msg="Loading…" />}
            {rows?.length === 0 && <EmptyRow cols={heads.length} msg={search ? 'No matches for your search.' : `No ${label} overrides for this month.`} />}
            {rows?.map(r => (
              <tr key={r.employeeId}>
                <td style={tdStyle}>{r.employeeCode ?? '\u2014'}</td>
                <td style={tdStyle}>{r.employeeName}</td>
                <td style={tdStyle}>{money(r.grossSalary)}</td>
                <td style={tdStyle}>{money(r.employeeCalculated)}</td>
                <td style={{ ...tdStyle, fontWeight: r.employeeOverride != null ? 700 : undefined }}>{money(r.employeeOverride)}</td>
                {employer && <td style={tdStyle}>{money(r.employerCalculated)}</td>}
                {employer && <td style={{ ...tdStyle, fontWeight: r.employerOverride != null ? 700 : undefined }}>{money(r.employerOverride)}</td>}
                <td style={tdStyle}>{monthLabel(r.overrideMonth)}</td>
                <td style={tdStyle}>{r.comment}</td>
                <td style={tdStyle}>
                  {canConfigure && <ActionDock items={[
                    { label: 'Edit', icon: Pencil, onClick: () => setEditing(r) },
                    { label: 'Clear', icon: Ban, danger: true, onClick: () => setClearing(r) },
                  ]} />}
                </td>
              </tr>
            ))}
          </tbody>
        </table>
        <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'flex-end', gap: 10, padding: '10px 14px', fontSize: 12.5, color: 'var(--txt-mut)' }}>
          <span>{total === 0 ? '0 overrides' : `${page * PAGE_SIZE + 1}-${Math.min((page + 1) * PAGE_SIZE, total)} of ${total}`}</span>
          <BtnGhost disabled={page === 0} onClick={() => setPage(p => Math.max(0, p - 1))}>Previous</BtnGhost>
          <BtnGhost disabled={page >= lastPage} onClick={() => setPage(p => Math.min(lastPage, p + 1))}>Next</BtnGhost>
        </div>
      </div>

      {editing && (
        <OverrideModal runId={runId} ruleType={ruleType} existing={editing === 'new' ? null : editing}
          onClose={() => setEditing(null)} onSaved={() => { setEditing(null); load(); }} />
      )}
      {clearing && (
        <ConfirmDialog
          title={`Clear ${label} Override`}
          message={`Clear the ${label} override for ${clearing.employeeName}? ${MANUAL.includes(ruleType) ? 'Nothing will be deducted for them this month.' : 'The calculated amount will apply again.'}`}
          confirmLabel="Clear" onClose={() => setClearing(null)} onConfirm={() => clear(clearing)} />
      )}
    </div>
  );
}

function OverrideModal({ runId, ruleType, existing, onClose, onSaved }: {
  runId: string; ruleType: StatutoryStepType; existing: StatutoryOverrideRow | null; onClose: () => void; onSaved: () => void;
}) {
  const token = useAuthStore(s => s.token)!;
  const { showToast } = useToast();
  const { employees } = useEmployeeDirectory();
  const label = TYPE_LABEL[ruleType];
  const employer = HAS_EMPLOYER.includes(ruleType);
  const manual = MANUAL.includes(ruleType);
  const [employeeId, setEmployeeId] = useState(existing?.employeeId ?? '');
  const [employeeAmount, setEmployeeAmount] = useState(existing?.employeeOverride != null ? String(existing.employeeOverride) : '');
  const [employerAmount, setEmployerAmount] = useState(existing?.employerOverride != null ? String(existing.employerOverride) : '');
  const [comment, setComment] = useState(existing?.comment ?? '');
  const [preview, setPreview] = useState<StatutoryStepPreview | null>(null);
  const [saving, setSaving] = useState(false);

  useEffect(() => {
    if (!employeeId) { setPreview(null); return; }
    payrollApi.previewStatutoryStep(runId, ruleType, employeeId, token).then(setPreview).catch(() => setPreview(null));
  }, [runId, ruleType, employeeId, token]);

  const isNum = (v: string) => v.trim() !== '' && Number(v) >= 0;
  const hasAmount = manual ? isNum(employeeAmount) : (isNum(employeeAmount) || (employer && isNum(employerAmount)));
  const badInput = (employeeAmount.trim() !== '' && !isNum(employeeAmount)) || (employerAmount.trim() !== '' && !isNum(employerAmount));
  const valid = !!employeeId && hasAmount && !badInput && !!comment.trim();

  async function save() {
    setSaving(true);
    try {
      await payrollApi.saveStatutoryStep(runId, ruleType, {
        employeeId,
        employeeAmount: isNum(employeeAmount) ? Number(employeeAmount) : null,
        employerAmount: employer && isNum(employerAmount) ? Number(employerAmount) : null,
        comment: comment.trim(),
      }, token);
      showToast('success', `${label} override saved. It applies at the next Process Payroll.`);
      onSaved();
    } catch (e) {
      showToast('error', e instanceof Error ? e.message : 'Failed to save the override');
    } finally {
      setSaving(false);
    }
  }

  return (
    <Modal title={`${existing ? 'Edit' : 'Add'} ${label} Override`} subtitle={existing?.employeeName} onClose={onClose}>
      {!existing && (
        <FormRow>
          <label style={labelStyle}>Employee</label>
          <EmployeePicker value={employeeId} onChange={setEmployeeId} options={employees.map(e => ({ id: e.userId, label: e.fullName }))} />
        </FormRow>
      )}
      {employeeId && preview && (
        <div style={{ fontSize: 12.5, color: 'var(--txt-mut)', marginBottom: 12 }}>
          {preview.note ? preview.note : (
            <>Gross salary <strong style={{ color: 'var(--txt)' }}>{money(preview.grossSalary)}</strong>
              {!manual && <> · calculated employee <strong style={{ color: 'var(--txt)' }}>{money(preview.employeeCalculated)}</strong></>}
              {employer && !manual && <> · calculated employer <strong style={{ color: 'var(--txt)' }}>{money(preview.employerCalculated)}</strong></>}</>
          )}
        </div>
      )}
      <FormRow>
        <label style={labelStyle}>{manual ? `${label} amount to deduct` : 'Employee amount (override)'}</label>
        <input type="number" min={0} value={employeeAmount} onChange={e => setEmployeeAmount(e.target.value)} style={inputStyle} />
      </FormRow>
      {employer && (
        <FormRow>
          <label style={labelStyle}>Employer amount (override){ruleType === 'LWF' ? ' - shown as a contribution' : ''}</label>
          <input type="number" min={0} value={employerAmount} onChange={e => setEmployerAmount(e.target.value)} style={inputStyle} />
        </FormRow>
      )}
      <FormRow>
        <label style={labelStyle}>Comment (required)</label>
        <textarea value={comment} onChange={e => setComment(e.target.value)} style={{ ...inputStyle, minHeight: 70, resize: 'vertical' }} />
      </FormRow>
      <div style={{ display: 'flex', gap: 10, justifyContent: 'flex-end' }}>
        <BtnGhost onClick={onClose}>Cancel</BtnGhost>
        <BtnPrimary onClick={save} disabled={!valid || saving}>{saving ? 'Saving…' : 'Save'}</BtnPrimary>
      </div>
    </Modal>
  );
}
