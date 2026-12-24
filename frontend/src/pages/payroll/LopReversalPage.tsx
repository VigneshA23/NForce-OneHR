import { useCallback, useEffect, useMemo, useState } from 'react';
import { RotateCcw, Paperclip } from 'lucide-react';
import PageTitleBlock from '../../components/PageTitleBlock';
import { useAuthStore } from '../../store/authStore';
import { useToast } from '../../context/ToastContext';
import { hasPermission } from '../../lib/permissions';
import { payrollApi } from '../../api/payroll';
import {
  lopReversalApi, type HistoricalLopRecord, type LopReversalDetail, type LopReversalPreview, type LopReversalSummary,
} from '../../api/lopReversal';
import {
  panelStyle, thStyle, tdStyle, inputStyle, labelStyle, fmtCurrency, fmtDate, fmtDateTime, EmptyRow, FilterBar,
  StatusBadge, Modal, BtnPrimary, BtnGhost, NoPermissionNote, useEmployeeDirectory,
} from './payrollShared';
import './payroll.css';

const NO_EMPLOYEES: Set<string> = new Set();
type Tab = 'history' | 'requests' | 'approvals';

const monthLabel = (iso: string) => new Date(iso).toLocaleDateString('en-IN', { month: 'short', year: 'numeric' });
const days = (n: number) => String(Number(n));
// <input type="month"> gives "2026-10"; the API wants a date inside that month.
const monthParam = (m: string) => (m ? `${m}-01` : undefined);

/**
 * LOP Reversal. With `runId` it is the embedded view of the payroll run's Leave, Attendance & Payable Units step (PRK-03):
 * no page header, and limited to the employees that run covers. Without it, the standalone page.
 */
export default function LopReversalPage({ runId }: { runId?: string } = {}) {
  const permissions = useAuthStore(s => s.permissions);
  const canView = hasPermission(permissions, 'payroll', 'VIEW', 'ALL');
  const canManage = hasPermission(permissions, 'payroll', 'CONFIGURE', 'ALL');
  const [tab, setTab] = useState<Tab>('history');
  const [reverse, setReverse] = useState<HistoricalLopRecord | null>(null);
  const [refresh, setRefresh] = useState(0);
  const token = useAuthStore(s => s.token) ?? '';
  // The employees the run covers; null on the standalone page (no limit).
  const [scope, setScope] = useState<Set<string> | null>(null);
  useEffect(() => {
    if (!runId || !canView) return;
    payrollApi.listRunLopReversalHistory(runId, {}, token).then(r => setScope(new Set(r.map(x => x.employeeId)))).catch(() => setScope(new Set()));
  }, [runId, token, canView, refresh]);

  // Embedded: nothing from outside the run is shown while the run's employees are still loading.
  const runScope = runId ? (scope ?? NO_EMPLOYEES) : null;

  if (!canView) return <NoPermissionNote action="view LOP records" />;

  const tabs: { id: Tab; label: string }[] = [
    { id: 'history', label: 'Historical LOP' },
    { id: 'requests', label: 'Reversal Requests & Audit' },
    ...(canManage ? [{ id: 'approvals' as Tab, label: 'Pending Approvals' }] : []),
  ];

  return (
    <div style={runId ? undefined : { padding: 24 }}>
      {!runId && (
        <PageTitleBlock icon={RotateCcw} card>
          <h1 style={{ margin: 0, fontSize: 22 }}>LOP Reversal</h1>
          <p style={{ margin: '4px 0 0', color: 'var(--txt-mut)', fontSize: 13 }}>
            Review past LOP deductions, reverse the incorrect ones and keep an audit trail of every correction.
          </p>
        </PageTitleBlock>
      )}

      <div style={{ display: 'flex', gap: 8, margin: runId ? '0 0 14px' : '18px 0' }} role="tablist">
        {tabs.map(t => (
          <button key={t.id} role="tab" aria-selected={tab === t.id} onClick={() => setTab(t.id)}
            style={{ padding: '8px 16px', borderRadius: 8, border: '1px solid var(--line)', cursor: 'pointer', fontWeight: 600, fontSize: 13,
              background: tab === t.id ? 'var(--brand)' : 'var(--panel)', color: tab === t.id ? '#fff' : 'var(--txt-mut)' }}>
            {t.label}
          </button>
        ))}
      </div>

      {tab === 'history' && <HistoryTab runId={runId} canManage={canManage} refresh={refresh} onReverse={setReverse} />}
      {tab === 'requests' && <RequestsTab scope={runScope} canManage={canManage} refresh={refresh} onChanged={() => setRefresh(r => r + 1)} />}
      {tab === 'approvals' && canManage && <ApprovalsTab scope={runScope} refresh={refresh} onChanged={() => setRefresh(r => r + 1)} />}

      {reverse && (
        <InitiateModal record={reverse} onClose={() => setReverse(null)}
          onDone={() => { setReverse(null); setRefresh(r => r + 1); setTab('requests'); }} />
      )}
    </div>
  );
}

