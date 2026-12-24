import { useEffect, useRef, useState } from 'react';
import PageTitleBlock from '../components/PageTitleBlock';
import { useSearchParams } from 'react-router-dom';
import {
  CalendarClock, CalendarDays, Check, CheckCircle2, ClipboardCheck, Clock, FileText, Hourglass, Home, Package, Search, ShieldCheck, Wallet, X,
  type LucideIcon,
} from 'lucide-react';
import { useAuthStore } from '../store/authStore';
import WfhCancelActivityCard from './wfh/WfhCancelActivityCard';
import WfhBlackoutFlagCard from './wfh/WfhBlackoutFlagCard';
import { EmployeeAvatar } from '../components/EmployeeAvatar';
import { useEmployeeCodes } from '../lib/useEmployeeCodes';
import { useCan } from '../lib/access';
import { TablePagination, clampPage, paginate } from '../components/TablePagination';
import { approvalCenterApi, type ApprovalItem, type ProfileChangeField, type RequestType } from '../api/approvalCenter';
import { helpContentApprovalApi, type ApprovalDiff } from '../api/helpContentApproval';
import { AttachmentViewerModal } from '../components/helpContent/AttachmentViewerModal';
import { ReceiptViewerModal } from '../components/expenses/ReceiptViewerModal';
import { leaveApi } from '../api/leave';
import { halfDayEdgesLabel, partialDayLabel, yearBreakdownLabel } from '../utils/leaveDays';
import { approvalProgressLine, currentStep } from '../utils/leaveApprovalChain';
import { leaveTypeLabel } from '../utils/optionalHolidays';
import { ApprovalSteps } from '../components/leave/ApprovalSteps';
import { DelegationDialog } from '../components/leave/DelegationDialog';
import { regularizationApi } from '../api/attendance';
import { expensesApi } from '../api/expenses';
import { assetsApi } from '../api/assets';
import { attendanceRequestApi } from '../api/attendanceRequests';
import { overtimeRequestApi } from '../api/overtimeRequests';
import { compOffApi } from '../api/compOff';
import { profileChangeRequestApi } from '../api/profileChangeRequests';
import { useToast } from '../context/ToastContext';
import { formatDurationMinutes } from '../context/TimeFormatContext';
import { UpdatedTag, latestSubmitted } from '../components/leave/UpdatedTag';
import './ApprovalsPage.css';
import { RecentChangesButton } from '../components/revert/RevertActions';
import { revertApi } from '../api/revert';
import { APPROVAL_CENTER_REVERT_MODULES } from '../lib/revert';

const overlayStyle: React.CSSProperties = { position: 'fixed', inset: 0, background: 'rgba(0,0,0,.65)', display: 'flex', alignItems: 'center', justifyContent: 'center', zIndex: 500 };
const modalStyle: React.CSSProperties = { background: 'var(--panel)', border: '1px solid var(--line)', borderRadius: 12, width: '94vw', maxWidth: 520, boxShadow: '0 24px 64px rgba(0,0,0,.55)', maxHeight: '90vh', overflowY: 'auto' };
const inputStyle: React.CSSProperties = { width: '100%', background: 'var(--shell)', border: '1px solid var(--line2)', borderRadius: 6, padding: '9px 11px', color: 'var(--txt)', fontSize: 13, boxSizing: 'border-box', outline: 'none' };
const labelStyle: React.CSSProperties = { display: 'block', fontSize: 11, fontWeight: 600, color: 'var(--txt-mut)', marginBottom: 5, textTransform: 'uppercase', letterSpacing: '.06em' };

/** Filter chips / badges: a request type, plus Comp-Off (Comp-Off leave requests and Comp-Off credits together). */
type Tab = RequestType | 'COMP_OFF';
const tabOf = (i: ApprovalItem): Tab =>
  i.requestType === 'COMP_OFF_CREDIT' || (i.requestType === 'LEAVE' && i.leaveTypeCode === 'COMP_OFF') ? 'COMP_OFF' : i.requestType;

const TYPE_LABELS: Record<Tab, string> = {
  COMP_OFF: 'Comp-Off',
  COMP_OFF_CREDIT: 'Comp-Off Credit',
  LEAVE: 'Leave',
  REGULARIZATION: 'Attendance Reg.',
  EXPENSE: 'Expense',
  ASSET_REQUEST: 'Asset Request',
  WFH: 'Work From Home',
  PARTIAL_DAY: 'Partial Day',
  OVERTIME: 'Overtime',
  HELP_CONTENT: 'FAQs & Guides',
  PROFILE_CHANGE: 'Profile Change',
};

// Full-length labels for the "No pending ... requests" empty state, which has room to spell
// things out - everywhere else (tab pills, badges, aria-labels) keeps using TYPE_LABELS'
// abbreviated forms since those are space-constrained.
const EMPTY_STATE_TYPE_LABELS: Record<Tab, string> = {
  ...TYPE_LABELS,
  REGULARIZATION: 'Attendance Regularization',
};

const TYPE_COLORS: Record<Tab, string> = {
  COMP_OFF: 'rgba(20,184,166,.18)',
  COMP_OFF_CREDIT: 'rgba(20,184,166,.18)',
  LEAVE: 'rgba(99,102,241,.18)',
  REGULARIZATION: 'rgba(245,158,11,.18)',
  EXPENSE: 'rgba(16,185,129,.18)',
  ASSET_REQUEST: 'rgba(139,92,246,.18)',
  WFH: 'rgba(76,141,214,.18)',
  PARTIAL_DAY: 'rgba(224,169,59,.18)',
  OVERTIME: 'rgba(236,72,153,.18)',
  HELP_CONTENT: 'rgba(20,184,166,.18)',
  PROFILE_CHANGE: 'rgba(234,88,12,.18)',
};

const TYPE_TEXT: Record<Tab, string> = {
  COMP_OFF: '#14B8A6',
  COMP_OFF_CREDIT: '#14B8A6',
  LEAVE: '#818CF8',
  REGULARIZATION: '#F59E0B',
  EXPENSE: '#10B981',
  ASSET_REQUEST: '#8B5CF6',
  WFH: '#4C8DD6',
  PARTIAL_DAY: '#E0A93B',
  OVERTIME: '#EC4899',
  HELP_CONTENT: '#14B8A6',
  PROFILE_CHANGE: '#EA580C',
};

const TYPE_ICONS: Record<Tab, LucideIcon> = {
  COMP_OFF: CalendarClock,
  COMP_OFF_CREDIT: CalendarClock,
  LEAVE: CalendarDays,
  REGULARIZATION: CalendarClock,
  EXPENSE: Wallet,
  ASSET_REQUEST: Package,
  WFH: Home,
  PARTIAL_DAY: Hourglass,
  OVERTIME: Clock,
  HELP_CONTENT: FileText,
  PROFILE_CHANGE: ShieldCheck,
};

const EMPTY_VALUE = '-';

type ReviewMode = 'approve' | 'reject';
/** 'review' = opened by clicking the row itself: details first, with both decisions available. */
type ReviewModalMode = ReviewMode | 'review';

/** Composite identity for a queue row - a plain requestType+id pair collides across types
 *  (e.g. a LEAVE id and an EXPENSE id can be numerically equal), so every place that needs to
 *  key/select/dedupe a row (table row key, checkbox selection) goes through this. */
function rowKey(item: Pick<ApprovalItem, 'id' | 'requestType'>): string {
  return `${item.requestType}:${item.id}`;
}

/** Single source of truth for "which endpoint approves this request type" - shared by the
 *  single-item ReviewModal and the bulk-action modal so the per-type dispatch is never
 *  duplicated (and never drifts) between the two. */
function approveItem(item: ApprovalItem, token: string) {
  if (item.requestType === 'LEAVE') {
    return item.leaveCancellation ? leaveApi.approveCancellation(item.id, token) : leaveApi.approve(item.id, token);
  }
  if (item.requestType === 'COMP_OFF_CREDIT') return compOffApi.decide(token, item.id, 'APPROVE');
  if (item.requestType === 'REGULARIZATION') return regularizationApi.approve(item.id, token);
  if (item.requestType === 'EXPENSE') {
    return item.approvalStage === 'MANAGER'
      ? expensesApi.managerApprove(item.id, token)
      : expensesApi.finalApprove(item.id, token);
  }
  if (item.requestType === 'ASSET_REQUEST') return assetsApi.approveRequest(Number(item.id), token);
  // WFH-03: a multi-day request is approved as one, every day together (day by day is in the review window).
  if (item.requestType === 'WFH' && item.wfhGroupId && item.wfhDays) return attendanceRequestApi.decideWfhRange(item.wfhGroupId, item.wfhDays.map((d) => d.id), undefined, token);
  if (item.requestType === 'WFH' || item.requestType === 'PARTIAL_DAY') return attendanceRequestApi.approve(item.id, token);
  if (item.requestType === 'OVERTIME') return overtimeRequestApi.approve(item.id, token);
  if (item.requestType === 'PROFILE_CHANGE') return profileChangeRequestApi.approve(item.id, token);
  return helpContentApprovalApi.approve(item.id, token);
}

