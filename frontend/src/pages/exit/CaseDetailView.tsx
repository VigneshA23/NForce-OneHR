import { useCallback, useEffect, useState } from 'react';
import { Link, useNavigate, useParams } from 'react-router-dom';
import {
  exitApi, type ExitCaseDetail, type ExitType, type ShortfallDecision,
} from '../../api/exit';
import { useAuthStore } from '../../store/authStore';
import { useToast } from '../../context/ToastContext';
import { useCan } from '../../lib/access';
import { ClearancePanel } from './ClearanceViews';
import { DocumentsCard, FnfCard, ReporteesCard } from './FnfViews';
import { CaseInterviewCard } from './InterviewViews';
import { OnboardingPendingCard } from './OnboardingPendingCard';
import { NoticeCard, NoticeRows, useNoticePreview } from './NoticeCard';
import {
  btn, btnDanger, btnGhost, card, CaseSummary, EXIT_TYPE_LABEL, Field, fmt, input, labelStyle, ReasonCodeField, SHORTFALL_LABEL, Timeline, today,
  effectiveLwd,
} from './shared';

type Mode = 'team' | 'org';

function useAct(onDone: (d: ExitCaseDetail) => void) {
  const { showToast } = useToast();
  const [busy, setBusy] = useState(false);
  const run = async (fn: () => Promise<ExitCaseDetail>, ok: string) => {
    setBusy(true);
    try {
      const d = await fn();
      showToast('success', ok);
      onDone(d);
    } catch (e) {
      showToast('error', e instanceof Error ? e.message : 'Something went wrong');
    } finally { setBusy(false); }
  };
  return { busy, run };
}

function ManagerPanel({ detail, onDone }: { detail: ExitCaseDetail; onDone: (d: ExitCaseDetail) => void }) {
  const token = useAuthStore((s) => s.token)!;
  const c = detail.exitCase;
  const { busy, run } = useAct(onDone);
  const [comment, setComment] = useState('');
  const [lwd, setLwd] = useState(c.requestedLwd ?? c.calculatedLwd);
  const [rehire, setRehire] = useState<'' | 'yes' | 'no'>('');
  const [shortfall, setShortfall] = useState<ShortfallDecision | ''>('');
  const [error, setError] = useState('');

  const act = (action: 'APPROVE' | 'HOLD' | 'REJECT') => {
    if (action !== 'APPROVE' && !comment.trim()) {
      setError(action === 'REJECT' ? 'A comment is required to reject' : 'A note is required to start a retention discussion');
      return;
    }
    setError('');
    void run(() => exitApi.decide(token, c.id, {
      action, comment: comment.trim() || undefined, lwd: action === 'APPROVE' ? lwd : undefined,
      rehireEligible: rehire === '' ? null : rehire === 'yes', shortfallRecommendation: shortfall || null,
    }), action === 'APPROVE' ? 'Approved – sent to HR' : action === 'HOLD' ? 'Marked as under discussion' : 'Resignation rejected');
  };

  return (
    <div style={{ ...card, display: 'grid', gap: 12 }}>
      <div style={labelStyle}>Your decision</div>
      <div style={{ fontSize: 12, color: 'var(--txt-mut)' }}>If you hold or reject, your note is sent to the employee. A comment you add when approving is seen by management and HR only.</div>
      <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(200px, 1fr))', gap: 14 }}>
        <Field label="Approved last working day">
          <input type="date" style={input} value={lwd} min={c.resignationDate} onChange={(e) => setLwd(e.target.value)} />
        </Field>
        <Field label="Eligible for rehire">
          <select style={input} value={rehire} onChange={(e) => setRehire(e.target.value as '' | 'yes' | 'no')}>
            <option value="">Not specified</option><option value="yes">Yes</option><option value="no">No</option>
          </select>
        </Field>
        <Field label="Notice shortfall (recommendation)">
          <select style={input} value={shortfall} onChange={(e) => setShortfall(e.target.value as ShortfallDecision | '')}>
            <option value="">No recommendation</option>
            {(Object.keys(SHORTFALL_LABEL) as ShortfallDecision[]).map((k) => <option key={k} value={k}>{SHORTFALL_LABEL[k]}</option>)}
          </select>
        </Field>
      </div>
      <Field label="Comment / note (mandatory to hold or reject)" error={error}>
        <textarea style={{ ...input, minHeight: 70 }} maxLength={4000} value={comment} onChange={(e) => { setComment(e.target.value); setError(''); }} />
      </Field>
      <div style={{ display: 'flex', gap: 10, flexWrap: 'wrap' }}>
        <button style={btn} disabled={busy} onClick={() => act('APPROVE')}>Approve</button>
        <button style={btnGhost} disabled={busy} onClick={() => act('HOLD')}>Hold for retention discussion</button>
        <button style={btnDanger} disabled={busy} onClick={() => act('REJECT')}>Reject</button>
      </div>
    </div>
  );
}

