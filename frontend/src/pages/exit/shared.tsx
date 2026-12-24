import { useEffect, useState, type CSSProperties, type ReactNode } from 'react';
import { exitApi } from '../../api/exit';
import { useAuthStore } from '../../store/authStore';
import { localToday, reasonCodeOptions } from '../../lib/exitRules';
import type { ExitCase, ExitCaseDetail, ExitStatus, ExitType, ReasonCategory, ShortfallDecision } from '../../api/exit';

export const input: CSSProperties = { background: 'var(--shell)', border: '1px solid var(--line2)', borderRadius: 6, padding: '8px 10px', color: 'var(--txt)', fontSize: 13, boxSizing: 'border-box', outline: 'none', width: '100%' };
export const labelStyle: CSSProperties = { display: 'block', fontSize: 11, fontWeight: 600, color: 'var(--txt-mut)', marginBottom: 5, textTransform: 'uppercase', letterSpacing: '.06em' };
export const th: CSSProperties = { textAlign: 'left', fontSize: 11, color: 'var(--txt-mut)', textTransform: 'uppercase', letterSpacing: '.05em', padding: '8px 10px', borderBottom: '1px solid var(--line2)', whiteSpace: 'nowrap' };
export const td: CSSProperties = { padding: '9px 10px', fontSize: 13, color: 'var(--txt)', borderBottom: '1px solid var(--line2)', whiteSpace: 'nowrap' };
export const btn: CSSProperties = { background: 'var(--accent, #3b82f6)', color: '#fff', border: 'none', borderRadius: 6, padding: '8px 14px', fontSize: 13, fontWeight: 600, cursor: 'pointer' };
export const btnGhost: CSSProperties = { ...btn, background: 'transparent', color: 'var(--txt)', border: '1px solid var(--line2)' };
export const btnDanger: CSSProperties = { ...btn, background: '#E5534B' };
export const card: CSSProperties = { border: '1px solid var(--line2)', borderRadius: 10, padding: 16, background: 'var(--surface, transparent)' };
export const errText: CSSProperties = { color: '#E5534B', fontSize: 12, marginTop: 4 };

export const STATUS_LABEL: Record<ExitStatus, string> = {
  PENDING_MANAGER: 'Pending Manager Approval',
  UNDER_DISCUSSION: 'Under Discussion',
  PENDING_HR: 'Pending HR Approval',
  APPROVED: 'Approved – Serving Notice',
  CLEARANCE_COMPLETED: 'Clearance Completed',
  REJECTED: 'Rejected',
  WITHDRAWN: 'Withdrawn',
  COMPLETED: 'Completed',
};
const STATUS_COLOR: Record<ExitStatus, string> = {
  PENDING_MANAGER: '#E0A93B', UNDER_DISCUSSION: '#5B8DEF', PENDING_HR: '#E0A93B', APPROVED: '#3FB27F', CLEARANCE_COMPLETED: '#3FB27F',
  REJECTED: '#E5534B', WITHDRAWN: '#8A8F98', COMPLETED: '#8A8F98',
};
export const REASON_LABEL: Record<ReasonCategory, string> = {
  BETTER_OPPORTUNITY: 'Better opportunity', HIGHER_STUDIES: 'Higher studies', RELOCATION: 'Relocation',
  PERSONAL: 'Personal', HEALTH: 'Health', OTHER: 'Other',
};
export const EXIT_TYPE_LABEL: Record<ExitType, string> = {
  RESIGNATION: 'Resignation', TERMINATION: 'Termination', ABSCONDING: 'Absconding', RETIREMENT: 'Retirement',
  CONTRACT_END: 'Contract end', DEATH: 'Death',
};
export const SHORTFALL_LABEL: Record<ShortfallDecision, string> = { WAIVE: 'Waive', RECOVER: 'Recover from settlement' };
const EVENT_LABEL: Record<string, string> = {
  SUBMITTED: 'Resignation submitted', ROUTED_TO_HR: 'Routed to HR', MANAGER_APPROVED: 'Manager approved',
  MANAGER_HOLD: 'Manager started a retention discussion', MANAGER_REJECTED: 'Manager rejected', HR_APPROVED: 'HR approved',
  HR_REJECTED: 'HR rejected', LWD_CHANGED: 'Last working day changed', PAST_LWD_CONFIRMED: 'Past last working day confirmed',
  ESCALATED: 'Escalated to skip-level manager and HR', WITHDRAWN: 'Withdrawn', WITHDRAWAL_REQUESTED: 'Withdrawal requested',
  WITHDRAWAL_MANAGER_APPROVED: 'Withdrawal approved by manager', WITHDRAWAL_MANAGER_REJECTED: 'Withdrawal rejected by manager',
  WITHDRAWAL_APPROVED: 'Withdrawal approved by HR', WITHDRAWAL_HR_REJECTED: 'Withdrawal rejected by HR', INITIATED: 'Exit initiated by HR',
  NOTICE_CALCULATED: 'Notice calculated', SHORTFALL_WAIVED: 'Notice shortfall waived',
  FNF_HOLD: 'F&F put on hold', FNF_RELEASED: 'F&F released', ACCESS_REVOKE_SCHEDULED: 'System access revocation scheduled',
  FNF_CALCULATED: 'F&F calculated', FNF_FINALIZED: 'F&F finalized', FNF_REOPENED: 'F&F reopened',
  FNF_LINE_ADDED: 'F&F line added', FNF_LINE_REMOVED: 'F&F line removed', LETTERS_GENERATED: 'Exit letters generated',
  EXITED: 'Employee exited', COMPLETED: 'Exit completed',
  CLEARANCE_CLEARED: 'Clearance task cleared', CLEARANCE_DUES_FOUND: 'Dues found', CLEARANCE_REOPENED: 'Clearance task re-opened',
  CLEARANCE_COMPLETED: 'Clearance completed', ASSET_RETURNED: 'Asset returned', ASSET_LOST: 'Asset lost', ASSET_DAMAGED: 'Asset damaged',
  INTERVIEW_SUBMITTED: 'Exit interview submitted',
};