/** Reject-side counterpart of {@link approveItem} - same per-type dispatch, same reuse rationale. */
function rejectItem(item: ApprovalItem, reason: string, token: string) {
  if (item.requestType === 'LEAVE') {
    return item.leaveCancellation ? leaveApi.rejectCancellation(item.id, reason, token) : leaveApi.reject(item.id, reason, token);
  }
  if (item.requestType === 'COMP_OFF_CREDIT') return compOffApi.decide(token, item.id, 'REJECT', reason);
  if (item.requestType === 'REGULARIZATION') return regularizationApi.reject(item.id, reason, token);
  if (item.requestType === 'EXPENSE') {
    return item.approvalStage === 'MANAGER'
      ? expensesApi.managerReject(item.id, reason, token)
      : expensesApi.finalReject(item.id, reason, token);
  }
  if (item.requestType === 'ASSET_REQUEST') return assetsApi.rejectRequest(Number(item.id), reason, token);
  if (item.requestType === 'WFH' && item.wfhGroupId && item.wfhDays) return attendanceRequestApi.decideWfhRange(item.wfhGroupId, [], reason, token);
  if (item.requestType === 'WFH' || item.requestType === 'PARTIAL_DAY') return attendanceRequestApi.reject(item.id, reason, token);
  if (item.requestType === 'OVERTIME') return overtimeRequestApi.reject(item.id, reason, token);
  if (item.requestType === 'PROFILE_CHANGE') return profileChangeRequestApi.reject(item.id, reason, token);
  return helpContentApprovalApi.reject(item.id, reason, token);
}

function TypeBadge({ type }: { type: Tab }) {
  return (
    <span style={{ fontSize: 10.5, fontWeight: 700, padding: '3px 8px', borderRadius: 20, background: TYPE_COLORS[type], color: TYPE_TEXT[type], whiteSpace: 'nowrap' }}>
      {TYPE_LABELS[type]}
    </span>
  );
}

function fmtCurrency(n: number) {
  return new Intl.NumberFormat('en-IN', { style: 'currency', currency: 'INR', maximumFractionDigits: 2 }).format(n);
}

function fmtDate(s?: string | null) {
  if (!s) return EMPTY_VALUE;
  return new Date(s).toLocaleDateString('en-IN', { day: 'numeric', month: 'short', year: 'numeric' });
}

function fmtTime(s?: string | null) {
  if (!s) return EMPTY_VALUE;
  return new Date(s).toLocaleTimeString('en-IN', { hour: '2-digit', minute: '2-digit' });
}

/** Overtime's requested duration ("Overtime Hours") - derived from requestedCheckIn/Out rather
 * than shown as raw clock times, since the employee-facing concept is hours claimed, not when. */
function fmtOvertimeHours(startIso?: string | null, endIso?: string | null) {
  if (!startIso || !endIso) return EMPTY_VALUE;
  const minutes = Math.round((new Date(endIso).getTime() - new Date(startIso).getTime()) / 60000);
  if (minutes <= 0) return EMPTY_VALUE;
  const h = Math.floor(minutes / 60);
  const m = minutes % 60;
  return h > 0 ? `${h}h ${m}m` : `${m}m`;
}

function getRequestedDates(item: ApprovalItem) {
  if (item.requestType === 'LEAVE') {
    if (item.leaveCancellation && item.leaveCancelFrom) {
      return `Cancel ${item.leaveCancelFrom}${item.leaveCancelTo && item.leaveCancelTo !== item.leaveCancelFrom ? ` to ${item.leaveCancelTo}` : ''}`;
    }
    if (!item.leaveStartDate) return EMPTY_VALUE;
    return `${item.leaveStartDate}${item.leaveEndDate && item.leaveStartDate !== item.leaveEndDate ? ` to ${item.leaveEndDate}` : ''}${item.leaveHalfDay ? (item.leaveHalfDaySession === 'SECOND_HALF' ? ' (second half)' : item.leaveHalfDaySession === 'FIRST_HALF' ? ' (first half)' : ' (half day)') : ''}${halfDayEdgesLabel(item.leaveStartSession, item.leaveEndSession) ? ` (${halfDayEdgesLabel(item.leaveStartSession, item.leaveEndSession)})` : ''}`;
  }
  if (item.requestType === 'WFH' && item.wfhDays && item.wfhDays.length > 1) {
    return `${item.wfhDays[0].date} to ${item.wfhDays[item.wfhDays.length - 1].date} (${item.wfhDays.length} days)`;
  }
  if (item.requestType === 'REGULARIZATION' || item.requestType === 'WFH' || item.requestType === 'PARTIAL_DAY' || item.requestType === 'OVERTIME') {
    return item.attendanceDate ?? EMPTY_VALUE;
  }
  if (item.requestType === 'EXPENSE') {
    return item.expenseDate ?? EMPTY_VALUE;
  }
  if (item.requestType === 'COMP_OFF_CREDIT') return item.compOffWorkDate ? `Worked ${item.compOffWorkDate}` : EMPTY_VALUE;
  // Asset requests only ever collect Category + Reason (see RequestAssetModal) - there's no
  // separate "requested date" field to show. Rather than leave the column looking blank/broken,
  // fall back to the submission date, which is a real, already-captured date for every request
  // (item.createdAt is always populated). Sliced to a plain date to match the un-formatted
  // ISO date strings the other branches above show in this same column.
  if (item.requestType === 'ASSET_REQUEST' || item.requestType === 'PROFILE_CHANGE') {
    return item.createdAt.slice(0, 10);
  }
  return EMPTY_VALUE;
}

function getReason(item: ApprovalItem) {
  if (item.requestType === 'LEAVE') return (item.leaveCancellation ? item.leaveCancelReason : item.leaveReason) ?? EMPTY_VALUE;
  if (item.requestType === 'EXPENSE') return item.businessPurpose ?? EMPTY_VALUE;
  if (item.requestType === 'COMP_OFF_CREDIT') return `Credit of ${item.compOffDays} day${item.compOffDays === 1 ? '' : 's'}${item.compOffReason ? `: ${item.compOffReason}` : ''}`;
  if (item.requestType === 'ASSET_REQUEST') return item.assetRequestReason ?? EMPTY_VALUE;
  if (item.requestType === 'PROFILE_CHANGE') {
    return (item.profileChangeFields ?? []).map(f => f.label).join(', ') || EMPTY_VALUE;
  }
  if (
    item.requestType === 'REGULARIZATION' ||
    item.requestType === 'WFH' ||
    item.requestType === 'PARTIAL_DAY' ||
    item.requestType === 'OVERTIME'
  ) {
    return item.regularizationReason ?? EMPTY_VALUE;
  }
  return EMPTY_VALUE;
}

function ActionIconButton({
  label,
  title,
  color,
  onClick,
  children,
}: {
  label: string;
  title: string;
  color: string;
  background?: string;
  border?: string;
  onClick: (event: React.MouseEvent<HTMLButtonElement>) => void;
  children: React.ReactNode;
}) {
  // Same labelled row-action buttons as the rest of the app: icon + the word, tinted by outcome.
  const word = title.replace(/ request$/i, '');
  return (
    <button
      type="button"
      aria-label={label}
      title={title}
      onClick={onClick}
      className={`nf-act-btn ${color === '#2FB67C' ? 'nf-act-btn--ok' : 'nf-act-btn--danger'}`}
    >
      {children}{word}
    </button>
  );
}

