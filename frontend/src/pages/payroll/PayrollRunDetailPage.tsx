import { useCallback, useEffect, useState, type ReactNode } from 'react';
import { useNavigate, useParams } from 'react-router-dom';
import {
  ArrowLeft, Users, IndianRupee, Wallet, CalendarCheck, PauseCircle, LockOpen, Lock, Play, UserRoundPlus, Gift,
  Receipt as ReceiptIcon, ShieldCheck, AlertTriangle, CheckCircle2, Check, PieChart, ClipboardList,
} from 'lucide-react';
import PageTitleBlock from '../../components/PageTitleBlock';
import { useAuthStore } from '../../store/authStore';
import { hasPermission } from '../../lib/permissions';
import { useToast } from '../../context/ToastContext';
import { payrollApi, type PayrollRunResponse, type PayrollRunEventResponse, type PayrollRunSummaryResponse, type PayrollRunStatus, type PayGroupResponse, type PreApprovalSummaryResponse, type PayrollRunStepResponse, type PayrollStepKey } from '../../api/payroll';
import {
  fmtCurrency, fmtDate, fmtDateTime, StatusBadge, StatTile, SectionHead, Modal, FormRow,
  labelStyle, inputStyle, BtnPrimary, BtnGhost, WithFaqPanel, useEmployeeDirectory, panelStyle, thStyle, tdStyle, type FaqItem,
} from './payrollShared';
import { STEP_DEFS, completedCount, incompleteSteps, stepStatusLine, STEP_STATUS_LABEL } from './payrollSteps';
import { PayrollOutcomeSection } from './PayrollOutcomeSection';
import './payroll.css';

export type RunAction = 'process' | 'lock' | 'unlock';

/** Which run-level buttons a status shows (PRK-01): Process Payroll while the run isn't locked (and it can be repeated),
 * Lock Payroll alongside it (enabled only once PROCESSED - see canLock), Unlock only on a LOCKED run. A hint only -
 * the backend's own guards are the real enforcement. */
export function availableActions(status: PayrollRunStatus): RunAction[] {
  switch (status) {
    case 'OPEN': return ['process', 'lock'];
    case 'PROCESSED': return ['process', 'lock'];
    case 'LOCKED': return ['unlock'];
    default: return [];
  }
}

export const canLock = (status: PayrollRunStatus) => status === 'PROCESSED';

/** "DEC-2026 (NOV 26 – DEC 25, 30 days)" */
export function runTitle(cycleStart: string, cycleEnd: string, days: number): string {
  const [ey, em] = cycleEnd.split('-').map(Number);
  const [, sm, sd] = cycleStart.split('-').map(Number);
  const [, , ed] = cycleEnd.split('-').map(Number);
  const mon = (m: number) => new Date(2000, m - 1, 1).toLocaleDateString('en-US', { month: 'short' }).toUpperCase();
  return `${mon(em)}-${ey} (${mon(sm)} ${sd} – ${mon(em)} ${ed}, ${days} days)`;
}

function daysInclusive(a: string, b: string) {
  const [y1, m1, d1] = a.split('-').map(Number); const [y2, m2, d2] = b.split('-').map(Number);
  return Math.round((Date.UTC(y2, m2 - 1, d2) - Date.UTC(y1, m1 - 1, d1)) / 86400000) + 1;
}

const STEP_ICON: Record<PayrollStepKey, ReactNode> = {
  LEAVE_ATTENDANCE: <CalendarCheck size={20} />, JOINERS_EXITS: <UserRoundPlus size={20} />, BONUS_REVISIONS_OT: <Gift size={20} />,
  REIMBURSEMENT_ADHOC: <ReceiptIcon size={20} />, HOLDS_ARREARS: <PauseCircle size={20} />, OVERRIDE: <ShieldCheck size={20} />,
};
const STEP_TONE: Record<PayrollStepKey, string> = {
  LEAVE_ATTENDANCE: 'var(--brand)', JOINERS_EXITS: 'var(--ok)', BONUS_REVISIONS_OT: 'var(--warn)',
  REIMBURSEMENT_ADHOC: 'var(--info)', HOLDS_ARREARS: 'var(--risk)', OVERRIDE: 'var(--brand)',
};

