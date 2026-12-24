import { useEffect, useMemo, useState } from 'react';
import { useNavigate } from 'react-router-dom';
import {
  exitApi, type ExitCase, type ExitDashboard, type ExitSettings, type ExitType, type ShortfallDecision,
} from '../../api/exit';
import { employeesApi, type EmployeeRecord } from '../../api/employees';
import { leaveConfigApi, type LeaveType } from '../../api/leave';
import { useAuthStore } from '../../store/authStore';
import { useCan } from '../../lib/access';
import { useToast } from '../../context/ToastContext';
import { splitReasonCodes } from '../../lib/exitRules';
import ExitDashboardView from './ExitDashboard';
import { ClearanceConfig, InterviewQuestionsConfig } from './ExitConfigViews';
import { InterviewAnalytics } from './InterviewViews';
import { btn, btnGhost, card, EXIT_TYPE_LABEL, Field, fmt, input, labelStyle, ReasonCodeField, SHORTFALL_LABEL, STATUS_LABEL, today } from './shared';
import { CaseTable } from './TeamExitsView';

type Tab = 'cases' | 'dashboard' | 'settings' | 'initiate' | 'clearance' | 'interview';

function Settings() {
  const token = useAuthStore((s) => s.token)!;
  const can = useCan();
  const { showToast } = useToast();
  const [s, setS] = useState<Omit<ExitSettings, 'updatedAt'> | null>(null);
  const [codesText, setCodesText] = useState('');
  const editable = can('exit_management', 'CONFIGURE');
  const [leaveTypes, setLeaveTypes] = useState<LeaveType[]>([]);
  useEffect(() => {
    leaveConfigApi.listTypes(token).then((t) => setLeaveTypes(t.filter((x) => x.active && x.classification === 'PAID'))).catch(() => setLeaveTypes([]));
  }, [token]);
  useEffect(() => { exitApi.settings(token).then(({ updatedAt: _u, ...rest }) => { setS(rest); setCodesText(rest.reasonCodes.join(', ')); }).catch(() => undefined); }, [token]);
  if (!s) return <div style={{ color: 'var(--txt-mut)' }}>Loading…</div>;
  const num = (k: 'noticeDaysConfirmed' | 'noticeDaysProbation' | 'managerSlaDays') => (
    <input type="number" min={0} style={input} disabled={!editable} value={s[k]} onChange={(e) => setS({ ...s, [k]: Number(e.target.value) })} />
  );
  const n = (label: string, k: 'encashDivisor' | 'gratuityMinYears' | 'gratuityRoundUpDays' | 'gratuityDivisor' | 'gratuityDays' | 'gratuityCap' | 'fnfPaymentDays' | 'exAccessDays') => (
    <Field label={label}>
      <input type="number" min={0} style={input} disabled={!editable} value={s[k]} onChange={(e) => setS({ ...s, [k]: Number(e.target.value) })} />
    </Field>
  );
  const save = () => exitApi.updateSettings(token, s).then(() => showToast('success', 'Settings saved'))
    .catch((e) => showToast('error', e instanceof Error ? e.message : 'Could not save'));
  return (
    <div style={{ ...card, display: 'grid', gap: 14, maxWidth: 520 }}>
      <Field label="Notice period – confirmed employees (days)">{num('noticeDaysConfirmed')}</Field>
      <Field label="Notice period – employees on probation (days)">{num('noticeDaysProbation')}</Field>
      <Field label="Manager SLA before escalation (days)">{num('managerSlaDays')}</Field>
      <Field label="Notice recovery is calculated on">
        <select style={input} disabled={!editable} value={s.buyoutBasis} onChange={(e) => setS({ ...s, buyoutBasis: e.target.value as 'BASIC' | 'GROSS' })}>
          <option value="BASIC">Basic pay</option>
          <option value="GROSS">Gross pay</option>
        </select>
      </Field>
      <label style={{ fontSize: 13, display: 'flex', gap: 8, alignItems: 'center' }}>
        <input type="checkbox" disabled={!editable} checked={s.allowLeaveAdjustment} onChange={(e) => setS({ ...s, allowLeaveAdjustment: e.target.checked })} />
        Allow available leave to be adjusted against a notice shortfall
      </label>
      {s.allowLeaveAdjustment && (
        <Field label="Leave type used for the adjustment (e.g. Earned Leave)">
          <select style={input} disabled={!editable} value={s.leaveAdjustTypeId ?? ''} onChange={(e) => setS({ ...s, leaveAdjustTypeId: e.target.value || null })}>
            <option value="">Select…</option>
            {leaveTypes.map((t) => <option key={t.id} value={t.id}>{t.name}</option>)}
          </select>
        </Field>
      )}
      <Field label="Retirement age (years)">
        <input type="number" min={40} max={80} style={input} disabled={!editable} value={s.retirementAge} onChange={(e) => setS({ ...s, retirementAge: Number(e.target.value) })} />
      </Field>
      <Field label="Exit interview opens (days before the last working day)">
        <input type="number" min={0} max={60} style={input} disabled={!editable} value={s.interviewWindowDays} onChange={(e) => setS({ ...s, interviewWindowDays: Number(e.target.value) })} />
      </Field>
      <div style={{ ...labelStyle, marginTop: 6 }}>Leave encashment</div>
      <Field label="Encashment pay basis">
        <select style={input} disabled={!editable} value={s.encashBasis} onChange={(e) => setS({ ...s, encashBasis: e.target.value as 'BASIC' | 'BASIC_DA' })}>
          <option value="BASIC">Basic</option><option value="BASIC_DA">Basic + DA</option>
        </select>
      </Field>
      {n('Per-day divisor (26 or 30)', 'encashDivisor')}
      <Field label="Maximum days that can be encashed (blank = no limit)">
        <input type="number" min={0} style={input} disabled={!editable} value={s.encashMaxDays ?? ''} onChange={(e) => setS({ ...s, encashMaxDays: e.target.value === '' ? null : Number(e.target.value) })} />
      </Field>
      <div style={{ ...labelStyle, marginTop: 6 }}>Gratuity</div>
      <label style={{ fontSize: 13, display: 'flex', gap: 8, alignItems: 'center' }}>
        <input type="checkbox" disabled={!editable} checked={s.gratuityEnabled} onChange={(e) => setS({ ...s, gratuityEnabled: e.target.checked })} /> Pay gratuity on exit
      </label>
      {n('Minimum years of service', 'gratuityMinYears')}
      {n('Days into the next year that count as a completed year', 'gratuityRoundUpDays')}
      {n('Days per year of service (15)', 'gratuityDays')}
      {n('Divisor (26)', 'gratuityDivisor')}
      {n('Maximum gratuity', 'gratuityCap')}
      <div style={{ fontSize: 12, color: 'var(--txt-mut)' }}>Confirm these rules with HR or legal; the Labour Codes change eligibility and the F&amp;F payment timeline.</div>
      <div style={{ ...labelStyle, marginTop: 6 }}>Settlement, access and reasons</div>
      {n('F&F payment due (days after the last working day)', 'fnfPaymentDays')}
      {n('Ex-employee access (days after exit)', 'exAccessDays')}
      <Field label="Exit reason codes (comma separated)">
        <input style={input} disabled={!editable} value={codesText} onChange={(e) => { setCodesText(e.target.value); setS({ ...s, reasonCodes: splitReasonCodes(e.target.value) }); }} />
      </Field>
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
  const [noticeDate, setNoticeDate] = useState(today());
  const [lwd, setLwd] = useState('');
  const [immediateEffect, setImmediate] = useState(false);
  const [absentSince, setAbsentSince] = useState('');
  const [notices, setNotices] = useState<string[]>([]);
  const [shortfall, setShortfall] = useState<ShortfallDecision | ''>('');
  const [letter, setLetter] = useState<File | null>(null);
  const [retirementNote, setRetirementNote] = useState('');
  const [errors, setErrors] = useState<Record<string, string>>({});
  const [busy, setBusy] = useState(false);
  useEffect(() => { employeesApi.list(token).then(setPeople).catch(() => setPeople([])); }, [token]);

  // Retirement: the LWD defaults to date of birth + the policy retirement age.
  useEffect(() => {
    setRetirementNote('');
    if (exitType !== 'RETIREMENT' || !employeeUserId) return;
    exitApi.retirementDate(token, employeeUserId)
      .then((r) => { setLwd(r.retirementDate); setRetirementNote(`Retirement date from date of birth ${fmt(r.dateOfBirth)} and retirement age ${r.retirementAge}.`); })
      .catch((e) => setRetirementNote(e instanceof Error ? e.message : 'Could not work out the retirement date'));
  }, [token, exitType, employeeUserId]);
  useEffect(() => { if (exitType !== 'TERMINATION') setImmediate(false); }, [exitType]);
  useEffect(() => { if (immediateEffect) setLwd(today()); }, [immediateEffect]);

  const absconding = exitType === 'ABSCONDING';
  const submit = async () => {
    const e: Record<string, string> = {};
    if (!employeeUserId) e.employee = 'Select an employee';
    if (!reasonDetail.trim()) e.reason = 'Enter a reason';
    if (!lwd) e.lwd = 'Choose the last working day';
    if (absconding && !absentSince) e.absent = 'Enter the date the employee has been absent since';
    if (noticeDate && lwd && noticeDate > lwd) e.notice = 'The notice date cannot be after the last working day';
    setErrors(e);
    if (Object.keys(e).length) return;
    const past = lwd < today();
    if (past && !window.confirm(`The last working day (${fmt(lwd)}) is in the past. Proceed anyway? This will be logged.`)) return;
    if (immediateEffect && !window.confirm('The employee will be signed out and lose system access right away. Continue?')) return;
    setBusy(true);
    try {
      const d = await exitApi.initiate(token, {
        employeeUserId, exitType, reasonDetail: reasonDetail.trim(), reasonCode: reasonCode.trim() || undefined,
        // With immediate effect the server's own "today" is used, so a time-zone difference cannot get in the way.
        lwd: immediateEffect ? null : lwd, noticeDate: immediateEffect && noticeDate >= today() ? null : noticeDate || null,
        immediateEffect, absentSince: absconding ? absentSince : null, noticesSentDates: absconding ? notices.filter(Boolean) : [],
        shortfallDecision: shortfall || null, confirmPastLwd: past,
      }, letter);
      showToast('success', immediateEffect ? 'Exit initiated – system access has ended' : 'Exit initiated');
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
          {(Object.keys(EXIT_TYPE_LABEL) as ExitType[]).filter((k) => k !== 'RESIGNATION').map((k) => <option key={k} value={k}>{EXIT_TYPE_LABEL[k]}</option>)}
        </select>
      </Field>
      <Field label="Reason" error={errors.reason}><textarea style={{ ...input, minHeight: 70 }} value={reasonDetail} onChange={(e) => setReason(e.target.value)} /></Field>
      <ReasonCodeField value={reasonCode} onChange={setCode} />
      {absconding && (
        <>
          <Field label="Absent since" error={errors.absent}><input type="date" style={input} max={today()} value={absentSince} onChange={(e) => setAbsentSince(e.target.value)} /></Field>
          <Field label="Dates notices were sent">
            <div style={{ display: 'grid', gap: 6 }}>
              {notices.map((n, i) => (
                <div key={i} style={{ display: 'flex', gap: 6 }}>
                  <input type="date" style={input} max={today()} value={n} onChange={(e) => setNotices(notices.map((x, j) => (j === i ? e.target.value : x)))} />
                  <button type="button" style={btnGhost} onClick={() => setNotices(notices.filter((_, j) => j !== i))}>Remove</button>
                </div>
              ))}
              <div><button type="button" style={btnGhost} onClick={() => setNotices([...notices, ''])}>+ Add date</button></div>
            </div>
          </Field>
          <div style={{ fontSize: 12, color: '#E0A93B' }}>The employee will not be notified on their work email, and F&amp;F is held until HR releases it.</div>
        </>
      )}
      {exitType === 'TERMINATION' && (
        <label style={{ fontSize: 13, display: 'flex', gap: 8, alignItems: 'center' }}>
          <input type="checkbox" checked={immediateEffect} onChange={(e) => setImmediate(e.target.checked)} />
          Termination with immediate effect (the employee loses system access as soon as you save)
        </label>
      )}
      <Field label="Notice date" error={errors.notice}><input type="date" style={input} value={noticeDate} onChange={(e) => setNoticeDate(e.target.value)} /></Field>
      <Field label="Last working day" error={errors.lwd}>
        <input type="date" style={input} disabled={immediateEffect} value={lwd} onChange={(e) => setLwd(e.target.value)} />
        {retirementNote && <div style={{ fontSize: 12, color: 'var(--txt-mut)', marginTop: 4 }}>{retirementNote}</div>}
      </Field>
      {(exitType === 'TERMINATION' || absconding) && (
        <Field label="Notice shortfall">
          <select style={input} value={shortfall} onChange={(e) => setShortfall(e.target.value as ShortfallDecision | '')}>
            <option value="">Follow policy</option>
            {(Object.keys(SHORTFALL_LABEL) as ShortfallDecision[]).map((k) => <option key={k} value={k}>{SHORTFALL_LABEL[k]}</option>)}
          </select>
        </Field>
      )}
      <Field label={exitType === 'TERMINATION' ? 'Termination letter / show-cause notice (optional)' : 'Supporting document (optional)'}>
        <input type="file" accept=".pdf,.doc,.docx,.png,.jpg,.jpeg" onChange={(e) => setLetter(e.target.files?.[0] ?? null)} />
      </Field>
      <div><button style={btn} disabled={busy} onClick={submit}>{busy ? 'Saving…' : 'Initiate exit'}</button></div>
    </div>
  );
}


/** What is waiting on someone right now, across the organisation. The first three also filter the list below. */
function WaitingStrip({ d, status, onPick }: { d: ExitDashboard; status: string; onPick: (status: string) => void }) {
  const items: [string, number, string | null][] = [
    ['Waiting for manager', d.pendingManager, 'PENDING_MANAGER'], ['Under discussion', d.underDiscussion, 'UNDER_DISCUSSION'],
    ['Waiting for HR', d.pendingHr, 'PENDING_HR'], ['Escalated', d.escalated, null], ['Withdrawal requests', d.withdrawalRequests, null],
  ];
  return (
    <div style={{ display: 'flex', flexWrap: 'wrap', gap: 10, marginBottom: 14 }}>
      {items.map(([label, count, filter]) => {
        const box = { ...card, padding: '10px 12px', flex: '1 1 130px', minWidth: 130, textAlign: 'left' as const };
        const body = <><div style={labelStyle}>{label}</div><div style={{ fontSize: 20, fontWeight: 700, color: 'var(--txt)' }}>{count}</div></>;
        return filter
          ? <button key={label} type="button" aria-pressed={status === filter} onClick={() => onPick(status === filter ? '' : filter)} style={{ ...box, cursor: 'pointer', borderColor: status === filter ? 'var(--accent, #3b82f6)' : 'var(--line2)' }}>{body}</button>
          : <div key={label} style={box}>{body}</div>;
      })}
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
  const [waiting, setWaiting] = useState<ExitDashboard | null>(null);

  useEffect(() => { if (tab === 'cases') exitApi.dashboard(token).then(setWaiting).catch(() => setWaiting(null)); }, [token, tab]);

  useEffect(() => {
    if (tab !== 'cases') return;
    const t = setTimeout(() => {
      exitApi.orgCases(token, status || undefined, q.trim() || undefined).then(setRows)
        .catch((e) => showToast('error', e instanceof Error ? e.message : 'Could not load exits'));
    }, 250);
    return () => clearTimeout(t);
  }, [token, tab, status, q, showToast]);

  const tabs = useMemo<[Tab, string][]>(() => [
    ['cases', 'All exits'], ['dashboard', 'Dashboard'], ...(can('exit_management', 'APPROVE') ? [['initiate', 'Initiate exit'] as [Tab, string]] : []), ['clearance', 'Clearance setup'], ['interview', 'Exit interviews'], ['settings', 'Settings'],
  ], [can]);

  return (
    <div style={{ display: 'grid', gap: 16 }}>
      <div style={{ display: 'flex', gap: 8, flexWrap: 'wrap' }}>
        {tabs.map(([k, label]) => (
          <button key={k} onClick={() => setTab(k)} style={{ ...btn, background: tab === k ? 'var(--accent, #3b82f6)' : 'transparent', color: tab === k ? '#fff' : 'var(--txt)', border: '1px solid var(--line2)' }}>{label}</button>
        ))}
      </div>
      {tab === 'dashboard' && <ExitDashboardView />}
      {tab === 'settings' && <Settings />}
      {tab === 'clearance' && <ClearanceConfig />}
      {tab === 'interview' && (
        <div style={{ display: 'grid', gap: 16 }}>
          <InterviewAnalytics />
          <InterviewQuestionsConfig />
        </div>
      )}
      {tab === 'initiate' && <Initiate onDone={(id) => navigate(`/exit/org/${id}`)} />}
      {tab === 'cases' && (
        <div style={card}>
          {waiting && <WaitingStrip d={waiting} status={status} onPick={setStatus} />}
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
