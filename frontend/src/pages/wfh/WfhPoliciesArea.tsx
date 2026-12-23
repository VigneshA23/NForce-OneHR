/**
 * WFH-01 / WFH-02: Work From Home policies in Organization Masters (Attendance). Three views:
 *  - Policies: several policies, one of them the org default; create, edit, duplicate, delete.
 *  - Rules: assign a policy by department, location, shift, employment type or grade, through the
 *    shared auto-assignment rules screen (the same one penalization and leave plans use).
 *  - Employees: who is on which policy today and why, individual assignments with dates, and the
 *    history. An individual assignment outranks a rule, and a rule outranks the org default.
 * A request is always checked against the policy in effect on the day it is for.
 */
import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { TabBar } from '../../components/TabBar';
import { TablePagination } from '../../components/TablePagination';
import { usePaged } from '../../components/usePaged';
import { useToast } from '../../context/ToastContext';
import { wfhAssignmentApi, wfhPolicyApi, type WfhAllocation, type WfhEmployeeDetail, type WfhEmployeeRow, type WfhPolicyListItem, type WfhResolution } from '../../api/wfhPolicy';
import type { WfhPolicy } from '../../api/attendanceRequests';
import AssignmentRulesSection from '../penalization/AssignmentRulesSection';
import WfhPolicyEditor, { policyFacts } from './WfhPolicySection';
import {
  Badge, ConfirmDialog, Dialog, DialogActions, FormError, errMsg, fmtDate, hintS, inputS, labelS, primaryBtn, secondaryBtn,
} from '../leave-config/leaveConfigUi';
import './wfhUi.css';
import { openPicker } from '../../utils/openPicker';

const isoDate = (d: Date) => `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`;

const SOURCE_LABEL: Record<string, string> = { ALLOCATION: 'Assigned', RULE: 'Rule', DEFAULT: 'Default' };
function sourceText(source: string | null, ruleName: string | null): string {
  if (!source) return '-';
  return source === 'RULE' && ruleName ? `Rule: ${ruleName}` : SOURCE_LABEL[source];
}
const tone = (source: string | null) => (source === 'ALLOCATION' ? 'info' : source === 'RULE' ? 'ok' : 'dim') as 'info' | 'ok' | 'dim';

function MoreMenu({ label, children }: { label: string; children: (close: () => void) => React.ReactNode }) {
  const [open, setOpen] = useState(false);
  const ref = useRef<HTMLDivElement>(null);
  useEffect(() => {
    if (!open) return;
    const away = (e: MouseEvent) => { if (!ref.current?.contains(e.target as Node)) setOpen(false); };
    const esc = (e: KeyboardEvent) => { if (e.key === 'Escape') setOpen(false); };
    document.addEventListener('mousedown', away); document.addEventListener('keydown', esc);
    return () => { document.removeEventListener('mousedown', away); document.removeEventListener('keydown', esc); };
  }, [open]);
  return (
    <div ref={ref} style={{ position: 'relative' }}>
      <button type="button" className="wfh-btn wfh-more" aria-label={label} aria-haspopup="menu" aria-expanded={open} onClick={() => setOpen((o) => !o)}>...</button>
      {open && <div className="wfh-menu" role="menu">{children(() => setOpen(false))}</div>}
    </div>
  );
}

// ── Policies ───────────────────────────────────────────────────────────────────────────────

