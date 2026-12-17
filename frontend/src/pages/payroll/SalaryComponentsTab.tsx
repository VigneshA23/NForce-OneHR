import { useEffect, useState } from 'react';
import { Plus, Pencil, Ban, CheckCircle2, ArrowUp, ArrowDown, Check, Receipt, ListOrdered, Landmark } from 'lucide-react';
import { ActionDock } from '../../components/ActionDock';
import { TabBar, type TabDef } from '../../components/TabBar';
import { useAuthStore } from '../../store/authStore';
import { useToast } from '../../context/ToastContext';
import { payrollApi, type SalaryComponentCatalogResponse } from '../../api/payroll';
import {
  panelStyle, thStyle, tdStyle, EmptyRow, Drawer, FormRow, labelStyle, inputStyle,
  BtnPrimary, BtnGhost, SectionHead, FilterBar, WithFaqPanel, type FaqItem,
} from './payrollShared';

const FAQ_ITEMS: FaqItem[] = [
  { q: 'What’s the difference between the three tabs here?', a: 'Components is the master catalog - create, edit, activate or deactivate. Order of Components sets the sequence components print in. Accounting Code records an optional ledger/GL reference per component.' },
  { q: 'What does "Shown on Payslip" actually control?', a: "When off, that component is left off the generated payslip PDF entirely - even though it still counts toward CTC and still appears in the salary structure. Useful for internal-only deductions you don't want an employee to see as a line item." },
  { q: 'What does the Order of Components sequence actually affect?', a: 'The order components print in everywhere a component list is shown - payslip, pay register, reports and salary breakup. Drag the arrows into the order you want, then Save Order; it only takes effect once saved.' },
  { q: 'Can I change a component’s type after creating it?', a: 'No - Component Type is fixed once a component exists (shown read-only in the Edit drawer). If you got it wrong, deactivate it and create a new one instead; a component already used by a structure or a processed payroll run can’t be deleted.' },
  { q: 'What is Accounting Code used for?', a: 'Just a reference ledger/GL code for your own accounting system - this app doesn’t validate or sync it against anything external.' },
];

const TYPE_LABEL: Record<string, string> = {
  EARNING: 'Earning', AD_HOC_EARNING: 'Ad-hoc Earning', DEDUCTION: 'Deduction',
  AD_HOC_DEDUCTION: 'Ad-hoc Deduction', REIMBURSEMENT: 'Reimbursement', CONTRIBUTION: 'Contribution',
};

interface ComponentForm {
  name: string; type: string; taxable: boolean; taxSection: string;
  exemptNewRegime: boolean; paidOutsideAnnual: boolean; includeInTax: boolean;
  includedInCtc: boolean; shownOnPayslip: boolean; prorateOnLop: boolean; active: boolean;
}

/** TX-01: only these types can also be exempt under the new regime. TX-02: only these can be paid outside the annual salary. */
const NEW_REGIME_TYPES = ['EARNING', 'REIMBURSEMENT', 'DEDUCTION'];
const OUTSIDE_ANNUAL_TYPES = ['EARNING', 'REIMBURSEMENT', 'AD_HOC_EARNING'];

function emptyForm(): ComponentForm {
  return { name: '', type: 'EARNING', taxable: true, taxSection: '', exemptNewRegime: false, paidOutsideAnnual: false, includeInTax: true, includedInCtc: true, shownOnPayslip: true, prorateOnLop: true, active: true };
}

/** What gets saved: the flags that do not apply to the chosen type are cleared, so the server never sees an impossible combination. */
function normalised(f: ComponentForm): ComponentForm {
  const paidOutsideAnnual = f.type === 'AD_HOC_EARNING' ? true : OUTSIDE_ANNUAL_TYPES.includes(f.type) && f.paidOutsideAnnual;
  return {
    ...f, paidOutsideAnnual, includeInTax: paidOutsideAnnual ? f.includeInTax : true,
    exemptNewRegime: !f.taxable && NEW_REGIME_TYPES.includes(f.type) && f.exemptNewRegime,
  };
}

