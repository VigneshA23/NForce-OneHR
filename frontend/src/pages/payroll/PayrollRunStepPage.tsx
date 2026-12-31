import { useCallback, useEffect, useState, type ReactNode } from 'react';
import { useNavigate, useParams } from 'react-router-dom';
import { X, Check, Info, Upload } from 'lucide-react';
import { useAuthStore } from '../../store/authStore';
import { hasPermission } from '../../lib/permissions';
import { useToast } from '../../context/ToastContext';
import { payrollApi, type PayrollRunResponse, type PayGroupResponse, type PayrollStepKey } from '../../api/payroll';
import { BtnPrimary, BtnGhost, fmtCycle } from './payrollShared';
import { stepDefBySlug } from './payrollSteps';
import { CostReportTab } from './CostReportTab';
import { LeaveAppliedReviewTab } from './LeaveAppliedReviewTab';
import { NoAttendanceReviewTab } from './NoAttendanceReviewTab';
import { LeaveDebtReviewTab } from './LeaveDebtReviewTab';
import { PayableUnitsTab } from './PayableUnitsTab';
import { LopSummaryTab } from './LopSummaryTab';
import LopReversalPage from './LopReversalPage';
import { NewJoineesTab, ExitsTab, FnfSettlementTab } from './JoinersExitsTab';
import { AdHocPaymentsTab } from './AdHocPaymentsTab';
import { BonusImportWizard } from './BonusImportWizard';
import { SalaryRevisionTab } from './SalaryRevisionTab';
import { OvertimeTab } from './OvertimeTab';
import { SalaryComponentClaimTab } from './SalaryComponentClaimTab';
import { AdHocDeductionsTab } from './AdHocDeductionsTab';
import { SalaryHoldsTab } from './SalaryHoldsTab';
import { ArrearsTab } from './ArrearsTab';
import { StatutoryOverrideTab } from './StatutoryOverrideTab';
import './payroll.css';

/**
 * PRK-02 - one input step as a full-page screen with its own URL (/payroll-runs/:runId/:stepSlug): a numbered stepper
 * across the top, an info banner per sub-step, and Back / Save & Continue (Save & Close / Mark as Complete on the last).
 * The sub-screens save inline, so "Save & Continue" only moves on. 'review' and 'cost-report' are the Payslips and Cost
 * Report pages. The Pay Register (PRK-06) and Payroll Outcome (PRK-07) have their own routes.
 */
