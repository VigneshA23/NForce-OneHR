import { useEffect, useState } from 'react';
import { Plus, Trash2, Users } from 'lucide-react';
import { PersonCellById } from '../../components/PersonCell';
import { ActionDock } from '../../components/ActionDock';
import { useAuthStore } from '../../store/authStore';
import { useToast } from '../../context/ToastContext';
import { payrollApi, type AdHocPaymentResponse, type SalaryComponentCatalogResponse } from '../../api/payroll';
import {
  panelStyle, thStyle, tdStyle, fmtCurrency, fmtDateTime, EmptyRow, Modal, FormRow, labelStyle,
  inputStyle, BtnPrimary, BtnGhost, SectionHead, NoPermissionNote, ConfirmDialog, EmployeePicker, useEmployeeDirectory,
  FilterBar,
} from './payrollShared';

type Kind = 'ADHOC' | 'BONUS';
const WORDS: Record<Kind, { title: string; noun: string; add: string; empty: string }> = {
  ADHOC: { title: 'Ad-hoc Payments', noun: 'ad-hoc payment', add: 'Add Payment', empty: 'No ad-hoc payments for this run.' },
  BONUS: { title: 'Bonus', noun: 'bonus', add: 'Add Bonus', empty: 'No bonuses for this run.' },
};

function BulkAddModal({ runId, kind, components, employeeCount, onClose, onDone }: {
  runId: string;
  kind: Kind;
  components: SalaryComponentCatalogResponse[];
  employeeCount: number;
  onClose: () => void;
  onDone: (message: string) => void;
}) {
  const token = useAuthStore(s => s.token)!;
  const { showToast } = useToast();
  const [componentName, setComponentName] = useState(components[0]?.name ?? '');
  const [amount, setAmount] = useState('');
  const [reason, setReason] = useState('');
  const [submitting, setSubmitting] = useState(false);

  const valid = !!componentName && Number(amount) > 0 && !!reason.trim();

  async function submit() {
    if (!valid) return;
    setSubmitting(true);
    try {
      const result = await payrollApi.bulkAddAdHocPayment(runId, { componentName, amount: Number(amount), reason: reason.trim(), kind }, token);
      onClose();
      onDone(result.skippedCount > 0
        ? `Added to ${result.added.length} employee(s) - skipped ${result.skippedCount} who already had ${componentName} this cycle`
        : `Added to ${result.added.length} employee(s)`);
    } catch (e) {
      showToast('error', e instanceof Error ? e.message : 'Failed to add payment');
    } finally {
      setSubmitting(false);
    }
  }

  return (
    <Modal title="Add to All Employees" subtitle={`Same amount and reason, applied once to every one of the ${employeeCount} employee(s) in this run. Anyone who already has this component added in this run is skipped - safe to re-run.`} onClose={onClose}>
      <FormRow>
        <label style={labelStyle}>Component</label>
        <select value={componentName} onChange={e => setComponentName(e.target.value)} style={inputStyle}>
          {components.map(c => <option key={c.id} value={c.name}>{c.name}</option>)}
        </select>
      </FormRow>
      <FormRow>
        <label style={labelStyle}>Amount (per employee)</label>
        <input type="number" min={0} step="0.01" value={amount} onChange={e => setAmount(e.target.value)} style={inputStyle} />
      </FormRow>
      <FormRow>
        <label style={labelStyle}>Reason</label>
        <textarea value={reason} onChange={e => setReason(e.target.value)} style={{ ...inputStyle, minHeight: 70, resize: 'vertical' }} />
      </FormRow>
      <div style={{ display: 'flex', gap: 10, justifyContent: 'flex-end' }}>
        <BtnGhost onClick={onClose}>Cancel</BtnGhost>
        <BtnPrimary onClick={submit} disabled={!valid || submitting}>{submitting ? 'Adding…' : `Add to ${employeeCount} Employees`}</BtnPrimary>
      </div>
    </Modal>
  );
}