function PoliciesView({ token, canConfigure, forceEditable }: { token: string; canConfigure: boolean; forceEditable: boolean }) {
  const { showToast } = useToast();
  const [policies, setPolicies] = useState<WfhPolicyListItem[] | null>(null);
  const [error, setError] = useState('');
  const [editing, setEditing] = useState<{ policy: WfhPolicy | null; template?: WfhPolicy } | null>(null);
  const [deleting, setDeleting] = useState<WfhPolicyListItem | null>(null);

  const load = useCallback(async () => {
    try { setPolicies(await wfhPolicyApi.list(token)); setError(''); } catch (e) { setError(errMsg(e)); }
  }, [token]);
  useEffect(() => { void load(); }, [load]);

  async function makeDefault(p: WfhPolicyListItem) {
    try { await wfhPolicyApi.makeDefault(p.id as string, token); showToast('success', `"${p.name}" is now the default policy`); await load(); }
    catch (e) { showToast('error', errMsg(e)); }
  }

  if (editing) {
    return (
      <WfhPolicyEditor token={token} policy={editing.policy} template={editing.template} forceEditable={forceEditable}
        onSaved={() => void load()} onClose={() => { setEditing(null); void load(); }} />
    );
  }
  return (
    <div>
      <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 12, flexWrap: 'wrap', marginBottom: 12 }}>
        <p style={{ ...hintS, margin: 0, flex: '1 1 320px' }}>
          Employees follow the policy assigned to them, else the one a rule gives them, else the default policy.
        </p>
        {canConfigure && <button type="button" data-testid="new-policy" style={primaryBtn()} onClick={() => setEditing({ policy: null })}>New policy</button>}
      </div>
      <FormError error={error} />
      {policies === null ? <p style={hintS}>Loading...</p> : (
        <div className="wfh-list wfh-list--policies" data-testid="policy-table">
          <div className="wfh-row wfh-row--head"><span>Policy</span><span>Employees</span><span>What it allows</span><span /></div>
          {policies.map((p) => (
            <div key={p.id} data-testid="policy-row" className={`wfh-row wfh-row--item${p.defaultPolicy ? ' is-default' : ''}`}>
              <div className="c-name">
                <div className="wfh-name">{p.name} {p.defaultPolicy && <Badge tone="info">Default</Badge>}</div>
              </div>
              <div className="c-count wfh-cell"><span className="wfh-lbl">Employees</span><strong>{p.employeeCount ?? 0}</strong></div>
              <div className="c-facts wfh-facts">
                {policyFacts(p).map((f) => <span key={f.k} className="wfh-fact"><span>{f.k}</span>{f.v}</span>)}
              </div>
              <div className="c-actions wfh-actions">
                <button type="button" className="wfh-btn" onClick={() => setEditing({ policy: p })}>{canConfigure ? 'Edit' : 'View'}</button>
                {canConfigure && (
                  <MoreMenu label={`More actions for ${p.name}`}>{(close) => <>
                    <button type="button" role="menuitem" onClick={() => { close(); setEditing({ policy: null, template: { ...p, id: undefined, name: `${p.name} copy`, defaultPolicy: false } }); }}>Duplicate</button>
                    {!p.defaultPolicy && <button type="button" role="menuitem" onClick={() => { close(); void makeDefault(p); }}>Make default</button>}
                    {!p.defaultPolicy && <button type="button" role="menuitem" className="is-danger" onClick={() => { close(); setDeleting(p); }}>Delete</button>}
                  </>}</MoreMenu>
                )}
              </div>
            </div>
          ))}
          {policies.length === 0 && <div className="wfh-empty">No policies yet.</div>}
        </div>
      )}
      {deleting && (
        <ConfirmDialog title="Delete this policy?" body={`"${deleting.name}" will be removed. A policy that anyone is, or ever was, assigned to cannot be deleted.`}
          confirmLabel="Delete" danger onClose={() => setDeleting(null)}
          onConfirm={async () => { await wfhPolicyApi.remove(deleting.id as string, token); showToast('success', 'Policy deleted'); setDeleting(null); await load(); }} />
      )}
    </div>
  );
}

// ── Assign (one or many) ───────────────────────────────────────────────────────────────────

