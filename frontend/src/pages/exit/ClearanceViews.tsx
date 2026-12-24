import { useCallback, useEffect, useState } from 'react';
import { Link } from 'react-router-dom';
import { exitApi, type AssetReturn, type ClearanceTask, type ExitCaseDetail, type MyClearanceTask } from '../../api/exit';
import { useAuthStore } from '../../store/authStore';
import { useCan } from '../../lib/access';
import { useToast } from '../../context/ToastContext';
import {
  btn, btnGhost, card, CLEARANCE_LABEL, DEPARTMENT_LABEL, Field, fmt, input, labelStyle, td, th,
} from './shared';

const STATUS_COLOR: Record<string, string> = { PENDING: '#E0A93B', CLEARED: '#3FB27F', DUES_FOUND: '#E5534B', CANCELLED: '#8A8F98' };
const money = (n: number | null | undefined) => (n == null ? '—' : n.toLocaleString(undefined, { minimumFractionDigits: 2, maximumFractionDigits: 2 }));

function Pill({ task }: { task: ClearanceTask }) {
  const c = STATUS_COLOR[task.status] ?? 'var(--txt-mut)';
  return <span style={{ color: c, border: `1px solid ${c}`, borderRadius: 10, padding: '2px 8px', fontSize: 11, fontWeight: 600, whiteSpace: 'nowrap' }}>{CLEARANCE_LABEL[task.status] ?? task.status}</span>;
}

// ---------------------------------------------------------------------------------------------------- assets (US-E09)

