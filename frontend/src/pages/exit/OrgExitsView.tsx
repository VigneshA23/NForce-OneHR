import { useEffect, useMemo, useState } from 'react';
import { useNavigate } from 'react-router-dom';
import {
  exitApi, type ExitCase, type ExitDashboard, type ExitSettings, type ExitType, type ShortfallDecision,
} from '../../api/exit';
import { employeesApi, type EmployeeRecord } from '../../api/employees';
import { useAuthStore } from '../../store/authStore';
import { useCan } from '../../lib/access';
import { useToast } from '../../context/ToastContext';
import { btn, card, EXIT_TYPE_LABEL, Field, fmt, input, labelStyle, SHORTFALL_LABEL, STATUS_LABEL, today } from './shared';
import { CaseTable } from './TeamExitsView';

type Tab = 'cases' | 'dashboard' | 'settings' | 'initiate';

function Dashboard() {
  const token = useAuthStore((s) => s.token)!;
  const [d, setD] = useState<ExitDashboard | null>(null);
  useEffect(() => { exitApi.dashboard(token).then(setD).catch(() => setD(null)); }, [token]);
  if (!d) return <div style={{ color: 'var(--txt-mut)' }}>Loading…</div>;
  const tiles: [string, number][] = [
    ['Active exits', d.active], ['Pending manager', d.pendingManager], ['Under discussion', d.underDiscussion],
    ['Pending HR', d.pendingHr], ['Serving notice', d.serving], ['Escalated', d.escalated], ['Withdrawal requests', d.withdrawalRequests],
  ];
  return (
    <div style={{ display: 'grid', gap: 16 }}>
      <div style={{ display: 'flex', flexWrap: 'wrap', gap: 12 }}>
        {tiles.map(([t, v]) => (
          <div key={t} style={{ ...card, flex: '1 1 150px', minWidth: 150 }}>
            <div style={labelStyle}>{t}</div>
            <div style={{ fontSize: 26, fontWeight: 700, color: 'var(--txt)' }}>{v}</div>
          </div>
        ))}
      </div>
      <div style={card}>
        <div style={labelStyle}>All cases by status</div>
        <ul style={{ margin: 0, padding: 0, listStyle: 'none', fontSize: 13 }}>
          {Object.entries(d.byStatus).map(([s, n]) => (
            <li key={s} style={{ display: 'flex', justifyContent: 'space-between', padding: '3px 0' }}>
              <span>{STATUS_LABEL[s as keyof typeof STATUS_LABEL] ?? s}</span><strong>{n}</strong>
            </li>
          ))}
        </ul>
      </div>
    </div>
  );
}

function Settings() {
  const token = useAuthStore((s) => s.token)!;
  const can = useCan();
  const { showToast } = useToast();
  const [s, setS] = useState<Omit<ExitSettings, 'updatedAt'> | null>(null);
  const editable = can('exit_management', 'CONFIGURE');
  useEffect(() => { exitApi.settings(token).then(({ updatedAt: _u, ...rest }) => setS(rest)).catch(() => undefined); }, [token]);
  if (!s) return <div style={{ color: 'var(--txt-mut)' }}>Loading…</div>;
  const num = (k: keyof typeof s) => (
    <input type="number" min={0} style={input} disabled={!editable} value={s[k]} onChange={(e) => setS({ ...s, [k]: Number(e.target.value) })} />
  );
  const save = () => exitApi.updateSettings(token, s).then(() => showToast('success', 'Settings saved'))
    .catch((e) => showToast('error', e instanceof Error ? e.message : 'Could not save'));
  return (
    <div style={{ ...card, display: 'grid', gap: 14, maxWidth: 520 }}>
      <Field label="Notice period – confirmed employees (days)">{num('noticeDaysConfirmed')}</Field>
      <Field label="Notice period – employees on probation (days)">{num('noticeDaysProbation')}</Field>
      <Field label="Manager SLA before escalation (days)">{num('managerSlaDays')}</Field>
      {editable && <div><button style={btn} onClick={save}>Save settings</button></div>}
    </div>
  );
}