function ChangesModal({ diff, onClose }: { diff: ApprovalDiff; onClose: () => void }) {
  const changedFields = diff.fieldChanges.filter(f => f.changed);
  const attachmentChanges = diff.attachmentChanges.filter(c => c.changeType !== 'UNCHANGED');
  return (
    <div onClick={e => { if (e.target === e.currentTarget) onClose(); }} style={{ position: 'fixed', inset: 0, background: 'rgba(0,0,0,.65)', display: 'flex', alignItems: 'center', justifyContent: 'center', zIndex: 600 }}>
      <div style={{ background: 'var(--panel)', border: '1px solid var(--line)', borderRadius: 12, width: '94vw', maxWidth: 620, maxHeight: '80vh', overflowY: 'auto', boxShadow: '0 24px 64px rgba(0,0,0,.55)' }}>
        <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', padding: '16px 20px', borderBottom: '1px solid var(--line)' }}>
          <span style={{ fontFamily: 'Inter, sans-serif', fontWeight: 700, fontSize: 15, color: 'var(--txt)' }}>Changes vs. previous submission</span>
          <button onClick={onClose} style={{ background: 'none', border: 'none', cursor: 'pointer', color: 'var(--txt-dim)', padding: 4, borderRadius: 4, display: 'flex' }}><X size={16} /></button>
        </div>
        <div style={{ padding: 20 }}>
          {changedFields.length === 0 && attachmentChanges.length === 0 ? (
            <div style={{ fontSize: 13, color: 'var(--txt-dim)' }}>No changes detected versus the previous submission.</div>
          ) : (
            <>
              {changedFields.map(f => (
                <div key={f.fieldName} style={{ marginBottom: 14 }}>
                  <div style={{ fontSize: 11, fontWeight: 700, color: 'var(--txt-mut)', textTransform: 'uppercase', letterSpacing: '.06em', marginBottom: 5 }}>{f.fieldName}</div>
                  <div style={{ fontSize: 13, lineHeight: 1.6 }}>
                    {f.segments.map((s, i) => (
                      <span
                        key={i}
                        style={{
                          background: s.type === 'ADDED' ? 'rgba(16,185,129,.18)' : s.type === 'REMOVED' ? 'rgba(228,55,61,.18)' : 'transparent',
                          textDecoration: s.type === 'REMOVED' ? 'line-through' : 'none',
                          color: s.type === 'REMOVED' ? 'var(--txt-dim)' : 'var(--txt)',
                        }}
                      >
                        {s.text}
                      </span>
                    ))}
                  </div>
                </div>
              ))}
              {attachmentChanges.map((c, i) => (
                <div key={i} style={{ fontSize: 12.5, color: 'var(--txt-mut)', marginBottom: 6 }}>
                  <strong style={{ color: 'var(--txt)' }}>{c.changeType}:</strong>{' '}
                  {c.changeType === 'ADDED' && c.fileName}
                  {c.changeType === 'REMOVED' && c.previousFileName}
                  {c.changeType === 'REPLACED' && `${c.previousFileName} to ${c.fileName}`}
                  {c.changeType === 'REORDERED' && `${c.fileName} (position ${(c.previousDisplayOrder ?? 0) + 1} to ${(c.displayOrder ?? 0) + 1})`}
                </div>
              ))}
            </>
          )}
        </div>
      </div>
    </div>
  );
}

function HelpContentReviewSection({ item, token }: { item: ApprovalItem; token: string }) {
  const [diff, setDiff] = useState<ApprovalDiff | null>(null);
  const [viewingAttachments, setViewingAttachments] = useState(false);
  const [showChanges, setShowChanges] = useState(false);

  useEffect(() => { helpContentApprovalApi.getDiff(item.id, token).then(setDiff); }, [item.id, token]);

  return (
    <div style={{ display: 'flex', flexDirection: 'column', gap: 12, marginBottom: 16 }}>
      <Row label="Type" value={item.helpContentType} />
      <Row label="Title" value={item.helpContentTitle} />
      {item.helpContentDescription && <Row label="Description" value={item.helpContentDescription} />}
      {item.helpContentBody && <Row label="Body" value={item.helpContentBody} />}
      {item.helpContentCategory && <Row label="Category" value={item.helpContentCategory} />}
      <Row label="Attempt" value={`#${item.helpContentAttemptNumber}`} />

      <div style={{ display: 'flex', alignItems: 'center', gap: 10, flexWrap: 'wrap' }}>
        {(diff?.current.attachments.length ?? 0) > 0 && (
          <span style={{ fontSize: 12, color: 'var(--txt-mut)' }}>
            This submission has {diff?.current.attachments.length} attachment{(diff?.current.attachments.length ?? 0) === 1 ? '' : 's'}. Would you like to take a look?
          </span>
        )}
        <button
          onClick={() => setViewingAttachments(true)}
          disabled={!diff || (diff?.current.attachments.length ?? 0) === 0}
          style={{ background: 'none', border: '1px solid var(--line2)', borderRadius: 6, padding: '5px 12px', fontSize: 11.5, fontWeight: 600, color: 'var(--brand)', cursor: diff && (diff?.current.attachments.length ?? 0) > 0 ? 'pointer' : 'not-allowed', opacity: diff && (diff?.current.attachments.length ?? 0) > 0 ? 1 : 0.5 }}
        >
          View Attachments
        </button>
        {item.helpContentModifiedSincePrevious && (
          <>
            <span style={{ fontSize: 10.5, fontWeight: 700, padding: '3px 8px', borderRadius: 20, background: 'rgba(245,158,11,.15)', color: '#F59E0B' }}>Modified since previous submission</span>
            <button onClick={() => setShowChanges(true)} disabled={!diff} style={{ background: 'none', border: 'none', color: 'var(--brand)', fontSize: 12, fontWeight: 600, cursor: diff ? 'pointer' : 'not-allowed', padding: 0 }}>View Changes</button>
          </>
        )}
      </div>

      {viewingAttachments && diff && (
        <AttachmentViewerModal
          title={item.helpContentTitle ?? 'Attachments'}
          attachments={diff.current.attachments}
          fetchBlob={attachmentId => helpContentApprovalApi.downloadAttachment(item.id, attachmentId, token)}
          onClose={() => setViewingAttachments(false)}
        />
      )}
      {showChanges && diff && <ChangesModal diff={diff} onClose={() => setShowChanges(false)} />}
    </div>
  );
}