function UnlockModal({ onClose, onConfirm }: { onClose: () => void; onConfirm: (reason: string) => Promise<boolean> }) {
  const [reason, setReason] = useState('');
  const [submitting, setSubmitting] = useState(false);

  async function submit() {
    if (!reason.trim()) return;
    setSubmitting(true);
    try {
      if (await onConfirm(reason.trim())) onClose();
    } finally {
      setSubmitting(false);
    }
  }

  return (
    <Modal title="Unlock Payroll" subtitle="Moves this run back to PROCESSED so inputs can be edited and payroll processed again. Blocked if a later month is already locked." onClose={onClose}>
      <FormRow>
        <label style={labelStyle}>Reason</label>
        <textarea value={reason} onChange={e => setReason(e.target.value)} style={{ ...inputStyle, minHeight: 80, resize: 'vertical' }} />
      </FormRow>
      <div style={{ display: 'flex', gap: 10, justifyContent: 'flex-end' }}>
        <BtnGhost onClick={onClose}>Cancel</BtnGhost>
        <BtnPrimary onClick={submit} disabled={!reason.trim() || submitting}>{submitting ? 'Unlocking…' : 'Unlock'}</BtnPrimary>
      </div>
    </Modal>
  );
}

/** Confirmation before locking: the existing pre-approval checks - who needs attention and what changed in net pay since last month. */
function LockModal({ preApproval, steps, onClose, onConfirm }: { preApproval: PreApprovalSummaryResponse | null; steps: PayrollRunStepResponse[]; onClose: () => void; onConfirm: () => Promise<boolean> }) {
  const [submitting, setSubmitting] = useState(false);
  async function submit() {
    setSubmitting(true);
    try { if (await onConfirm()) onClose(); } finally { setSubmitting(false); }
  }
  const attention = preApproval?.needsAttentionDetails ?? [];
  const variances = preApproval?.variances ?? [];
  const open = incompleteSteps(steps);
  return (
    <Modal title="Lock Payroll" subtitle="Locking makes this month final: every input becomes read-only and payslips can be released. Only Unlock reopens it." onClose={onClose} wide>
      <div style={{ maxHeight: '55vh', overflowY: 'auto', marginBottom: 14 }}>
        {open.length > 0 && (
          <div style={{ ...panelStyle, padding: '10px 14px', marginBottom: 14, fontSize: 13 }}>
            <strong>{open.length} of {steps.length} steps aren't marked complete</strong> (you can still lock):
            <ul style={{ margin: '6px 0 0', paddingLeft: 18, color: 'var(--txt-mut)' }}>
              {open.map(st => <li key={st.stepKey}>{st.label} - {STEP_STATUS_LABEL[st.status]}</li>)}
            </ul>
          </div>
        )}
        {(preApproval?.draftSettlements?.length ?? 0) > 0 && (
          <div className="nf-pr-infobanner is-warn" role="alert" style={{ marginBottom: 14 }}>
            <span>
              <strong>{preApproval!.draftSettlements.length} Full &amp; Final settlement(s) are still drafts</strong> and are not in this payroll (you can still lock):
              <ul style={{ margin: '6px 0 0', paddingLeft: 18 }}>
                {preApproval!.draftSettlements.map(d => <li key={d.employeeId}>{d.employeeName} - last working day {fmtDate(d.lastWorkingDay)}</li>)}
              </ul>
            </span>
          </div>
        )}
        <div className="nf-pr-subhead">Needs attention ({attention.length})</div>
        {attention.length === 0
          ? <div style={{ color: 'var(--txt-mut)', fontSize: 13, marginBottom: 14 }}>No employees need attention.</div>
          : (
            <div style={{ ...panelStyle, marginBottom: 14 }}>
              <table className="nf-pr-table nf-pr-aligned nf-pr-c2" style={{ width: '100%', borderCollapse: 'collapse' }}>
                <thead><tr>{['Employee', 'Reason(s)'].map(h => <th key={h} style={thStyle}>{h}</th>)}</tr></thead>
                <tbody>{attention.map(i => <tr key={i.employeeId}><td style={tdStyle}>{i.employeeName}</td><td style={tdStyle}>{i.reasons.join(', ')}</td></tr>)}</tbody>
              </table>
            </div>
          )}
        <div className="nf-pr-subhead">Net pay changes since last month ({variances.length})</div>
        {variances.length === 0
          ? <div style={{ color: 'var(--txt-mut)', fontSize: 13 }}>No net-pay changes to review.</div>
          : (
            <div style={panelStyle}>
              <table className="nf-pr-table nf-pr-aligned nf-pr-c5" style={{ width: '100%', borderCollapse: 'collapse' }}>
                <thead><tr>{['Employee', 'Previous Net', 'Current Net', 'Change', 'Likely Reason(s)'].map(h => <th key={h} style={thStyle}>{h}</th>)}</tr></thead>
                <tbody>{variances.map(v => (
                  <tr key={v.employeeId}>
                    <td style={tdStyle}>{v.employeeName}</td><td style={tdStyle}>{fmtCurrency(v.previousNetPay)}</td><td style={tdStyle}>{fmtCurrency(v.currentNetPay)}</td>
                    <td style={{ ...tdStyle, color: v.delta >= 0 ? 'var(--ok)' : 'var(--risk)' }}>{v.delta >= 0 ? '+' : ''}{fmtCurrency(v.delta)}</td>
                    <td style={tdStyle}>{v.drivers.join(', ')}</td>
                  </tr>
                ))}</tbody>
              </table>
            </div>
          )}
      </div>
      <div style={{ display: 'flex', gap: 10, justifyContent: 'flex-end' }}>
        <BtnGhost onClick={onClose}>Cancel</BtnGhost>
        <BtnPrimary onClick={submit} disabled={submitting}>{submitting ? 'Locking…' : 'Confirm & Lock'}</BtnPrimary>
      </div>
    </Modal>
  );
}