function WithdrawalPanel({ detail, who, onDone }: { detail: ExitCaseDetail; who: 'manager' | 'hr'; onDone: (d: ExitCaseDetail) => void }) {
  const token = useAuthStore((s) => s.token)!;
  const c = detail.exitCase;
  const { busy, run } = useAct(onDone);
  const [comment, setComment] = useState('');
  const [error, setError] = useState('');
  const call = (approve: boolean) => {
    if (!approve && !comment.trim()) { setError('A comment is required to reject the withdrawal'); return; }
    setError('');
    const fn = who === 'manager' ? exitApi.decideWithdrawal : exitApi.hrWithdrawal;
    void run(() => fn(token, c.id, approve, comment.trim() || undefined), approve ? 'Withdrawal approved' : 'Withdrawal rejected');
  };
  return (
    <div style={{ ...card, display: 'grid', gap: 12, borderColor: '#E0A93B' }}>
      <div style={labelStyle}>Withdrawal request</div>
      <div style={{ fontSize: 13 }}>{c.employeeName} wants to withdraw the approved resignation. Reason: {c.withdrawalReason}</div>
      {who === 'hr' && <div style={{ fontSize: 12, color: 'var(--txt-mut)' }}>Approving cancels the clearance tasks, removes the exit badge and keeps the employee active.</div>}
      <Field label="Comment" error={error}>
        <textarea style={{ ...input, minHeight: 60 }} maxLength={4000} value={comment} onChange={(e) => { setComment(e.target.value); setError(''); }} />
      </Field>
      <div style={{ display: 'flex', gap: 10 }}>
        <button style={btn} disabled={busy} onClick={() => call(true)}>Approve withdrawal</button>
        <button style={btnDanger} disabled={busy} onClick={() => call(false)}>Reject withdrawal</button>
      </div>
    </div>
  );
}

function FnfPanel({ detail, onDone }: { detail: ExitCaseDetail; onDone: (d: ExitCaseDetail) => void }) {
  const token = useAuthStore((s) => s.token)!;
  const c = detail.exitCase;
  const { busy, run } = useAct(onDone);
  const [comment, setComment] = useState('');
  const [error, setError] = useState('');
  const release = () => {
    if (!comment.trim()) { setError('A comment is required to release F&F'); return; }
    setError('');
    void run(() => exitApi.releaseFnf(token, c.id, comment.trim()), 'F&F released');
  };
  return (
    <div style={{ ...card, display: 'grid', gap: 12, borderColor: '#E0A93B' }}>
      <div style={labelStyle}>F&amp;F on hold</div>
      <div style={{ fontSize: 13 }}>{c.fnfHoldReason ?? 'F&F is on hold.'} It stays on hold until you release it.</div>
      <Field label="Release comment" error={error}>
        <textarea style={{ ...input, minHeight: 60 }} maxLength={4000} value={comment} onChange={(e) => { setComment(e.target.value); setError(''); }} />
      </Field>
      <div><button style={btn} disabled={busy} onClick={release}>Release F&amp;F</button></div>
    </div>
  );
}

