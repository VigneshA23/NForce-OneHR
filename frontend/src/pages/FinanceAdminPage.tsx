import { useEffect, useMemo, useState, type ReactNode } from 'react';
import { useNavigate, useParams, useSearchParams } from 'react-router-dom';
import { Wallet } from 'lucide-react';
import PageTitleBlock from '../components/PageTitleBlock';
import { TabBar } from '../components/TabBar';
import { FINANCE_TABS, canEditBankDetails, canViewBankDetails, employeeTabs, tabFromAddress } from '../lib/financeConsole';
import { useAuthStore } from '../store/authStore';
import { MySalaryPanel, MyPayslipsPanel, MyIncomeTaxPanel, useLoad, Status } from './MyPayPanels';
import { DeclarationPanel, PreviousIncomePanel, FormsPanel } from './MyTaxPanels';
import { adminTaxApi, financeAdminApi, CATEGORY_LABEL, type FinancialDetails, type QueueRow, type TaxSettings, type ApprovalRow, type Partner, type TaxRules, type Slab, type DeclCategory } from '../api/myTax';
import { panelStyle, thStyle, tdStyle, inputStyle, labelStyle, fmtCurrency, fmtDate, fmtDateTime, SectionHead, BtnPrimary, BtnGhost, EmployeePicker } from './payroll/payrollShared';

// US-F15 / F11 / F17 / F18 - Super Admin finance console. The server gates every call on finance:CONFIGURE:ALL, except bank and
// statutory details, which are payroll data (payroll:VIEW:ALL to read, payroll:CONFIGURE:ALL to save) - see lib/financeConsole.