export function ReviewModal({ item, mode, onClose, onApproved, onRejected, token }: {
  item: ApprovalItem;
  mode: ReviewModalMode;
  onClose: () => void;
  onApproved: () => void;
  onRejected: () => void;
  token: string;
}) {
  const { showToast } = useToast();
  const [rejectReason, setRejectReason] = useState('');
  const [submitting, setSubmitting] = useState(false);
  const [viewingReceipt, setViewingReceipt] = useState(false);
  // WFH-03: the days of a multi-day request, each ticked (to approve) or not. Unticked days are rejected, with a reason.
  const wfhDays = item.requestType === 'WFH' && item.wfhGroupId && item.wfhDays && item.wfhDays.length > 1 ? item.wfhDays : null;
  const [approvedDays, setApprovedDays] = useState<Set<string>>(() => new Set((item.wfhDays ?? []).map((d) => d.id)));
  const [partialReason, setPartialReason] = useState('');
  const partial = !!wfhDays && approvedDays.size > 0 && approvedDays.size < wfhDays.length;
  // Only a row click ('review') can step into the reject reason from inside the modal; the
  // row's own Approve/Reject icons still open straight into their single decision as before.
  const [activeMode, setActiveMode] = useState<ReviewModalMode>(mode);

  const overlayRef = useRef<HTMLDivElement>(null);

  // Escape closes only when nothing is stacked on top - the receipt / attachment / changes
  // viewers render as nested fixed overlays inside this one and have no Escape handling of
  // their own, so without this check Escape there would close the whole review.
  useEffect(() => {
    function onKey(e: KeyboardEvent) {
      if (e.key !== 'Escape' || submitting) return;
      if (overlayRef.current?.querySelector('div[style*="position: fixed"]')) return;
      onClose();
    }
    document.addEventListener('keydown', onKey);
    return () => document.removeEventListener('keydown', onKey);
  }, [onClose, submitting]);

  async function handleApprove() {
    setSubmitting(true);
    try {
      if (wfhDays && item.wfhGroupId) {
        const r = await attendanceRequestApi.decideWfhRange(item.wfhGroupId, [...approvedDays], partial ? partialReason.trim() : undefined, token);
        showToast('success', r.rejected > 0 ? `Approved ${r.approved} of ${r.approved + r.rejected} days of ${item.employeeName}'s request` : `Approved ${item.employeeName}'s request`);
        onApproved();
        onClose();
        return;
      }
      const result = await approveItem(item, token);
      // LV-12: approving one level of a multi-level leave request moves it on to the next level.
      const movedOn = item.requestType === 'LEAVE' && !item.leaveCancellation
        && (result as { status?: string } | undefined)?.status === 'PENDING';
      showToast('success', movedOn
        ? `Approved at your level; ${item.employeeName}'s request moves to the next level`
        : `Approved ${item.employeeName}'s request`);
      onApproved();
      onClose();
    } catch (e) {
      showToast('error', e instanceof Error ? e.message : 'Approve failed');
      setSubmitting(false);
    }
  }

  async function handleReject() {
    if (!rejectReason.trim()) return;
    setSubmitting(true);
    try {
      await rejectItem(item, rejectReason.trim(), token);
      showToast('success', `Rejected ${item.employeeName}'s request`);
      onRejected();
      onClose();
    } catch (e) {
      showToast('error', e instanceof Error ? e.message : 'Reject failed');
      setSubmitting(false);
    }
  }

  const noDayTicked = !!wfhDays && approvedDays.size === 0;
  const needsReason = partial && !partialReason.trim();
  const approveLabel = partial ? `Approve ${approvedDays.size} of ${wfhDays?.length} days` : 'Approve';
  const approveButton = (
    <button className="apv-btn" onClick={handleApprove} disabled={submitting || noDayTicked || needsReason} style={{ background: submitting || noDayTicked || needsReason ? 'var(--raised2)' : 'rgba(47,182,124,.15)', border: '1px solid rgba(47,182,124,.3)', color: '#2FB67C' }}>
      <Check size={14} /> {submitting ? 'Approving…' : approveLabel}
    </button>
  );

  return (
    <div ref={overlayRef} className="apv-overlay" role="dialog" aria-modal="true" aria-label={`${TYPE_LABELS[item.requestType]} request from ${item.employeeName}`}>
      <div className="apv-modal">
        <div className="apv-modal-head">
          <span className="apv-head-av"><EmployeeAvatar userId={item.employeeUserId} name={item.employeeName} size={48} fontSize={16} /></span>
          <div style={{ minWidth: 0, flex: 1 }}>
            <div className="apv-head-name">{item.employeeName}</div>
            <div style={{ display: 'flex', alignItems: 'center', gap: 8, marginTop: 5, flexWrap: 'wrap' }}>
              <TypeBadge type={tabOf(item)} />
              {item.leaveCancellation && (
                <span style={{ fontSize: 10.5, fontWeight: 700, padding: '3px 8px', borderRadius: 20, background: 'rgba(239,68,68,.15)', color: '#EF4444' }}>
                  Cancellation
                </span>
              )}
              {item.leaveBackdated && !item.leaveCancellation && (
                <span style={{ fontSize: 10.5, fontWeight: 700, padding: '3px 8px', borderRadius: 20, background: 'rgba(245,158,11,.15)', color: '#B45309' }}>
                  Back-dated
                </span>
              )}
              {!item.leaveCancellation && currentStep(item.leaveApprovalSteps) && (
                <span style={{ fontSize: 10.5, fontWeight: 700, padding: '3px 8px', borderRadius: 20, background: 'color-mix(in srgb, var(--info) 15%, transparent)', color: 'var(--info)' }}>
                  Level {currentStep(item.leaveApprovalSteps)!.level} of {item.leaveApprovalSteps!.length}
                </span>
              )}
              {item.leaveApprovingFor && (
                <span style={{ fontSize: 10.5, fontWeight: 700, padding: '3px 8px', borderRadius: 20, background: 'color-mix(in srgb, var(--brand) 14%, transparent)', color: 'var(--brand)' }}>
                  For {item.leaveApprovingFor}
                </span>
              )}
              <span className="apv-head-sub">
                Submitted {fmtDate(item.createdAt)}{item.editedAt && <> · Updated {fmtDate(item.editedAt)}</>}
              </span>
            </div>
          </div>
          <button onClick={onClose} aria-label="Close" className="apv-head-x"><X size={16} /></button>
        </div>

        <div className="apv-modal-body">
          {item.requestType === 'LEAVE' && (
            <div className="apv-detail-grid">
              {item.leaveCancellation && (
                <>
                  <Row label="Cancel" value={`${item.leaveCancelFrom}${item.leaveCancelTo !== item.leaveCancelFrom ? ` to ${item.leaveCancelTo}` : ''} (${item.leaveCancelDays} day${item.leaveCancelDays === 1 ? '' : 's'})`} span />
                  <Row label="Why cancel" value={item.leaveCancelReason} span />
                </>
              )}
              {item.leavePayrollLockNote && !item.leaveCancellation && (
                <div style={{ gridColumn: '1 / -1', fontSize: 12.5, color: 'var(--warn)', fontWeight: 600 }}>{item.leavePayrollLockNote}</div>
              )}
              {item.leaveApprovingFor && (
                <div style={{ gridColumn: '1 / -1', fontSize: 12.5, color: 'var(--txt-mut)' }}>
                  You are deciding for {item.leaveApprovingFor}, who has handed you their leave approvals.
                </div>
              )}
              {!item.leaveCancellation && (item.leaveApprovalSteps?.length ?? 0) > 0 && (
                <div style={{ gridColumn: '1 / -1' }}>
                  <div style={{ fontSize: 11, fontWeight: 600, color: 'var(--txt-mut)', textTransform: 'uppercase', letterSpacing: '.04em', marginBottom: 6 }}>Approval levels</div>
                  <ApprovalSteps steps={item.leaveApprovalSteps} />
                </div>
              )}
              <Row label="Type" value={item.leaveTypeName ? leaveTypeLabel(item.leaveTypeName, item.leaveHolidayName) : item.leaveTypeName} />
              <Row label="Days" value={`${item.leaveTotalDays}${yearBreakdownLabel(item.leaveDaysByYear) ? ` (${yearBreakdownLabel(item.leaveDaysByYear)})` : ''}`} />
              <Row label="Dates" value={`${item.leaveStartDate}${item.leaveStartDate !== item.leaveEndDate ? ` to ${item.leaveEndDate}` : ''}${item.leaveHalfDay ? (item.leaveHalfDaySession === 'SECOND_HALF' ? ' (second half)' : item.leaveHalfDaySession === 'FIRST_HALF' ? ' (first half)' : ' (half day)') : ''}${halfDayEdgesLabel(item.leaveStartSession, item.leaveEndSession) ? ` (${halfDayEdgesLabel(item.leaveStartSession, item.leaveEndSession)})` : ''}${partialDayLabel(item.leaveDurationType ?? 'HOURLY', item.leaveHours, item.leaveTotalDays) ? ` (${partialDayLabel(item.leaveDurationType ?? 'HOURLY', item.leaveHours, item.leaveTotalDays)})` : ''}`} span />
              <Row label={item.leaveCancellation ? 'Approved leave' : 'Reason'} value={item.leaveCancellation ? `${item.leaveReason ?? ''}` : item.leaveReason} span />
              {item.leaveAttachmentName && (
                <div style={{ gridColumn: '1 / -1' }}>
                  <button type="button" className="apv-link"
                    onClick={() => leaveApi.downloadAttachment(item.leaveRequestId ?? item.id, item.leaveAttachmentName!, token)
                      .catch(e => showToast('error', e instanceof Error ? e.message : 'Download failed'))}
                    style={{ background: 'none', border: 'none', padding: 0, color: 'var(--brand)', cursor: 'pointer', fontSize: 13 }}>
                    Attachment: {item.leaveAttachmentName}
                  </button>
                </div>
              )}
            </div>
          )}

          {item.requestType === 'REGULARIZATION' && (
            <div className="apv-detail-grid">
              <Row label="Attendance Date" value={item.attendanceDate} span />
              <Row label="Requested Check-in" value={item.requestedCheckIn ? fmtTime(item.requestedCheckIn) : 'Not provided'} />
              <Row label="Requested Check-out" value={item.requestedCheckOut ? fmtTime(item.requestedCheckOut) : 'Not provided'} />
              <Row label="Reason" value={item.regularizationReason} span />
            </div>
          )}

          {item.requestType === 'EXPENSE' && (
            <div className="apv-detail-grid">
              <Row label="Stage" value={item.approvalStage === 'FINAL' ? 'Pending Final Approval (HR/Admin)' : 'Pending Manager Review'} span />
              <Row label="Category" value={item.expenseCategoryName} />
              <Row label="Amount" value={fmtCurrency(item.expenseAmount ?? 0)} />
              <Row label="Expense Date" value={fmtDate(item.expenseDate)} />
              <div>
                <div style={labelStyle}>Receipt</div>
                <button
                  onClick={() => setViewingReceipt(true)}
                  style={{ background: 'none', border: '1px solid var(--line2)', borderRadius: 6, padding: '6px 12px', fontSize: 12.5, color: 'var(--brand)', cursor: 'pointer' }}
                >
                  View Receipt
                </button>
              </div>
              <Row label="Business Purpose" value={item.businessPurpose} span />
            </div>
          )}

          {item.requestType === 'ASSET_REQUEST' && (
            <div className="apv-detail-grid">
              <Row label="Category Requested" value={item.requestedCategoryName} span />
              <Row label="Reason" value={item.assetRequestReason} span />
            </div>
          )}

          {(item.requestType === 'WFH' || item.requestType === 'PARTIAL_DAY') && (
            <div className="apv-detail-grid">
              <Row label={wfhDays ? 'Dates' : 'Date'} value={wfhDays ? getRequestedDates(item) : item.attendanceDate} span={!!wfhDays} />
              {/* partialDayHours is stored as a decimal (e.g. 3.33 for 3h 20m) - round-trip
                  through minutes so the modal shows a precise "3h 20m" instead of that raw
                  fraction, matching the duration format used everywhere else in the app. */}
              {item.requestType === 'WFH' && item.wfhDayMode && (
                <Row label="Duration" value={item.wfhDayMode === 'FIRST_HALF' ? 'First half' : item.wfhDayMode === 'SECOND_HALF' ? 'Second half' : 'Full day'} />
              )}
              {item.requestType === 'WFH' && item.wfhAnchorDay && (
                <>
                  <Row label="Office day" value="Yes, flagged: the team is in the office" />
                  <Row label="Exception reason" value={item.wfhAnchorReason ?? undefined} span />
                </>
              )}
              {item.requestType === 'WFH' && item.wfhOverLimit && (
                <>
                  <Row label="Over limit" value="Yes, flagged to HR" />
                  <Row label="Justification" value={item.wfhOverLimitJustification ?? undefined} span />
                </>
              )}
              {item.requestType === 'PARTIAL_DAY' && <Row label="Duration" value={item.partialDayHours != null ? (formatDurationMinutes(Math.round(item.partialDayHours * 60)) ?? undefined) : undefined} />}
              <Row label="Reason" value={item.regularizationReason} span />
            </div>
          )}

          {wfhDays && (
            <div data-testid="wfh-days" style={{ marginTop: 14 }}>
              <div style={{ fontSize: 12, fontWeight: 600, color: 'var(--txt-mut)', marginBottom: 8 }}>
                Days ({wfhDays.length}). Untick any day you do not approve.
              </div>
              <div style={{ display: 'flex', flexDirection: 'column', gap: 6 }}>
                {wfhDays.map((d) => {
                  const on = approvedDays.has(d.id);
                  return (
                    <label key={d.id} data-testid="wfh-day" style={{ display: 'flex', alignItems: 'center', gap: 10, padding: '8px 10px', borderRadius: 8, cursor: 'pointer', fontSize: 13,
                      background: on ? 'rgba(47,182,124,.08)' : 'var(--raised)', border: '1px solid ' + (on ? 'rgba(47,182,124,.3)' : 'var(--line2)') }}>
                      <input type="checkbox" style={{ accentColor: 'var(--brand)', width: 16, height: 16 }} checked={on} disabled={submitting} onChange={() => setApprovedDays((prev) => { const next = new Set(prev); if (next.has(d.id)) next.delete(d.id); else next.add(d.id); return next; })} />
                      <span style={{ color: 'var(--txt)', fontWeight: 600 }}>{new Date(d.date + 'T00:00:00').toLocaleDateString('en-IN', { weekday: 'short', day: 'numeric', month: 'short', year: 'numeric' })}</span>
                      <span style={{ color: 'var(--txt-mut)' }}>{d.mode === 'FIRST_HALF' ? 'First half' : d.mode === 'SECOND_HALF' ? 'Second half' : 'Full day'}</span>
                    </label>
                  );
                })}
              </div>
              {noDayTicked && <div style={{ fontSize: 12, color: 'var(--txt-dim)', marginTop: 8 }}>Tick at least one day to approve, or use Reject for the whole request.</div>}
              {partial && (
                <div style={{ marginTop: 12 }}>
                  <label style={labelStyle}>Reason for the days not approved (required)</label>
                  <textarea style={{ ...inputStyle, minHeight: 64, resize: 'vertical', fontFamily: 'inherit' }} value={partialReason} onChange={(e) => setPartialReason(e.target.value)}
                    placeholder="The employee sees this reason against the days you left out" />
                </div>
              )}
            </div>
          )}

          {item.requestType === 'OVERTIME' && (
            <div className="apv-detail-grid">
              <Row label="Date" value={item.attendanceDate} />
              <Row label="Overtime Hours" value={fmtOvertimeHours(item.requestedCheckIn, item.requestedCheckOut)} />
              <Row label="Reason" value={item.regularizationReason} span />
            </div>
          )}

          {item.requestType === 'COMP_OFF_CREDIT' && (
            <div className="apv-detail-grid">
              <Row label="Request" value="Comp-Off credit to add to the balance" />
              <Row label="Worked on" value={item.compOffWorkDate ?? undefined} />
              <Row label="Comp-Off" value={`${item.compOffDays} day${item.compOffDays === 1 ? '' : 's'}`} />
              <Row label="Reason" value={item.compOffReason ?? undefined} span />
            </div>
          )}

          {item.requestType === 'HELP_CONTENT' && <HelpContentReviewSection item={item} token={token} />}

          {item.requestType === 'PROFILE_CHANGE' && <ProfileChangeSection item={item} token={token} />}

          {activeMode === 'reject' && (
            <div style={{ marginTop: 18 }}>
              <label style={labelStyle}>Rejection Reason (required)</label>
              <textarea
                style={{ ...inputStyle, minHeight: 80, resize: 'vertical', fontFamily: 'inherit' }}
                value={rejectReason}
                onChange={e => setRejectReason(e.target.value)}
                placeholder="Why is this request being rejected?"
                autoFocus
              />
            </div>
          )}
        </div>

        <div className="apv-modal-foot">
          {activeMode === 'reject' ? (
            <>
              {mode === 'review' && (
                <button className="apv-btn apv-btn-ghost" onClick={() => setActiveMode('review')} disabled={submitting}>Back</button>
              )}
              <button className="apv-btn" onClick={handleReject} disabled={!rejectReason.trim() || submitting} style={{ background: rejectReason.trim() ? '#C0392B' : 'var(--raised2)', color: rejectReason.trim() ? '#fff' : 'var(--txt-dim)', border: 'none' }}>
                {submitting ? 'Rejecting…' : 'Confirm Reject'}
              </button>
            </>
          ) : activeMode === 'review' ? (
            <>
              <button className="apv-btn" onClick={() => setActiveMode('reject')} disabled={submitting} style={{ background: 'rgba(228,55,61,.12)', border: '1px solid rgba(228,55,61,.28)', color: '#E4373D' }}>
                <X size={14} /> Reject
              </button>
              {approveButton}
            </>
          ) : (
            approveButton
          )}
        </div>
      </div>
      {viewingReceipt && item.requestType === 'EXPENSE' && (
        <ReceiptViewerModal claimId={item.id} token={token} onClose={() => setViewingReceipt(false)} />
      )}
    </div>
  );
}