function Opt({ on, locked, title, hint, onToggle }: { on: boolean; locked?: boolean; title: string; hint?: string; onToggle: () => void }) {
  return (
    <button type="button" role="switch" aria-checked={on} aria-disabled={locked} disabled={locked} className={`nf-pr-opt${on ? ' is-on' : ''}`} onClick={onToggle}>
      <span className="nf-pr-opt-box">{on && <Check size={13} />}</span>
      <span>
        <span className="nf-pr-opt-title">{title}</span>
        {hint && <span className="nf-pr-opt-hint">{hint}</span>}
      </span>
    </button>
  );
}

const NOTE_STYLE = { fontSize: 12, color: 'var(--warn, #b45309)', margin: '4px 2px 8px', lineHeight: 1.45 } as const;

function fromExisting(c: SalaryComponentCatalogResponse): ComponentForm {
  return {
    name: c.name, type: c.type, taxable: c.taxable, taxSection: c.taxSection ?? '',
    exemptNewRegime: c.exemptNewRegime ?? false, paidOutsideAnnual: c.paidOutsideAnnual ?? false, includeInTax: c.includeInTax ?? true,
    includedInCtc: c.includedInCtc, shownOnPayslip: c.shownOnPayslip, prorateOnLop: c.prorateOnLop, active: c.active,
  };
}

/** Keka's "Edit Salary Component" right drawer (§1.4) - a grey read-only COMPONENT TYPE block
 * (type can't change once a component exists; it's a free choice only while creating), an Enabled
 * toggle, then the component's own fields as a checklist. */