const EVENT_LABEL: Record<PayrollRunEventResponse['eventType'], string> = {
  OPENED: 'Month opened', PROCESSED: 'Payroll processed', STEP_COMPLETED: 'Step completed', LOCKED: 'Payroll locked', UNLOCKED: 'Payroll unlocked',
  PAYSLIP_RECALCULATED: 'Payslip recalculated',
};

const OTHER_RUN_LABEL = (status: PayrollRunStatus | null) => (status ? `run is ${status.toLowerCase()}` : 'no run opened for this month');

/** A run pays only its own pay group, so everyone employed in the cycle that it does not pay is named here. */
function NotInThisPayroll({ summary }: { summary: PayrollRunSummaryResponse }) {
  const { notCovered, otherPayGroups } = summary;
  if (!notCovered?.length && !otherPayGroups?.length) return null;
  return (
    <div className={`nf-pr-infobanner${notCovered.length ? ' is-warn' : ''}`} role="note" style={{ marginBottom: 18 }}>
      <AlertTriangle size={16} />
      <div>
        {notCovered.length > 0 && (
          <details>
            <summary style={{ cursor: 'pointer' }}>{notCovered.length} employee{notCovered.length === 1 ? ' is' : 's are'} not paid by this payroll</summary>
            <ul style={{ margin: '6px 0 0', paddingLeft: 18 }}>
              {notCovered.map(n => <li key={n.employeeId}>{n.employeeName}{n.employeeCode ? ` (${n.employeeCode})` : ''}: {n.reason}</li>)}
            </ul>
          </details>
        )}
        {otherPayGroups.length > 0 && (
          <div>Paid by their own payroll run: {otherPayGroups.map(g => `${g.name} - ${g.employees} employee${g.employees === 1 ? '' : 's'}, ${OTHER_RUN_LABEL(g.runStatus)}`).join('; ')}</div>
        )}
      </div>
    </div>
  );
}