function AddPaymentModal({ runId, kind, components, onClose, onCreated }: {
  runId: string;
  kind: Kind;
  components: SalaryComponentCatalogResponse[];
  onClose: () => void;
  onCreated: (p: AdHocPaymentResponse) => void;
}) {
  const token = useAuthStore(s => s.token)!;
  const { showToast } = useToast();
  const { employees } = useEmployeeDirectory();
  const [employeeId, setEmployeeId] = useState('');
  const [componentName, setComponentName] = useState(components[0]?.name ?? '');
  const [amount, setAmount] = useState('');
  const [reason, setReason] = useState('');
  const [submitting, setSubmitting] = useState(false);

  const valid = !!employeeId && !!componentName && Number(amount) > 0 && !!reason.trim();

  async function submit() {
    if (!valid) return;
    setSubmitting(true);
    try {
      const payment = await payrollApi.addAdHocPayment(runId, { employeeId, componentName, amount: Number(amount), reason: reason.trim(), kind }, token);
      onCreated(payment);
      onClose();
      showToast('success', kind === 'BONUS' ? 'Bonus added' : 'Ad-hoc payment added');
    } catch (e) {
      showToast('error', e instanceof Error ? e.message : 'Failed to add payment');
    } finally {
      setSubmitting(false);
    }
  }

  return (
    <Modal title={kind === 'BONUS' ? 'Add Bonus' : 'Add Ad-hoc Payment'} subtitle="A one-off amount for this run, added at face value - never prorated for LOP or joiner/exit." onClose={onClose}>
      <FormRow>
        <label style={labelStyle}>Employee</label>
        <EmployeePicker value={employeeId} onChange={setEmployeeId} options={employees.map(e => ({ id: e.userId, label: e.fullName }))} />
      </FormRow>
      <FormRow>
        <label style={labelStyle}>Component</label>
        <select value={componentName} onChange={e => setComponentName(e.target.value)} style={inputStyle}>
          {components.map(c => <option key={c.id} value={c.name}>{c.name}</option>)}
        </select>
      </FormRow>
      <FormRow>
        <label style={labelStyle}>Amount</label>
        <input type="number" min={0} step="0.01" value={amount} onChange={e => setAmount(e.target.value)} style={inputStyle} />
      </FormRow>
      <FormRow>
        <label style={labelStyle}>Reason</label>
        <textarea value={reason} onChange={e => setReason(e.target.value)} style={{ ...inputStyle, minHeight: 70, resize: 'vertical' }} />
      </FormRow>
      <div style={{ display: 'flex', gap: 10, justifyContent: 'flex-end' }}>
        <BtnGhost onClick={onClose}>Cancel</BtnGhost>
        <BtnPrimary onClick={submit} disabled={!valid || submitting}>{submitting ? 'Adding…' : WORDS[kind].add}</BtnPrimary>
      </div>
    </Modal>
  );
}