function HrPanel(
{ detail, onDone }: { detail: ExitCaseDetail; onDone: (d: ExitCaseDetail) => void }) {
  const token = useAuthStore((s) => s.token)!;
  const c = detail.exitCase;
  const { busy, run } = useAct(onDone);
  const baseline = c.managerLwd ?? c.requestedLwd ?? c.calculatedLwd;
  const [lwd, setLwd] = useState(baseline);
  const [exitType, setExitType] = useState<ExitType>(c.exitType);
  const [reasonCode, setReasonCode] = useState(c.reasonCode ?? '');
  const [shortfall, setShortfall] = useState<ShortfallDecision | ''>(c.shortfallRecommendation ?? '');
  const [waiverReason, setWaiverReason] = useState('');
  const [adjustLeave, setAdjustLeave] = useState(true);
  const preview = useNoticePreview(c.id, lwd, shortfall, adjustLeave);
  const waiving = shortfall === 'WAIVE' && (preview?.shortfallDays ?? 0) > 0;
  const [comment, setComment] = useState('');
  const [error, setError] = useState('');

  const changed = lwd !== baseline;
  const past = lwd < today();

  const approve = () => {
    if (waiving && !waiverReason.trim()) { setError('A waiver reason is required to waive the notice shortfall'); return; }
    if (changed && !comment.trim()) { setError('A comment is required when the last working day differs from the manager-approved date'); return; }
    if (past && !window.confirm(`The last working day (${fmt(lwd)}) is in the past. Approve anyway? This will be logged.`)) return;
    setError('');
    void run(() => exitApi.approve(token, c.id, {
      finalLwd: lwd, exitType, reasonCode: reasonCode.trim() || undefined, shortfallDecision: shortfall || null,
      comment: comment.trim() || undefined, confirmPastLwd: past,
      waiverReason: waiving ? waiverReason.trim() : undefined, adjustLeave,
    }), 'Exit approved – clearance checklist created');
  };
  const reject = () => {
    if (!comment.trim()) { setError('A comment is required to reject'); return; }
    setError('');
    void run(() => exitApi.reject(token, c.id, comment.trim()), 'Resignation rejected');
  };

  return (
    <div style={{ ...card, display: 'grid', gap: 12 }}>
      <div style={labelStyle}>HR approval</div>
      <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(200px, 1fr))', gap: 14 }}>
        <Field label="Final last working day">
          <input type="date" style={input} value={lwd} min={c.resignationDate} onChange={(e) => setLwd(e.target.value)} />
        </Field>
        <Field label="Exit type">
          <select style={input} value={exitType} onChange={(e) => setExitType(e.target.value as ExitType)}>
            {(Object.keys(EXIT_TYPE_LABEL) as ExitType[]).map((k) => <option key={k} value={k}>{EXIT_TYPE_LABEL[k]}</option>)}
          </select>
        </Field>
        <ReasonCodeField value={reasonCode} current={c.reasonCode} onChange={setReasonCode} />
        <Field label="Notice shortfall">
          <select style={input} value={shortfall} onChange={(e) => setShortfall(e.target.value as ShortfallDecision | '')}>
            <option value="">No decision</option>
            {(Object.keys(SHORTFALL_LABEL) as ShortfallDecision[]).map((k) => <option key={k} value={k}>{SHORTFALL_LABEL[k]}</option>)}
          </select>
        </Field>
      </div>
      {changed && <div style={{ fontSize: 12, color: '#E0A93B' }}>This differs from the manager-approved date ({fmt(baseline)}). A comment is required and the employee and manager will be notified.</div>}
      {past && <div style={{ fontSize: 12, color: '#E5534B' }}>This date is in the past. You will be asked to confirm.</div>}
      {preview && <div style={{ border: '1px solid var(--line2)', borderRadius: 8, padding: 12 }}><div style={labelStyle}>Notice settlement (preview)</div><NoticeRows n={preview} /></div>}
      {preview && preview.shortfallDays > 0 && !waiving && (
        <label style={{ fontSize: 13, display: 'flex', gap: 8, alignItems: 'center' }}>
          <input type="checkbox" checked={adjustLeave} onChange={(e) => setAdjustLeave(e.target.checked)} /> Use available leave first (when the policy allows)
        </label>
      )}
      {waiving && (
        <Field label="Waiver reason">
          <input style={input} maxLength={1000} value={waiverReason} onChange={(e) => { setWaiverReason(e.target.value); setError(''); }} />
        </Field>
      )}
      <Field label="Comment" error={error}>
        <textarea style={{ ...input, minHeight: 70 }} maxLength={4000} value={comment} onChange={(e) => { setComment(e.target.value); setError(''); }} />
      </Field>
      <div style={{ display: 'flex', gap: 10 }}>
        <button style={btn} disabled={busy} onClick={approve}>Approve &amp; confirm LWD</button>
        <button style={btnDanger} disabled={busy} onClick={reject}>Reject</button>
      </div>
    </div>
  );
}