function costTile(label: string, value: number, prev: number | null | undefined, tone: string, sign: string | null) {
  const delta = prev != null ? value - prev : null;
  const hint = prev == null ? 'No previous month to compare'
    : `Last month ${fmtCurrency(prev)} · ${delta === 0 ? 'no change' : `${delta! > 0 ? '+' : '-'}${fmtCurrency(Math.abs(delta!))}`}`;
  return <StatTile key={label} tone={tone} icon={<IndianRupee size={20} />} label={sign ? `${sign} ${label}` : label} value={fmtCurrency(value)} hint={hint} />;
}

/**
 * The run console, structured the same way Keka's own "Run Payroll" screen is: a set of named
 * step-cards (not a flat tab bar) - Leave/Attendance/Payable Units, New Joinees & Exits, Bonus/
 * Revisions/OT, Reimbursement/Adhoc/Deduction, Salaries on Hold & Arrears, Statutory Override —
 * each its own small wizard of sub-steps. Steps/sub-steps this codebase doesn't have a backend for
 * yet (New Joinees & Exits, Bonus/Revisions/OT, Statutory Override, LOP Summary/Reversal, Payable
 * Units, Salary Component Claim, Expenses, Arrears) are shown disabled rather than omitted, so the
 * shape of the real workflow is visible now and each one only has to be wired up, not invented,
 * once its backend exists.
 */
const FAQ_ITEMS: FaqItem[] = [
  { q: 'What does Process Payroll do?', a: 'Calculates a payslip for everyone in this run\u2019s pay group except employees on a processing hold, using current LOP, ad-hoc payments, statutory rules, holds and arrears, and moves the run to Processed. Opening a month calculates nothing. You can run it again as often as you like before locking - each pass recalculates the payslips and keeps your review decisions and any payslip already released or paid. Each pay group has its own run, and anyone not paid by this one is listed under the totals.' },
  { q: 'Do I have to finish every step before processing?', a: 'No. The six input steps guide you through what to check, and "Mark as Complete" only helps you keep track. Process Payroll and Lock are never blocked by incomplete steps; the Lock confirmation just lists the ones you haven\u2019t completed. Changing anything in a completed step puts it back in progress.' },
  { q: 'When can I lock the payroll?', a: 'Once the run is Processed and the Leave Applied, No Attendance and Leave Debts reviews are fully decided. If loss of pay or arrears changed after the last processing, you are asked to process again first. The confirmation shows who still needs attention and how net pay changed since last month. A locked run is final: every input step is read-only.' },
  { q: 'How do I change a locked month?', a: 'Use Unlock (needs a reason). It moves the run back to Processed so you can edit inputs and process again. It is blocked while a later month is already locked. Every unlock is kept in the Activity panel.' },
  { q: 'Where do Arrears come from?', a: 'They’re never entered directly - a backdated salary revision, an approved LOP reversal, unpaid leave cancelled after its month was locked, or releasing a processing hold after the lock automatically creates an arrears row, which the next payroll pays once as a line item. The Arrears tab (under Holds & Arrears) is read-only.' },
  { q: 'What’s the difference between a Processing Hold and a Payout Hold?', a: 'A Processing Hold excludes someone from this run entirely - Process Payroll skips them. A Payout Hold still includes them in the run’s numbers but holds back the actual payment for that person.' },
  { q: 'Why can’t I edit a statutory deduction amount directly on a payslip?', a: 'Payslip line items are rebuilt on every Process Payroll, so a direct edit would be silently lost. Use Statutory Override instead - it persists independently of any one run and survives reprocessing.' },
];