function AssignDialog({ employees, policies, token, onClose, onDone }: {
  employees: WfhEmployeeRow[]; policies: WfhPolicyListItem[]; token: string; onClose(): void; onDone(): void;
}) {
  const { showToast } = useToast();
  const [policyId, setPolicyId] = useState(policies[0]?.id ?? '');
  const [from, setFrom] = useState(isoDate(new Date()));
  const [to, setTo] = useState('');
  const [conflicts, setConflicts] = useState<Record<string, WfhAllocation>>({});
  const [error, setError] = useState('');
  const [busy, setBusy] = useState(false);
  const ids = employees.map((e) => e.employeeUserId);

  useEffect(() => {
    if (!from) return;
    let live = true;
    wfhAssignmentApi.checkConflicts(ids, from, to || null, token).then((c) => { if (live) setConflicts(c); }).catch(() => { if (live) setConflicts({}); });
    return () => { live = false; };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [from, to, token, ids.join(',')]);

  async function submit(e: React.FormEvent) {
    e.preventDefault();
    if (!policyId) { setError('Choose a policy'); return; }
    if (to && to < from) { setError('"Until" cannot be before "From"'); return; }
    setBusy(true); setError('');
    try {
      const input = { policyId, effectiveFrom: from, effectiveTo: to || null };
      if (employees.length === 1) {
        await wfhAssignmentApi.allocate(ids[0], input, token);
        showToast('success', `${employees[0].fullName} assigned`);
      } else {
        const r = await wfhAssignmentApi.bulkAllocate(ids, input, token);
        showToast(r.failed.length ? 'error' : 'success', `${r.succeededIds.length} assigned${r.failed.length ? `, ${r.failed.length} skipped (${r.failed[0].reason})` : ''}`);
      }
      onDone(); onClose();
    } catch (err) { setError(errMsg(err)); setBusy(false); }
  }

  const clashing = employees.filter((e) => conflicts[e.employeeUserId]);
  return (
    <Dialog title={employees.length === 1 ? `Assign a policy to ${employees[0].fullName}` : `Assign a policy to ${employees.length} employees`} kind="add" width={520} onClose={onClose}>
      <form onSubmit={submit}>
        <p style={hintS}>An assignment overrides rules and the default for its dates. Requests are checked against the policy in effect on the day they are for.</p>
        <div style={{ marginBottom: 14 }}>
          <label style={labelS} htmlFor="wa-policy">Policy</label>
          <select id="wa-policy" style={inputS} value={policyId} onChange={(e) => setPolicyId(e.target.value)}>
            {policies.map((p) => <option key={p.id} value={p.id}>{p.name}{p.defaultPolicy ? ' (default)' : ''}</option>)}
          </select>
        </div>
        <div style={{ display: 'flex', gap: 12, marginBottom: 14, flexWrap: 'wrap' }}>
          <div style={{ flex: '1 1 150px' }}>
            <label style={labelS} htmlFor="wa-from">From</label>
            <input id="wa-from" type="date" onClick={openPicker} style={inputS} value={from} onChange={(e) => setFrom(e.target.value)} />
          </div>
          <div style={{ flex: '1 1 150px' }}>
            <label style={labelS} htmlFor="wa-to">Until</label>
            <input id="wa-to" type="date" onClick={openPicker} style={inputS} value={to} min={from} onChange={(e) => setTo(e.target.value)} />
            <span style={{ fontSize: 11, color: 'var(--txt-dim)' }}>Blank means no end date</span>
          </div>
        </div>
        {clashing.length > 0 && (
          <div role="alert" style={{ fontSize: 12, color: 'var(--warn, #b7791f)', marginBottom: 12, lineHeight: 1.5 }}>
            {clashing.length === 1
              ? `${clashing[0].fullName} already has "${conflicts[clashing[0].employeeUserId].policyName}" from ${fmtDate(conflicts[clashing[0].employeeUserId].effectiveFrom)}. End or remove it first.`
              : `${clashing.length} employee(s) already have an overlapping assignment and will be skipped.`}
          </div>
        )}
        <FormError error={error} />
        <DialogActions busy={busy} label="Assign" onCancel={onClose} />
      </form>
    </Dialog>
  );
}

// ── One employee: history and "which policy on this date" ───────────────────────────────────

function HistoryDialog({ employee, policies, token, canConfigure, onClose, onChanged }: {
  employee: WfhEmployeeRow; policies: WfhPolicyListItem[]; token: string; canConfigure: boolean; onClose(): void; onChanged(): void;
}) {
  const { showToast } = useToast();
  const [detail, setDetail] = useState<WfhEmployeeDetail | null>(null);
  const [editing, setEditing] = useState<WfhAllocation | null>(null);
  const [form, setForm] = useState({ policyId: '', from: '', to: '' });
  const [error, setError] = useState('');
  const [busy, setBusy] = useState(false);
  const [asOf, setAsOf] = useState(isoDate(new Date()));
  const [resolution, setResolution] = useState<WfhResolution | null>(null);

  const load = useCallback(() => {
    wfhAssignmentApi.employee(employee.employeeUserId, token).then(setDetail).catch((e) => setError(errMsg(e)));
  }, [employee.employeeUserId, token]);
  useEffect(load, [load]);

  useEffect(() => {
    if (!asOf) return;
    let live = true;
    wfhAssignmentApi.resolve(employee.employeeUserId, asOf, token).then((r) => { if (live) setResolution(r); }).catch(() => { if (live) setResolution(null); });
    return () => { live = false; };
  }, [asOf, employee.employeeUserId, token, detail]);

  async function act(fn: () => Promise<unknown>, done: string) {
    setBusy(true); setError('');
    try { await fn(); showToast('success', done); setEditing(null); load(); onChanged(); } catch (e) { setError(errMsg(e)); } finally { setBusy(false); }
  }

  const statusBadge = (s: string) => <Badge tone={s === 'CURRENT' ? 'ok' : s === 'FUTURE' ? 'info' : 'dim'}>{s === 'CURRENT' ? 'Current' : s === 'FUTURE' ? 'Upcoming' : 'Past'}</Badge>;
  return (
    <Dialog title={`${employee.fullName}: Work From Home policy`} width={680} onClose={onClose}>
      <div data-testid="resolve-box" style={{ display: 'flex', gap: 12, alignItems: 'flex-end', flexWrap: 'wrap', marginBottom: 14, padding: '10px 12px', borderRadius: 10, background: 'var(--raised)', border: '1px solid var(--line)' }}>
        <div>
          <label style={labelS} htmlFor="wa-asof">Policy in effect on</label>
          <input id="wa-asof" type="date" onClick={openPicker} style={{ ...inputS, width: 160 }} value={asOf} onChange={(e) => setAsOf(e.target.value)} />
        </div>
        <div style={{ fontSize: 13, color: 'var(--txt)', paddingBottom: 8 }}>
          {resolution ? <><b>{resolution.policyName}</b> <span style={{ color: 'var(--txt-mut)' }}>({sourceText(resolution.source, resolution.ruleName)})</span></> : '...'}
        </div>
      </div>

      <div style={{ fontSize: 13, fontWeight: 700, margin: '4px 0 8px' }}>Assigned to this employee</div>
      <div className="wfh-list wfh-list--history">
        <div className="wfh-row wfh-row--head"><span>Policy</span><span>From</span><span>Until</span><span>Status</span><span /></div>
        {(detail?.history ?? []).map((a) => (
          <div key={a.id} className="wfh-row wfh-row--item">
            <div className="c-name wfh-name">{a.policyName}</div>
            <div className="c-from wfh-cell"><span className="wfh-lbl">From</span>{fmtDate(a.effectiveFrom)}<span className="wfh-narrow-only"> until {a.effectiveTo ? fmtDate(a.effectiveTo) : 'no end'}</span></div>
            <div className="c-until wfh-cell">{a.effectiveTo ? fmtDate(a.effectiveTo) : 'No end'}</div>
            <div className="c-status">{statusBadge(a.status)}</div>
            <div className="c-actions wfh-actions">
              {canConfigure && a.status !== 'HISTORICAL' && <>
                <button type="button" className="wfh-btn" disabled={busy} onClick={() => { setEditing(a); setForm({ policyId: a.policyId, from: a.effectiveFrom, to: a.effectiveTo ?? '' }); }}>Edit</button>
                <button type="button" className="wfh-btn" disabled={busy}
                  onClick={() => void act(() => wfhAssignmentApi.remove(a.id, token), a.status === 'CURRENT' ? 'Assignment ended yesterday' : 'Assignment removed')}>
                  {a.status === 'CURRENT' ? 'End' : 'Remove'}
                </button>
              </>}
            </div>
          </div>
        ))}
        {detail && detail.history.length === 0 && <div className="wfh-empty">Never assigned directly.</div>}
      </div>
      {editing && (
        <div style={{ display: 'flex', gap: 10, alignItems: 'flex-end', flexWrap: 'wrap', marginTop: 12 }}>
          <div style={{ flex: '1 1 160px' }}>
            <label style={labelS} htmlFor="wa-edit-policy">Policy</label>
            <select id="wa-edit-policy" style={inputS} value={form.policyId} onChange={(e) => setForm({ ...form, policyId: e.target.value })}>
              {policies.map((p) => <option key={p.id} value={p.id}>{p.name}</option>)}
            </select>
          </div>
          <div><label style={labelS} htmlFor="wa-edit-from">From</label><input id="wa-edit-from" type="date" onClick={openPicker} style={inputS} value={form.from} onChange={(e) => setForm({ ...form, from: e.target.value })} /></div>
          <div><label style={labelS} htmlFor="wa-edit-to">Until</label><input id="wa-edit-to" type="date" onClick={openPicker} style={inputS} value={form.to} onChange={(e) => setForm({ ...form, to: e.target.value })} /></div>
          <button style={primaryBtn(busy)} disabled={busy}
            onClick={() => void act(() => wfhAssignmentApi.update(editing.id, { policyId: form.policyId, effectiveFrom: form.from, effectiveTo: form.to || null }, token), 'Assignment updated')}>Save</button>
        </div>
      )}

      <div style={{ fontSize: 13, fontWeight: 700, margin: '18px 0 8px' }}>Assigned by a rule over time</div>
      <div className="wfh-list wfh-list--rules" data-testid="rule-history">
        <div className="wfh-row wfh-row--head"><span>Policy</span><span>Rule</span><span>From</span><span>Until</span></div>
        {(detail?.ruleHistory ?? []).map((r, i) => (
          <div key={i} className="wfh-row wfh-row--item">
            <div className="wfh-name">{r.policyName}</div>
            <div className="wfh-cell">{r.ruleName}</div>
            <div className="wfh-cell">{fmtDate(r.effectiveFrom)}</div>
            <div className="wfh-cell">{r.effectiveTo ? fmtDate(r.effectiveTo) : 'Current'}</div>
          </div>
        ))}
        {detail && detail.ruleHistory.length === 0 && <div className="wfh-empty">No rule has assigned this employee.</div>}
      </div>
      <FormError error={error} />
      <div style={{ display: 'flex', justifyContent: 'flex-end', marginTop: 14 }}>
        <button type="button" style={secondaryBtn} onClick={onClose}>Close</button>
      </div>
    </Dialog>
  );
}

// ── Employees ──────────────────────────────────────────────────────────────────────────────

function EmployeesView({ token, canConfigure }: { token: string; canConfigure: boolean }) {
  const { showToast } = useToast();
  const [rows, setRows] = useState<WfhEmployeeRow[] | null>(null);
  const [policies, setPolicies] = useState<WfhPolicyListItem[]>([]);
  const [error, setError] = useState('');
  const [query, setQuery] = useState('');
  const [policyFilter, setPolicyFilter] = useState('');
  const [sourceFilter, setSourceFilter] = useState('');
  const [selected, setSelected] = useState<Set<string>>(new Set());
  const [assigning, setAssigning] = useState<WfhEmployeeRow[] | null>(null);
  const [history, setHistory] = useState<WfhEmployeeRow | null>(null);

  const load = useCallback(async () => {
    try {
      const [r, p] = await Promise.all([wfhAssignmentApi.employees(token), wfhPolicyApi.list(token)]);
      setRows(r); setPolicies(p); setError('');
    } catch (e) { setError(errMsg(e)); }
  }, [token]);
  useEffect(() => { void load(); }, [load]);

  const filtered = useMemo(() => (rows ?? []).filter((r) => {
    const q = query.trim().toLowerCase();
    if (q && !`${r.fullName} ${r.employeeCode ?? ''} ${r.departmentName ?? ''} ${r.locationName ?? ''}`.toLowerCase().includes(q)) return false;
    if (policyFilter && r.policyId !== policyFilter) return false;
    if (sourceFilter && r.source !== sourceFilter) return false;
    return true;
  }), [rows, query, policyFilter, sourceFilter]);
  const paged = usePaged(filtered, [query, policyFilter, sourceFilter], 25);
  const chosen = (rows ?? []).filter((r) => selected.has(r.employeeUserId));

  function toggle(id: string) {
    const next = new Set(selected);
    if (next.has(id)) next.delete(id); else next.add(id);
    setSelected(next);
  }

  async function endSelected() {
    try {
      const r = await wfhAssignmentApi.bulkRemove([...selected], token);
      showToast(r.failed.length ? 'error' : 'success', `${r.succeededIds.length} assignment(s) ended${r.failed.length ? `, ${r.failed.length} had no current assignment` : ''}`);
      setSelected(new Set()); await load();
    } catch (e) { showToast('error', errMsg(e)); }
  }

  const allOnPage = paged.pageRows.length > 0 && paged.pageRows.every((r) => selected.has(r.employeeUserId));
  return (
    <div>
      <div style={{ display: 'flex', gap: 10, flexWrap: 'wrap', alignItems: 'flex-end', marginBottom: 12 }}>
        <div style={{ flex: '1 1 220px', maxWidth: 320 }}>
          <label style={labelS} htmlFor="wa-q">Search</label>
          <input id="wa-q" style={inputS} value={query} placeholder="Name, code, department, location" onChange={(e) => setQuery(e.target.value)} />
        </div>
        <div style={{ flex: '0 1 200px' }}>
          <label style={labelS} htmlFor="wa-pf">Policy</label>
          <select id="wa-pf" style={inputS} value={policyFilter} onChange={(e) => setPolicyFilter(e.target.value)}>
            <option value="">All policies</option>{policies.map((p) => <option key={p.id} value={p.id}>{p.name}</option>)}
          </select>
        </div>
        <div style={{ flex: '0 1 160px' }}>
          <label style={labelS} htmlFor="wa-sf">How</label>
          <select id="wa-sf" style={inputS} value={sourceFilter} onChange={(e) => setSourceFilter(e.target.value)}>
            <option value="">Any</option><option value="ALLOCATION">Assigned</option><option value="RULE">By rule</option><option value="DEFAULT">Default</option>
          </select>
        </div>
        {canConfigure && selected.size > 0 && (
          <div style={{ display: 'flex', gap: 8, marginLeft: 'auto', flexWrap: 'wrap' }}>
            <span style={{ fontSize: 12.5, color: 'var(--txt-mut)', alignSelf: 'center' }}>{selected.size} selected</span>
            <button style={primaryBtn()} onClick={() => setAssigning(chosen)}>Assign policy</button>
            <button style={secondaryBtn} onClick={() => void endSelected()}>End current assignment</button>
          </div>
        )}
      </div>
      <FormError error={error} />
      {rows === null ? <p style={hintS}>Loading...</p> : (
        <>
          <div className="wfh-list wfh-list--employees" data-testid="employee-table">
            <div className="wfh-row wfh-row--head">
              <span /><span>Employee</span><span>Department</span><span>Location</span><span>Policy today</span><span>Upcoming</span><span />
            </div>
            {paged.pageRows.map((r) => (
              <div key={r.employeeUserId} data-testid="employee-row" className={`wfh-row wfh-row--item${selected.has(r.employeeUserId) ? ' is-selected' : ''}`}>
                <div className="c-pick">
                  {canConfigure && <input type="checkbox" checked={selected.has(r.employeeUserId)} onChange={() => toggle(r.employeeUserId)} aria-label={`Select ${r.fullName}`} />}
                </div>
                <div className="c-name">
                  <div className="wfh-name">{r.fullName}{!r.active && <Badge tone="dim">Inactive</Badge>}</div>
                  {r.employeeCode && <div className="wfh-sub">{r.employeeCode}</div>}
                </div>
                <div className="c-dept wfh-cell">{r.departmentName ?? '-'}</div>
                <div className="c-loc wfh-cell">{r.locationName ?? '-'}</div>
                <div className="c-policy wfh-cell">
                  <div><strong>{r.policyName ?? '-'}</strong></div>
                  <div style={{ marginTop: 4 }}><Badge tone={tone(r.source)}>{sourceText(r.source, r.ruleName)}</Badge></div>
                </div>
                <div className={`c-up wfh-cell${r.upcomingAllocation ? "" : " is-none"}`}>
                  {r.upcomingAllocation ? <><span className="wfh-lbl">Upcoming</span>{r.upcomingAllocation.policyName} from {fmtDate(r.upcomingAllocation.effectiveFrom)}</> : <span style={{ color: 'var(--txt-dim)' }}>None</span>}
                </div>
                <div className="c-actions wfh-actions">
                  {canConfigure && <button type="button" className="wfh-btn" onClick={() => setAssigning([r])}>Assign</button>}
                  <button type="button" className="wfh-btn" onClick={() => setHistory(r)}>History</button>
                </div>
              </div>
            ))}
            {filtered.length === 0 && <div className="wfh-empty">No employees match.</div>}
          </div>
          {canConfigure && paged.pageRows.length > 0 && (
            <button type="button" style={{ ...secondaryBtn, marginTop: 8 }} onClick={() => {
              const next = new Set(selected);
              paged.pageRows.forEach((r) => (allOnPage ? next.delete(r.employeeUserId) : next.add(r.employeeUserId)));
              setSelected(next);
            }}>{allOnPage ? 'Clear this page' : 'Select this page'}</button>
          )}
          {filtered.length > 0 && <TablePagination {...paged.pagerProps} noun="employees" />}
        </>
      )}
      {assigning && <AssignDialog employees={assigning} policies={policies} token={token} onClose={() => setAssigning(null)} onDone={() => { setSelected(new Set()); void load(); }} />}
      {history && <HistoryDialog employee={history} policies={policies} token={token} canConfigure={canConfigure} onClose={() => setHistory(null)} onChanged={() => void load()} />}
    </div>
  );
}

// ── The area ───────────────────────────────────────────────────────────────────────────────

export default function WfhPoliciesArea({ token, canConfigure = true, forceEditable = false }: { token: string; canConfigure?: boolean; forceEditable?: boolean }) {
  const [view, setView] = useState<'policies' | 'rules' | 'employees'>('policies');
  const loadTargets = useCallback(async () => (await wfhPolicyApi.list(token)).map((p) => ({ id: p.id as string, name: p.name })), [token]);
  return (
    <div data-testid="wfh-area" style={{ padding: '16px 18px' }}>
      <h2 style={{ margin: '0 0 4px', fontSize: 16, fontWeight: 700 }}>Work From Home policies</h2>
      <p style={{ ...hintS, maxWidth: 720 }}>
        Different groups can have different Work From Home rules, for example unlimited for contractors and 2 days a month for full-time staff.
        Each employee is on one policy: one assigned to them, else the first matching rule, else the default.
      </p>
      <TabBar size="sm" ariaLabel="Work From Home policies" style={{ marginBottom: 14 }} active={view} onChange={setView}
        tabs={[{ key: 'policies', label: 'Policies' }, { key: 'rules', label: 'Assignment rules' }, { key: 'employees', label: 'Employees' }]} />
      {view === 'policies' && <PoliciesView token={token} canConfigure={canConfigure} forceEditable={forceEditable} />}
      {view === 'rules' && <AssignmentRulesSection token={token} domain="WFH_POLICY" loadTargets={loadTargets} canEdit={canConfigure} noun="WFH policy" />}
      {view === 'employees' && <EmployeesView token={token} canConfigure={canConfigure} />}
    </div>
  );
}