function Initiate({ onDone }: { onDone: (id: string) => void }) {
  const token = useAuthStore((s) => s.token)!;
  const { showToast } = useToast();
  const [people, setPeople] = useState<EmployeeRecord[]>([]);
  const [employeeUserId, setEmployee] = useState('');
  const [exitType, setExitType] = useState<ExitType>('TERMINATION');
  const [reasonDetail, setReason] = useState('');
  const [reasonCode, setCode] = useState('');
  const [lwd, setLwd] = useState('');
  const [shortfall, setShortfall] = useState<ShortfallDecision | ''>('');
  const [errors, setErrors] = useState<Record<string, string>>({});
  const [busy, setBusy] = useState(false);
  useEffect(() => { employeesApi.list(token).then(setPeople).catch(() => setPeople([])); }, [token]);

  const submit = async () => {
    const e: Record<string, string> = {};
    if (!employeeUserId) e.employee = 'Select an employee';
    if (!reasonDetail.trim()) e.reason = 'Enter a reason';
    if (!lwd) e.lwd = 'Choose the last working day';
    setErrors(e);
    if (Object.keys(e).length) return;
    const past = lwd < today();
    if (past && !window.confirm(`The last working day (${fmt(lwd)}) is in the past. Proceed anyway? This will be logged.`)) return;
    setBusy(true);
    try {
      const d = await exitApi.initiate(token, { employeeUserId, exitType, reasonDetail: reasonDetail.trim(), reasonCode: reasonCode.trim() || undefined, lwd, shortfallDecision: shortfall || null, confirmPastLwd: past });
      showToast('success', 'Exit initiated');
      onDone(d.exitCase.id);
    } catch (err) {
      showToast('error', err instanceof Error ? err.message : 'Could not initiate the exit');
    } finally { setBusy(false); }
  };

  return (
    <div style={{ ...card, display: 'grid', gap: 14, maxWidth: 620 }}>
      <Field label="Employee" error={errors.employee}>
        <select style={input} value={employeeUserId} onChange={(e) => setEmployee(e.target.value)}>
          <option value="">Select…</option>
          {people.map((p) => <option key={p.userId} value={p.userId}>{p.fullName} ({p.employeeCode})</option>)}
        </select>
      </Field>
      <Field label="Exit type">
        <select style={input} value={exitType} onChange={(e) => setExitType(e.target.value as ExitType)}>
          {(Object.keys(EXIT_TYPE_LABEL) as ExitType[]).map((k) => <option key={k} value={k}>{EXIT_TYPE_LABEL[k]}</option>)}
        </select>
      </Field>
      <Field label="Reason" error={errors.reason}><textarea style={{ ...input, minHeight: 70 }} value={reasonDetail} onChange={(e) => setReason(e.target.value)} /></Field>
      <Field label="Reason code"><input style={input} maxLength={60} value={reasonCode} onChange={(e) => setCode(e.target.value)} /></Field>
      <Field label="Last working day" error={errors.lwd}><input type="date" style={input} value={lwd} onChange={(e) => setLwd(e.target.value)} /></Field>
      <Field label="Notice shortfall">
        <select style={input} value={shortfall} onChange={(e) => setShortfall(e.target.value as ShortfallDecision | '')}>
          <option value="">No decision</option>
          {(Object.keys(SHORTFALL_LABEL) as ShortfallDecision[]).map((k) => <option key={k} value={k}>{SHORTFALL_LABEL[k]}</option>)}
        </select>
      </Field>
      <div><button style={btn} disabled={busy} onClick={submit}>{busy ? 'Saving…' : 'Initiate exit'}</button></div>
    </div>
  );
}

/** Org → Exits: dashboard, every exit case, settings and HR-initiated exits. */
export default function OrgExitsView() {
  const token = useAuthStore((s) => s.token)!;
  const can = useCan();
  const navigate = useNavigate();
  const { showToast } = useToast();
  const [tab, setTab] = useState<Tab>('cases');
  const [rows, setRows] = useState<ExitCase[] | null>(null);
  const [status, setStatus] = useState('');
  const [q, setQ] = useState('');

  useEffect(() => {
    if (tab !== 'cases') return;
    const t = setTimeout(() => {
      exitApi.orgCases(token, status || undefined, q.trim() || undefined).then(setRows)
        .catch((e) => showToast('error', e instanceof Error ? e.message : 'Could not load exits'));
    }, 250);
    return () => clearTimeout(t);
  }, [token, tab, status, q, showToast]);

  const tabs = useMemo<[Tab, string][]>(() => [
    ['cases', 'All exits'], ['dashboard', 'Dashboard'], ...(can('exit_management', 'APPROVE') ? [['initiate', 'Initiate exit'] as [Tab, string]] : []), ['settings', 'Settings'],
  ], [can]);

  return (
    <div style={{ display: 'grid', gap: 16 }}>
      <div style={{ display: 'flex', gap: 8, flexWrap: 'wrap' }}>
        {tabs.map(([k, label]) => (
          <button key={k} onClick={() => setTab(k)} style={{ ...btn, background: tab === k ? 'var(--accent, #3b82f6)' : 'transparent', color: tab === k ? '#fff' : 'var(--txt)', border: '1px solid var(--line2)' }}>{label}</button>
        ))}
      </div>
      {tab === 'dashboard' && <Dashboard />}
      {tab === 'settings' && <Settings />}
      {tab === 'initiate' && <Initiate onDone={(id) => navigate(`/exit/org/${id}`)} />}
      {tab === 'cases' && (
        <div style={card}>
          <div style={{ display: 'flex', gap: 12, flexWrap: 'wrap', marginBottom: 12 }}>
            <input style={{ ...input, maxWidth: 260 }} placeholder="Search name or code" value={q} onChange={(e) => setQ(e.target.value)} />
            <select style={{ ...input, maxWidth: 240 }} value={status} onChange={(e) => setStatus(e.target.value)}>
              <option value="">All statuses</option>
              {Object.entries(STATUS_LABEL).map(([k, v]) => <option key={k} value={k}>{v}</option>)}
            </select>
          </div>
          {rows ? <CaseTable rows={rows} base="/exit/org" /> : <div style={{ color: 'var(--txt-mut)' }}>Loading…</div>}
        </div>
      )}
    </div>
  );
}