/** Every asset assigned to the exiting employee, each marked returned, lost or damaged. */
export function AssetsPanel({ caseId, onChanged }: { caseId: string; onChanged: () => void }) {
  const token = useAuthStore((s) => s.token)!;
  const { showToast } = useToast();
  const [rows, setRows] = useState<AssetReturn[] | null>(null);
  const [open, setOpen] = useState<string | null>(null);
  const [status, setStatus] = useState<'RETURNED' | 'LOST' | 'DAMAGED'>('RETURNED');
  const [condition, setCondition] = useState('GOOD');
  const [amount, setAmount] = useState('');
  const [remarks, setRemarks] = useState('');
  const [error, setError] = useState('');
  const [busy, setBusy] = useState(false);

  const load = useCallback(() => {
    exitApi.assets(token, caseId).then(setRows).catch((e) => showToast('error', e instanceof Error ? e.message : 'Could not load the assets'));
  }, [token, caseId, showToast]);
  useEffect(load, [load]);

  const begin = (id: string) => { setOpen(id); setStatus('RETURNED'); setCondition('GOOD'); setAmount(''); setRemarks(''); setError(''); };
  const save = async (a: AssetReturn) => {
    const loss = status !== 'RETURNED';
    if (loss && !(Number(amount) > 0)) { setError('A recovery amount is required for a lost or damaged asset'); return; }
    setBusy(true);
    try {
      await exitApi.markAsset(token, a.id, {
        status, condition: status === 'RETURNED' ? condition : undefined, recoveryAmount: loss ? Number(amount) : null, remarks: remarks.trim() || undefined,
      });
      showToast('success', loss ? 'Recorded – the recovery is added to the F&F deductions' : 'Asset marked as returned');
      setOpen(null);
      load();
      onChanged();
    } catch (e) {
      showToast('error', e instanceof Error ? e.message : 'Could not update the asset');
    } finally { setBusy(false); }
  };

  if (!rows) return <div style={{ fontSize: 13, color: 'var(--txt-mut)' }}>Loading assets…</div>;
  if (rows.length === 0) return <div style={{ fontSize: 13, color: 'var(--txt-mut)' }}>No assets are assigned to this employee.</div>;
  return (
    <div style={{ overflowX: 'auto' }}>
      <table style={{ width: '100%', borderCollapse: 'collapse' }}>
        <thead><tr><th style={th}>Asset</th><th style={th}>Serial no.</th><th style={th}>Status</th><th style={th}>Condition</th><th style={th}>Returned</th><th style={th}>Recovery</th><th style={th} /></tr></thead>
        <tbody>
          {rows.map((a) => (
            <tr key={a.id}>
              <td style={td}>{[a.category, a.brand, a.model].filter(Boolean).join(' ')} <span style={{ color: 'var(--txt-mut)' }}>{a.assetTag}</span></td>
              <td style={td}>{a.serialNumber ?? '—'}</td>
              <td style={td}>{a.status === 'PENDING' ? 'Pending' : a.status.charAt(0) + a.status.slice(1).toLowerCase()}</td>
              <td style={td}>{a.returnCondition ?? '—'}</td>
              <td style={td}>{fmt(a.returnedOn)}</td>
              <td style={td}>{a.recoveryAmount ? money(a.recoveryAmount) : '—'}</td>
              <td style={td}>
                {a.status === 'PENDING' && open !== a.id && <button style={btnGhost} onClick={() => begin(a.id)}>Record</button>}
              </td>
            </tr>
          ))}
        </tbody>
      </table>
      {rows.filter((a) => a.id === open).map((a) => (
        <div key={a.id} style={{ ...card, display: 'grid', gap: 12, marginTop: 10 }}>
          <div style={labelStyle}>Record {a.assetTag}</div>
          <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(180px, 1fr))', gap: 12 }}>
            <Field label="Outcome">
              <select style={input} value={status} onChange={(e) => { setStatus(e.target.value as typeof status); setError(''); }}>
                <option value="RETURNED">Returned</option><option value="DAMAGED">Damaged</option><option value="LOST">Lost</option>
              </select>
            </Field>
            {status === 'RETURNED' && (
              <Field label="Condition on return">
                <select style={input} value={condition} onChange={(e) => setCondition(e.target.value)}><option value="GOOD">Good</option><option value="FAIR">Fair</option></select>
              </Field>
            )}
            {status !== 'RETURNED' && (
              <Field label="Recovery amount" error={error}>
                <input type="number" min={0} style={input} value={amount} onChange={(e) => { setAmount(e.target.value); setError(''); }} />
              </Field>
            )}
          </div>
          <Field label="Remarks"><input style={input} maxLength={1000} value={remarks} onChange={(e) => setRemarks(e.target.value)} /></Field>
          <div style={{ display: 'flex', gap: 10 }}>
            <button style={btn} disabled={busy} onClick={() => save(a)}>Save</button>
            <button style={btnGhost} disabled={busy} onClick={() => setOpen(null)}>Cancel</button>
          </div>
        </div>
      ))}
    </div>
  );
}

// ---------------------------------------------------------------------------------------------------- one task