/**
 * Confirmation for a bulk approve/reject - deliberately just the warning (+ a shared rejection
 * reason for reject) and Confirm/Cancel, no per-item detail, since the point of "select several
 * and approve/reject them" is to skip reviewing each one individually. Runs every item's
 * approve/reject concurrently via Promise.allSettled rather than aborting the whole batch on
 * the first failure - one flaky request shouldn't force re-selecting and re-submitting the
 * rest that would have succeeded.
 */
function BulkActionModal({ items, mode, onClose, onDone, token }: {
  items: ApprovalItem[];
  mode: ReviewMode;
  onClose: () => void;
  onDone: (succeeded: ApprovalItem[]) => void;
  token: string;
}) {
  const { showToast } = useToast();
  const [rejectReason, setRejectReason] = useState('');
  const [submitting, setSubmitting] = useState(false);
  const verb = mode === 'approve' ? 'approve' : 'reject';

  async function handleConfirm() {
    if (mode === 'reject' && !rejectReason.trim()) return;
    setSubmitting(true);
    const results = await Promise.allSettled(
      items.map(item => (mode === 'approve' ? approveItem(item, token) : rejectItem(item, rejectReason.trim(), token)))
    );
    const succeeded = items.filter((_, i) => results[i].status === 'fulfilled');
    const failedCount = items.length - succeeded.length;

    if (succeeded.length > 0) {
      const verbed = mode === 'approve' ? 'Approved' : 'Rejected';
      showToast('success', `${verbed} ${succeeded.length} request${succeeded.length === 1 ? '' : 's'}${failedCount > 0 ? ` - ${failedCount} failed` : ''}`);
    }
    if (failedCount > 0 && succeeded.length === 0) {
      showToast('error', `Failed to ${verb} the selected requests`);
    }

    setSubmitting(false);
    if (succeeded.length > 0) {
      onDone(succeeded);
      onClose();
    }
  }

  return (
    <div style={overlayStyle}>
      <div style={{ ...modalStyle, maxWidth: 440 }}>
        <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', padding: '16px 20px', borderBottom: '1px solid var(--line)' }}>
          <span style={{ fontFamily: 'Inter, sans-serif', fontWeight: 700, fontSize: 15, color: 'var(--txt)' }}>
            {mode === 'approve' ? 'Approve Selected Requests' : 'Reject Selected Requests'}
          </span>
          <button onClick={onClose} disabled={submitting} style={{ background: 'none', border: 'none', cursor: submitting ? 'not-allowed' : 'pointer', color: 'var(--txt-dim)', padding: 4, borderRadius: 4, display: 'flex' }}><X size={16} /></button>
        </div>

        <div style={{ padding: 20 }}>
          <p style={{ fontSize: 13.5, color: 'var(--txt)', margin: 0, marginBottom: mode === 'reject' ? 16 : 20, lineHeight: 1.5 }}>
            Are you sure you want to {verb} all {items.length} selected request{items.length === 1 ? '' : 's'}?
          </p>

          {mode === 'reject' && (
            <>
              <label style={labelStyle}>Rejection Reason (required)</label>
              <textarea
                style={{ ...inputStyle, minHeight: 80, resize: 'vertical', fontFamily: 'inherit', marginBottom: 16 }}
                value={rejectReason}
                onChange={e => setRejectReason(e.target.value)}
                placeholder="This reason will be sent to every selected request being rejected."
                autoFocus
              />
            </>
          )}

          <div style={{ display: 'flex', justifyContent: 'flex-end', gap: 8 }}>
            <button
              onClick={onClose}
              disabled={submitting}
              style={{ background: 'var(--raised2)', color: 'var(--txt-mut)', border: '1px solid var(--line2)', borderRadius: 7, padding: '9px 16px', fontSize: 13, cursor: submitting ? 'not-allowed' : 'pointer' }}
            >
              Cancel
            </button>
            {mode === 'approve' ? (
              <button
                onClick={handleConfirm}
                disabled={submitting}
                style={{ display: 'flex', alignItems: 'center', gap: 5, background: submitting ? 'var(--raised2)' : 'rgba(47,182,124,.15)', border: '1px solid rgba(47,182,124,.3)', borderRadius: 7, padding: '9px 18px', fontSize: 13, color: '#2FB67C', cursor: submitting ? 'not-allowed' : 'pointer', fontWeight: 600 }}
              >
                <Check size={13} /> {submitting ? 'Approving…' : 'Confirm'}
              </button>
            ) : (
              <button
                onClick={handleConfirm}
                disabled={!rejectReason.trim() || submitting}
                style={{ background: rejectReason.trim() ? '#C0392B' : 'var(--raised2)', color: rejectReason.trim() ? '#fff' : 'var(--txt-dim)', border: 'none', borderRadius: 7, padding: '9px 18px', fontSize: 13, fontWeight: 600, cursor: !rejectReason.trim() || submitting ? 'not-allowed' : 'pointer' }}
              >
                {submitting ? 'Rejecting…' : 'Confirm'}
              </button>
            )}
          </div>
        </div>
      </div>
    </div>
  );
}