export const today = () => localToday();
export const fmt = (d: string | null | undefined) =>
  d ? new Date(`${d.slice(0, 10)}T00:00:00`).toLocaleDateString(undefined, { day: '2-digit', month: 'short', year: 'numeric' }) : '—';
export const fmtTime = (d: string) => new Date(d).toLocaleString(undefined, { day: '2-digit', month: 'short', year: 'numeric', hour: '2-digit', minute: '2-digit' });
export const effectiveLwd = (c: ExitCase) => c.finalLwd ?? c.managerLwd ?? c.requestedLwd ?? c.calculatedLwd;

export function StatusBadge({ status, immediate }: { status: ExitStatus; immediate?: boolean }) {
  const c = STATUS_COLOR[status] ?? 'var(--txt-mut)';
  const label = status === 'APPROVED' && immediate ? 'Approved – Immediate' : STATUS_LABEL[status] ?? status;
  return <span style={{ color: c, border: `1px solid ${c}`, borderRadius: 10, padding: '2px 8px', fontSize: 11, fontWeight: 600, whiteSpace: 'nowrap' }}>{label}</span>;
}

export const CLEARANCE_LABEL: Record<string, string> = { PENDING: 'Pending', CLEARED: '✓ Cleared', DUES_FOUND: 'Dues found', CANCELLED: 'Cancelled' };
export const DEPARTMENT_LABEL = (d: string) => ({ LINE_MANAGER: 'Manager', IT: 'IT', ADMIN: 'Admin', FINANCE: 'Finance', HR: 'HR' } as Record<string, string>)[d] ?? d.replace(/_/g, ' ');

export function WithdrawalNote({ c }: { c: ExitCase }) {
  const text = c.withdrawalStatus === 'PENDING_MANAGER' ? 'Withdrawal requested – awaiting manager approval'
    : c.withdrawalStatus === 'PENDING_HR' ? 'Withdrawal requested – awaiting HR approval'
    : c.withdrawalStatus === 'REJECTED' ? 'Withdrawal request was not approved' : null;
  if (!text) return null;
  return <div style={{ ...card, borderColor: '#E0A93B', marginTop: 12, fontSize: 13 }}>{text}{c.withdrawalReason ? <div style={{ color: 'var(--txt-mut)', marginTop: 4 }}>Reason: {c.withdrawalReason}</div> : null}</div>;
}