export function AdHocPaymentsTab({ runId, canConfigure, kind = 'ADHOC', headerExtra }: { runId: string; canConfigure: boolean; kind?: Kind; headerExtra?: React.ReactNode }) {
  const words = WORDS[kind];
  const token = useAuthStore(s => s.token)!;
  const { showToast } = useToast();
  const { nameFor } = useEmployeeDirectory();
  const [payments, setPayments] = useState<AdHocPaymentResponse[]>([]);
  const [components, setComponents] = useState<SalaryComponentCatalogResponse[]>([]);
  const [employeeCount, setEmployeeCount] = useState(0);
  const [showAdd, setShowAdd] = useState(false);
  const [showBulkAdd, setShowBulkAdd] = useState(false);
  const [removing, setRemoving] = useState<AdHocPaymentResponse | null>(null);
  const [search, setSearch] = useState('');

  function reload() {
    payrollApi.listAdHocPayments(runId, token, kind).then(setPayments).catch(() => showToast('error', 'Failed to load ad-hoc payments'));
  }

  useEffect(reload, [runId, token, kind]);
  useEffect(() => {
    payrollApi.listSalaryComponents(token)
      .then(all => setComponents(all.filter(c => c.type === 'AD_HOC_EARNING' && c.active)))
      .catch(() => {});
  }, [token]);
  useEffect(() => {
    payrollApi.runSummary(runId, token).then(s => setEmployeeCount(s.totalEmployees)).catch(() => {});
  }, [runId, token]);

  async function remove(paymentId: string) {
    try {
      await payrollApi.removeAdHocPayment(runId, paymentId, token);
      showToast('success', `${kind === 'BONUS' ? 'Bonus' : 'Payment'} removed`);
      reload();
    } catch (e) {
      showToast('error', e instanceof Error ? e.message : 'Failed to remove payment');
    }
  }

  const filtered = payments.filter(p => nameFor(p.employeeId).toLowerCase().includes(search.trim().toLowerCase()));

  return (
    <div>
      <SectionHead
        title={words.title}
        action={
          <div style={{ display: 'flex', alignItems: 'center', gap: 14 }}>
            {payments.length > 0 && (
              <span style={{ fontSize: 13, color: 'var(--txt-mut)' }}>{fmtCurrency(payments.reduce((sum, p) => sum + p.amount, 0))} this cycle</span>
            )}
            {canConfigure ? (
              <>
                {headerExtra}
                <BtnGhost onClick={() => setShowBulkAdd(true)}><Users size={14} style={{ marginRight: 6, verticalAlign: 'text-bottom' }} />Add to All</BtnGhost>
                <BtnPrimary onClick={() => setShowAdd(true)}><Plus size={14} style={{ marginRight: 6, verticalAlign: 'text-bottom' }} />{words.add}</BtnPrimary>
              </>
            ) : <NoPermissionNote action={`add ${words.noun}s`} />}
          </div>
        }
      />
      <FilterBar search={search} onSearchChange={setSearch} />
      <div style={panelStyle}>
        <table className="nf-pr-center nf-pr-table" style={{ width: '100%', borderCollapse: 'collapse' }}>
          <thead>
            <tr>{['Employee', 'Component', 'Amount', 'Reason', 'Added By', 'Added At', ''].map(h => <th key={h} style={thStyle}>{h}</th>)}</tr>
          </thead>
          <tbody>
            {filtered.map(p => (
              <tr key={p.id}>
                <td style={tdStyle}><PersonCellById userId={p.employeeId} name={nameFor(p.employeeId)} /></td>
                <td style={tdStyle}>{p.componentName}</td>
                <td style={tdStyle}>{fmtCurrency(p.amount)}</td>
                <td style={tdStyle}>{p.reason}</td>
                <td style={tdStyle}>{p.addedByName}</td>
                <td style={tdStyle}>{fmtDateTime(p.addedAt)}</td>
                <td style={tdStyle}>
                  {canConfigure && <ActionDock items={[{ label: 'Remove', icon: Trash2, danger: true, onClick: () => setRemoving(p) }]} />}
                </td>
              </tr>
            ))}
            {filtered.length === 0 && (
              <EmptyRow cols={7} msg={payments.length === 0 ? words.empty : 'No matches for your search.'} />
            )}
          </tbody>
        </table>
      </div>
      {showAdd && (
        <AddPaymentModal
          runId={runId}
          kind={kind}
          components={components}
          onClose={() => setShowAdd(false)}
          onCreated={p => setPayments(prev => [p, ...prev])}
        />
      )}
      {showBulkAdd && (
        <BulkAddModal
          runId={runId}
          kind={kind}
          components={components}
          employeeCount={employeeCount}
          onClose={() => setShowBulkAdd(false)}
          onDone={message => { showToast('success', message); reload(); }}
        />
      )}
      {removing && (
        <ConfirmDialog
          title={`Remove ${kind === 'BONUS' ? 'Bonus' : 'Ad-hoc Payment'}`}
          message={`Remove the ${fmtCurrency(removing.amount)} ${removing.componentName} payment for ${nameFor(removing.employeeId)}? This can't be undone.`}
          confirmLabel="Remove"
          onClose={() => setRemoving(null)}
          onConfirm={() => remove(removing.id)}
        />
      )}
    </div>
  );
}