/** Mark a task cleared, report dues (amount and remarks mandatory) or re-open it. */
function TaskActions({ task, onChanged }: { task: ClearanceTask; onChanged: () => void }) {
  const token = useAuthStore((s) => s.token)!;
  const { showToast } = useToast();
  const [mode, setMode] = useState<'idle' | 'dues'>('idle');
  const [amount, setAmount] = useState(task.duesAmount ? String(task.duesAmount) : '');
  const [remarks, setRemarks] = useState(task.remarks ?? '');
  const [errors, setErrors] = useState<{ amount?: string; remarks?: string }>({});
  const [busy, setBusy] = useState(false);

  const run = async (status: 'PENDING' | 'CLEARED' | 'DUES_FOUND') => {
    if (status === 'DUES_FOUND') {
      const e: { amount?: string; remarks?: string } = {};
      if (!(Number(amount) > 0)) e.amount = 'Enter the amount due';
      if (!remarks.trim()) e.remarks = 'Remarks are required';
      setErrors(e);
      if (Object.keys(e).length) return;
    }
    setBusy(true);
    try {
      await exitApi.updateClearance(token, task.id, { status, remarks: remarks.trim() || undefined, duesAmount: status === 'DUES_FOUND' ? Number(amount) : null });
      showToast('success', status === 'CLEARED' ? 'Task cleared' : status === 'DUES_FOUND' ? 'Dues recorded – added to the final settlement' : 'Task re-opened');
      setMode('idle');
      onChanged();
    } catch (e) {
      showToast('error', e instanceof Error ? e.message : 'Could not update the task');
    } finally { setBusy(false); }
  };

  if (task.status === 'CANCELLED') return null;
  return (
    <div style={{ display: 'grid', gap: 10 }}>
      {mode === 'dues' && (
        <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(200px, 1fr))', gap: 12 }}>
          <Field label="Amount due" error={errors.amount}><input type="number" min={0} style={input} value={amount} onChange={(e) => { setAmount(e.target.value); setErrors({}); }} /></Field>
          <Field label="Remarks" error={errors.remarks}><input style={input} maxLength={2000} value={remarks} onChange={(e) => { setRemarks(e.target.value); setErrors({}); }} /></Field>
        </div>
      )}
      <div style={{ display: 'flex', gap: 8, flexWrap: 'wrap' }}>
        {mode === 'idle' && task.status !== 'CLEARED' && <button style={btn} disabled={busy} onClick={() => run('CLEARED')}>Mark cleared</button>}
        {mode === 'idle' && task.status !== 'CLEARED' && <button style={btnGhost} disabled={busy} onClick={() => setMode('dues')}>Dues found</button>}
        {mode === 'dues' && <button style={btn} disabled={busy} onClick={() => run('DUES_FOUND')}>Save dues</button>}
        {mode === 'dues' && <button style={btnGhost} disabled={busy} onClick={() => setMode('idle')}>Cancel</button>}
        {mode === 'idle' && task.status !== 'PENDING' && <button style={btnGhost} disabled={busy} onClick={() => run('PENDING')}>Re-open</button>}
      </div>
    </div>
  );
}

function TaskRow({ task, caseId, canAct, onChanged }: { task: ClearanceTask; caseId: string; canAct: boolean; onChanged: () => void }) {
  const [assets, setAssets] = useState(false);
  const overdue = task.overdue;
  return (
    <div style={{ borderTop: '1px solid var(--line2)', padding: '12px 0', display: 'grid', gap: 8, background: overdue ? 'rgba(229,83,75,.07)' : undefined, paddingLeft: overdue ? 8 : 0 }}>
      <div style={{ display: 'flex', justifyContent: 'space-between', gap: 12, flexWrap: 'wrap' }}>
        <div>
          <div style={{ fontSize: 13, fontWeight: 600, color: 'var(--txt)' }}>{task.title}</div>
          <div style={{ fontSize: 12, color: overdue ? '#E5534B' : 'var(--txt-mut)' }}>
            {DEPARTMENT_LABEL(task.department)}{task.ownerName ? ` · ${task.ownerName}` : ''}
            {task.dueDate && task.status !== 'CLEARED' && task.status !== 'CANCELLED' ? ` · due ${fmt(task.dueDate)}${overdue ? ' (overdue)' : ''}` : ''}
            {task.status === 'CLEARED' && task.clearedAt ? ` · cleared ${fmt(task.clearedAt)}` : ''}
          </div>
        </div>
        <Pill task={task} />
      </div>
      {task.status === 'DUES_FOUND' && <div style={{ fontSize: 12, color: '#E5534B' }}>Dues {money(task.duesAmount)}{task.remarks ? ` – ${task.remarks}` : ''}</div>}
      {task.status !== 'DUES_FOUND' && task.remarks && <div style={{ fontSize: 12, color: 'var(--txt-mut)' }}>{task.remarks}</div>}
      {canAct && task.tracksAssets && task.status !== 'CANCELLED' && (
        <div>
          <button style={{ ...btnGhost, padding: '4px 10px', fontSize: 12 }} onClick={() => setAssets((v) => !v)}>{assets ? 'Hide assets' : 'Show assets'}</button>
          {assets && <div style={{ marginTop: 10 }}><AssetsPanel caseId={caseId} onChanged={onChanged} /></div>}
        </div>
      )}
      {canAct && <TaskActions task={task} onChanged={onChanged} />}
    </div>
  );
}