function ComponentDrawer({ title, initial, isNew, onClose, onSubmit }: {
  title: string; initial: ComponentForm; isNew: boolean; onClose: () => void; onSubmit: (form: ComponentForm) => Promise<void>;
}) {
  const [form, setForm] = useState(initial);
  const [submitting, setSubmitting] = useState(false);
  const valid = !!form.name.trim();

  async function submit() {
    if (!valid) return;
    setSubmitting(true);
    try { await onSubmit(normalised(form)); onClose(); } finally { setSubmitting(false); }
  }

  return (
    <Drawer
      title={title}
      subtitle="Set how this component behaves in CTC, tax and payslips."
      onClose={onClose}
      readOnlyBlock={!isNew ? (
        <div><div style={labelStyle}>Component Type</div><div style={{ fontSize: 14, fontWeight: 700, color: 'var(--txt)' }}>{TYPE_LABEL[form.type] ?? form.type}</div></div>
      ) : undefined}
      footer={(
        <>
          <BtnGhost onClick={onClose}>Discard</BtnGhost>
          <BtnPrimary onClick={submit} disabled={!valid || submitting}>{submitting ? 'Saving…' : isNew ? 'Create' : 'Update'}</BtnPrimary>
        </>
      )}
    >
      {!isNew && (
        <div className="nf-pr-dsec">
          <button type="button" role="switch" aria-checked={form.active} className={`nf-pr-opt${form.active ? ' is-on' : ''}`} onClick={() => setForm(f => ({ ...f, active: !f.active }))}>
            <span className="nf-pr-opt-box">{form.active && <Check size={13} />}</span>
            <span>
              <span className="nf-pr-opt-title">{form.active ? 'This component is enabled' : 'This component is disabled'}</span>
              <span className="nf-pr-opt-hint">Disabled components are hidden from new structures.</span>
            </span>
          </button>
        </div>
      )}
      <div className="nf-pr-dsec-title">Basics</div>
      <FormRow>
        <label style={labelStyle}>Component Name</label>
        <input value={form.name} onChange={e => setForm(f => ({ ...f, name: e.target.value }))} style={inputStyle} placeholder="e.g. HRA" />
      </FormRow>
      {isNew && (
        <FormRow>
          <label style={labelStyle}>Component Type</label>
          <select value={form.type} onChange={e => setForm(f => ({ ...f, type: e.target.value }))} style={inputStyle}>
            {Object.entries(TYPE_LABEL).map(([val, label]) => <option key={val} value={val}>{label}</option>)}
          </select>
        </FormRow>
      )}
      <FormRow>
        <label style={labelStyle}>Tax Section <span style={{ color: 'var(--txt-dim)', fontWeight: 400, textTransform: 'none', letterSpacing: 0 }}>(Optional)</span></label>
        <input value={form.taxSection} onChange={e => setForm(f => ({ ...f, taxSection: e.target.value }))} style={inputStyle} placeholder="e.g. 10(13A)" />
      </FormRow>

      <div className="nf-pr-dsec-title" style={{ marginTop: 22 }}>Characteristics</div>
      <div className="nf-pr-opts">
        {/* TX-01: the stored Taxable flag, inverted for display */}
        <Opt on={!form.taxable} title="This component is tax exempted (non-taxable)" hint="Left out of taxable income under the old regime."
          onToggle={() => setForm(f => ({ ...f, taxable: !f.taxable, exemptNewRegime: f.taxable ? f.exemptNewRegime : false }))} />
        {!form.taxable && NEW_REGIME_TYPES.includes(form.type) && (
          <Opt on={form.exemptNewRegime} title="This component is also exempted under New tax regime"
            onToggle={() => setForm(f => ({ ...f, exemptNewRegime: !f.exemptNewRegime }))} />
        )}
        {!form.taxable && NEW_REGIME_TYPES.includes(form.type) && form.exemptNewRegime && (
          <div role="note" style={NOTE_STYLE}>Only allowances covered by Rule 2BB(3) (e.g. children's education, transport between home and office, special compensatory allowances) are exempt under the new regime. Check eligibility before enabling.</div>
        )}
        {/* TX-02: paid outside the annual salary */}
        {OUTSIDE_ANNUAL_TYPES.includes(form.type) && (
          <Opt on={form.type === 'AD_HOC_EARNING' || form.paidOutsideAnnual} locked={form.type === 'AD_HOC_EARNING'} title="Paid outside the annual salary"
            hint={form.type === 'AD_HOC_EARNING' ? 'Always on for ad-hoc earnings.' : 'Bonus, one-time payouts and some allowances: counted in the month they are paid, never projected.'}
            onToggle={() => setForm(f => ({ ...f, paidOutsideAnnual: !f.paidOutsideAnnual }))} />
        )}
        {OUTSIDE_ANNUAL_TYPES.includes(form.type) && (form.type === 'AD_HOC_EARNING' || form.paidOutsideAnnual) && (
          <Opt on={form.includeInTax} title="Include this component in tax computations"
            onToggle={() => setForm(f => ({ ...f, includeInTax: !f.includeInTax }))} />
        )}
        {OUTSIDE_ANNUAL_TYPES.includes(form.type) && (form.type === 'AD_HOC_EARNING' || form.paidOutsideAnnual) && !form.includeInTax && (
          <div role="note" style={NOTE_STYLE}>Only untick this if the payment is not taxable by law.</div>
        )}
        {([
          ['includedInCtc', 'Included in CTC', 'Part of the annual cost to company.'],
          ['shownOnPayslip', 'Shown on payslip', 'Printed as a line on the payslip.'],
          ['prorateOnLop', 'Prorate on LOP', 'Reduced for loss of pay days.'],
        ] as const).map(([key, label, hint]) => (
          <button key={key} type="button" role="switch" aria-checked={form[key]} className={`nf-pr-opt${form[key] ? ' is-on' : ''}`} onClick={() => setForm(f => ({ ...f, [key]: !f[key] }))}>
            <span className="nf-pr-opt-box">{form[key] && <Check size={13} />}</span>
            <span>
              <span className="nf-pr-opt-title">{label}</span>
              <span className="nf-pr-opt-hint">{hint}</span>
            </span>
          </button>
        ))}
      </div>
    </Drawer>
  );
}

/** Keka's "Order of components" screen (§3.8) - a single flat sequence across the whole catalog
 * (not per-category: SalaryComponentService#reorder assigns position = index in whatever list it
 * gets, so this always sends every id, never a filtered subset, to avoid two categories' positions
 * colliding). Up/down arrows instead of drag-and-drop - no DnD library is already a dependency
 * here, and arrows are just as usable for a list this short. */
function OrderOfComponentsPanel({ catalog, onChanged }: { catalog: SalaryComponentCatalogResponse[]; onChanged: () => void }) {
  const token = useAuthStore(s => s.token)!;
  const { showToast } = useToast();
  const [order, setOrder] = useState<SalaryComponentCatalogResponse[]>([]);
  const [saving, setSaving] = useState(false);
  const [dirty, setDirty] = useState(false);

  useEffect(() => {
    setOrder([...catalog].sort((a, b) => a.displayOrder - b.displayOrder || a.name.localeCompare(b.name)));
    setDirty(false);
  }, [catalog]);

  function move(index: number, delta: number) {
    const target = index + delta;
    if (target < 0 || target >= order.length) return;
    setOrder(prev => {
      const next = [...prev];
      [next[index], next[target]] = [next[target], next[index]];
      return next;
    });
    setDirty(true);
  }

  async function save() {
    setSaving(true);
    try {
      await payrollApi.reorderSalaryComponents(order.map(c => c.id), token);
      showToast('success', 'Component order saved');
      setDirty(false);
      onChanged();
    } catch (e) {
      showToast('error', e instanceof Error ? e.message : 'Failed to save order');
    } finally {
      setSaving(false);
    }
  }

  return (
    <div>
      <SectionHead
        icon={ListOrdered}
        title="Order of Components"
        subtitle="This order is used everywhere a component list appears: payslip, pay register, reports and salary breakup."
        action={<BtnPrimary onClick={save} disabled={!dirty || saving}>{saving ? 'Saving…' : 'Save Order'}</BtnPrimary>}
      />
      <div style={panelStyle}>
        <table className="nf-pr-table nf-pr-center-seq" style={{ width: '100%', borderCollapse: 'collapse' }}>
          <thead><tr>{['Sequence', 'Component Name', 'Component Type', ''].map(h => <th key={h} style={thStyle}>{h}</th>)}</tr></thead>
          <tbody>
            {order.map((c, i) => (
              <tr key={c.id}>
                <td style={tdStyle}>{i + 1}</td>
                <td style={tdStyle}>{c.name}</td>
                <td style={tdStyle}>{TYPE_LABEL[c.type] ?? c.type}</td>
                <td style={tdStyle}>
                  <div style={{ display: 'flex', gap: 4 }}>
                    <button type="button" onClick={() => move(i, -1)} disabled={i === 0} aria-label="Move up"
                      style={{ display: 'inline-flex', alignItems: 'center', background: 'var(--raised)', border: '1px solid var(--line2)', borderRadius: 6, padding: 5, cursor: i === 0 ? 'not-allowed' : 'pointer', color: i === 0 ? 'var(--txt-dim)' : 'var(--txt-mut)' }}>
                      <ArrowUp size={13} />
                    </button>
                    <button type="button" onClick={() => move(i, 1)} disabled={i === order.length - 1} aria-label="Move down"
                      style={{ display: 'inline-flex', alignItems: 'center', background: 'var(--raised)', border: '1px solid var(--line2)', borderRadius: 6, padding: 5, cursor: i === order.length - 1 ? 'not-allowed' : 'pointer', color: i === order.length - 1 ? 'var(--txt-dim)' : 'var(--txt-mut)' }}>
                      <ArrowDown size={13} />
                    </button>
                  </div>
                </td>
              </tr>
            ))}
            {order.length === 0 && <EmptyRow cols={4} msg="No salary components yet." />}
          </tbody>
        </table>
      </div>
    </div>
  );
}

/** Keka's "Accounting code" screen (§3.8) - an optional ledger/GL code per component, admin-
 * entered only (no accounting-system integration exists to validate or fetch it from). */
function AccountingCodePanel({ catalog, onChanged }: { catalog: SalaryComponentCatalogResponse[]; onChanged: () => void }) {
  const token = useAuthStore(s => s.token)!;
  const { showToast } = useToast();
  const [drafts, setDrafts] = useState<Record<string, string>>({});
  const [savingId, setSavingId] = useState<string | null>(null);

  function valueFor(c: SalaryComponentCatalogResponse): string {
    return drafts[c.id] ?? c.accountingCode ?? '';
  }

  async function save(c: SalaryComponentCatalogResponse) {
    const value = valueFor(c).trim();
    setSavingId(c.id);
    try {
      await payrollApi.updateSalaryComponent(c.id, { accountingCode: value }, token);
      showToast('success', 'Accounting code saved');
      onChanged();
    } catch (e) {
      showToast('error', e instanceof Error ? e.message : 'Failed to save accounting code');
    } finally {
      setSavingId(null);
    }
  }

  return (
    <div>
      <SectionHead
        icon={Landmark}
        title="Accounting Code"
        subtitle="An optional ledger code per component, for your own accounting system's reference. It is not validated against anything."
      />
      <div style={panelStyle}>
        <table className="nf-pr-table nf-pr-center" style={{ width: '100%', borderCollapse: 'collapse' }}>
          <thead><tr>{['Component Name', 'Component Type', 'Accounting Code', ''].map(h => <th key={h} style={thStyle}>{h}</th>)}</tr></thead>
          <tbody>
            {catalog.map(c => {
              const value = valueFor(c);
              const changed = value !== (c.accountingCode ?? '');
              return (
                <tr key={c.id}>
                  <td style={tdStyle}>{c.name}</td>
                  <td style={tdStyle}>{TYPE_LABEL[c.type] ?? c.type}</td>
                  <td style={tdStyle}>
                    <input
                      value={value} onChange={e => setDrafts(d => ({ ...d, [c.id]: e.target.value }))}
                      style={{ ...inputStyle, maxWidth: 160 }} placeholder="e.g. GL-4010"
                    />
                  </td>
                  <td style={tdStyle}>
                    {changed && <BtnGhost onClick={() => save(c)} disabled={savingId === c.id}>{savingId === c.id ? 'Saving…' : 'Save'}</BtnGhost>}
                  </td>
                </tr>
              );
            })}
            {catalog.length === 0 && <EmptyRow cols={4} msg="No salary components yet." />}
          </tbody>
        </table>
      </div>
    </div>
  );
}

type ComponentView = 'components' | 'order' | 'accounting-code';
const COMPONENT_VIEWS: TabDef<ComponentView>[] = [
  { key: 'components', label: 'Components' },
  { key: 'order', label: 'Order of Components' },
  { key: 'accounting-code', label: 'Accounting Code' },
];

export function SalaryComponentsTab({ catalog, onChanged }: { catalog: SalaryComponentCatalogResponse[]; onChanged: () => void }) {
  const token = useAuthStore(s => s.token)!;
  const { showToast } = useToast();
  const [view, setView] = useState<ComponentView>('components');
  const [showCreate, setShowCreate] = useState(false);
  const [editing, setEditing] = useState<SalaryComponentCatalogResponse | null>(null);
  const [search, setSearch] = useState('');

  async function create(form: ComponentForm) {
    try {
      await payrollApi.createSalaryComponent({ ...form, taxSection: form.taxSection.trim() || undefined }, token);
      showToast('success', 'Component created');
      onChanged();
    } catch (e) {
      showToast('error', e instanceof Error ? e.message : 'Failed to create component');
    }
  }

  async function update(id: string, form: ComponentForm) {
    try {
      await payrollApi.updateSalaryComponent(id, { ...form, taxSection: form.taxSection.trim() || undefined }, token);
      showToast('success', 'Component updated');
      onChanged();
    } catch (e) {
      showToast('error', e instanceof Error ? e.message : 'Failed to update component');
    }
  }

  async function toggleActive(c: SalaryComponentCatalogResponse) {
    try {
      await payrollApi.updateSalaryComponent(c.id, { active: !c.active }, token);
      showToast('success', c.active ? 'Component deactivated' : 'Component activated');
      onChanged();
    } catch (e) {
      showToast('error', e instanceof Error ? e.message : 'Failed to update component');
    }
  }

  const filtered = catalog.filter(c => c.name.toLowerCase().includes(search.trim().toLowerCase()));

  return (
    <>
    <TabBar tabs={COMPONENT_VIEWS} active={view} onChange={setView} className="nf-boxedtabs" ariaLabel="Salary component views" style={{ marginBottom: 18 }} />
    <WithFaqPanel items={FAQ_ITEMS} title="Salary Components Help">
    <div>
      {view === 'order' && <OrderOfComponentsPanel catalog={catalog} onChanged={onChanged} />}
      {view === 'accounting-code' && <AccountingCodePanel catalog={catalog} onChanged={onChanged} />}

      {view === 'components' && (
        <>
      <SectionHead
        icon={Receipt}
        title="Salary Components"
        subtitle="Every earning, deduction, reimbursement and contribution a salary structure can use."
        action={<BtnPrimary onClick={() => setShowCreate(true)}><Plus size={14} style={{ marginRight: 6, verticalAlign: 'text-bottom' }} />Add Component</BtnPrimary>}
      />
      <FilterBar search={search} onSearchChange={setSearch} placeholder="Search component" />
      <div style={panelStyle}>
        <table className="nf-pr-table nf-pr-center nf-pr-compact-th" style={{ width: '100%', borderCollapse: 'collapse', tableLayout: 'fixed', minWidth: 720 }}>
          <thead>
            <tr>
              <th style={{ ...thStyle, width: '20%', whiteSpace: 'normal' }}>Name</th>
              <th style={{ ...thStyle, width: '13%', whiteSpace: 'normal' }}>Type</th>
              <th style={{ ...thStyle, width: '10%', whiteSpace: 'normal' }}>Tax</th>
              <th style={{ ...thStyle, width: '9%', whiteSpace: 'normal' }}>In CTC</th>
              <th style={{ ...thStyle, width: '11%', whiteSpace: 'normal' }}>On Payslip</th>
              <th style={{ ...thStyle, width: '12%', whiteSpace: 'normal' }}>Prorate on LOP</th>
              <th style={{ ...thStyle, width: '10%', whiteSpace: 'normal' }}>Status</th>
              <th style={thStyle} className="nf-dock-cell" />
            </tr>
          </thead>
          <tbody>
            {filtered.map(c => (
              <tr key={c.id}>
                <td style={tdStyle}>{c.name}</td>
                <td style={tdStyle}>{TYPE_LABEL[c.type] ?? c.type}</td>
                <td style={tdStyle}>
                  {c.taxable ? 'Taxable' : c.exemptNewRegime ? 'Exempt (Old + New)' : 'Exempt (Old)'}
                  {c.paidOutsideAnnual && <div style={{ fontSize: 11, color: 'var(--txt-dim)' }}>Outside annual salary{c.includeInTax ? '' : ', not in tax'}</div>}
                </td>
                <td style={tdStyle}>{c.includedInCtc ? 'Yes' : 'No'}</td>
                <td style={tdStyle}>{c.shownOnPayslip ? 'Yes' : 'No'}</td>
                <td style={tdStyle}>{c.prorateOnLop ? 'Yes' : 'No'}</td>
                <td style={tdStyle}>{c.active ? 'Active' : 'Inactive'}</td>
                <td className="nf-dock-cell" style={tdStyle}>
                  <ActionDock items={[
                    { label: 'Edit', icon: Pencil, onClick: () => setEditing(c) },
                    { label: c.active ? 'Deactivate' : 'Activate', icon: c.active ? Ban : CheckCircle2, onClick: () => toggleActive(c) },
                  ]} />
                </td>
              </tr>
            ))}
            {filtered.length === 0 && (
              <EmptyRow cols={8} msg={catalog.length === 0 ? 'No salary components yet - add one above.' : 'No matches for your search.'} />
            )}
          </tbody>
        </table>
      </div>

      {showCreate && (
        <ComponentDrawer title="Add Salary Component" initial={emptyForm()} isNew onClose={() => setShowCreate(false)} onSubmit={create} />
      )}
      {editing && (
        <ComponentDrawer title={`Edit Salary Component - ${editing.name}`} initial={fromExisting(editing)} isNew={false} onClose={() => setEditing(null)} onSubmit={form => update(editing.id, form)} />
      )}
        </>
      )}
    </div>
    </WithFaqPanel>
    </>
  );
}