// ───────────────────────────── Historical LOP (US: view historical LOP records)

function HistoryTab({ runId, canManage, refresh, onReverse }: { runId?: string; canManage: boolean; refresh: number; onReverse: (r: HistoricalLopRecord) => void }) {
  const token = useAuthStore(s => s.token) ?? '';
  const { showToast } = useToast();
  const [q, setQ] = useState('');
  const [month, setMonth] = useState('');
  const [rows, setRows] = useState<HistoricalLopRecord[] | null>(null);

  useEffect(() => {
    // Debounced so typing a name doesn't fire a request per keystroke.
    const t = setTimeout(() => {
      const filters = { q: q.trim() || undefined, month: monthParam(month) };
      (runId ? payrollApi.listRunLopReversalHistory(runId, filters, token) : lopReversalApi.history(token, filters))
        .then(setRows).catch(e => { setRows([]); showToast('error', e.message); });
    }, 250);
    return () => clearTimeout(t);
  }, [token, runId, q, month, refresh, showToast]);

  return (
    <div style={panelStyle}>
      <FilterBar search={q} onSearchChange={setQ} placeholder="Search by employee ID or name">
        <input type="month" aria-label="Payroll month" value={month} onChange={e => setMonth(e.target.value)} style={{ ...inputStyle, width: 170 }} />
      </FilterBar>
      <table style={{ width: '100%', borderCollapse: 'collapse' }}>
        <thead><tr>
          {['Employee', 'Payroll month', 'LOP days', 'LOP amount', 'Payroll status', 'Reversed', ''].map(h => <th key={h} style={thStyle}>{h}</th>)}
        </tr></thead>
        <tbody>
          {rows === null && <EmptyRow cols={7} msg="Loading…" />}
          {rows?.length === 0 && <EmptyRow cols={7} msg="No LOP records found" />}
          {rows?.map(r => (
            <tr key={r.payslipId}>
              <td style={tdStyle}>{r.employeeName ?? r.employeeId}{r.employeeCode && <div style={{ fontSize: 11.5, color: 'var(--txt-dim)' }}>{r.employeeCode}</div>}</td>
              <td style={tdStyle}>{monthLabel(r.payrollMonth)}<div style={{ fontSize: 11.5, color: 'var(--txt-dim)' }}>{fmtDate(r.cycleStart)} – {fmtDate(r.cycleEnd)}</div></td>
              <td style={tdStyle}>{days(r.lopDays)}</td>
              <td style={tdStyle}>{fmtCurrency(r.lopAmount)}</td>
              <td style={tdStyle}><StatusBadge status={r.payrollStatus} /></td>
              <td style={tdStyle}>{days(r.reversedDays)} / {days(r.lopDays)}</td>
              <td style={tdStyle}>
                {canManage && <BtnGhost disabled={r.reversibleDays <= 0} onClick={() => onReverse(r)}>Reverse LOP</BtnGhost>}
              </td>
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  );
}

// ───────────────────────────── Initiate (US: initiate LOP reversal request)

function InitiateModal({ record, onClose, onDone }: { record: HistoricalLopRecord; onClose: () => void; onDone: () => void }) {
  const token = useAuthStore(s => s.token) ?? '';
  const { showToast } = useToast();
  const [daysText, setDaysText] = useState('');
  const [reason, setReason] = useState('');
  const [files, setFiles] = useState<File[]>([]);
  const [preview, setPreview] = useState<LopReversalPreview | null>(null);
  const [busy, setBusy] = useState(false);

  const value = Number(daysText);
  const tooMany = daysText !== '' && value > record.reversibleDays;
  const valid = daysText !== '' && value > 0 && !tooMany && reason.trim().length > 0;

  useEffect(() => {
    if (!(value > 0) || tooMany) { setPreview(null); return; }
    const t = setTimeout(() => {
      lopReversalApi.preview(token, record.payslipId, daysText).then(setPreview).catch(() => setPreview(null));
    }, 250);
    return () => clearTimeout(t);
  }, [token, record.payslipId, daysText, value, tooMany]);

  async function submit() {
    setBusy(true);
    try {
      await lopReversalApi.initiate(token, { payslipId: record.payslipId, reversalDays: value, reason: reason.trim() }, files);
      showToast('success', 'Reversal request submitted for approval');
      onDone();
    } catch (e) {
      showToast('error', (e as Error).message);
    } finally {
      setBusy(false);
    }
  }

  return (
    <Modal title="Reverse LOP" subtitle={`${record.employeeName ?? ''} · ${monthLabel(record.payrollMonth)}`} onClose={onClose}>
      <p style={{ fontSize: 13, color: 'var(--txt-mut)', margin: '0 0 12px' }}>
        Original LOP: <b>{days(record.lopDays)} day(s)</b> ({fmtCurrency(record.lopAmount)}). Still reversible: <b>{days(record.reversibleDays)}</b>.
      </p>
      <label style={labelStyle} htmlFor="lop-days">LOP days to reverse</label>
      <input id="lop-days" type="number" min="0" step="0.5" value={daysText} onChange={e => setDaysText(e.target.value)} style={inputStyle} />
      {tooMany && <div role="alert" style={{ color: 'var(--risk)', fontSize: 12, marginTop: 4 }}>Cannot exceed the {days(record.reversibleDays)} reversible day(s).</div>}
      <div style={{ margin: '12px 0', fontSize: 13 }}>
        Reversal amount: <b>{preview ? fmtCurrency(preview.reversalAmount) : '—'}</b>
        {preview && <span style={{ color: 'var(--txt-dim)' }}> ({fmtCurrency(preview.perDayAmount)} per day)</span>}
      </div>
      <label style={labelStyle} htmlFor="lop-reason">Reason</label>
      <textarea id="lop-reason" rows={3} maxLength={2000} value={reason} onChange={e => setReason(e.target.value)} style={{ ...inputStyle, resize: 'vertical' }} />
      <label style={{ ...labelStyle, marginTop: 12 }} htmlFor="lop-docs">Supporting documents (optional, max 5, 5 MB each)</label>
      <input id="lop-docs" type="file" multiple accept=".pdf,.doc,.docx,.png,.jpg,.jpeg,.xls,.xlsx"
        onChange={e => setFiles(Array.from(e.target.files ?? []).slice(0, 5))} />
      <div style={{ display: 'flex', justifyContent: 'flex-end', gap: 8, marginTop: 18 }}>
        <BtnGhost onClick={onClose}>Cancel</BtnGhost>
        <BtnPrimary disabled={!valid || busy} onClick={submit}>{busy ? 'Submitting…' : 'Submit for approval'}</BtnPrimary>
      </div>
    </Modal>
  );
}

// ───────────────────────────── Requests + audit history

function RequestsTab({ scope, canManage, refresh, onChanged }: { scope: Set<string> | null; canManage: boolean; refresh: number; onChanged: () => void }) {
  const token = useAuthStore(s => s.token) ?? '';
  const { showToast } = useToast();
  const { employees } = useEmployeeDirectory();
  const [employeeId, setEmployeeId] = useState('');
  const [month, setMonth] = useState('');
  const [status, setStatus] = useState('');
  const [rows, setRows] = useState<LopReversalSummary[] | null>(null);
  const [openId, setOpenId] = useState<string | null>(null);

  const load = useCallback(() => {
    lopReversalApi.list(token, { employeeId: employeeId || undefined, month: monthParam(month), status: status || undefined })
      .then(r => setRows(scope ? r.filter(x => scope.has(x.employeeId)) : r)).catch(e => { setRows([]); showToast('error', e.message); });
  }, [token, scope, employeeId, month, status, showToast]);
  useEffect(load, [load, refresh]);

  return (
    <>
    <div style={panelStyle}>
      <FilterBar>
        <select aria-label="Employee" value={employeeId} onChange={e => setEmployeeId(e.target.value)} style={{ ...inputStyle, width: 220 }}>
          <option value="">All employees</option>
          {employees.filter(e => !scope || scope.has(e.userId)).map(e => <option key={e.userId} value={e.userId}>{e.fullName}</option>)}
        </select>
        <input type="month" aria-label="Payroll month" value={month} onChange={e => setMonth(e.target.value)} style={{ ...inputStyle, width: 170 }} />
        <select aria-label="Status" value={status} onChange={e => setStatus(e.target.value)} style={{ ...inputStyle, width: 160 }}>
          <option value="">All statuses</option>
          {['PENDING', 'APPROVED', 'REJECTED', 'PROCESSED'].map(s => <option key={s} value={s}>{s}</option>)}
        </select>
      </FilterBar>
      <SummaryTable rows={rows} onOpen={setOpenId} empty="No reversal requests found" />
    </div>
    {openId && <DetailModal id={openId} canManage={canManage} onClose={() => setOpenId(null)} onChanged={() => { load(); onChanged(); }} />}
    </>
  );
}

function SummaryTable({ rows, onOpen, empty }: { rows: LopReversalSummary[] | null; onOpen: (id: string) => void; empty: string }) {
  return (
    <table style={{ width: '100%', borderCollapse: 'collapse' }}>
      <thead><tr>
        {['Employee', 'Payroll month', 'Original LOP', 'Reversal days', 'Amount', 'Status', 'Requested by', 'Requested on'].map(h => <th key={h} style={thStyle}>{h}</th>)}
      </tr></thead>
      <tbody>
        {rows === null && <EmptyRow cols={8} msg="Loading…" />}
        {rows?.length === 0 && <EmptyRow cols={8} msg={empty} />}
        {rows?.map(r => (
          <tr key={r.id} tabIndex={0} style={{ cursor: 'pointer' }} onClick={() => onOpen(r.id)} onKeyDown={e => { if (e.key === 'Enter') onOpen(r.id); }}>
            <td style={tdStyle}>{r.employeeName ?? r.employeeId}{r.employeeCode && <div style={{ fontSize: 11.5, color: 'var(--txt-dim)' }}>{r.employeeCode}</div>}</td>
            <td style={tdStyle}>{monthLabel(r.payrollMonth)}</td>
            <td style={tdStyle}>{days(r.originalLopDays)}</td>
            <td style={tdStyle}>{days(r.reversalDays)}</td>
            <td style={tdStyle}>{fmtCurrency(r.reversalAmount)}</td>
            <td style={tdStyle}><StatusBadge status={r.status} /></td>
            <td style={tdStyle}>{r.requestedByName ?? '—'}</td>
            <td style={tdStyle}>{fmtDateTime(r.requestedAt)}</td>
          </tr>
        ))}
      </tbody>
    </table>
  );
}

const EVENT_LABEL: Record<string, string> = { INITIATED: 'Initiated', APPROVED: 'Approved', REJECTED: 'Rejected', PROCESSED: 'Processed' };

function DetailModal({ id, canManage, onClose, onChanged }: { id: string; canManage: boolean; onClose: () => void; onChanged: () => void }) {
  const token = useAuthStore(s => s.token) ?? '';
  const { showToast } = useToast();
  const [d, setD] = useState<LopReversalDetail | null>(null);
  const [comments, setComments] = useState('');
  const [busy, setBusy] = useState(false);

  useEffect(() => {
    lopReversalApi.get(token, id).then(setD).catch(e => { showToast('error', e.message); onClose(); });
    // eslint-disable-next-line react-hooks/exhaustive-deps -- parents pass fresh closures every render; refetch only when the request changes
  }, [token, id]);

  async function act(kind: 'approve' | 'reject' | 'process') {
    if (kind === 'reject' && !comments.trim()) { showToast('error', 'Comments are required to reject a reversal'); return; }
    setBusy(true);
    try {
      const next = await lopReversalApi[kind](token, id, comments.trim());
      setD(next); setComments(''); onChanged();
      showToast('success', kind === 'approve' ? (next.arrearsStatus ? 'Reversal approved. It will be paid as arrears in the next payroll' : 'Reversal approved') : kind === 'reject' ? 'Reversal rejected' : 'Reversal marked as processed');
    } catch (e) {
      showToast('error', (e as Error).message);
    } finally {
      setBusy(false);
    }
  }

  const s = d?.summary;
  const actionable = useMemo(() => canManage && !!s && (s.status === 'PENDING' || (s.status === 'APPROVED' && !d?.arrearsStatus)), [canManage, s, d]);

  return (
    <Modal title="LOP reversal" subtitle={s ? `${s.employeeName ?? ''} · ${monthLabel(s.payrollMonth)}` : undefined} onClose={onClose} wide>
      {!d || !s ? <p>Loading…</p> : (
        <>
          <dl style={{ display: 'grid', gridTemplateColumns: 'max-content 1fr', gap: '6px 16px', fontSize: 13, margin: 0 }}>
            <dt>Status</dt><dd style={{ margin: 0 }}><StatusBadge status={s.status} /></dd>
            <dt>Cycle</dt><dd style={{ margin: 0 }}>{fmtDate(d.cycleStart)} – {fmtDate(d.cycleEnd)}</dd>
            <dt>Original LOP days</dt><dd style={{ margin: 0 }}>{days(s.originalLopDays)}</dd>
            <dt>Reversal days</dt><dd style={{ margin: 0 }}>{days(s.reversalDays)}</dd>
            <dt>Adjustment amount</dt><dd style={{ margin: 0 }}>{fmtCurrency(s.reversalAmount)} ({fmtCurrency(d.perDayAmount)} / day)</dd>
            <dt>Reason</dt><dd style={{ margin: 0 }}>{s.reason}</dd>
          </dl>

          {d.documents.length > 0 && (
            <div style={{ marginTop: 12 }}>
              <div style={labelStyle}>Supporting documents</div>
              {d.documents.map(doc => (
                <button key={doc.id} onClick={() => lopReversalApi.downloadDocument(token, id, doc).catch(e => showToast('error', e.message))}
                  style={{ display: 'flex', alignItems: 'center', gap: 6, background: 'none', border: 'none', color: 'var(--brand)', cursor: 'pointer', padding: '2px 0', fontSize: 13 }}>
                  <Paperclip size={13} /> {doc.fileName}
                </button>
              ))}
            </div>
          )}

          <div style={{ ...labelStyle, marginTop: 16 }}>Audit history</div>
          <ol style={{ margin: 0, paddingLeft: 18, fontSize: 13, lineHeight: 1.6 }}>
            {d.history.map(e => (
              <li key={e.id}>
                <b>{EVENT_LABEL[e.eventType] ?? e.eventType}</b> by {e.actorName ?? e.actorId} · {fmtDateTime(e.createdAt)}
                {e.eventType === 'INITIATED' && e.reason && <div style={{ color: 'var(--txt-mut)' }}>Reason: {e.reason}</div>}
                {e.comments && <div style={{ color: 'var(--txt-mut)' }}>Comments: {e.comments}</div>}
                {e.adjustmentAmount != null && <div style={{ color: 'var(--txt-dim)' }}>{days(e.reversalDays ?? 0)} day(s) · {fmtCurrency(e.adjustmentAmount)}</div>}
              </li>
            ))}
          </ol>

          {s.status === 'APPROVED' && (
            <p style={{ fontSize: 13, color: 'var(--txt-mut)', margin: '16px 0 0' }}>
              {d.arrearsStatus === 'APPLIED' ? 'Included as arrears in the current payroll. It is marked processed when that payroll is locked.'
                : d.arrearsStatus === 'PENDING' ? 'Paid as arrears in the employee\u2019s next payroll, and marked processed when that payroll is locked.'
                : 'Payroll does not pay this one by itself, for example because the employee left. Pay it another way, then mark it as processed.'}
            </p>
          )}

          {actionable && (
            <div style={{ marginTop: 16 }}>
              <label style={labelStyle} htmlFor="lop-comments">Comments{s.status === 'PENDING' ? ' (required to reject)' : ''}</label>
              <textarea id="lop-comments" rows={2} maxLength={2000} value={comments} onChange={e => setComments(e.target.value)} style={{ ...inputStyle, resize: 'vertical' }} />
              <div style={{ display: 'flex', justifyContent: 'flex-end', gap: 8, marginTop: 12 }}>
                {s.status === 'PENDING' ? (
                  <>
                    <BtnGhost disabled={busy} onClick={() => act('reject')}>Reject</BtnGhost>
                    <BtnPrimary disabled={busy} onClick={() => act('approve')}>Approve</BtnPrimary>
                  </>
                ) : (
                  <BtnPrimary disabled={busy} onClick={() => act('process')}>Mark as processed</BtnPrimary>
                )}
              </div>
            </div>
          )}
        </>
      )}
    </Modal>
  );
}

// ───────────────────────────── Approvals (US: approve or reject LOP reversal)

function ApprovalsTab({ scope, refresh, onChanged }: { scope: Set<string> | null; refresh: number; onChanged: () => void }) {
  const token = useAuthStore(s => s.token) ?? '';
  const { showToast } = useToast();
  const [rows, setRows] = useState<LopReversalSummary[] | null>(null);
  const [openId, setOpenId] = useState<string | null>(null);

  const load = useCallback(() => {
    lopReversalApi.pending(token).then(r => setRows(scope ? r.filter(x => scope.has(x.employeeId)) : r)).catch(e => { setRows([]); showToast('error', e.message); });
  }, [token, scope, showToast]);
  useEffect(load, [load, refresh]);

  return (
    <>
      <div style={panelStyle}>
        <SummaryTable rows={rows} onOpen={setOpenId} empty="No pending LOP reversal requests" />
      </div>
      {openId && <DetailModal id={openId} canManage onClose={() => setOpenId(null)} onChanged={() => { load(); onChanged(); }} />}
    </>
  );
}