// ---------------------------------------------------------------------------------------------------- HR case view

/** Org case detail: the whole checklist, actionable by HR with approve rights and read-only for everyone else. */
export function ClearancePanel({ detail, editable, onChanged }: { detail: ExitCaseDetail; editable: boolean; onChanged: () => void }) {
  const tasks = detail.clearance;
  if (tasks.length === 0) return null;
  const live = detail.exitCase.status === 'APPROVED' || detail.exitCase.status === 'CLEARANCE_COMPLETED';
  const dues = tasks.filter((t) => t.status === 'DUES_FOUND').reduce((n, t) => n + (t.duesAmount ?? 0), 0);
  return (
    <div style={card}>
      <div style={labelStyle}>Clearance checklist</div>
      {detail.exitCase.status === 'CLEARANCE_COMPLETED' && <div style={{ fontSize: 13, color: '#3FB27F', marginBottom: 6 }}>Every department has cleared. Completed {fmt(detail.exitCase.clearanceCompletedAt)}.</div>}
      {dues > 0 && <div style={{ fontSize: 13, color: '#E5534B', marginBottom: 6 }}>Dues of {money(dues)} will be deducted in the final settlement.</div>}
      {tasks.map((t) => <TaskRow key={t.id} task={t} caseId={detail.exitCase.id} canAct={live && editable} onChanged={onChanged} />)}
    </div>
  );
}

// ---------------------------------------------------------------------------------------------------- owner inbox

/** Clearance tasks assigned to the signed-in user (manager, IT, Admin, Finance, HR) across all exits. */
export function MyClearanceView() {
  const token = useAuthStore((s) => s.token)!;
  const can = useCan();
  const { showToast } = useToast();
  const [rows, setRows] = useState<MyClearanceTask[] | null>(null);
  const load = useCallback(() => {
    exitApi.myClearance(token).then(setRows).catch((e) => showToast('error', e instanceof Error ? e.message : 'Could not load your clearance tasks'));
  }, [token, showToast]);
  useEffect(load, [load]);

  if (!rows) return <div style={{ color: 'var(--txt-mut)' }}>Loading…</div>;
  if (rows.length === 0) return <div style={{ ...card, textAlign: 'center', color: 'var(--txt-mut)', fontSize: 13 }}>No clearance tasks are waiting for you.</div>;
  const byCase = rows.reduce<Record<string, MyClearanceTask[]>>((m, r) => { (m[r.caseId] ??= []).push(r); return m; }, {});
  return (
    <div style={{ display: 'grid', gap: 16 }}>
      {Object.entries(byCase).map(([caseId, list]) => (
        <div key={caseId} style={card}>
          <div style={{ display: 'flex', justifyContent: 'space-between', flexWrap: 'wrap', gap: 8 }}>
            <div>
              <strong style={{ color: 'var(--txt)' }}>{list[0].employeeName}</strong>
              <span style={{ fontSize: 12, color: 'var(--txt-mut)' }}> {list[0].employeeCode ? `· ${list[0].employeeCode} ` : ''}· last working day {fmt(list[0].lastWorkingDay)}</span>
            </div>
            {can('exit_management', 'VIEW') && <Link to={`/exit/org/${caseId}`} style={{ fontSize: 12, color: 'var(--accent, #3b82f6)' }}>Open case</Link>}
          </div>
          {list.map((r) => <TaskRow key={r.task.id} task={r.task} caseId={caseId} canAct onChanged={load} />)}
        </div>
      ))}
    </div>
  );
}