export function Field({ label, children, error }: { label: string; children: ReactNode; error?: string }) {
  return (
    <div>
      <label style={labelStyle}>{label}</label>
      {children}
      {error && <div style={errText}>{error}</div>}
    </div>
  );
}

/** The reason codes HR configured under Settings; free text is not accepted once a list exists. */
export function ReasonCodeField({ value, current, onChange }: { value: string; current?: string | null; onChange: (code: string) => void }) {
  const token = useAuthStore((s) => s.token)!;
  const [codes, setCodes] = useState<string[] | null>(null);
  useEffect(() => { exitApi.settings(token).then((s) => setCodes(s.reasonCodes)).catch(() => setCodes([])); }, [token]);
  return (
    <Field label="Reason code">
      <select style={input} value={value} onChange={(e) => onChange(e.target.value)}>
        <option value="">Not specified</option>
        {reasonCodeOptions(codes ?? [], current).map((code) => <option key={code} value={code}>{code}</option>)}
      </select>
      {codes?.length === 0 && <div style={{ fontSize: 12, color: 'var(--txt-mut)', marginTop: 4 }}>No reason codes are set up yet. Add them under Settings.</div>}
    </Field>
  );
}

export function Fact({ label, value }: { label: string; value: ReactNode }) {
  return (
    <div style={{ minWidth: 150 }}>
      <div style={{ fontSize: 11, color: 'var(--txt-mut)', textTransform: 'uppercase', letterSpacing: '.05em' }}>{label}</div>
      <div style={{ fontSize: 14, color: 'var(--txt)', marginTop: 3 }}>{value}</div>
    </div>
  );
}

export function ClearanceProgress({ cleared, total }: { cleared: number; total: number }) {
  const pct = total === 0 ? 0 : Math.round((cleared / total) * 100);
  return (
    <div>
      <div style={{ height: 8, background: 'var(--line2)', borderRadius: 4, overflow: 'hidden' }}>
        <div style={{ width: `${pct}%`, height: '100%', background: '#3FB27F' }} />
      </div>
      <div style={{ fontSize: 12, color: 'var(--txt-mut)', marginTop: 4 }}>{cleared} of {total} clearance task{total === 1 ? '' : 's'} cleared</div>
    </div>
  );
}