export default function CaseDetailView({ mode }: { mode: Mode }) {
  const { caseId } = useParams<{ caseId: string }>();
  const token = useAuthStore((s) => s.token)!;
  const can = useCan();
  const { showToast } = useToast();
  const navigate = useNavigate();
  const [detail, setDetail] = useState<ExitCaseDetail | null>(null);

  const load = useCallback(() => {
    if (!caseId) return;
    (mode === 'team' ? exitApi.teamCase(token, caseId) : exitApi.orgCase(token, caseId))
      .then(setDetail)
      .catch((e) => {
        showToast('error', e instanceof Error ? e.message : 'Could not load the case');
        navigate(`/exit/${mode}`, { replace: true });
      });
  }, [caseId, mode, token, showToast, navigate]);
  useEffect(load, [load]);

  if (!detail) return <div style={{ color: 'var(--txt-mut)' }}>Loading…</div>;
  const c = detail.exitCase;
  const has = (a: string) => c.actions.includes(a as never);
  // What the server accepts: HR with approve rights, and never on their own exit.
  const canApprove = can('exit_management', 'APPROVE') && !c.ownCase;

  return (
    <div style={{ display: 'grid', gap: 16 }}>
      <div><Link to={`/exit/${mode}`} style={{ fontSize: 13, color: 'var(--accent, #3b82f6)' }}>← Back to {mode === 'team' ? 'team exits' : 'all exits'}</Link></div>
      <div style={{ ...card, display: 'flex', flexWrap: 'wrap', gap: 20, alignItems: 'center' }}>
        <div>
          <div style={{ fontSize: 18, fontWeight: 700, color: 'var(--txt)' }}>{c.employeeName}</div>
          <div style={{ fontSize: 12, color: 'var(--txt-mut)' }}>
            {[c.employeeCode, c.departmentName, c.managerName ? `Reports to ${c.managerName}` : null].filter(Boolean).join(' · ')}
          </div>
        </div>
        <div style={{ fontSize: 13 }}>Proposed LWD: <strong>{fmt(effectiveLwd(c))}</strong></div>
        {c.escalated && <span style={{ color: '#E0A93B', fontSize: 12, fontWeight: 600 }}>Escalated – manager SLA missed</span>}
        {c.letterName && (
          <button style={btnGhost} onClick={() => exitApi.downloadLetter(token, c.id, c.letterName!).catch((e) => showToast('error', e.message))}>
            Resignation letter
          </button>
        )}
      </div>

      {mode === 'team' && has('MANAGER_DECIDE') && <ManagerPanel detail={detail} onDone={setDetail} />}
      {mode === 'team' && has('MANAGER_WITHDRAWAL') && <WithdrawalPanel detail={detail} who="manager" onDone={setDetail} />}
      {mode === 'org' && has('HR_APPROVE') && <HrPanel detail={detail} onDone={setDetail} />}
      {mode === 'org' && has('HR_WITHDRAWAL') && <WithdrawalPanel detail={detail} who="hr" onDone={setDetail} />}
      {mode === 'org' && has('RELEASE_FNF') && <FnfPanel detail={detail} onDone={setDetail} />}

      {mode === 'org' && canApprove && ['APPROVED', 'CLEARANCE_COMPLETED', 'COMPLETED'].includes(c.status) && <OnboardingPendingCard caseId={c.id} />}

      <CaseSummary detail={detail} hideClearance={mode === 'org'} />
      {mode === 'org' && <NoticeCard detail={detail} editable={canApprove && c.status === 'APPROVED'} onDone={setDetail} />}
      {mode === 'org' && <ReporteesCard detail={detail} />}
      {mode === 'org' && <ClearancePanel detail={detail} editable={canApprove} onChanged={load} />}
      {mode === 'org' && ['APPROVED', 'CLEARANCE_COMPLETED', 'COMPLETED'].includes(c.status) && <FnfCard caseId={c.id} editable={canApprove} onChanged={load} />}
      {mode === 'org' && ['CLEARANCE_COMPLETED', 'COMPLETED'].includes(c.status) && <DocumentsCard caseId={c.id} editable={canApprove} refreshKey={detail.timeline.length} />}
      {mode === 'org' && ['APPROVED', 'CLEARANCE_COMPLETED', 'COMPLETED'].includes(c.status) && <CaseInterviewCard caseId={c.id} />}
      {mode === 'org' && (
        <div style={card}>
          <div style={labelStyle}>Leave balance
 ({new Date().getFullYear()})</div>
          {detail.leaveBalances.length === 0 ? <div style={{ fontSize: 13, color: 'var(--txt-mut)' }}>No leave balances.</div> : (
            <ul style={{ margin: 0, padding: 0, listStyle: 'none', fontSize: 13 }}>
              {detail.leaveBalances.map((b) => (
                <li key={b.leaveType} style={{ display: 'flex', justifyContent: 'space-between', padding: '3px 0' }}>
                  <span>{b.leaveType}</span><span>{b.remaining} left of {b.total} (used {b.used})</span>
                </li>
              ))}
            </ul>
          )}
          {(c.personalEmail || c.personalPhone) && (
            <div style={{ fontSize: 13, marginTop: 10, color: 'var(--txt-mut)' }}>Post-exit contact: {[c.personalEmail, c.personalPhone].filter(Boolean).join(' · ')}</div>
          )}
        </div>
      )}
      <Timeline detail={detail} />
    </div>
  );
}