const muted = { fontSize: 13, color: 'var(--txt-mut)' } as const;
const IFSC = /^[A-Za-z]{4}0[A-Za-z0-9]{6}$/;
const NAME = /^[A-Za-z]+(?:[ '.&-][A-Za-z]+)*$/;
/** Bank & Statutory field rules - every field is optional, but a value that is given must be well formed (same rules the server applies). */
const BANK_RULES: { key: keyof FinancialDetails; test: (v: string) => boolean; msg: string }[] = [
  { key: 'bankName', test: v => NAME.test(v), msg: 'Letters and spaces only' },
  { key: 'bankAccountNumber', test: v => /^\d{9,18}$/.test(v), msg: '9 to 18 digits' },
  { key: 'bankIfsc', test: v => IFSC.test(v), msg: '11 characters, and the 5th must be 0' },
  { key: 'accountHolderName', test: v => NAME.test(v), msg: 'Letters and spaces only' },
  { key: 'panNumber', test: v => /^[A-Z]{5}\d{4}[A-Z]$/.test(v), msg: 'Format ABCDE1234F' },
  { key: 'uanNumber', test: v => /^\d{12}$/.test(v), msg: 'Exactly 12 digits' },
  { key: 'pfNumber', test: v => /^[A-Za-z0-9/-]{5,30}$/.test(v), msg: '5 to 30 letters, digits, / or -' },
  { key: 'nameAsPerPf', test: v => NAME.test(v), msg: 'Letters and spaces only' },
  { key: 'esiNumber', test: v => /^\d{10,17}$/.test(v), msg: '10 to 17 digits' },
  { key: 'professionalTaxNumber', test: v => /^[A-Za-z0-9/-]{5,30}$/.test(v), msg: '5 to 30 letters, digits, / or -' },
];

function Field({ label, children }: { label: string; children: ReactNode }) {
  return <label style={{ display: 'block' }}><span style={labelStyle}>{label}</span>{children}</label>;
}

export default function FinanceAdminPage() {
  const token = useAuthStore(s => s.token)!;
  const { userId } = useParams();
  const navigate = useNavigate();
  const api = useMemo(() => financeAdminApi(token), [token]);
  const [search, setSearch] = useSearchParams();
  // The tab lives in the address, so a notification can open the Proof Queue directly.
  const tab = tabFromAddress(FINANCE_TABS, search.get('tab'));
  const setTab = (key: string) => setSearch(key === 'employee' ? {} : { tab: key }, { replace: true });
  return (
    <div style={{ padding: '24px 28px' }}>
      <PageTitleBlock icon={Wallet} card>
        <h1 style={{ margin: 0, fontSize: 22, fontWeight: 800, color: 'var(--txt)' }}>Employee Finances</h1>
        <p style={{ margin: '2px 0 0', fontSize: 13, color: 'var(--txt-mut)' }}>Pay, tax and finance settings for every employee. Every change is logged.</p>
      </PageTitleBlock>
      <TabBar tabs={FINANCE_TABS} active={tab} onChange={setTab} ariaLabel="Finance admin sections" style={{ marginBottom: 16 }} />
      {tab === 'employee' && <EmployeeView token={token} api={api} userId={userId} onPick={id => navigate(`/finances/${id}`)} />}
      {tab === 'proofs' && <ProofQueue api={api} />}
      {tab === 'config' && <Configuration api={api} />}
      {tab === 'audit' && <AuditLog api={api} />}
    </div>
  );
}

// ── employee view ───────────────────────────────────────────────────────────

function EmployeeView({ token, api, userId, onPick }: { token: string; api: ReturnType<typeof financeAdminApi>; userId?: string; onPick: (id: string) => void }) {
  const permissions = useAuthStore(s => s.permissions);
  const bankVisible = canViewBankDetails(permissions);
  const empTabs = employeeTabs(bankVisible);
  const [search] = useSearchParams();
  const wanted = search.get('view');
  const [sub, setSub] = useState(tabFromAddress(empTabs, wanted));
  useEffect(() => { if (wanted) setSub(tabFromAddress(employeeTabs(true), wanted)); }, [wanted, userId]);
  const people = useLoad(() => api.employees(''), [api]);
  // The list comes from payroll: without payroll access it would only show an error here.
  const missing = useLoad(() => (bankVisible ? api.missingBank() : Promise.resolve([])), [api, bankVisible]);
  const missingIds = new Set((missing.data ?? []).map(m => m.employeeId));
  const options = (people.data ?? []).map(p => ({ id: p.id, label: `${p.name} (${p.code})` }));
  return (
    <>
      <div style={{ maxWidth: 420, marginBottom: 16 }}>
        <EmployeePicker value={userId ?? ''} onChange={onPick} options={options} />
      </div>
      {!userId && (
        <>
          {!!missing.data?.length && (
            <div style={{ ...panelStyle, padding: '16px 20px', marginBottom: 16 }}>
              <strong style={{ color: 'var(--txt)' }}>Missing bank details ({missing.data.length})</strong>
              {missing.data.map(m => (
                <div key={m.employeeId} style={{ padding: '6px 0', borderTop: '1px solid var(--line)' }}>
                  <button onClick={() => onPick(m.employeeId)} style={{ background: 'none', border: 'none', color: 'var(--brand)', cursor: 'pointer', padding: 0 }}>{m.employeeName} ({m.employeeCode})</button>
                </div>
              ))}
            </div>
          )}
          {missing.error && <div style={muted}>{missing.error}</div>}
          <div style={{ ...panelStyle, padding: '16px 20px' }}>
            <strong style={{ color: 'var(--txt)' }}>All employees{people.data ? ` (${people.data.length})` : ''}</strong>
            {people.error && <div style={muted}>{people.error}</div>}
            {people.data?.length === 0 && <div style={muted}>No employees found.</div>}
            {people.data?.map(p => (
              <div key={p.id} style={{ padding: '6px 0', borderTop: '1px solid var(--line)' }}>
                <button onClick={() => onPick(p.id)} style={{ background: 'none', border: 'none', color: 'var(--brand)', cursor: 'pointer', padding: 0 }}>{p.name} ({p.code})</button>
                {missingIds.has(p.id) && <span style={{ ...muted, marginLeft: 8 }}>Bank details missing</span>}
              </div>
            ))}
          </div>
        </>
      )}
      {userId && (
        <>
          <TabBar tabs={empTabs} active={sub} onChange={setSub} size="sm" className="nf-boxedtabs" style={{ marginBottom: 16 }} />
          <EmployeeSection key={userId + sub} token={token} api={api} uid={userId} sub={sub} />
        </>
      )}
    </>
  );
}

function EmployeeSection({ token, api, uid, sub }: { token: string; api: ReturnType<typeof financeAdminApi>; uid: string; sub: string }) {
  const taxApi = useMemo(() => adminTaxApi(token, uid), [token, uid]);
  const permissions = useAuthStore(s => s.permissions);
  const bank = { view: canViewBankDetails(permissions), edit: canEditBankDetails(permissions) };
  const [period, setPeriod] = useState<string | null>(null);
  const periods = useLoad(() => api.payslipPeriods(uid), [api, uid]);
  if (sub === 'summary') return <>{bank.view && <BankStatutory api={api} uid={uid} canEdit={bank.edit} />}<AdminRegime api={api} uid={uid} /></>;
  if (sub === 'salary') return <MySalaryPanel token={token} uid={uid} />;
  if (sub === 'income-tax') return <MyIncomeTaxPanel token={token} uid={uid} />;
  if (sub === 'payslips') return <MyPayslipsPanel token={token} uid={uid} periods={periods.data ?? []} selected={period} downloading={null} onSelect={setPeriod} onDownload={() => {}} />;
  if (sub === 'declaration') return <DeclarationPanel api={taxApi} adminMode loadTax={fy => api.incomeTax(uid, fy)} />;
  if (sub === 'previous') return <PreviousIncomePanel api={taxApi} admin />;
  return <FormsPanel token={token} api={taxApi} admin />;
}

function BankStatutory({ api, uid, canEdit }: { api: ReturnType<typeof financeAdminApi>; uid: string; canEdit: boolean }) {
  const [rev, setRev] = useState(0);
  const { data, error } = useLoad<FinancialDetails>(() => api.financialDetails(uid), [api, uid, rev]);
  const [f, setF] = useState<FinancialDetails | null>(null);
  const [msg, setMsg] = useState<string | null>(null);
  useEffect(() => setF(data ?? null), [data]);
  if (!f) return <Status error={error} />;
  const set = <K extends keyof FinancialDetails>(k: K, v: FinancialDetails[K]) => setF({ ...f, [k]: v });
  const errors: Partial<Record<keyof FinancialDetails, string>> = {};
  for (const r of BANK_RULES) { const v = ((f[r.key] as string | null) ?? '').trim(); if (v && !r.test(v)) errors[r.key] = r.msg; }
  if (f.pfEnabled && !(f.pfNumber ?? '').trim()) errors.pfNumber = 'Required when PF is enabled';
  if (f.esiEnabled && !(f.esiNumber ?? '').trim()) errors.esiNumber = 'Required when ESI is enabled';
  const hasErrors = Object.keys(errors).length > 0;
  const upper = new Set<keyof FinancialDetails>(['panNumber', 'bankIfsc']);
  const text = (k: keyof FinancialDetails, label: string) => (
    <Field label={label}>
      <input style={inputStyle} disabled={!canEdit} value={(f[k] as string | null) ?? ''} aria-invalid={!!errors[k]}
        onChange={e => set(k, (upper.has(k) ? e.target.value.toUpperCase() : e.target.value) as never)} />
      {errors[k] && <span role="alert" style={{ color: 'var(--err, #b91c1c)', fontSize: 12 }}>{errors[k]}</span>}
    </Field>
  );
  const save = async () => {
    setMsg(null);
    try {
      const { employeeId: _a, employeeCode: _b, employeeName: _c, ...rest } = f;
      await api.saveFinancialDetails(uid, rest);
      setMsg('Saved. The change is logged.'); setRev(r => r + 1);
    } catch (e) { setMsg(e instanceof Error ? e.message : 'Save failed'); }
  };
  return (
    <div style={{ ...panelStyle, padding: '18px 20px' }}>
      <SectionHead title={`${f.employeeName} (${f.employeeCode})`} />
      <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(220px, 1fr))', gap: 14 }}>
        {text('bankName', 'Bank name')}{text('bankAccountNumber', 'Account number')}{text('bankIfsc', 'IFSC')}
        {text('accountHolderName', 'Name on account')}{text('panNumber', 'PAN')}{text('uanNumber', 'UAN')}
        {text('pfNumber', 'PF number')}{text('nameAsPerPf', 'Name as per PF')}{text('esiNumber', 'ESI number')}{text('professionalTaxNumber', 'PT number')}
        <Field label="PF join date"><input type="date" disabled={!canEdit} style={inputStyle} value={f.pfRegistrationDate ?? ''} onChange={e => set('pfRegistrationDate', e.target.value || null)} /></Field>
        <Field label="PF enabled"><input type="checkbox" disabled={!canEdit} checked={f.pfEnabled} onChange={e => set('pfEnabled', e.target.checked)} /></Field>
        <Field label="ESI enabled"><input type="checkbox" disabled={!canEdit} checked={f.esiEnabled} onChange={e => set('esiEnabled', e.target.checked)} /></Field>
      </div>
      <div style={{ marginTop: 16 }}>
        {canEdit ? <BtnPrimary onClick={save} disabled={hasErrors}>Save</BtnPrimary>
          : <span style={muted}>You can view these details. Changing them needs the Payroll configure permission.</span>}
      </div>
      {canEdit && hasErrors && <div role="alert" style={{ color: 'var(--err, #b91c1c)', fontSize: 12, marginTop: 8 }}>Fix the highlighted fields to save.</div>}
      {msg && <div role="status" style={{ ...muted, marginTop: 10 }}>{msg}</div>}
    </div>
  );
}

// ── proof queue (F11) ───────────────────────────────────────────────────────

function ProofQueue({ api }: { api: ReturnType<typeof financeAdminApi> }) {
  const [emp, setEmp] = useState('');
  const [category, setCategory] = useState('');
  const [status, setStatus] = useState('PENDING');
  const [rev, setRev] = useState(0);
  const people = useLoad(() => api.employees(''), [api]);
  const { data, error } = useLoad<QueueRow[]>(() => api.queue({ employeeId: emp || undefined, category, status }), [api, emp, category, status, rev]);
  return (
    <>
      <ApprovalQueue api={api} />
      <div style={{ display: 'flex', gap: 12, flexWrap: 'wrap', marginBottom: 16, alignItems: 'flex-end' }}>
        <div style={{ minWidth: 260 }}><EmployeePicker value={emp} onChange={setEmp} options={(people.data ?? []).map(p => ({ id: p.id, label: `${p.name} (${p.code})` }))} /></div>
        <select value={category} onChange={e => setCategory(e.target.value)} aria-label="Category" style={{ padding: 8, borderRadius: 6 }}>
          <option value="">All categories</option>
          {(Object.keys(CATEGORY_LABEL) as DeclCategory[]).map(c => <option key={c} value={c}>{CATEGORY_LABEL[c]}</option>)}
        </select>
        <select value={status} onChange={e => setStatus(e.target.value)} aria-label="Status" style={{ padding: 8, borderRadius: 6 }}>
          {['', 'PENDING', 'ACCEPTED', 'PARTIAL', 'REJECTED'].map(s => <option key={s} value={s}>{s || 'All statuses'}</option>)}
        </select>
        {emp && <BtnGhost onClick={() => setEmp('')}>Clear employee</BtnGhost>}
      </div>
      {!data ? <Status error={error} /> : data.length === 0 ? <div style={{ ...panelStyle, padding: 24, ...muted }}>No proofs match.</div>
        : data.map(r => <QueueCard key={r.declarationId} r={r} api={api} onDone={() => setRev(x => x + 1)} />)}
    </>
  );
}

function QueueCard({ r, api, onDone }: { r: QueueRow; api: ReturnType<typeof financeAdminApi>; onDone: () => void }) {
  const [comment, setComment] = useState('');
  const [amount, setAmount] = useState('');
  const [err, setErr] = useState<string | null>(null);
  const decide = async (decision: 'ACCEPT' | 'PARTIAL' | 'REJECT') => {
    setErr(null);
    try { await api.decide(r.declarationId, { decision, acceptedAmount: amount ? Number(amount) : undefined, comment }); onDone(); }
    catch (e) { setErr(e instanceof Error ? e.message : 'Failed'); }
  };
  return (
    <div style={{ ...panelStyle, padding: '14px 18px', marginBottom: 12 }}>
      <div style={{ color: 'var(--txt)' }}><strong>{r.employeeName}</strong> ({r.employeeCode}) · {CATEGORY_LABEL[r.category]} · {r.name} · {fmtCurrency(r.amount)}</div>
      <div style={muted}>Status: {r.status}{r.status === 'PARTIAL' && ` (${fmtCurrency(r.acceptedAmount)} accepted)`}{r.comment && ` · "${r.comment}"`}</div>
      <div style={{ margin: '6px 0' }}>
        {r.proofs.map(p => <button key={p.id} onClick={() => api.openProof(p.id, p.fileName)} style={{ display: 'block', background: 'none', border: 'none', color: 'var(--brand)', cursor: 'pointer', padding: 0, fontSize: 13 }}>{p.fileName}</button>)}
      </div>
      <div style={{ display: 'flex', gap: 8, flexWrap: 'wrap', alignItems: 'center' }}>
        <input aria-label="Comment" placeholder="Comment (required unless accepting in full)" value={comment} onChange={e => setComment(e.target.value)} style={{ ...inputStyle, flex: '2 1 220px', width: 'auto' }} />
        <input aria-label="Accepted amount" type="number" placeholder="Accepted amount (partial)" value={amount} onChange={e => setAmount(e.target.value)} style={{ ...inputStyle, flex: '1 1 140px', width: 'auto' }} />
        <BtnPrimary onClick={() => decide('ACCEPT')}>Accept</BtnPrimary>
        <BtnGhost onClick={() => decide('PARTIAL')}>Accept partly</BtnGhost>
        <BtnGhost onClick={() => decide('REJECT')}>Reject</BtnGhost>
      </div>
      {err && <div role="alert" style={{ color: 'var(--err, #b91c1c)', fontSize: 13, marginTop: 6 }}>{err}</div>}
    </div>
  );
}

// ── TX-03: tax and deduction settings, declaration approvals, admin regime ──

type Api = ReturnType<typeof financeAdminApi>;

function Check({ label, checked, onChange, indent, hint }: { label: string; checked: boolean; onChange: (v: boolean) => void; indent?: boolean; hint?: string }) {
  return (
    <label style={{ display: 'block', fontSize: 13, color: 'var(--txt)', margin: '6px 0', marginLeft: indent ? 24 : 0 }}>
      <input type="checkbox" checked={checked} onChange={e => onChange(e.target.checked)} /> {label}
      {hint && <span style={{ display: 'block', ...muted, marginLeft: 22 }}>{hint}</span>}
    </label>
  );
}

function NumberField({ label, value, min, max, onChange }: { label: string; value: number; min: number; max?: number; onChange: (n: number) => void }) {
  return <Field label={label}><input type="number" min={min} max={max} style={{ ...inputStyle, width: 120 }} value={value} onChange={e => onChange(Number(e.target.value))} /></Field>;
}

function TaxSettingsCard({ api }: { api: Api }) {
  const [rev, setRev] = useState(0);
  const { data } = useLoad(() => api.taxSettings(), [api, rev]);
  const [s, setS] = useState<TaxSettings | null>(null);
  const [msg, setMsg] = useState<string | null>(null);
  const [warnings, setWarnings] = useState<string[]>([]);
  useEffect(() => { if (data) setS(data); }, [data]);
  if (!s) return <Card title="Tax and deduction settings"><div style={muted}>Loading…</div></Card>;
  const set = <K extends keyof TaxSettings>(k: K, v: TaxSettings[K]) => setS(prev => (prev ? { ...prev, [k]: v } : prev));
  const dayOk = s.monthlyCutoffDay >= 1 && s.monthlyCutoffDay <= 28;
  const save = async () => {
    setMsg(null); setWarnings([]);
    try { const r = await api.saveTaxSettings(s); setWarnings(r.warnings); setMsg('Saved'); setRev(x => x + 1); }
    catch (e) { setMsg(e instanceof Error ? e.message : 'Failed'); }
  };
  return (
    <Card title="Tax and deduction settings">
      <strong style={{ color: 'var(--txt)' }}>Income tax declarations</strong>
      <div style={{ display: 'flex', gap: 16, flexWrap: 'wrap', margin: '8px 0' }}>
        <NumberField label="Monthly cut-off day (1 to 28)" value={s.monthlyCutoffDay} min={1} max={28} onChange={n => set('monthlyCutoffDay', n)} />
        <NumberField label="New joiners can declare within (days)" value={s.newJoinerDeclarationDays} min={0} onChange={n => set('newJoinerDeclarationDays', n)} />
        <Field label="New joiner final cut-off"><input type="date" style={inputStyle} value={s.newJoinerDeclarationFinalCutoff ?? ''} onChange={e => set('newJoinerDeclarationFinalCutoff', e.target.value || null)} /></Field>
      </div>
      <div style={muted}>Declarations made after the monthly cut-off day count from the next month&apos;s TDS. The financial-year cut-off is the Investment Declaration window&apos;s close date under Windows.</div>
      <Check label="Require approval for any change to declarations submitted before the cut-off" checked={s.requireApprovalForChanges} onChange={v => set('requireApprovalForChanges', v)} />
      <Check label="Allow employees to submit declarations after the cut-off" checked={s.allowLateDeclarations} onChange={v => set('allowLateDeclarations', v)} />
      {s.allowLateDeclarations && <Check indent label="Require approval for late declarations" checked={s.requireApprovalForLate} onChange={v => set('requireApprovalForLate', v)} />}
      <Check label="Send reminder emails" checked={s.remindersEnabled} onChange={v => set('remindersEnabled', v)}
        hint="Reminds employees of an approaching cut-off, emails the payroll admin about pending items, and emails the employee when a declaration or proof is approved or rejected." />

      <strong style={{ color: 'var(--txt)', display: 'block', marginTop: 14 }}>Proofs</strong>
      <Check label="Employees must submit proof of declarations" checked={s.proofsRequired} onChange={v => set('proofsRequired', v)}
        hint={s.proofsRequired ? undefined : 'Declared amounts count without proof, and the proof window is for information only.'} />
      <div style={muted}>The proof cut-off date is the Proof Submission window&apos;s close date under Windows.</div>

      <strong style={{ color: 'var(--txt)', display: 'block', marginTop: 14 }}>Tax regime</strong>
      <Check label="Allow employees to opt in/out of the new regime" checked={s.allowRegimeChoice} onChange={v => set('allowRegimeChoice', v)}
        hint={s.allowRegimeChoice ? undefined : 'Only the admin can set an employee\u2019s regime; the employee sees it read-only.'} />
      <div style={{ display: 'flex', gap: 16, flexWrap: 'wrap', margin: '8px 0' }}>
        <NumberField label="New joiners can choose within (days)" value={s.newJoinerRegimeDays} min={0} onChange={n => set('newJoinerRegimeDays', n)} />
        <Field label="New joiner regime final cut-off"><input type="date" style={inputStyle} value={s.newJoinerRegimeFinalCutoff ?? ''} onChange={e => set('newJoinerRegimeFinalCutoff', e.target.value || null)} /></Field>
      </div>
      <div style={muted}>The regime cut-off for existing employees is the Tax Regime Change window under Windows.</div>

      <strong style={{ color: 'var(--txt)', display: 'block', marginTop: 14 }}>Professional Tax</strong>
      <Check label="Professional Tax applies" checked={s.professionalTaxEnabled} onChange={v => set('professionalTaxEnabled', v)}
        hint={s.professionalTaxEnabled ? undefined : 'Process Payroll calculates no PT; the PT override tab and the PT card in Payroll Outcome are hidden.'} />

      <div style={{ marginTop: 14 }}><BtnPrimary onClick={save} disabled={!dayOk}>Save settings</BtnPrimary></div>
      {!dayOk && <div role="alert" style={{ color: 'var(--err, #b91c1c)', fontSize: 13, marginTop: 6 }}>The monthly cut-off day must be between 1 and 28.</div>}
      {warnings.map(w => <div key={w} role="status" style={{ color: 'var(--warn, #b45309)', fontSize: 13, marginTop: 6 }}>{w}</div>)}
      {msg && <div role="status" style={{ ...muted, marginTop: 6 }}>{msg}</div>}
    </Card>
  );
}

function ApprovalQueue({ api }: { api: Api }) {
  const [rev, setRev] = useState(0);
  const [comment, setComment] = useState<Record<string, string>>({});
  const [err, setErr] = useState<string | null>(null);
  const { data } = useLoad<ApprovalRow[]>(() => api.approvals(), [api, rev]);
  if (!data || data.length === 0) return null;
  const decide = async (id: string, approve: boolean) => {
    setErr(null);
    try { await api.decideApproval(id, { approve, comment: comment[id] }); setRev(x => x + 1); }
    catch (e) { setErr(e instanceof Error ? e.message : 'Failed'); }
  };
  return (
    <Card title="Declarations waiting for approval">
      {err && <div role="alert" style={{ color: 'var(--err, #b91c1c)', fontSize: 13, marginBottom: 8 }}>{err}</div>}
      {data.map(r => (
        <div key={r.declarationId} style={{ padding: '10px 0', borderTop: '1px solid var(--line)' }}>
          <div style={{ color: 'var(--txt)' }}>
            <strong>{r.employeeName}</strong> ({r.employeeCode}) · {CATEGORY_LABEL[r.category]} · {r.name} · {fmtCurrency(r.amount)}
            {r.late && <span style={{ color: 'var(--warn, #b45309)' }}> · late</span>}
          </div>
          <div style={muted}>
            {r.status === 'PENDING' ? 'New declaration' : r.pendingDelete ? 'Requested deletion' : `Requested change to ${r.pendingName} · ${fmtCurrency(r.pendingAmount ?? 0)}`}
          </div>
          <div style={{ display: 'flex', gap: 8, flexWrap: 'wrap', marginTop: 8 }}>
            <input aria-label="Comment" placeholder="Comment (required to reject)" value={comment[r.declarationId] ?? ''} onChange={e => setComment(c => ({ ...c, [r.declarationId]: e.target.value }))} style={{ ...inputStyle, flex: '2 1 220px', width: 'auto' }} />
            <BtnPrimary onClick={() => decide(r.declarationId, true)}>Approve</BtnPrimary>
            <BtnGhost onClick={() => decide(r.declarationId, false)}>Reject</BtnGhost>
          </div>
        </div>
      ))}
    </Card>
  );
}

/** Set one employee's regime on their behalf: the only way when employees may not choose themselves. */
function AdminRegime({ api, uid }: { api: Api; uid: string }) {
  const [rev, setRev] = useState(0);
  const [msg, setMsg] = useState<string | null>(null);
  const { data } = useLoad(() => api.regimeOf(uid), [api, uid, rev]);
  if (!data) return null;
  const set = async (r: 'OLD' | 'NEW') => {
    setMsg(null);
    try { await api.setRegime(uid, r); setMsg('Regime updated'); setRev(x => x + 1); }
    catch (e) { setMsg(e instanceof Error ? e.message : 'Failed'); }
  };
  return (
    <Card title="Tax regime">
      <div style={{ color: 'var(--txt)', marginBottom: 8 }}>
        {data.regime === 'OLD' ? 'Old Regime' : 'New Regime'}{!data.canChoose && <span style={muted}> · employees cannot change this themselves</span>}
      </div>
      <div style={{ display: 'flex', gap: 8, flexWrap: 'wrap' }}>
        <BtnGhost onClick={() => set('NEW')} disabled={data.regime === 'NEW'}>Set New Regime</BtnGhost>
        <BtnGhost onClick={() => set('OLD')} disabled={data.regime === 'OLD'}>Set Old Regime</BtnGhost>
        <BtnGhost onClick={async () => { setMsg(null); try { await api.unlockRegime(uid); setMsg('Regime change unlocked for this employee (one time).'); } catch (e) { setMsg(e instanceof Error ? e.message : 'Failed'); } }}>Unlock tax regime change</BtnGhost>
      </div>
      {msg && <div role="status" style={{ ...muted, marginTop: 8 }}>{msg}</div>}
    </Card>
  );
}

// ── configuration (F17 + F13 publish + F14 partners) ────────────────────────

const today = () => new Date().toISOString().slice(0, 10);
const curFy = () => { const n = new Date(); return n.getMonth() >= 3 ? n.getFullYear() : n.getFullYear() - 1; };

function Configuration({ api }: { api: ReturnType<typeof financeAdminApi> }) {
  return (
    <>
      <TaxSettingsCard api={api} />
      <WindowsCard api={api} />
      <FormAndDueDate api={api} />
      <PartnersCard api={api} />
      <RulesCard api={api} />
    </>
  );
}

function Card({ title, children }: { title: string; children: ReactNode }) {
  return <div style={{ ...panelStyle, padding: '16px 20px', marginBottom: 18 }}><SectionHead title={title} />{children}</div>;
}

function WindowsCard({ api }: { api: ReturnType<typeof financeAdminApi> }) {
  const [rev, setRev] = useState(0);
  const [msg, setMsg] = useState<string | null>(null);
  const { data } = useLoad(() => api.windows(), [api, rev]);
  const [form, setForm] = useState<Record<string, { opensOn: string; closesOn: string; monthly: boolean }>>({
    DECLARATION: { opensOn: today(), closesOn: today(), monthly: true }, PROOF: { opensOn: today(), closesOn: today(), monthly: false }, REGIME: { opensOn: today(), closesOn: today(), monthly: false },
  });
  useEffect(() => { data?.forEach(w => w.opensOn && w.closesOn && setForm(f => ({ ...f, [w.kind]: { opensOn: w.opensOn!, closesOn: w.closesOn!, monthly: w.monthly } }))); }, [data]);
  const save = async (kind: 'DECLARATION' | 'PROOF' | 'REGIME') => {
    setMsg(null);
    try {
      await (kind === 'REGIME' ? api.setRegimeWindow(form.REGIME) : api.setWindow(kind, form[kind]));
      // best practice (not a block): leave at least 30 days between the declaration and proof cut-offs
      const gap = (new Date(form.PROOF.closesOn).getTime() - new Date(form.DECLARATION.closesOn).getTime()) / 86400000;
      setMsg(kind !== 'REGIME' && gap < 30 ? 'Saved. Best practice: set the proof cut-off at least 30 days after the declaration cut-off.' : 'Saved');
      setRev(r => r + 1);
    }
    catch (e) { setMsg(e instanceof Error ? e.message : 'Failed'); }
  };
  return (
    <Card title="Windows">
      {(['DECLARATION', 'PROOF', 'REGIME'] as const).map(k => (
        <div key={k} style={{ display: 'flex', gap: 12, alignItems: 'flex-end', flexWrap: 'wrap', marginBottom: 12 }}>
          <strong style={{ width: 170, color: 'var(--txt)' }}>{k === 'DECLARATION' ? 'Investment Declaration (FY cut-off)' : k === 'PROOF' ? 'Proof Submission (proof cut-off)' : 'Tax Regime Change (existing employees)'}</strong>
          <Field label="Opens"><input type="date" style={inputStyle} value={form[k].opensOn} onChange={e => setForm(f => ({ ...f, [k]: { ...f[k], opensOn: e.target.value } }))} /></Field>
          <Field label="Closes"><input type="date" style={inputStyle} value={form[k].closesOn} onChange={e => setForm(f => ({ ...f, [k]: { ...f[k], closesOn: e.target.value } }))} /></Field>
          <BtnPrimary onClick={() => save(k)}>Save</BtnPrimary>
        </div>
      ))}
      {msg && <div role="status" style={muted}>{msg}</div>}
    </Card>
  );
}

function FormAndDueDate({ api }: { api: ReturnType<typeof financeAdminApi> }) {
  const [fy, setFy] = useState(curFy());
  const [rev, setRev] = useState(0);
  const [due, setDue] = useState('');
  const [msg, setMsg] = useState<string | null>(null);
  const st = useLoad(() => api.form130Status(fy), [api, fy, rev]);
  const saved = useLoad(() => api.getDueDate(fy), [api, fy, rev]);
  useEffect(() => { if (saved.data) setDue(saved.data.dueDate ?? ''); }, [saved.data]);
  const act = async (fn: () => Promise<unknown>, ok: string) => { setMsg(null); try { await fn(); setMsg(ok); setRev(r => r + 1); } catch (e) { setMsg(e instanceof Error ? e.message : 'Failed'); } };
  return (
    <Card title="Form 130 and ITR due date">
      <select value={fy} onChange={e => setFy(Number(e.target.value))} aria-label="Financial year" style={{ padding: 8, borderRadius: 6, marginBottom: 12 }}>
        {[curFy(), curFy() - 1].map(y => <option key={y} value={y}>FY {y}-{String(y + 1).slice(2)}</option>)}
      </select>
      {st.data && (
        <div style={{ ...muted, marginBottom: 10 }}>
          {st.data.published ? `Published on ${fmtDate(st.data.publishedOn)}.` : 'Not published.'} {st.data.ready} of {st.data.employees} employees can download; {st.data.missingPan} have no PAN on file and cannot (their forms can't be locked).
        </div>
      )}
      <div style={{ display: 'flex', gap: 12, flexWrap: 'wrap', alignItems: 'flex-end' }}>
        <BtnPrimary onClick={() => act(() => api.publishForm130(fy), 'Published. Employees were notified.')}>{st.data?.published ? 'Publish again and notify' : 'Publish Form 130 and notify'}</BtnPrimary>
        <Field label="ITR due date"><input type="date" style={inputStyle} value={due} onChange={e => setDue(e.target.value)} /></Field>
        <BtnGhost onClick={() => act(() => api.setDueDate(fy, due), 'Due date saved')} disabled={!due}>Save due date</BtnGhost>
      </div>
      {msg && <div role="status" style={{ ...muted, marginTop: 10 }}>{msg}</div>}
    </Card>
  );
}

const blankPartner = { kind: 'FILING', name: '', url: 'https://', description: '', steps: '', couponCode: '', featured: false, enabled: true } as const;

function PartnersCard({ api }: { api: ReturnType<typeof financeAdminApi> }) {
  const [rev, setRev] = useState(0);
  const [edit, setEdit] = useState<Partial<Partner> | null>(null);
  const [msg, setMsg] = useState<string | null>(null);
  const { data } = useLoad<Partner[]>(() => api.partners(), [api, rev]);
  const run = async (fn: () => Promise<unknown>) => { setMsg(null); try { await fn(); setEdit(null); setRev(r => r + 1); } catch (e) { setMsg(e instanceof Error ? e.message : 'Failed'); } };
  return (
    <Card title="Tax filing and tax saving partners">
      {data?.length === 0 && <div style={muted}>No partners yet. Until you add and turn one on, the Tax Filing and Tax Saving Investment tabs tell employees that no partners are available.</div>}
      {data?.map(p => (
        <div key={p.id} style={{ display: 'flex', justifyContent: 'space-between', gap: 12, padding: '8px 0', borderTop: '1px solid var(--line)' }}>
          <div style={{ color: 'var(--txt)' }}>{p.name} <span style={muted}>· {p.kind === 'FILING' ? 'Filing' : 'Saving'}{p.couponCode ? ` · ${p.couponCode}` : ''}</span></div>
          <div style={{ display: 'flex', gap: 8 }}>
            <BtnGhost onClick={() => run(() => api.savePartner({ ...p, enabled: !p.enabled }))}>{p.enabled ? 'Turn off' : 'Turn on'}</BtnGhost>
            <BtnGhost onClick={() => setEdit(p)}>Edit</BtnGhost>
            <BtnGhost onClick={() => run(() => api.deletePartner(p.id))}>Delete</BtnGhost>
          </div>
        </div>
      ))}
      {edit ? (
        <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(220px, 1fr))', gap: 12, marginTop: 14 }}>
          <Field label="Type"><select style={inputStyle} value={edit.kind} onChange={e => setEdit({ ...edit, kind: e.target.value as Partner['kind'] })}><option value="FILING">Tax filing</option><option value="SAVING">Tax saving</option></select></Field>
          <Field label="Name"><input style={inputStyle} value={edit.name ?? ''} onChange={e => setEdit({ ...edit, name: e.target.value })} /></Field>
          <Field label="Link (https)"><input style={inputStyle} value={edit.url ?? ''} onChange={e => setEdit({ ...edit, url: e.target.value })} /></Field>
          <Field label="Coupon code"><input style={inputStyle} value={edit.couponCode ?? ''} onChange={e => setEdit({ ...edit, couponCode: e.target.value })} /></Field>
          <Field label="Description"><input style={inputStyle} value={edit.description ?? ''} onChange={e => setEdit({ ...edit, description: e.target.value })} /></Field>
          <Field label="Steps (one per line)"><textarea style={inputStyle} rows={3} value={edit.steps ?? ''} onChange={e => setEdit({ ...edit, steps: e.target.value })} /></Field>
          <label style={{ fontSize: 13 }}><input type="checkbox" checked={!!edit.featured} onChange={e => setEdit({ ...edit, featured: e.target.checked })} /> Featured</label>
          <label style={{ fontSize: 13 }}><input type="checkbox" checked={edit.enabled !== false} onChange={e => setEdit({ ...edit, enabled: e.target.checked })} /> Enabled</label>
          <div style={{ display: 'flex', gap: 8 }}>
            <BtnPrimary onClick={() => run(() => api.savePartner(edit as Partner))}>Save partner</BtnPrimary>
            <BtnGhost onClick={() => setEdit(null)}>Cancel</BtnGhost>
          </div>
        </div>
      ) : <div style={{ marginTop: 12 }}><BtnGhost onClick={() => setEdit({ ...blankPartner })}>+ Add partner</BtnGhost></div>}
      {msg && <div role="alert" style={{ color: 'var(--err, #b91c1c)', fontSize: 13, marginTop: 8 }}>{msg}</div>}
    </Card>
  );
}

function RulesCard({ api }: { api: ReturnType<typeof financeAdminApi> }) {
  const [fy, setFy] = useState(curFy());
  const [regime, setRegime] = useState<'OLD' | 'NEW'>('NEW');
  const { data, error } = useLoad<TaxRules>(() => api.rules(fy, regime), [api, fy, regime]);
  const [r, setR] = useState<TaxRules | null>(null);
  const [msg, setMsg] = useState<string | null>(null);
  useEffect(() => setR(data ?? null), [data]);
  const setSlab = (i: number, patch: Partial<Slab>) => r && setR({ ...r, slabs: r.slabs.map((s, x) => (x === i ? { ...s, ...patch } : s)) });
  const num = (v: string) => (v === '' ? 0 : Number(v));
  return (
    <Card title="Tax slabs and rebate">
      <div style={{ display: 'flex', gap: 12, marginBottom: 12 }}>
        <select value={fy} onChange={e => setFy(Number(e.target.value))} aria-label="Financial year" style={{ padding: 8, borderRadius: 6 }}>
          {[curFy() + 1, curFy(), curFy() - 1].map(y => <option key={y} value={y}>FY {y}-{String(y + 1).slice(2)}</option>)}
        </select>
        <select value={regime} onChange={e => setRegime(e.target.value as 'OLD' | 'NEW')} aria-label="Regime" style={{ padding: 8, borderRadius: 6 }}>
          <option value="NEW">New regime</option><option value="OLD">Old regime</option>
        </select>
      </div>
      {!r ? <Status error={error} /> : (
        <>
          <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(180px, 1fr))', gap: 12, marginBottom: 12 }}>
            <Field label="Standard deduction"><input type="number" style={inputStyle} value={r.standardDeduction} onChange={e => setR({ ...r, standardDeduction: num(e.target.value) })} /></Field>
            <Field label="87A rebate up to income"><input type="number" style={inputStyle} value={r.rebateThreshold} onChange={e => setR({ ...r, rebateThreshold: num(e.target.value) })} /></Field>
            <Field label="87A maximum rebate"><input type="number" style={inputStyle} value={r.rebateMax} onChange={e => setR({ ...r, rebateMax: num(e.target.value) })} /></Field>
            <Field label="Cess (0.04 = 4%)"><input type="number" step="0.01" style={inputStyle} value={r.cessRate} onChange={e => setR({ ...r, cessRate: num(e.target.value) })} /></Field>
          </div>
          <table style={{ width: '100%', borderCollapse: 'collapse', marginBottom: 10 }}>
            <thead><tr>{['From', 'To (blank = no limit)', 'Rate (0.05 = 5%)', ''].map(h => <th key={h} style={thStyle}>{h}</th>)}</tr></thead>
            <tbody>{r.slabs.map((s, i) => (
              <tr key={i}>
                <td style={tdStyle}><input type="number" style={inputStyle} value={s.from} onChange={e => setSlab(i, { from: num(e.target.value) })} /></td>
                <td style={tdStyle}><input type="number" style={inputStyle} value={s.to ?? ''} onChange={e => setSlab(i, { to: e.target.value === '' ? null : Number(e.target.value) })} /></td>
                <td style={tdStyle}><input type="number" step="0.01" style={inputStyle} value={s.rate} onChange={e => setSlab(i, { rate: num(e.target.value) })} /></td>
                <td style={tdStyle}><BtnGhost onClick={() => setR({ ...r, slabs: r.slabs.filter((_, x) => x !== i) })}>Remove</BtnGhost></td>
              </tr>
            ))}</tbody>
          </table>
          <div style={{ display: 'flex', gap: 10 }}>
            <BtnGhost onClick={() => setR({ ...r, slabs: [...r.slabs, { from: r.slabs.at(-1)?.to ?? 0, to: null, rate: 0 }] })}>+ Add slab</BtnGhost>
            <BtnPrimary onClick={async () => { setMsg(null); try { setR(await api.saveRules(r)); setMsg('Saved. Applies to the next calculation.'); } catch (e) { setMsg(e instanceof Error ? e.message : 'Failed'); } }}>Save rules</BtnPrimary>
          </div>
          <div style={{ ...muted, marginTop: 8 }}>Slabs must start at 0 and join up; only the last slab has no upper limit. Surcharge bands are not editable here.</div>
          {msg && <div role="status" style={{ ...muted, marginTop: 6 }}>{msg}</div>}
        </>
      )}
    </Card>
  );
}