/** The facts, manager decision and clearance progress of one case, shared by all three views. */
export function CaseSummary({ detail, hideClearance }: { detail: ExitCaseDetail; hideClearance?: boolean }) {
  const c = detail.exitCase;
  return (
    <div style={{ display: 'grid', gap: 16 }}>
      <div style={{ ...card, display: 'flex', flexWrap: 'wrap', gap: 20 }}>
        <Fact label="Status" value={<StatusBadge status={c.status} immediate={c.immediate} />} />
        <Fact label="Exit type" value={EXIT_TYPE_LABEL[c.exitType]} />
        <Fact label="Resignation date" value={fmt(c.resignationDate)} />
        <Fact label={`Notice period${c.probation ? ' (probation)' : ''}`} value={`${c.noticeDays} days`} />
        <Fact label="Calculated LWD" value={fmt(c.calculatedLwd)} />
        {c.requestedLwd && <Fact label="Requested LWD" value={fmt(c.requestedLwd)} />}
        {c.managerLwd && <Fact label="Manager-approved LWD" value={fmt(c.managerLwd)} />}
        <Fact label="Last working day" value={c.finalLwd ? <strong>{fmt(c.finalLwd)}{c.lwdLocked ? ' 🔒' : ''}</strong> : 'Not confirmed yet'} />
        {c.absentSince && <Fact label="Absent since" value={fmt(c.absentSince)} />}
        {c.noticesSentDates.length > 0 && <Fact label="Notices sent" value={c.noticesSentDates.map(fmt).join(', ')} />}
        {c.accessRevokeOn && <Fact label="System access revoked on" value={fmt(c.accessRevokeOn)} />}
      </div>
      {c.shortfallDays > 0 && (
        <div style={{ ...card, fontSize: 13 }}>
          The notice served is {c.shortfallDays} day{c.shortfallDays === 1 ? '' : 's'} short of the notice period. HR can waive the shortfall or recover it from the final settlement
          {c.shortfallRecommendation ? ` (manager recommends: ${SHORTFALL_LABEL[c.shortfallRecommendation]})` : ''}
          {c.shortfallDecision ? ` – HR decision: ${SHORTFALL_LABEL[c.shortfallDecision]}` : ''}.
        </div>
      )}
      {c.reasonCategory && (
        <div style={card}>
          <div style={labelStyle}>Reason</div>
          <div style={{ fontSize: 13 }}>{REASON_LABEL[c.reasonCategory]}{c.reasonCode ? ` · ${c.reasonCode}` : ''}</div>
          {c.reasonDetail && <div style={{ fontSize: 13, color: 'var(--txt-mut)', marginTop: 6, whiteSpace: 'pre-wrap' }}>{c.reasonDetail}</div>}
        </div>
      )}
      {(c.managerDecision || c.hrComment) && (
        <div style={card}>
          {c.managerDecision && (
            <div style={{ fontSize: 13 }}>
              <strong>Manager:</strong> {c.managerDecision === 'HOLD' ? 'Retention discussion' : c.managerDecision === 'APPROVED' ? 'Approved' : 'Rejected'}
              {c.managerComment ? ` – ${c.managerComment}` : ''}
              {c.rehireEligible != null && <div style={{ color: 'var(--txt-mut)' }}>Eligible for rehire: {c.rehireEligible ? 'Yes' : 'No'}</div>}
            </div>
          )}
          {c.hrComment && <div style={{ fontSize: 13, marginTop: c.managerDecision ? 8 : 0 }}><strong>HR:</strong> {c.hrComment}</div>}
        </div>
      )}
      {c.fnfHold && (
        <div style={{ ...card, borderColor: c.fnfReleasedAt ? '#3FB27F' : '#E0A93B', fontSize: 13 }}>
          {c.fnfReleasedAt
            ? <>F&amp;F was released on {fmt(c.fnfReleasedAt)}{c.fnfReleaseComment ? ` – ${c.fnfReleaseComment}` : ''}.</>
            : <>F&amp;F is on hold{c.fnfHoldReason ? ` – ${c.fnfHoldReason}` : ''} until HR releases it.</>}
        </div>
      )}
      <WithdrawalNote c={c} />
      {c.clearanceTotal > 0 && !hideClearance && (
        <div style={card}>
          <div style={labelStyle}>Clearance</div>
          <ClearanceProgress cleared={c.clearanceCleared} total={c.clearanceTotal} />
          <ul style={{ margin: '10px 0 0', padding: 0, listStyle: 'none', fontSize: 13 }}>
            {detail.clearance.map((t) => (
              <li key={t.id} style={{ display: 'flex', justifyContent: 'space-between', padding: '4px 0', color: t.status === 'CANCELLED' ? 'var(--txt-mut)' : 'var(--txt)', textDecoration: t.status === 'CANCELLED' ? 'line-through' : 'none' }}>
                <span>{DEPARTMENT_LABEL(t.department)} · {t.title}{t.dueDate && t.status !== 'CLEARED' && t.status !== 'CANCELLED' ? ` (due ${fmt(t.dueDate)})` : ''}</span>
                <span style={{ color: t.overdue ? '#E5534B' : undefined, fontWeight: t.overdue ? 600 : undefined }}>{t.overdue ? 'Overdue · ' : ''}{CLEARANCE_LABEL[t.status] ?? t.status}</span>
              </li>
            ))}
          </ul>
        </div>
      )}
    </div>
  );
}

export function Timeline({ detail }: { detail: ExitCaseDetail }) {
  return (
    <div style={card}>
      <div style={labelStyle}>Timeline</div>
      <ul style={{ margin: 0, padding: 0, listStyle: 'none', display: 'grid', gap: 10 }}>
        {detail.timeline.map((e, i) => (
          <li key={i} style={{ fontSize: 13 }}>
            <div><strong>{EVENT_LABEL[e.event] ?? e.event}</strong>{e.actorName ? ` · ${e.actorName}` : ''}</div>
            {e.note && <div style={{ color: 'var(--txt-mut)', whiteSpace: 'pre-wrap' }}>{e.note}</div>}
            <div style={{ color: 'var(--txt-mut)', fontSize: 11 }}>{fmtTime(e.at)}</div>
          </li>
        ))}
      </ul>
    </div>
  );
}