export default function PayrollRunDetailPage() {
  const { runId } = useParams<{ runId: string }>();
  const navigate = useNavigate();
  const token = useAuthStore(s => s.token)!;
  const permissions = useAuthStore(s => s.permissions);
  const canConfigure = hasPermission(permissions, 'payroll', 'CONFIGURE', 'ALL');
  const { showToast } = useToast();
  const { nameFor } = useEmployeeDirectory();

  const [run, setRun] = useState<PayrollRunResponse | null>(null);
  const [payGroups, setPayGroups] = useState<PayGroupResponse[]>([]);
  const [steps, setSteps] = useState<PayrollRunStepResponse[]>([]);
  const [busy, setBusy] = useState(false);
  const [showUnlock, setShowUnlock] = useState(false);
  const [showLock, setShowLock] = useState(false);
  const [activity, setActivity] = useState<PayrollRunEventResponse[]>([]);
  const [summary, setSummary] = useState<PayrollRunSummaryResponse | null>(null);
  const [preApproval, setPreApproval] = useState<PreApprovalSummaryResponse | null>(null);
  const [showNeedsAttention, setShowNeedsAttention] = useState(false);

  const reload = useCallback(() => {
    if (!runId) return;
    payrollApi.getRun(runId, token).then(setRun).catch(() => showToast('error', 'Failed to load this payroll run'));
    payrollApi.runActivity(runId, token).then(setActivity).catch(() => {});
    payrollApi.runSummary(runId, token).then(setSummary).catch(() => {});
    payrollApi.runSteps(runId, token).then(setSteps).catch(() => {});
    payrollApi.preApprovalSummary(runId, token).then(setPreApproval).catch(() => {});
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [runId, token]);

  useEffect(() => { reload(); }, [reload]);

  // Pay Group name only, for the header - there's no second pay group's worth of UI to build yet,
  // just a one-time reminder of which pay group this run belongs to (today's only real gap once a
  // company has more than one).
  useEffect(() => { payrollApi.listPayGroups(token).then(setPayGroups).catch(() => {}); }, [token]);

  async function act(action: () => Promise<PayrollRunResponse>, successMessage: string): Promise<boolean> {
    setBusy(true);
    try {
      const updated = await action();
      setRun(updated);
      reload();
      showToast('success', successMessage);
      return true;
    } catch (e) {
      showToast('error', e instanceof Error ? e.message : 'Action failed');
      return false;
    } finally {
      setBusy(false);
    }
  }

  if (!run || !runId) {
    return <div style={{ padding: '24px 28px', color: 'var(--txt-mut)' }}>Loading…</div>;
  }

  const locked = run.status === 'LOCKED';
  const actions = canConfigure ? availableActions(run.status) : [];
  const calendarDays = summary?.calendarDays ?? daysInclusive(run.cycleStart, run.cycleEnd);
  const payGroupName = payGroups.find(pg => pg.id === run.payGroupId)?.name;
  const go = (slug: string) => navigate(`/payroll-runs/${runId}/${slug}`);
  const done = completedCount(steps);
  const stepOf = (key: PayrollStepKey) => steps.find(x => x.stepKey === key);

  return (
    <div style={{ padding: '24px 28px' }}>
      <button onClick={() => navigate('/payroll-runs')} style={{ display: 'flex', alignItems: 'center', gap: 6, background: 'none', border: 'none', color: 'var(--txt-mut)', fontSize: 13, cursor: 'pointer', padding: 0, marginBottom: 14 }}>
        <ArrowLeft size={15} /> Back to Payroll Runs
      </button>

      <div className="nf-page-hdr nf-pr-hdr">
        <PageTitleBlock icon={Wallet}>
          <h1 style={{ margin: 0, fontSize: 22, fontWeight: 800, letterSpacing: '-.01em', color: 'var(--txt)' }}>
            {runTitle(run.cycleStart, run.cycleEnd, calendarDays)}
          </h1>
          <div style={{ marginTop: 4, display: 'flex', alignItems: 'center', gap: 10, flexWrap: 'wrap' }}>
            <StatusBadge status={run.status} />
            {payGroupName && <span style={{ fontSize: 12.5, color: 'var(--txt-mut)' }}>{payGroupName}</span>}
            <span style={{ fontSize: 12.5, color: 'var(--txt-mut)' }}>
              {run.processedAt ? `Payroll was last processed on ${fmtDateTime(run.processedAt)} by ${run.processedBy ? nameFor(run.processedBy) : '-'}` : 'Payroll has not been processed yet'}
            </span>
          </div>
        </PageTitleBlock>

        <div className="nf-pr-hero-actions">
          <BtnGhost onClick={() => go('cost-report')}><PieChart size={14} style={{ marginRight: 6, verticalAlign: 'text-bottom' }} />Cost report</BtnGhost>
          {actions.includes('unlock') && (
            <BtnGhost disabled={busy} onClick={() => setShowUnlock(true)}><LockOpen size={14} style={{ marginRight: 6, verticalAlign: 'text-bottom' }} />Unlock</BtnGhost>
          )}
        </div>
      </div>

      <WithFaqPanel items={FAQ_ITEMS} title="Payroll Run Help">
      <div>
      <div className="nf-pr-tiles" style={{ marginBottom: 18 }}>
        <StatTile tone="var(--info)" icon={<Users size={20} />} label="Total Employees" value={String(summary?.totalEmployees ?? run.employeeCount)} hint={summary ? `↑ ${summary.joinees} joinees · ↓ ${summary.exits} exits` : undefined} onClick={() => go('joiners-exits')} />
        <StatTile tone="var(--brand)" icon={<CalendarCheck size={20} />} label="Calendar Days" value={String(calendarDays)} hint="In this cycle" />
        <StatTile tone="var(--ok)" icon={<CheckCircle2 size={20} />} label="Payroll Processed" value={`${summary?.processedCount ?? 0}/${summary?.totalEmployees ?? 0}`} hint="Employees processed" onClick={() => go('review')} />
      </div>
      {summary && (
        <div className="nf-pr-tiles" style={{ marginBottom: 18 }}>
          {costTile('Employee Deposit', summary.employeeDeposit, summary.previousEmployeeDeposit, 'var(--ok)', null)}
          {costTile('Total Deductions', summary.totalDeductions, summary.previousTotalDeductions, 'var(--warn)', '+')}
          {costTile('Total Contributions', summary.totalContributions, summary.previousTotalContributions, 'var(--info)', '+')}
          {costTile('Total Payroll Cost', summary.totalPayrollCost, summary.previousTotalPayrollCost, 'var(--brand)', '=')}
        </div>
      )}

      {summary && <NotInThisPayroll summary={summary} />}

      <section className="nf-pr-runpanel" aria-label="Run Payroll">
        <SectionHead title="Run Payroll" />
        <div style={{ fontSize: 13, color: 'var(--txt-mut)' }}>Work through the inputs below, then process payroll. Marking a step complete is optional.</div>
        <div className="nf-pr-runcards">
          {STEP_DEFS.map(def => {
            const st = stepOf(def.key);
            const complete = st?.status === 'COMPLETED';
            return (
              <button type="button" key={def.key} className={`nf-pr-runcard${complete ? ' is-done' : ''}`} style={{ ['--mk' as string]: STEP_TONE[def.key] }} onClick={() => go(def.slug)}>
                <span className="nf-pr-stepcard-ico" style={{ ['--mk' as string]: STEP_TONE[def.key] }}>{STEP_ICON[def.key]}</span>
                <span>
                  <div className="nf-pr-runcard-title">{def.label}</div>
                  <div className="nf-pr-runcard-status">{stepStatusLine(st, fmtDateTime)}</div>
                </span>
                {complete && <span className="nf-pr-runcard-tick" title="Marked complete" aria-label="Completed"><Check size={14} /></span>}
              </button>
            );
          })}
        </div>
        <div style={{ fontSize: 12.5, color: 'var(--txt-mut)', marginBottom: 6 }}>{done} of {STEP_DEFS.length} steps completed</div>
        <div className="nf-pr-progress" role="progressbar" aria-valuemin={0} aria-valuemax={STEP_DEFS.length} aria-valuenow={done}><span style={{ width: `${(done / STEP_DEFS.length) * 100}%` }} /></div>
        <div className="nf-pr-runactions">
          {actions.includes('process') && (
            <BtnPrimary disabled={busy} onClick={() => act(() => payrollApi.processRun(runId, token), 'Payroll processed')}>
              <Play size={14} style={{ marginRight: 6, verticalAlign: 'text-bottom' }} />{busy ? 'Processing…' : 'Process Payroll'}
            </BtnPrimary>
          )}
          <BtnGhost disabled={run.status === 'OPEN'} onClick={() => go('review')}><ClipboardList size={14} style={{ marginRight: 6, verticalAlign: 'text-bottom' }} />Review all employees</BtnGhost>
          {canConfigure && !locked && (
            <BtnGhost disabled={busy || !canLock(run.status)} onClick={() => setShowLock(true)}>
              <Lock size={14} style={{ marginRight: 6, verticalAlign: 'text-bottom' }} />Lock Payroll
            </BtnGhost>
          )}
        </div>
      </section>

      {locked && <PayrollOutcomeSection runId={runId} />}

      {preApproval && (
        <div style={{ marginTop: 18 }}>
          <SectionHead title="Before You Lock" />

          <div className="nf-pr-tiles" style={{ marginBottom: 18 }}>
            {([
              ['Gross Pay', preApproval.current.grossPay, preApproval.previous?.grossPay, 'var(--brand)', 'review'],
              ['Deductions', preApproval.current.totalDeductions, preApproval.previous?.totalDeductions, 'var(--warn)', 'cost-report'],
              ['Net Pay', preApproval.current.netPay, preApproval.previous?.netPay, 'var(--ok)', 'review'],
              ['Employer Contributions', preApproval.current.employerContributions, preApproval.previous?.employerContributions, 'var(--info)', 'cost-report'],
            ] as const).map(([label, value, prevValue, tone, goTo]) => {
              const delta = prevValue != null ? value - prevValue : null;
              const hint = delta == null ? 'No previous cycle to compare'
                : delta === 0 ? 'No change vs last cycle'
                : `${delta > 0 ? 'Up' : 'Down'} ${fmtCurrency(Math.abs(delta))} vs last cycle`;
              return <StatTile key={label} tone={tone} icon={<IndianRupee size={20} />} label={label} value={fmtCurrency(value)} hint={hint} onClick={() => go(goTo)} />;
            })}
          </div>

          <div className="nf-pr-tiles" style={{ marginBottom: 20 }}>
            <StatTile tone="var(--info)" icon={<CheckCircle2 size={20} />} label="Processed" value={String(preApproval.processedCount)} hint="Included in this run" onClick={() => go('review')} />
            <StatTile tone="var(--warn)" icon={<PauseCircle size={20} />} label="On Hold" value={String(preApproval.onHoldCount)} hint="Held back from this run" onClick={() => go('holds-arrears')} />
            <StatTile
              tone="var(--risk)" icon={<AlertTriangle size={20} />} label="Needs Attention"
              value={String(preApproval.needsAttentionCount)}
              hint={preApproval.needsAttentionCount > 0 ? (showNeedsAttention ? 'Click to hide details' : 'Click to see who, and why') : undefined}
              onClick={preApproval.needsAttentionCount > 0 ? () => setShowNeedsAttention(v => !v) : undefined}
            />
          </div>

          {showNeedsAttention && preApproval.needsAttentionDetails.length > 0 && (
            <div style={{ marginBottom: 20 }}>
              <div className="nf-pr-subhead">
                Employees needing attention before locking
              </div>
              <div style={panelStyle}>
                <table className="nf-pr-table nf-pr-aligned nf-pr-c2" style={{ width: '100%', borderCollapse: 'collapse' }}>
                  <thead><tr>{['Employee', 'Reason(s)'].map(h => <th key={h} style={thStyle}>{h}</th>)}</tr></thead>
                  <tbody>
                    {preApproval.needsAttentionDetails.map(item => (
                      <tr key={item.employeeId}>
                        <td style={tdStyle}>{item.employeeName}</td>
                        <td style={tdStyle}>{item.reasons.join(', ')}</td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>
            </div>
          )}

          {preApproval.variances.length > 0 && (
            <div>
              <div className="nf-pr-subhead">
                Employees whose net pay changed vs last cycle
              </div>
              <div style={panelStyle}>
                <table className="nf-pr-table nf-pr-aligned nf-pr-c5" style={{ width: '100%', borderCollapse: 'collapse' }}>
                  <thead><tr>{['Employee', 'Previous Net', 'Current Net', 'Change', 'Likely Reason(s)'].map(h => <th key={h} style={thStyle}>{h}</th>)}</tr></thead>
                  <tbody>
                    {preApproval.variances.map(v => (
                      <tr key={v.employeeId}>
                        <td style={tdStyle}>{v.employeeName}</td>
                        <td style={tdStyle}>{fmtCurrency(v.previousNetPay)}</td>
                        <td style={tdStyle}>{fmtCurrency(v.currentNetPay)}</td>
                        <td style={{ ...tdStyle, color: v.delta >= 0 ? 'var(--ok)' : 'var(--risk)' }}>
                          {v.delta >= 0 ? '+' : ''}{fmtCurrency(v.delta)}
                        </td>
                        <td style={tdStyle}>{v.drivers.join(', ')}</td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>
            </div>
          )}
        </div>
      )}

      <div style={{ marginTop: 18 }}>
        <SectionHead title="Activity" />
        <div style={panelStyle}>
          <table className="nf-pr-table nf-pr-aligned nf-pr-c3" style={{ width: '100%', borderCollapse: 'collapse' }}>
            <thead><tr>{['When', 'Event', 'By'].map(h => <th key={h} style={thStyle}>{h}</th>)}</tr></thead>
            <tbody>
              {activity.map(ev => (
                <tr key={ev.id}>
                  <td style={tdStyle}>{fmtDateTime(ev.createdAt)}</td>
                  <td style={tdStyle}>{EVENT_LABEL[ev.eventType] ?? ev.eventType}{ev.note ? ` - ${ev.note}` : ''}</td>
                  <td style={tdStyle}>{ev.actorName ?? (ev.actorId ? nameFor(ev.actorId) : '-')}</td>
                </tr>
              ))}
              {activity.length === 0 && <tr><td style={tdStyle} colSpan={3}>No activity yet.</td></tr>}
            </tbody>
          </table>
        </div>
      </div>

      </div>
      </WithFaqPanel>

      {showLock && (
        <LockModal
          preApproval={preApproval}
          steps={steps}
          onClose={() => setShowLock(false)}
          onConfirm={() => act(() => payrollApi.lockRun(runId, token), 'Payroll locked')}
        />
      )}
      {showUnlock && (
        <UnlockModal
          onClose={() => setShowUnlock(false)}
          onConfirm={reason => act(() => payrollApi.unlockRun(runId, reason, token), 'Payroll unlocked')}
        />
      )}
    </div>
  );
}