// ── audit log (F18) ─────────────────────────────────────────────────────────

function AuditLog({ api }: { api: ReturnType<typeof financeAdminApi> }) {
  const [action, setAction] = useState('');
  const [emp, setEmp] = useState('');
  const actions = useLoad(() => api.auditActions(), [api]);
  const people = useLoad(() => api.employees(''), [api]);
  const { data, error } = useLoad(() => api.auditLog({ action, employeeId: emp || undefined }), [api, action, emp]);
  return (
    <>
      <div style={{ display: 'flex', gap: 12, flexWrap: 'wrap', marginBottom: 16 }}>
        <select value={action} onChange={e => setAction(e.target.value)} aria-label="Action" style={{ padding: 8, borderRadius: 6 }}>
          <option value="">All finance actions</option>
          {actions.data?.actions.map(a => <option key={a} value={a}>{a.replace(/_/g, ' ').toLowerCase()}</option>)}
        </select>
        <div style={{ minWidth: 260 }}><EmployeePicker value={emp} onChange={setEmp} options={(people.data ?? []).map(p => ({ id: p.id, label: `${p.name} (${p.code})` }))} /></div>
        {emp && <BtnGhost onClick={() => setEmp('')}>Clear employee</BtnGhost>}
      </div>
      {!action && !emp && <div style={{ ...muted, marginBottom: 12 }}>Views of unmasked bank and ID details are recorded too. To see them, choose "user sensitive data viewed" or an employee.</div>}
      <div style={{ ...panelStyle, overflowX: 'auto' }}>
        <table style={{ width: '100%', borderCollapse: 'collapse' }}>
          <thead><tr>{['When', 'Action', 'By', 'Employee', 'Change'].map(h => <th key={h} style={thStyle}>{h}</th>)}</tr></thead>
          <tbody>
            {data?.map(r => (
              <tr key={r.id}>
                <td style={tdStyle}>{fmtDateTime(r.at)}</td><td style={tdStyle}>{r.action.replace(/_/g, ' ').toLowerCase()}</td>
                <td style={tdStyle}>{r.actor ?? '-'}</td><td style={tdStyle}>{r.employee ?? '-'}</td>
                <td style={{ ...tdStyle, fontFamily: 'monospace', fontSize: 12 }}>{r.after ?? ''}</td>
              </tr>
            ))}
            {data?.length === 0 && <tr><td style={tdStyle} colSpan={5}>No entries.</td></tr>}
          </tbody>
        </table>
        {!data && <div style={{ padding: 16 }}><Status error={error} /></div>}
      </div>
    </>
  );
}