/** Icon for a detail row, picked from its label - presentation only. */
function rowIcon(label: string): LucideIcon {
  const l = label.toLowerCase();
  if (l.includes('date') || l.includes('dates')) return CalendarDays;
  if (l.includes('check-in') || l.includes('check-out') || l.includes('duration') || l.includes('hours') || l.includes('days')) return Clock;
  if (l.includes('amount') || l.includes('category') || l.includes('stage')) return Wallet;
  return FileText;
}

/** What the employee asked to change. Identifier-like values show masked; "Show full values" fetches the
 *  raw ones from the audited detail endpoint, so opening them is recorded in the audit log. */
function ProfileChangeSection({ item, token }: { item: ApprovalItem; token: string }) {
  const { showToast } = useToast();
  const [revealed, setRevealed] = useState<ProfileChangeField[] | null>(null);
  const [loading, setLoading] = useState(false);
  const fields = revealed ?? item.profileChangeFields ?? [];

  async function reveal() {
    setLoading(true);
    try {
      setRevealed((await profileChangeRequestApi.detail(item.id, token)).fields);
    } catch (e) {
      showToast('error', e instanceof Error ? e.message : 'Could not load the full values');
    } finally {
      setLoading(false);
    }
  }

  return (
    <div>
      <div className="apv-detail-grid">
        {fields.map(f => (
          <Row key={f.field} label={f.label} value={`${f.oldValue || EMPTY_VALUE}  →  ${f.newValue ?? 'Cleared'}`} span />
        ))}
      </div>
      <div style={{ marginTop: 10, display: 'flex', alignItems: 'center', gap: 10, flexWrap: 'wrap' }}>
        {!revealed && (
          <button
            onClick={reveal}
            disabled={loading}
            style={{ background: 'none', border: '1px solid var(--line2)', borderRadius: 6, padding: '6px 12px', fontSize: 12.5, color: 'var(--brand)', cursor: 'pointer' }}
          >
            {loading ? 'Loading…' : 'Show full values'}
          </button>
        )}
        <span style={{ fontSize: 12, color: 'var(--txt-dim)' }}>
          {revealed ? 'Full values shown. This view was recorded in the audit log.' : 'Identifiers are masked. Showing the full values is recorded in the audit log.'}
        </span>
      </div>
    </div>
  );
}

function Row({ label, value, span }: { label: string; value?: string | null; span?: boolean }) {
  const Icon = rowIcon(label);
  return (
    <div className={`apv-fact${span ? ' apv-span' : ''}`}>
      <span className="apv-fact-ico"><Icon size={15} /></span>
      <div className="apv-fact-main">
        <div className="apv-fact-lbl">{label}</div>
        <div className="apv-fact-val">{value ?? EMPTY_VALUE}</div>
      </div>
    </div>
  );
}

const ALL_TYPES: Tab[] = ['LEAVE', 'COMP_OFF', 'REGULARIZATION', 'EXPENSE', 'ASSET_REQUEST', 'WFH', 'PARTIAL_DAY', 'OVERTIME', 'HELP_CONTENT', 'PROFILE_CHANGE'];

// The permission that lets a user approve each request type (TEAM scope or wider).
const APPROVE_PERMISSION: Record<Tab, [string, string]> = {
  COMP_OFF: ['leave', 'APPROVE'],
  COMP_OFF_CREDIT: ['leave', 'APPROVE'],
  LEAVE: ['leave', 'APPROVE'],
  REGULARIZATION: ['regularization', 'APPROVE'],
  EXPENSE: ['expenses', 'APPROVE'],
  ASSET_REQUEST: ['assets', 'APPROVE'],
  WFH: ['attendance_requests', 'APPROVE'],
  PARTIAL_DAY: ['attendance_requests', 'APPROVE'],
  OVERTIME: ['overtime', 'APPROVE'],
  HELP_CONTENT: ['hr_help_content', 'APPROVE'],
  PROFILE_CHANGE: ['employee_sensitive', 'APPROVE'],
};