export default function PayrollRunStepPage() {
  const { runId, stepSlug } = useParams<{ runId: string; stepSlug: string }>();
  const navigate = useNavigate();
  const token = useAuthStore(s => s.token)!;
  const permissions = useAuthStore(s => s.permissions);
  const canConfigure = hasPermission(permissions, 'payroll', 'CONFIGURE', 'ALL');
  const { showToast } = useToast();

  const [run, setRun] = useState<PayrollRunResponse | null>(null);
  const [payGroups, setPayGroups] = useState<PayGroupResponse[]>([]);
  const [sub, setSub] = useState(0);
  const [busy, setBusy] = useState(false);
  const [showBonusImport, setShowBonusImport] = useState(false);
  const [bonusRev, setBonusRev] = useState(0);
  const [ptEnabled, setPtEnabled] = useState(true);

  useEffect(() => {
    if (!runId) return;
    payrollApi.getRun(runId, token).then(setRun).catch(() => showToast('error', 'Failed to load this payroll run'));
    payrollApi.listPayGroups(token).then(setPayGroups).catch(() => {});
    payrollApi.taxSettings(token).then(s => setPtEnabled(s.professionalTaxEnabled)).catch(() => {});
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [runId, token]);

  const baseDef = stepDefBySlug(stepSlug);
  // TX-03: with Professional Tax switched off the PT override tab is hidden.
  const def = baseDef && !ptEnabled && baseDef.key === 'OVERRIDE' ? { ...baseDef, subSteps: baseDef.subSteps.filter(s => s.key !== 'pt') } : baseDef;
  const touch = useCallback((key: PayrollStepKey) => () => {
    if (runId) payrollApi.touchRunStep(runId, key, token).catch(() => {});
  }, [runId, token]);

  if (!run || !runId) return <div style={{ padding: '24px 28px', color: 'var(--txt-mut)' }}>Loading…</div>;
  const close = () => navigate(`/payroll-runs/${runId}`);
  const locked = run.status === 'LOCKED';
  const canEdit = canConfigure && !locked;

  // Cost Report: a full page, not a step. (The Pay Register and Payroll Outcome have their own routes.)
  if (stepSlug === 'cost-report') {
    return (
      <div style={{ padding: '24px 28px' }}>
        <Header title="Cost Report" subtitle={fmtCycle(run.cycleStart, run.cycleEnd)} onClose={close} />
        <CostReportTab runId={runId} runStatus={run.status} />
      </div>
    );
  }
  if (!def) {
    return <div style={{ padding: '24px 28px', color: 'var(--txt-mut)' }}>Unknown step. <button onClick={close} style={{ background: 'none', border: 'none', color: 'var(--brand)', cursor: 'pointer' }}>Back to the run</button></div>;
  }

  const last = sub === def.subSteps.length - 1;
  const current = def.subSteps[sub];

  async function markComplete() {
    setBusy(true);
    try {
      await payrollApi.completeRunStep(runId!, def!.key, token);
      showToast('success', `${def!.label} marked complete`);
      close();
    } catch (e) {
      showToast('error', e instanceof Error ? e.message : 'Failed to mark the step complete');
    } finally {
      setBusy(false);
    }
  }

  let body: ReactNode = null;
  switch (`${def.key}/${current.key}`) {
    case 'LEAVE_ATTENDANCE/leave-applied': body = <LeaveAppliedReviewTab runId={runId} canConfigure={canEdit} />; break;
    case 'LEAVE_ATTENDANCE/no-attendance': body = <NoAttendanceReviewTab runId={runId} canConfigure={canEdit} />; break;
    case 'LEAVE_ATTENDANCE/leave-debts': body = <LeaveDebtReviewTab runId={runId} canConfigure={canEdit} />; break;
    case 'LEAVE_ATTENDANCE/lop-summary': body = <LopSummaryTab runId={runId} />; break;
    case 'LEAVE_ATTENDANCE/lop-reversal': body = <LopReversalPage runId={runId} />; break;
    case 'LEAVE_ATTENDANCE/payable-units': body = <PayableUnitsTab runId={runId} />; break;
    case 'JOINERS_EXITS/new-joinees': body = <NewJoineesTab runId={runId} canConfigure={canEdit} />; break;
    case 'JOINERS_EXITS/exits': body = <ExitsTab runId={runId} canConfigure={canEdit} />; break;
    case 'JOINERS_EXITS/fnf': body = <FnfSettlementTab runId={runId} />; break;
    case 'BONUS_REVISIONS_OT/bonus':
      body = (
        <AdHocPaymentsTab key={bonusRev} runId={runId} canConfigure={canEdit} kind="BONUS"
          headerExtra={<BtnGhost onClick={() => setShowBonusImport(true)}><Upload size={14} style={{ marginRight: 6, verticalAlign: 'text-bottom' }} />Import Bonuses</BtnGhost>} />
      );
      break;
    case 'BONUS_REVISIONS_OT/salary-revision': body = <SalaryRevisionTab runId={runId} payGroupId={run.payGroupId} canConfigure={canEdit} onChanged={touch('BONUS_REVISIONS_OT')} />; break;
    case 'BONUS_REVISIONS_OT/overtime': body = <OvertimeTab runId={runId} />; break;
    case 'REIMBURSEMENT_ADHOC/claims': body = <SalaryComponentClaimTab runId={runId} />; break;
    case 'REIMBURSEMENT_ADHOC/adhoc-payments': body = <AdHocPaymentsTab runId={runId} canConfigure={canEdit} kind="ADHOC" />; break;
    case 'REIMBURSEMENT_ADHOC/adhoc-deductions': body = <AdHocDeductionsTab runId={runId} canConfigure={canEdit} onChanged={touch('REIMBURSEMENT_ADHOC')} />; break;
    case 'HOLDS_ARREARS/processing-hold': body = <SalaryHoldsTab runId={runId} holdType="PROCESSING" canConfigure={canEdit} canRelease={canConfigure} locked={locked} />; break;
    case 'HOLDS_ARREARS/payout-hold': body = <SalaryHoldsTab runId={runId} holdType="PAYOUT" canConfigure={canEdit} canRelease={canConfigure} locked={locked} />; break;
    case 'HOLDS_ARREARS/arrears': body = <ArrearsTab runId={runId} />; break;
    case 'OVERRIDE/pt': body = <StatutoryOverrideTab runId={runId} ruleType="PROFESSIONAL_TAX" canConfigure={canEdit} />; break;
    case 'OVERRIDE/esi': body = <StatutoryOverrideTab runId={runId} ruleType="ESI" canConfigure={canEdit} />; break;
    case 'OVERRIDE/pf': body = <StatutoryOverrideTab runId={runId} ruleType="PF" canConfigure={canEdit} />; break;
    case 'OVERRIDE/tds': body = <StatutoryOverrideTab runId={runId} ruleType="TDS" canConfigure={canEdit} />; break;
    case 'OVERRIDE/lwf': body = <StatutoryOverrideTab runId={runId} ruleType="LWF" canConfigure={canEdit} />; break;
  }

  return (
    <div style={{ padding: '24px 28px' }}>
      <Header title={def.label} subtitle={fmtCycle(run.cycleStart, run.cycleEnd)} onClose={close} />

      <ol className="nf-pr-stepper" aria-label="Sub-steps">
        {def.subSteps.map((s, i) => (
          <li key={s.key} className={i < sub ? 'is-done' : i === sub ? 'is-now' : ''}>
            <button type="button" onClick={() => setSub(i)}>
              <span className="nf-pr-stepper-dot">{i < sub ? <Check size={13} /> : i + 1}</span>{s.label}
            </button>
          </li>
        ))}
      </ol>

      <div className="nf-pr-infobanner" role="note"><Info size={16} /><span>{current.info}</span></div>
      {locked && <div className="nf-pr-infobanner is-warn" role="status"><Info size={16} /><span>This run is locked, so this step is read-only{def.key === 'HOLDS_ARREARS' ? ', except that a hold can still be released' : ''}. Unlock the run to change it.</span></div>}

      <div style={{ marginBottom: 20 }}>{body}</div>

      <div className="nf-pr-stepfoot">
        <BtnGhost onClick={() => (sub === 0 ? close() : setSub(sub - 1))}>Back</BtnGhost>
        <span style={{ flex: 1 }} />
        {!last && <BtnPrimary onClick={() => setSub(sub + 1)}>Save &amp; Continue</BtnPrimary>}
        {last && <BtnGhost onClick={close}>Save &amp; Close</BtnGhost>}
        {last && canEdit && <BtnPrimary disabled={busy} onClick={markComplete}>{busy ? 'Saving…' : 'Mark as Complete'}</BtnPrimary>}
      </div>

      {showBonusImport && (
        <BonusImportWizard payGroups={payGroups} onClose={() => setShowBonusImport(false)} onImported={() => setBonusRev(r => r + 1)} />
      )}
    </div>
  );
}

function Header({ title, subtitle, onClose }: { title: string; subtitle: string; onClose: () => void }) {
  return (
    <div style={{ display: 'flex', alignItems: 'flex-start', justifyContent: 'space-between', gap: 12, marginBottom: 16 }}>
      <div>
        <h1 style={{ margin: 0, fontSize: 22, fontWeight: 800, letterSpacing: '-.01em', color: 'var(--txt)' }}>{title}</h1>
        <div style={{ fontSize: 12.5, color: 'var(--txt-mut)', marginTop: 2 }}>{subtitle}</div>
      </div>
      <button type="button" onClick={onClose} aria-label="Close" title="Close" style={{ background: 'none', border: '1px solid var(--line)', borderRadius: 10, padding: 6, cursor: 'pointer', color: 'var(--txt-mut)', display: 'inline-flex' }}>
        <X size={18} />
      </button>
    </div>
  );
}