export default function ApprovalsPage() {
  const token = useAuthStore(s => s.token)!;
  const can = useCan();
  const chipTypes = ALL_TYPES.filter(t => can(APPROVE_PERMISSION[t][0], APPROVE_PERMISSION[t][1], 'TEAM'));
  const [searchParams] = useSearchParams();
  const [items, setItems] = useState<ApprovalItem[]>([]);
  const [loading, setLoading] = useState(true);
  const [delegating, setDelegating] = useState(false);
  const [typeFilter, setTypeFilter] = useState<Tab | 'ALL'>(() => {
    const t = searchParams.get('type');
    return (ALL_TYPES as string[]).includes(t ?? '') ? (t as Tab) : 'ALL';
  });
  const [employeeSearch, setEmployeeSearch] = useState('');
  const [reviewing, setReviewing] = useState<{ item: ApprovalItem; mode: ReviewModalMode } | null>(null);
  const [selected, setSelected] = useState<Set<string>>(new Set());
  const [bulkAction, setBulkAction] = useState<ReviewMode | null>(null);

  // Background refresh of the pending queue - used after an approve/reject action to correct
  // `items` (and therefore the badge counts and visible list) against the true server state.
  // Deliberately silent: no loading spinner and no toast on failure, since this runs after the
  // optimistic local removal already gave the user feedback and a transient refetch failure
  // shouldn't interrupt them - the queue simply stays as optimistically updated until the next
  // successful reload (matches AssetsExpensesPage's reload()/PoliciesPage's
  // refreshPendingAckTotal() pattern of a silent best-effort refetch).
  function reloadQueue() {
    approvalCenterApi.listPending(token).then(setItems).catch(() => {});
  }

  useEffect(() => {
    approvalCenterApi.listPending(token)
      .then(setItems)
      .finally(() => setLoading(false));
  }, [token]);

  // Search narrows the whole queue by employee name first - category chips (and their counts)
  // then further narrow within whatever the search already matched, so typing a name and
  // switching categories compose instead of one silently overriding the other.
  const searchTerm = employeeSearch.trim().toLowerCase();
  const searched = searchTerm ? items.filter(i => i.employeeName.toLowerCase().includes(searchTerm)) : items;
  const filtered = typeFilter === 'ALL' ? searched : searched.filter(i => tabOf(i) === typeFilter);

  // Display paging only: the queue, search, category filter and "select all" still work over the whole
  // filtered list; this just limits how many rows are drawn at once.
  const codeFor = useEmployeeCodes();
  const [page, setPage] = useState(1);
  const [pageSize, setPageSize] = useState<number>(10);
  useEffect(() => { setPage(1); }, [typeFilter, employeeSearch]);
  const currentPage = clampPage(page, filtered.length, pageSize);
  const pagedItems = paginate(filtered, currentPage, pageSize);

  // Badge counts are totals over the full pending queue (`items`), not the search-narrowed
  // `searched`/`filtered` subsets - typing in the employee search box should narrow the visible
  // list below without making the "ALL"/per-type badge numbers shift.
  const counts: Record<string, number> = { ALL: items.length };
  ALL_TYPES.forEach(t => { counts[t] = items.filter(i => tabOf(i) === t).length; });

  // "Select all" only ever governs the currently-filtered/searched rows, not the whole queue -
  // selecting under one category filter and switching to another leaves that selection intact
  // (and out of sight) rather than silently dropping it.
  const visibleKeys = filtered.map(rowKey);
  const allVisibleSelected = visibleKeys.length > 0 && visibleKeys.every(k => selected.has(k));
  const someVisibleSelected = visibleKeys.some(k => selected.has(k));
  const selectedItems = items.filter(i => selected.has(rowKey(i)));

  // Removes the acted-on item immediately for a snappy UI, then kicks off a silent background
  // refetch of the full queue (reloadQueue) so `items` - and therefore the badge counts and
  // visible list - self-corrects if this optimistic removal turns out to be incomplete, or if
  // another approver acted on the same queue concurrently in a different session.
  function removeFromQueue(id: string, type: RequestType) {
    const key = `${type}:${id}`;
    setItems(prev => prev.filter(i => !(i.id === id && i.requestType === type)));
    setSelected(prev => { if (!prev.has(key)) return prev; const next = new Set(prev); next.delete(key); return next; });
    reloadQueue();
  }

  function toggleSelected(key: string) {
    setSelected(prev => {
      const next = new Set(prev);
      if (next.has(key)) next.delete(key); else next.add(key);
      return next;
    });
  }

  function toggleSelectAllVisible() {
    setSelected(prev => {
      const next = new Set(prev);
      if (allVisibleSelected) visibleKeys.forEach(k => next.delete(k));
      else visibleKeys.forEach(k => next.add(k));
      return next;
    });
  }

  function handleBulkDone(succeeded: ApprovalItem[]) {
    const succeededKeys = new Set(succeeded.map(rowKey));
    setItems(prev => prev.filter(i => !succeededKeys.has(rowKey(i))));
    setSelected(prev => {
      const next = new Set(prev);
      succeededKeys.forEach(k => next.delete(k));
      return next;
    });
    reloadQueue();
  }

  return (
    <div>
      <PageTitleBlock card icon={ClipboardCheck} style={{ marginBottom: 18 }}>
          <h1 className="apv-title">Approval Center</h1>
          <p className="apv-subtitle">All pending requests requiring your decision.</p>
          {can('leave', 'APPROVE', 'TEAM') && (
            <button type="button" onClick={() => setDelegating(true)}
              style={{ marginTop: 8, padding: 0, background: 'none', border: 'none', color: 'var(--info)', fontSize: 12.5, fontWeight: 600, cursor: 'pointer', textDecoration: 'underline' }}>
              Delegate my leave approvals
            </button>
          )}
          {/* HR Revert: every decision taken here, each for holders of its module's REVERT — approvals:REVERT:ALL recalls
             a decision to Pending (the approval chain runs again); approved regularizations (attendance) and expense
             claims (expenses) are reverted by their own module's rules. */}
          <RecentChangesButton module="approvals" anyOf={APPROVAL_CENTER_REVERT_MODULES} label="Recall a decision" title="Decided in the last 30 days"
            subtitle="Recalling sends a decision back to Pending and re-runs its approval chain (an approval's balance, profile or penalty effects are undone first). An approved regularization is reverted: the day's attendance goes back to what it was. Your own requests aren't listed."
            load={t => revertApi.decided(t)} onChanged={reloadQueue} style={{ display: 'block', marginTop: 10 }} />
      </PageTitleBlock>
      {delegating && <DelegationDialog token={token} onClose={() => { setDelegating(false); reloadQueue(); }} />}

      {/* Search + request-type tabs in one card. Tabs scroll horizontally on narrow viewports
         rather than wrapping into a tall block, so the table stays close to the filters. */}
      <div className="apv-toolbar">
        <div className="apv-toolbar-top">
          <div className="apv-search">
            <Search size={14} style={{ color: 'var(--txt-dim)', flexShrink: 0 }} aria-hidden="true" />
            <input
              type="text"
              value={employeeSearch}
              onChange={e => setEmployeeSearch(e.target.value)}
              placeholder="Search employee…"
              aria-label="Search by employee name"
            />
          </div>
          {!loading && (
            <span className="apv-result-count" aria-live="polite">
              {filtered.length === items.length
                ? `${items.length} pending request${items.length === 1 ? '' : 's'}`
                : `Showing ${filtered.length} of ${items.length} pending`}
            </span>
          )}
        </div>
        <div className="apv-tabs" role="group" aria-label="Filter by request type">
          {(['ALL', ...chipTypes] as const).map(t => (
            <button
              key={t}
              type="button"
              className="apv-tab"
              aria-pressed={typeFilter === t}
              onClick={() => setTypeFilter(t)}
            >
              {t === 'ALL' ? 'All' : TYPE_LABELS[t]} {counts[t] > 0 && <span className="apv-tab-count">{counts[t]}</span>}
            </button>
          ))}
        </div>
      </div>

      {/* Bulk action bar - appears only once at least one row is selected, right above the
         table it acts on. Wraps to two lines (count above, buttons below) on narrow viewports
         instead of overflowing. */}
      {selectedItems.length > 0 && (
        <div className="apv-bulk">
          <span style={{ fontSize: 13, fontWeight: 600, color: 'var(--txt)' }}>
            {selectedItems.length} selected
          </span>
          <div style={{ display: 'flex', gap: 8, flexWrap: 'wrap' }}>
            <button
              onClick={() => setBulkAction('approve')}
              style={{ display: 'flex', alignItems: 'center', gap: 5, background: 'rgba(47,182,124,.15)', border: '1px solid rgba(47,182,124,.3)', borderRadius: 7, padding: '7px 14px', fontSize: 12.5, color: '#2FB67C', cursor: 'pointer', fontWeight: 600 }}
            >
              <Check size={13} /> Approve Selected
            </button>
            <button
              onClick={() => setBulkAction('reject')}
              style={{ display: 'flex', alignItems: 'center', gap: 5, background: 'rgba(228,55,61,.12)', border: '1px solid rgba(228,55,61,.28)', borderRadius: 7, padding: '7px 14px', fontSize: 12.5, color: '#E4373D', cursor: 'pointer', fontWeight: 600 }}
            >
              <X size={13} /> Reject Selected
            </button>
            <button
              onClick={() => setSelected(new Set())}
              style={{ background: 'none', border: 'none', color: 'var(--txt-mut)', fontSize: 12.5, cursor: 'pointer', padding: '7px 6px' }}
            >
              Clear
            </button>
          </div>
        </div>
      )}

      <div className="apv-card">
        {loading ? (
          <div style={{ padding: 40, textAlign: 'center', color: 'var(--txt-dim)' }}>Loading…</div>
        ) : filtered.length === 0 ? (
          <div className="apv-empty">
            <div className="apv-empty-icon" aria-hidden="true"><CheckCircle2 size={24} /></div>
            <div style={{ fontSize: 15, fontWeight: 600, color: 'var(--txt)', marginBottom: 6 }}>Nothing pending</div>
            <div style={{ fontSize: 13, color: 'var(--txt-dim)' }}>
              {/* TYPE_LABELS stays abbreviated ("Attendance Reg.") for the tab pills/badges, where
                  space is tight - this empty-state message has room to spell it out in full. */}
              {typeFilter === 'ALL' && !searchTerm && 'No pending requests right now.'}
              {typeFilter !== 'ALL' && !searchTerm && `No pending ${EMPTY_STATE_TYPE_LABELS[typeFilter]} requests.`}
              {typeFilter === 'ALL' && searchTerm && `No pending requests match "${employeeSearch.trim()}".`}
              {typeFilter !== 'ALL' && searchTerm && `No pending ${EMPTY_STATE_TYPE_LABELS[typeFilter]} requests match "${employeeSearch.trim()}".`}
            </div>
          </div>
        ) : (
          <div>
            <table className="apv-table">
              {/* table-layout: fixed + width: 100% (see ApprovalsPage.css's .apv-table) with every
                  column given an explicit PERCENTAGE here - not pixels. Percentages always sum to
                  100% of whatever the card's actual width is, so the table can never end up wider
                  than its container (no horizontal scrollbar, Actions never pushed off-screen),
                  regardless of zoom level or how much room the sidebar leaves. Each column still
                  gets a deliberate, content-proportional share (Reason the most, since it's the
                  free-text column) instead of one single column absorbing 100% of any leftover
                  space, which is what produced the very visible dead gaps in both earlier passes
                  at this (fixed-px columns either came up short of 100%, or - when stretched to
                  fill - dumped all the slack into whichever one column was left unset). */}
              <colgroup>
                <col style={{ width: '3%' }} />
                <col style={{ width: '14%' }} />
                <col style={{ width: '18%' }} />
                <col style={{ width: '14%' }} />
                <col style={{ width: '13%' }} />
                <col style={{ width: '10%' }} />
                <col style={{ width: '10%' }} />
                <col style={{ width: '18%' }} />
              </colgroup>
              <thead>
                <tr>
                  <th className="apv-check">
                    <input
                      type="checkbox"
                      checked={allVisibleSelected}
                      ref={el => { if (el) el.indeterminate = someVisibleSelected && !allVisibleSelected; }}
                      onChange={toggleSelectAllVisible}
                      aria-label={allVisibleSelected ? 'Deselect all requests' : 'Select all requests'}
                    />
                  </th>
                  {['Type', 'Employee', 'Requested Dates', 'Reason', 'Submitted', 'Status', 'Actions'].map(h => <th key={h}>{h}</th>)}
                </tr>
              </thead>
              <tbody>
                {pagedItems.map(item => {
                  const requestedDates = getRequestedDates(item);
                  const reason = getReason(item);
                  const key = rowKey(item);
                  const TypeIcon = TYPE_ICONS[item.requestType];
                  const openReview = () => setReviewing({ item, mode: 'review' });

                  return (
                    // The whole row opens the request's details with Approve/Reject in one place -
                    // no separate "View" step. Checkbox and action cells stop propagation so they
                    // keep their own behaviour.
                    <tr
                      key={key}
                      className={`apv-row${selected.has(key) ? ' is-selected' : ''}`}
                      tabIndex={0}
                      aria-label={`Review ${item.employeeName}'s ${TYPE_LABELS[item.requestType]} request`}
                      onClick={openReview}
                      onKeyDown={e => { if (e.target === e.currentTarget && (e.key === 'Enter' || e.key === ' ')) { e.preventDefault(); openReview(); } }}
                    >
                      <td className="apv-check" onClick={e => e.stopPropagation()}>
                        <input
                          type="checkbox"
                          checked={selected.has(key)}
                          onChange={() => toggleSelected(key)}
                          aria-label={`Select ${item.employeeName}'s ${TYPE_LABELS[item.requestType]} request`}
                        />
                      </td>
                      <td className="apv-cell-type">
                        <div className="apv-type">
                          <span className="apv-type-icon" style={{ background: TYPE_COLORS[item.requestType], color: TYPE_TEXT[item.requestType] }} aria-hidden="true">
                            <TypeIcon size={16} />
                          </span>
                          <span className="apv-type-label" title={TYPE_LABELS[item.requestType]}>{TYPE_LABELS[item.requestType]}</span>
                        </div>
                      </td>
                      <td className="apv-cell-emp" data-label="Employee">
                        <div className="apv-emp">
                          <EmployeeAvatar userId={item.employeeUserId} name={item.employeeName} size={32} fontSize={11.5} />
                          <div className="apv-emp-text">
                            <span className="apv-emp-name" title={item.employeeName}>{item.employeeName}</span>
                            {codeFor(item.employeeUserId) && <span className="apv-emp-code">{codeFor(item.employeeUserId)}</span>}
                          </div>
                        </div>
                      </td>
                      <td className="apv-cell-dates apv-dates" data-label="Requested Dates">{requestedDates}</td>
                      <td className="apv-cell-reason" data-label="Reason">
                        <div className="apv-reason" title={reason}>{reason}</div>
                      </td>
                      <td className="apv-cell-submitted apv-submitted" data-label="Submitted">
                        {fmtDate(latestSubmitted(item))}
                        {item.editedAt && <div className="apv-submitted-tag"><UpdatedTag submittedOn={fmtDate(item.createdAt)} /></div>}
                      </td>
                      <td className="apv-cell-status">
                        <span className="apv-status"><Clock size={11} aria-hidden="true" /> Pending</span>
                        {item.requestType === 'LEAVE' && !item.leaveCancellation && approvalProgressLine(item.leaveApprovalSteps) && (
                          <div className="apv-status-sub">{approvalProgressLine(item.leaveApprovalSteps)}</div>
                        )}
                        {item.leaveApprovingFor && <div className="apv-status-sub">For {item.leaveApprovingFor}</div>}
                        {/* Expense claims now surface to HR/SA before Manager approval too (see
                            ApprovalCenterController's expense branch) - this makes that stage
                            visible at a glance in the queue itself, not just inside the detail
                            modal's "Stage" row, so admins can tell a not-yet-manager-approved
                            claim apart from one that's actually ready for their own final call. */}
                        {item.requestType === 'EXPENSE' && item.approvalStage === 'MANAGER' && (
                          <div className="apv-status-sub">Pending Manager Review</div>
                        )}
                      </td>
                      <td className="apv-cell-actions" onClick={e => e.stopPropagation()}>
                        <div className="apv-actions">
                          <ActionIconButton
                            label={`Approve ${item.employeeName}'s ${TYPE_LABELS[item.requestType]} request`}
                            title="Approve request"
                            color="#2FB67C"
                            background="rgba(47,182,124,.12)"
                            border="1px solid rgba(47,182,124,.3)"
                            onClick={event => {
                              event.stopPropagation();
                              setReviewing({ item, mode: 'approve' });
                            }}
                          >
                            <Check size={14} />
                          </ActionIconButton>
                          <ActionIconButton
                            label={`Reject ${item.employeeName}'s ${TYPE_LABELS[item.requestType]} request`}
                            title="Reject request"
                            color="#E4373D"
                            background="rgba(228,55,61,.12)"
                            border="1px solid rgba(228,55,61,.28)"
                            onClick={event => {
                              event.stopPropagation();
                              setReviewing({ item, mode: 'reject' });
                            }}
                          >
                            <X size={14} />
                          </ActionIconButton>
                        </div>
                      </td>
                    </tr>
                  );
                })}
              </tbody>
            </table>
          </div>
        )}
        {filtered.length > 0 && (
          <TablePagination
            page={currentPage} pageSize={pageSize} total={filtered.length} noun="requests"
            onPageChange={setPage} onPageSizeChange={n => { setPageSize(n); setPage(1); }}
          />
        )}
      </div>

      <WfhBlackoutFlagCard token={token} />
      <WfhCancelActivityCard token={token} />

      {reviewing && (
        <ReviewModal
          item={reviewing.item}
          mode={reviewing.mode}
          token={token}
          onClose={() => setReviewing(null)}
          onApproved={() => removeFromQueue(reviewing.item.id, reviewing.item.requestType)}
          onRejected={() => removeFromQueue(reviewing.item.id, reviewing.item.requestType)}
        />
      )}

      {bulkAction && (
        <BulkActionModal
          items={selectedItems}
          mode={bulkAction}
          token={token}
          onClose={() => setBulkAction(null)}
          onDone={handleBulkDone}
        />
      )}
    </div>
  );
}
