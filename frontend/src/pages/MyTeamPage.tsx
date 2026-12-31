import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { createPortal } from 'react-dom';
import { Link, useSearchParams } from 'react-router-dom';
import * as XLSX from 'xlsx';
import { autoSizeColumns } from '../lib/xlsxColumns';
import { ChevronDown, ChevronUp, Search, Check, X, AlertTriangle, Users, CheckCircle2, Clock, Home, MapPin, Mail, Sparkles, Award, BookOpen, Target, ExternalLink, LayoutGrid, ClipboardCheck, Hourglass, Repeat, LogIn, CalendarCheck, Timer, CalendarClock, ArrowUpRight, FileBarChart, UsersRound, Gauge, ShieldAlert, Ban, Gavel, Coffee, Turtle, Clock3, Layers } from 'lucide-react';
import type { LucideIcon } from 'lucide-react';
import { useAuthStore } from '../store/authStore';
import { toShellRole } from '../lib/nav.config';
import { hasPermission } from '../lib/permissions';
import { useCan } from '../lib/access';
import { useToast } from '../context/ToastContext';
import PenaltyDisputesPanel from './my-team/PenaltyDisputesPanel';
import PenaltyAnalyticsTab from './my-team/PenaltyAnalyticsTab';
import { dashboardApi, type DirectReport } from '../api/dashboard';
import {
  attendanceApi, regularizationApi, penaltiesApi, type AttendanceRecord,
  type TeamEffortEntry, type TeamNegligenceResponse,
  type TeamLateArrivalEntry, type TeamLeastHoursEntry, type TeamFrequentBreaksEntry,
  type TeamPunctualityResponse, type PunctualityLeaderboardEntry,
  type PenaltyRow, type PenaltyFilters, type AttendancePenaltyStatus, type RegularizationRecord,
} from '../api/attendance';
import { KebabMenu } from '../components/KebabMenu';
import { RecentChangesButton, useRecordRevert } from '../components/revert/RevertActions';
import { TablePagination, PAGE_SIZE_OPTIONS, clampPage, paginate } from '../components/TablePagination';
import { leaveApi, type LeaveBalance, type LeaveRequestRecord } from '../api/leave';
import { attendanceRequestApi, type AttendanceRequestRecord } from '../api/attendanceRequests';
import { holidaysApi, type HolidayRow } from '../api/holidays';
import { approvalCenterApi, type ApprovalItem, type RequestType } from '../api/approvalCenter';
import { expensesApi } from '../api/expenses';
import { assetsApi } from '../api/assets';
import {
  employeeAssignmentsApi, type EmployeeAssignmentRow, type AssignmentLookups, type AssignmentFilters,
} from '../api/employeeAssignments';
import { reportsApi, type AttendanceRequestReportType, type AttendanceRequestReportRow } from '../api/reports';
import { orgApi, type DepartmentRow, type LocationRow } from '../api/org';
import { directoryApi, type DirectoryEntry } from '../api/directory';
import { kudosApi } from '../api/kudos';
import { projectAllocationsApi, projectsApi } from '../api/projectAllocations';
import TeamCapacityTab from './my-team/TeamCapacityTab';
import { StatusBadge, inactiveDimStyle } from '../components/EmployeeStatus';
import DashTile from '../components/DashTile';
import { roundDays, hasYearlyQuota, yearlyQuota, viewableBalanceYears, leaveYearLabel } from '../utils/leaveDays';
import { useLeaveYear } from '../hooks/useLeaveYear';
import './myTeamTabs.css';
import { EmployeeAvatar } from '../components/EmployeeAvatar';
import { TypeBadge, groupRequestsByType, TYPE_LABELS } from '../components/TypeBadge';
import './myTeamAttention.css';
import './myTeamReports.css';
import './myTeamPanels.css';
import PageTitleBlock from '../components/PageTitleBlock';
import { businessTodayIsoDate } from '../utils/businessDate';
import { splitAttention, tabCoversOrganisation, type MyTeamTab } from '../lib/myTeam';
import { approveLeaveItem, rejectLeaveItem } from '../lib/leaveDecision';
import { countPenalties, PENALTY_STATUS_LABEL, PENALTY_STATUS_OPTIONS } from '../lib/penaltyStatus';
import { teamGrowthApi, type TeamGrowthSummary } from '../api/teamGrowth';
import { DetailModalShell } from '../components/TeamGrowthModal';
import { ChipGroup, TabBar } from '../components/TabBar';
import type { CertificateEntry, LearningEntry } from '../api/profile';
import WfhRosterTab from './wfh/WfhRosterTab';
import {
  MyTeamHero, TeamStatusCard, AttendanceSummaryCard, QuickActionsCard, TeamCalendarPanel,
  MemberGridSection, MemberGrid, MemberCard, Pill, prettyEmploymentType,
  buildDayContext, summarizeMonth, buildQuickActions,
  type MemberRow, type TeamMetrics, type AvatarRenderer,
} from './my-team/MyTeamRedesign';
import { openPicker } from '../utils/openPicker';

/* ── Date helpers (local to this page, matching the codebase's per-page convention) ── */
function todayIsoDate(): string {
  return new Date().toISOString().slice(0, 10);
}
/** Calls `load` whenever the tab becomes visible again; returns the effect cleanup. */
function refetchOnFocus(load: () => void): () => void {
  const onVisible = () => { if (document.visibilityState === 'visible') load(); };
  document.addEventListener('visibilitychange', onVisible);
  return () => document.removeEventListener('visibilitychange', onVisible);
}
function daysInMonth(year: number, month: number) {
  return new Date(year, month + 1, 0).getDate();
}
function toISODate(year: number, month: number, day: number) {
  return `${year}-${String(month + 1).padStart(2, '0')}-${String(day).padStart(2, '0')}`;
}
function mondayOf(d: Date): Date {
  const day = d.getDay();
  const diff = day === 0 ? -6 : 1 - day;
  const monday = new Date(d);
  monday.setDate(d.getDate() + diff);
  monday.setHours(0, 0, 0, 0);
  return monday;
}
function addDays(d: Date, n: number): Date {
  const copy = new Date(d);
  copy.setDate(copy.getDate() + n);
  return copy;
}
function toISO(d: Date): string {
  return toISODate(d.getFullYear(), d.getMonth(), d.getDate());
}
// Backend LocalDateTime strings are naive wall-clock digits already in the record's own
// resolved zone (browser-reported at Check-In/Web Clock-In, see AttendanceService.resolveZone)
// - there is nothing left to convert. Parsing with 'Z' and formatting with timeZone: 'UTC' reads
// those digits back out verbatim, regardless of the *viewer's* own browser timezone. Previously
// this appended '+05:30' (assumed IST) and let toLocaleTimeString re-project into the viewer's
// local zone, mislabeling and re-shifting any non-IST employee's recorded time.
function fmtTime(iso?: string | null) {
  if (!iso) return '-';
  const d = new Date(iso + 'Z');
  if (isNaN(d.getTime())) return '-';
  return d.toLocaleTimeString('en-US', { hour: 'numeric', minute: '2-digit', hour12: true, timeZone: 'UTC' });
}
// Shift start/end are plain LocalTime strings (e.g. "20:30:00") with no date/zone component at
// all - they represent the employee's own configured LOCAL shift time, not an instant to
// convert. Formatted directly, deliberately without any Date()/timezone math, so a viewer in a
// different zone (e.g. India HR looking at a US employee's shift) sees the employee's actual
// configured hours rather than having them silently reprojected into the viewer's own zone.
function fmtShiftRange(start: string, end: string): string {
  const fmt = (t: string) => {
    const [h, m] = t.split(':').map(Number);
    const hour12 = h % 12 === 0 ? 12 : h % 12;
    return `${hour12}:${String(m).padStart(2, '0')} ${h < 12 ? 'AM' : 'PM'}`;
  };
  return `${fmt(start)} to ${fmt(end)}`;
}
function fmtDateShort(iso?: string | null) {
  if (!iso) return '-';
  return new Date(iso + 'T00:00:00').toLocaleDateString('en-IN', { day: 'numeric', month: 'short' });
}
/** "Sep 16, 2026" - full date incl. year, for Effective From displays (a scheduled date can be far enough out that the bare day/month above would be ambiguous). */
function fmtEffectiveDate(iso: string) {
  return new Date(iso + 'T00:00:00').toLocaleDateString('en-US', { month: 'short', day: 'numeric', year: 'numeric' });
}
const WEEK_CHIPS = ['M', 'T', 'W', 'T', 'F'];
// Team calendar rows per page - a full month's daily indicators makes each row wide, so a large
// team (30+ direct reports) otherwise turns the calendar into an unbroken multi-screen scroll.
const TEAM_CALENDAR_PAGE_SIZE = 15;

/* ── Shared style constants (matching ApprovalsPage.tsx / LeavePage.tsx exactly) ── */
const overlayStyle: React.CSSProperties = { position: 'fixed', inset: 0, background: 'rgba(0,0,0,.65)', display: 'flex', alignItems: 'center', justifyContent: 'center', zIndex: 500 };
const modalStyle: React.CSSProperties = { background: 'var(--panel)', border: '1px solid var(--line)', borderRadius: 12, width: '94vw', maxWidth: 480, maxHeight: '90vh', overflowY: 'auto', boxShadow: '0 24px 64px rgba(0,0,0,.55)' };
const labelStyle: React.CSSProperties = { display: 'block', fontSize: 11, fontWeight: 600, color: 'var(--txt-mut)', marginBottom: 5, textTransform: 'uppercase', letterSpacing: '.06em' };
const inputStyle: React.CSSProperties = { width: '100%', background: 'var(--shell)', border: '1px solid var(--line2)', borderRadius: 6, padding: '9px 11px', color: 'var(--txt)', fontSize: 13, boxSizing: 'border-box', outline: 'none' };
const panelStyle: React.CSSProperties = { background: 'var(--panel)', border: '1px solid var(--line)', borderRadius: 18, overflow: 'hidden', boxShadow: '0 4px 14px rgba(16, 24, 40, .05)' };
const panelHeadStyle: React.CSSProperties = { padding: '15px 20px', borderBottom: '1px solid var(--line)', background: 'linear-gradient(135deg, color-mix(in srgb, var(--brand) 9%, var(--panel)), var(--panel))', display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 10 };
const panelTitleStyle: React.CSSProperties = { fontFamily: '"Space Grotesk", Inter, sans-serif', fontWeight: 700, fontSize: 15, letterSpacing: '-.01em', color: 'var(--txt)' };
const panelCountStyle: React.CSSProperties = { fontSize: 11, fontWeight: 700, color: 'var(--brand)', background: 'color-mix(in srgb, var(--brand) 11%, var(--panel))', border: '1px solid color-mix(in srgb, var(--brand) 24%, var(--line))', padding: '3px 10px', borderRadius: 20 };

/** Summary tiles shown at the top of each My Team tab (same DashTile every other page uses). */
function TabTiles({ items }: { items: { icon: React.ReactNode; label: string; value: string | number; sub?: string; accent: string }[] }) {
  return (
    <div className="nf-dash-row" style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(170px, 1fr))', gap: 12 }}>
      {items.map(t => <DashTile key={t.label} icon={t.icon} label={t.label} value={String(t.value)} sub={t.sub} accent={t.accent} />)}
    </div>
  );
}

function Avatar({ userId, name, size = 34 }: { userId?: string | null; name: string; size?: number }) {
  return (
    <EmployeeAvatar
      userId={userId}
      name={name}
      size={size}
      fontSize={size * 0.33}
      background="rgba(177,17,22,.18)"
      color="#e4373d"
      style={{ fontFamily: 'Inter, sans-serif' }}
    />
  );
}

type RosterStatus = 'IN' | 'OUT' | 'NOT_IN_YET' | 'LEAVE';
const STATUS_LABEL: Record<RosterStatus, string> = { IN: 'In', OUT: 'Out', NOT_IN_YET: 'Not in yet', LEAVE: 'Leave' };
interface RosterRow {
  dr: DirectReport;
  record: AttendanceRecord | undefined;
  status: RosterStatus;
  isLate: boolean;
  requests: ApprovalItem[];
  leaveTypeName: string | undefined;
}

/** "Cancel 3 Dec to 4 Dec (2 days) · Casual Leave" - the days given up, which can be part of the leave. */
function cancellationDetail(item: ApprovalItem): string {
  const from = item.leaveCancelFrom ?? item.leaveStartDate;
  const to = item.leaveCancelTo ?? item.leaveEndDate;
  const days = item.leaveCancelDays ?? item.leaveTotalDays;
  return `Cancel ${fmtDateShort(from)}${to && to !== from ? ` to ${fmtDateShort(to)}` : ''} (${days} day${days !== 1 ? 's' : ''}) · ${item.leaveTypeName}${item.leaveCancelReason ? ` · ${item.leaveCancelReason}` : ''}`;
}

/* ── Needs your attention: one queue item, with an inline reject-reason prompt ── */
function AttentionQueueItem({ item, token, onDone }: { item: ApprovalItem; token: string; onDone: (id: string) => void }) {
  const { showToast } = useToast();
  const [rejecting, setRejecting] = useState(false);
  const [reason, setReason] = useState('');
  const [busy, setBusy] = useState(false);
  const type = item.requestType;

  const cancellation = type === 'LEAVE' && !!item.leaveCancellation;

  // Same per-type dispatch as ApprovalsPage.tsx's approveItem/rejectItem (expense claims route
  // through manager- vs final-stage endpoints depending on item.approvalStage).
  function approveCall() {
    if (type === 'LEAVE') return approveLeaveItem(item, token);
    if (type === 'REGULARIZATION') return regularizationApi.approve(item.id, token);
    if (type === 'EXPENSE') {
      return item.approvalStage === 'MANAGER' ? expensesApi.managerApprove(item.id, token) : expensesApi.finalApprove(item.id, token);
    }
    return assetsApi.approveRequest(Number(item.id), token);
  }
  function rejectCall(trimmedReason: string) {
    if (type === 'LEAVE') return rejectLeaveItem(item, trimmedReason, token);
    if (type === 'REGULARIZATION') return regularizationApi.reject(item.id, trimmedReason, token);
    if (type === 'EXPENSE') {
      return item.approvalStage === 'MANAGER' ? expensesApi.managerReject(item.id, trimmedReason, token) : expensesApi.finalReject(item.id, trimmedReason, token);
    }
    return assetsApi.rejectRequest(Number(item.id), trimmedReason, token);
  }

  async function approve() {
    setBusy(true);
    try {
      await approveCall();
      showToast('success', `${cancellation ? 'Cancellation approved' : 'Approved'}: ${item.employeeName}`);
      onDone(item.id);
    } catch (e) {
      showToast('error', e instanceof Error ? e.message : 'Approve failed');
      setBusy(false);
    }
  }

  async function reject() {
    if (!reason.trim()) return;
    setBusy(true);
    try {
      await rejectCall(reason.trim());
      showToast('success', `${cancellation ? 'Cancellation rejected' : 'Rejected'}: ${item.employeeName}`);
      onDone(item.id);
    } catch (e) {
      showToast('error', e instanceof Error ? e.message : 'Reject failed');
      setBusy(false);
    }
  }

  const detail = cancellation
    ? cancellationDetail(item)
    : type === 'LEAVE'
    ? `${item.leaveTypeName} · ${fmtDateShort(item.leaveStartDate)}${item.leaveStartDate !== item.leaveEndDate ? ` to ${fmtDateShort(item.leaveEndDate)}` : ''} (${item.leaveTotalDays} day${item.leaveTotalDays !== 1 ? 's' : ''})`
    : type === 'EXPENSE'
    ? `${item.expenseCategoryName} · ₹${item.expenseAmount?.toFixed(2)}${item.approvalStage === 'FINAL' ? ' · awaiting final approval' : ''}`
    : type === 'ASSET_REQUEST'
    ? `${item.requestedCategoryName} · ${item.assetRequestReason ?? ''}`
    : `${fmtDateShort(item.attendanceDate)} · missing ${item.requestedCheckIn && item.requestedCheckOut ? 'check-in & check-out' : item.requestedCheckIn ? 'check-in' : 'check-out'}`;

  return (
    <div className="nf-att-item">
      <div className="nf-att-who">
        <Avatar userId={item.employeeUserId} name={item.employeeName} size={32} />
        <div className="nf-att-txt">
          <div className="nf-att-name">{item.employeeName}</div>
          <div className="nf-att-detail">{detail}</div>
        </div>
        <TypeBadge type={type} cancellation={cancellation} />
      </div>
      {rejecting ? (
        <div className="nf-att-reject">
          <textarea
            autoFocus
            value={reason}
            onChange={e => setReason(e.target.value)}
            placeholder="Reason for rejecting…"
            style={{ ...inputStyle, minHeight: 56, resize: 'vertical', fontFamily: 'inherit' }}
          />
          <div className="nf-att-actions">
            <button onClick={() => { setRejecting(false); setReason(''); }} className="nf-att-btn">Cancel</button>
            <button onClick={reject} disabled={!reason.trim() || busy} className="nf-att-btn is-danger">
              {busy ? 'Rejecting…' : 'Confirm reject'}
            </button>
          </div>
        </div>
      ) : (
        <div className="nf-att-actions">
          <button onClick={approve} disabled={busy} className="nf-att-btn is-ok">
            <Check size={13} /> Approve
          </button>
          <button onClick={() => setRejecting(true)} disabled={busy} className="nf-att-btn">
            <X size={13} /> Reject
          </button>
        </div>
      )}
    </div>
  );
}

/* ── Needs your attention: the pending queue. The list scrolls inside the card (so the page itself
 *  stays short), and the type chips only narrow what is shown - they never change what is pending. ── */
export function AttentionPanel({ items, token, onDone, others = 0 }: {
  items: ApprovalItem[]; token: string; onDone: (id: string) => void;
  /** Requests waiting on the viewer from people outside this team; decided in the Approval Center. */
  others?: number;
}) {
  const [filter, setFilter] = useState<RequestType | 'ALL'>('ALL');
  const order: RequestType[] = ['LEAVE', 'REGULARIZATION', 'EXPENSE', 'ASSET_REQUEST'];
  const counts = order.map(t => ({ type: t, count: items.filter(i => i.requestType === t).length })).filter(c => c.count > 0);
  const active = filter !== 'ALL' && counts.some(c => c.type === filter) ? filter : 'ALL';
  const visible = active === 'ALL' ? items : items.filter(i => i.requestType === active);

  return (
    <div className="nf-att">
      <div className="nf-att-head">
        <span className="nf-att-ico"><AlertTriangle size={15} /></span>
        <div className="nf-att-title">
          <span>Needs your attention</span>
          <small>{items.length === 0 ? 'All caught up' : 'Approve or reject without leaving this page'}</small>
        </div>
        <span className="nf-att-count">{items.length} pending</span>
      </div>
      {counts.length > 1 && (
        <div className="nf-att-chips" role="tablist" aria-label="Filter pending requests">
          <button role="tab" aria-selected={active === 'ALL'} className={active === 'ALL' ? 'is-on' : ''} onClick={() => setFilter('ALL')}>All <b>{items.length}</b></button>
          {counts.map(c => (
            <button key={c.type} role="tab" aria-selected={active === c.type} className={active === c.type ? 'is-on' : ''} onClick={() => setFilter(c.type)}>
              {TYPE_LABELS[c.type] ?? c.type} <b>{c.count}</b>
            </button>
          ))}
        </div>
      )}
      {items.length === 0 ? (
        <div className="nf-att-empty"><CheckCircle2 size={20} />Nothing pending right now.</div>
      ) : (
        <div className="nf-att-list">
          {visible.map(item => (
            <AttentionQueueItem key={`${item.requestType}:${item.id}`} item={item} token={token} onDone={onDone} />
          ))}
        </div>
      )}
      {others > 0 && (
        <div style={{ padding: '10px 16px', borderTop: '1px solid var(--line)', fontSize: 12, color: 'var(--txt-mut)' }}>
          {others} more from outside your team {others === 1 ? 'is' : 'are'} in the <Link to="/approvals" style={{ color: 'var(--brand)' }}>Approval Center</Link>.
        </div>
      )}
    </div>
  );
}

/* ── Roster card "View" detail modal ── */
export function EmployeeDetailModal({ row, onClose }: { row: RosterRow; onClose: () => void }) {
  const { dr, record, status, requests } = row;
  const regRequest = requests.find(r => r.requestType === 'REGULARIZATION');
  const missingFlag = regRequest
    ? (regRequest.requestedCheckIn && regRequest.requestedCheckOut ? 'Missing check-in & check-out'
      : regRequest.requestedCheckIn ? 'Missing check-in swipe' : 'Missing check-out swipe') + ` on ${fmtDateShort(regRequest.attendanceDate)}`
    : null;

  return createPortal(
    <div className="nf-rm-overlay" onClick={onClose}>
      <div className="nf-rm-dlg" style={{ maxWidth: 480 }} onClick={e => e.stopPropagation()}>
        <div className="nf-rm-head">
          <Avatar userId={dr.userId} name={dr.fullName} size={40} />
          <div className="nf-rm-titles">
            <div className="nf-rm-title">{dr.fullName}</div>
            <div className="nf-rm-sub">{dr.designationName ?? '-'}</div>
            <div className="nf-pm-code">{dr.employeeCode}</div>
          </div>
          <button type="button" className="nf-rm-x" aria-label="Close" onClick={onClose}><X size={16} /></button>
        </div>
        <div className="nf-pm-body">
          <div>
            <div className="nf-pm-sec">Today's attendance</div>
            <Row label="Status" value={STATUS_LABEL[status]} />
            {/* sessionStartedAt reflects the latest check-in of the day (checkInAt is fixed to
                the day's very first one and never updated on a same-day checkout+checkin resume
               , see AttendanceService.checkIn), same fallback AttendanceHeroBanner/
                AttendancePage already use, so a direct report's most recent check-in shows here
                too instead of a frozen original time. */}
            <Row label="Actual check-in" value={fmtTime(record?.sessionStartedAt ?? record?.checkInAt)} />
            <Row label="Actual check-out" value={fmtTime(record?.checkOutAt)} />
            {/* record.timezone is the employee's OWN effective timezone (locked in at their
                check-in, see Attendance.timezone), not the viewer's. Labeled explicitly so it's
                never ambiguous which zone the times above are in when viewing another employee. */}
            {record?.timezone && <Row label="Employee's timezone" value={record.timezone} />}
            {!!record?.lateByMinutes && <Row label="Late by" value={`${record.lateByMinutes} minutes`} />}
            {missingFlag && (
              <div className="nf-pm-flag">
                <AlertTriangle size={14} /> {missingFlag}
              </div>
            )}
          </div>
          <div>
            <div className="nf-pm-sec">Open requests</div>
            {requests.length === 0 ? (
              <div className="nf-pm-none"><CheckCircle2 size={16} />No open requests.</div>
            ) : (
              <div style={{ display: 'flex', flexDirection: 'column', gap: 8 }}>
                {requests.map(r => (
                  <div key={`${r.requestType}:${r.id}`} className="nf-pm-req">
                    <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 8 }}>
                      <span style={{ fontSize: 12.5, fontWeight: 600, color: 'var(--txt)' }}>{r.leaveCancellation ? 'Leave Cancellation' : TYPE_LABELS[r.requestType]}</span>
                      <TypeBadge type={r.requestType} cancellation={!!r.leaveCancellation} />
                    </div>
                    <div style={{ fontSize: 12, color: 'var(--txt-mut)' }}>
                      {r.leaveCancellation
                        ? cancellationDetail(r)
                        : r.requestType === 'LEAVE'
                        ? `${r.leaveTypeName} · ${fmtDateShort(r.leaveStartDate)}${r.leaveStartDate !== r.leaveEndDate ? ` to ${fmtDateShort(r.leaveEndDate)}` : ''}`
                        : r.requestType === 'EXPENSE'
                        ? `${r.expenseCategoryName} · ₹${r.expenseAmount?.toFixed(2)}`
                        : r.requestType === 'ASSET_REQUEST'
                        ? `${r.requestedCategoryName} · ${r.assetRequestReason ?? ''}`
                        : `${fmtDateShort(r.attendanceDate)} · ${r.regularizationReason ?? ''}`}
                    </div>
                  </div>
                ))}
              </div>
            )}
          </div>
        </div>
      </div>
    </div>,
    document.body,
  );
}

/**
 * Employment details for one employee - what clicking an avatar in either "Not in yet today"
 * card opens instead of EmployeeDetailModal's attendance/requests view. No personal fields (DOB,
 * personal email, address, emergency contact) - employment info only, same field set as the
 * Directory tab's own detail panel (DirectoryPage.tsx), and available for any employee since
 * DirectoryEntry itself already comes from the org-wide, unrestricted "/employees/directory" and
 * "/employees/my-peers" endpoints - no manager-only gating needed.
 */
export function EmployeeDetailsModal({ entry, onClose }: { entry: DirectoryEntry; onClose: () => void }) {
  return createPortal(
    <div className="nf-rm-overlay" onClick={onClose}>
      <div className="nf-rm-dlg" style={{ maxWidth: 480 }} onClick={e => e.stopPropagation()}>
        <div className="nf-rm-head">
          <Avatar userId={entry.userId} name={entry.fullName} size={40} />
          <div className="nf-rm-titles">
            <div className="nf-rm-title">{entry.fullName}</div>
            <div className="nf-rm-sub">{entry.designationName ?? '-'}</div>
            <div className="nf-pm-code">{entry.employeeCode}</div>
          </div>
          <button type="button" className="nf-rm-x" aria-label="Close" onClick={onClose}><X size={16} /></button>
        </div>
        <div className="nf-pm-body">
          <div className="nf-pm-sec">Employment details</div>
          <Row label="Employee code" value={entry.employeeCode || '-'} />
          <Row label="Work email" value={entry.email || '-'} />
          <Row label="Department" value={entry.departmentName || '-'} />
          <Row label="Designation" value={entry.designationName || '-'} />
          <Row label="Location" value={entry.locationName || '-'} />
          <Row label="Work mode" value={entry.workMode ? entry.workMode.replace('_', ' ') : '-'} />
          <Row label="Employment type" value={entry.employmentType ? entry.employmentType.replace('_', ' ') : '-'} />
          <Row label="Manager" value={entry.managerName || '-'} />
        </div>
      </div>
    </div>,
    document.body,
  );
}

function Row({ label, value }: { label: string; value: string }) {
  return (
    <div className="nf-pm-kv">
      <span>{label}</span>
      <b>{value}</b>
    </div>
  );
}

/**
 * Full "Not in yet today" roster - the card itself only previews a handful of avatars, this is
 * what "View employees" opens so a 100+-person team stays scrollable instead of growing the
 * card (or this modal) without bound. Reuses the same overlay/modal chrome and Avatar as
 * EmployeeDetailModal rather than introducing a second list/modal system.
 */
export function NotInYetListModal({ people, onSelect, onClose }: {
  people: { userId: string; fullName: string }[];
  onSelect: (userId: string) => void;
  onClose: () => void;
}) {
  return createPortal(
    <div className="nf-rm-overlay" onClick={onClose}>
      <div className="nf-rm-dlg" style={{ maxWidth: 420 }} onClick={e => e.stopPropagation()}>
        <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', padding: 18, borderBottom: '1px solid var(--line)' }}>
          <span style={panelTitleStyle}>Employees not in yet today</span>
          <button type="button" className="nf-rm-x" aria-label="Close" onClick={onClose}><X size={16} /></button>
        </div>
        <div className="nf-pm-list">
          {people.map(p => (
            <button
              key={p.userId}
              title={p.fullName}
              onClick={() => onSelect(p.userId)}
              className="nf-pm-person"
            >
              <Avatar userId={p.userId} name={p.fullName} size={30} />
              <span>{p.fullName}</span>
            </button>
          ))}
        </div>
      </div>
    </div>,
    document.body,
  );
}

/* ── Tooltip (hover/focus-only, portal-rendered) - same minimal pattern as AttendancePage's
 * local Tooltip (no shared tooltip component exists yet in this project, and no UI library is
 * installed); duplicated here rather than extracted/shared to keep this change scoped to this
 * page. Rendered through a portal so it always sits above the KPI card's own stacking context. */
function Tooltip({ content, children }: { content: React.ReactNode; children: React.ReactNode }) {
  const [coords, setCoords] = useState<{ top: number; left: number; placement: 'top' | 'bottom' } | null>(null);
  const anchorRef = useRef<HTMLSpanElement>(null);
  const TOOLTIP_MAX_WIDTH = 240;
  const GAP = 8;

  function show() {
    const el = anchorRef.current;
    if (!el) return;
    const rect = el.getBoundingClientRect();
    const placement: 'top' | 'bottom' = rect.top >= 60 + GAP ? 'top' : 'bottom';
    const maxLeft = Math.max(GAP, window.innerWidth - GAP - TOOLTIP_MAX_WIDTH);
    const left = Math.min(Math.max(rect.left, GAP), maxLeft);
    setCoords({ top: placement === 'top' ? rect.top - GAP : rect.bottom + GAP, left, placement });
  }
  function hide() {
    setCoords(null);
  }

  return (
    <>
      <span ref={anchorRef} onMouseEnter={show} onMouseLeave={hide} onFocus={show} onBlur={hide} style={{ display: 'block', minWidth: 0 }}>
        {children}
      </span>
      {coords && createPortal(
        <div
          role="tooltip"
          style={{
            position: 'fixed',
            top: coords.top,
            left: coords.left,
            transform: coords.placement === 'top' ? 'translateY(-100%)' : undefined,
            maxWidth: TOOLTIP_MAX_WIDTH,
            width: 'max-content',
            background: 'var(--raised2)',
            color: 'var(--txt)',
            border: '1px solid var(--line2)',
            borderRadius: 7,
            padding: '7px 10px',
            fontSize: 11.5,
            fontWeight: 600,
            lineHeight: 1.4,
            boxShadow: '0 8px 24px rgba(0,0,0,.35)',
            zIndex: 1000,
            pointerEvents: 'none',
          }}
        >
          {content}
        </div>,
        document.body,
      )}
    </>
  );
}

/**
 * Generic "employees behind this KPI" modal - every employee-related KPI card opens this
 * instead of ever printing a name directly on the card (ONEHR-334). Reuses the same overlay/
 * modal chrome and Avatar as the other My Team modals (NotInYetListModal, EmployeeDetailModal)
 * rather than introducing a new modal system. Long names ellipsis instead of wrapping/pushing
 * the row height around, and the list scrolls independently past a handful of people so the
 * modal itself never grows unbounded.
 */
/** One row's worth of `KpiEmployeesModal` data. `active` defaults to true (attendance-derived
 * KPIs have no inactive-employee concept today); `badge` is an optional trailing element - e.g.
 * "Needs your attention" uses it for the LEAVE/REGULARIZATION TypeBadge, since that KPI's count
 * is pending *requests* (an employee with two open requests appears twice, by design - see the
 * KpiCard call sites) rather than unique employees. */
interface KpiPerson {
  userId: string;
  fullName: string;
  active?: boolean;
  badge?: React.ReactNode;
}

function KpiEmployeesModal({ title, description, people, onClose }: {
  title: string;
  description: string;
  people: KpiPerson[];
  onClose: () => void;
}) {
  return (
    <div style={overlayStyle} onClick={onClose}>
      <div style={{ ...modalStyle, maxWidth: 420 }} onClick={e => e.stopPropagation()}>
        <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', padding: 18, borderBottom: '1px solid var(--line)' }}>
          <span style={panelTitleStyle}>{title}</span>
          <button onClick={onClose} style={{ background: 'none', border: 'none', cursor: 'pointer', color: 'var(--txt-mut)', padding: 5, borderRadius: 6 }}><X size={16} /></button>
        </div>
        <div style={{ padding: '12px 18px', fontSize: 12, color: 'var(--txt-mut)', borderBottom: '1px solid var(--line)' }}>{description}</div>
        {people.length === 0 ? (
          <div style={{ padding: '16px 18px', fontSize: 12.5, color: 'var(--txt-dim)' }}>No employees to show.</div>
        ) : (
          <div style={{ maxHeight: '60vh', overflowY: 'auto' }}>
            {people.map((p, i) => (
              <div key={`${p.userId}-${i}`} style={{ ...inactiveDimStyle(p.active ?? true), display: 'flex', alignItems: 'center', gap: 10, padding: '11px 18px', borderBottom: '1px solid var(--line)' }}>
                <Avatar userId={p.userId} name={p.fullName} size={30} />
                <span style={{ fontSize: 12.5, fontWeight: 600, color: 'var(--txt)', flex: 1, overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>{p.fullName}</span>
                {p.active === false && <StatusBadge active={false} />}
                {p.badge}
              </div>
            ))}
          </div>
        )}
      </div>
    </div>
  );
}

/* ── KPI card - `onClick` (only passed when the count is > 0) makes the whole card a button
 * that opens KpiEmployeesModal, with a "Click to view employees" tooltip as the hover/focus
 * affordance; cards with no employee-level drilldown (e.g. Team size, Needs your attention)
 * stay static, exactly as before. ── */
export function KpiCard({ icon, iconColor, label, value, note, onClick }: { icon: React.ReactNode; iconColor: string; label: string; value: React.ReactNode; note: string; onClick?: () => void }) {
  // Shared dashboard tile (accent bar, tinted fade, icon box) so these match every other page's tiles.
  const accent = iconColor === 'var(--txt-mut)' ? 'var(--brand)' : iconColor;
  const card = (
    <DashTile
      icon={icon}
      label={label}
      value={String(value)}
      sub={note}
      accent={accent}
      onClick={onClick}
    />
  );
  return onClick ? <Tooltip content="Click to view employees">{card}</Tooltip> : card;
}

/* ── Today panels (leave / not in yet), shared by the Direct Reports and Project Team views ── */
function TodayPanel({ icon, tone, title, count, children }: { icon: React.ReactNode; tone: 'leave' | 'wait'; title: string; count: string; children: React.ReactNode }) {
  return (
    <div className="nf-mp">
      <div className="nf-mp-head">
        <span className={`nf-mp-ico is-${tone}`}>{icon}</span>
        <span className="nf-mp-title">{title}</span>
        <span className="nf-mp-count">{count}</span>
      </div>
      {children}
    </div>
  );
}

const peopleCount = (n: number) => `${n} ${n === 1 ? 'person' : 'people'}`;

export function LeaveTodayPanel({ rows, emptyText }: { rows: { key: string; userId: string; name: string; leaveType: string; active: boolean }[]; emptyText: string }) {
  return (
    <TodayPanel icon={<CalendarClock size={15} />} tone="leave" title="Who's on leave today" count={peopleCount(rows.length)}>
      {rows.length === 0 ? (
        <div className="nf-mp-empty"><CheckCircle2 size={20} />{emptyText}</div>
      ) : (
        <div className="nf-mp-list">
          {rows.map(r => (
            <div key={r.key} className="nf-mp-row" style={inactiveDimStyle(r.active)}>
              <Avatar userId={r.userId} name={r.name} size={32} />
              <span className="nf-mp-name">{r.name}</span>
              {!r.active && <StatusBadge active={false} />}
              <span className="nf-mp-tag">{r.leaveType}</span>
            </div>
          ))}
        </div>
      )}
    </TodayPanel>
  );
}

/** Not in yet. variant "list" = scrolling rows (Direct Reports), "chips" = compact name chips (Project Team). */
export function NotInYetPanel({ loading, people, emptyText, variant, limit = 6, onPick, onViewAll }: {
  loading: boolean; people: { userId: string; name: string }[]; emptyText: string; variant: 'list' | 'chips'; limit?: number;
  onPick: (userId: string) => void; onViewAll: () => void;
}) {
  const shown = variant === 'chips' ? people.slice(0, limit) : people;
  return (
    <TodayPanel icon={<Clock size={15} />} tone="wait" title="Not in yet today" count={peopleCount(people.length)}>
      {loading ? (
        <div className="nf-mp-empty">Loading…</div>
      ) : people.length === 0 ? (
        <div className="nf-mp-empty"><CheckCircle2 size={20} />{emptyText}</div>
      ) : (
        <>
          {variant === 'list' ? (
            <div className="nf-mp-list">
              {shown.map(r => (
                <div key={r.userId} className="nf-mp-row is-click" title={r.name} onClick={() => onPick(r.userId)}>
                  <Avatar userId={r.userId} name={r.name} size={32} />
                  <span className="nf-mp-name">{r.name}</span>
                  <span className="nf-mp-wait">Not in yet</span>
                </div>
              ))}
            </div>
          ) : (
            <div className="nf-mp-chips">
              {shown.map(r => (
                <button type="button" key={r.userId} className="nf-mp-chip" title={r.name} onClick={() => onPick(r.userId)}>
                  <Avatar userId={r.userId} name={r.name} size={22} />{r.name}
                </button>
              ))}
              {people.length > limit && (
                <button type="button" className="nf-mp-chip is-more" title="View all employees not in yet" onClick={onViewAll}>+{people.length - limit} more</button>
              )}
            </div>
          )}
          <div className="nf-mp-foot">
            <button type="button" onClick={onViewAll}>View employees <ArrowUpRight size={13} /></button>
          </div>
        </>
      )}
    </TodayPanel>
  );
}

/* ── Calendar day-cell classification ── */
type DayCategory = 'holiday' | 'weekly-off' | 'leave' | 'wfh' | 'plain' | 'missing' | 'not-joined';
const DAY_COLORS: Record<Exclude<DayCategory, 'plain' | 'not-joined'>, string> = {
  holiday: '#2FA36B',
  'weekly-off': '#D4922E',
  leave: '#818CF8',
  wfh: 'var(--info)',
  missing: 'var(--risk)',
};

/* ── WFH / On duty: driven by APPROVED WFH requests only ──
 * Never by the employee's profile work mode (a HYBRID/REMOTE employee who didn't raise a WFH
 * request is not WFH that day) nor by a Web Clock-In (that has its own "Remote clock-ins" card).
 * There is no separate On Duty request type in the schema, so WFH is the only source. */
function wfhPeopleFrom(requests: AttendanceRequestRecord[]): { userId: string; fullName: string }[] {
  const seen = new Set<string>();
  const list: { userId: string; fullName: string }[] = [];
  requests.forEach(r => {
    if (r.status === 'APPROVED' && r.requestType === 'WFH' && !seen.has(r.employeeUserId)) {
      seen.add(r.employeeUserId);
      list.push({ userId: r.employeeUserId, fullName: r.employeeName });
    }
  });
  return list;
}

function formatDays(n: number): string {
  const v = Number(n);
  return Number.isInteger(v) ? String(v) : v.toFixed(1);
}

/** What is left of a balance: credited days left, or for a year that hasn't started, the expected days left (YE-04). */
function daysLeft(b: LeaveBalance): number {
  return b.expected ? Number(b.availableToApplyDays ?? 0) : Number(b.remainingDays ?? 0);
}

/** Roster card's leave balance (current year, or `year` = next year's expected view), one entry per paid type (`null` = loading). */
export function LeaveBalanceLine({ balances, year }: { balances: LeaveBalance[] | null; year?: number }) {
  // One compact line (total days left); the per-type breakdown opens on click so the card stays short.
  const muted: React.CSSProperties = { fontSize: 11.5, color: 'var(--txt-dim)' };
  const label = year != null ? `${leaveYearLabel(year)} leave balance` : 'Leave balance';
  if (balances === null) return <div style={muted}>{label}: Loading…</div>;
  if (balances.filter(hasYearlyQuota).length === 0) return <div style={muted}>{label}: none on file</div>;
  // Same rule as the Dashboard tile and the Leave page: types with no quota are left out and a
  // negative remaining balance counts as 0, so the numbers never disagree across pages.
  const quota = balances.filter(hasYearlyQuota);
  const left = roundDays(quota.reduce((a, b) => a + Math.max(0, daysLeft(b)), 0));
  const expected = quota.some(b => b.expected);
  return (
    <details className="nf-mt-lb">
      <summary>
        <span className="nf-mt-lb-k">{label}</span>
        <span className="nf-mt-lb-v"><strong>{formatDays(left)}</strong> days {expected ? 'expected' : 'left'}</span>
        <ChevronDown size={13} className="nf-mt-lb-chev" />
      </summary>
      <div className="nf-mt-lb-list">
        {quota.map(b => (
          <div key={b.leaveTypeCode}>
            <span>{b.leaveTypeName}</span>
            <span><strong>{formatDays(daysLeft(b))}</strong> / {formatDays(yearlyQuota(b))}</span>
          </div>
        ))}
      </div>
    </details>
  );
}

/** `${employeeUserId}:${requestDate}` keys for approved WFH requests - calendar day-cell lookup. */
function wfhDayKeysFrom(requests: AttendanceRequestRecord[]): Set<string> {
  return new Set(requests
    .filter(r => r.status === 'APPROVED' && r.requestType === 'WFH')
    .map(r => `${r.employeeUserId}:${r.requestDate}`));
}

/* ── Shared: date-range control for the leaderboard/negligence tabs ── */
function DateRangeControl({ from, to, onFrom, onTo }: { from: string; to: string; onFrom: (v: string) => void; onTo: (v: string) => void }) {
  return (
    <div style={{ display: 'flex', alignItems: 'center', gap: 8, padding: '12px 18px', borderBottom: '1px solid var(--line)', flexWrap: 'wrap' }}>
      <span style={{ fontSize: 11.5, fontWeight: 600, color: 'var(--txt-mut)' }}>Date range</span>
      <input type="date" onClick={openPicker} value={from} max={to} onChange={e => onFrom(e.target.value)} style={{ ...inputStyle, width: 'auto', padding: '6px 9px' }} />
      <span style={{ color: 'var(--txt-dim)', fontSize: 12 }}>to</span>
      <input type="date" onClick={openPicker} value={to} min={from} max={todayIsoDate()} onChange={e => onTo(e.target.value)} style={{ ...inputStyle, width: 'auto', padding: '6px 9px' }} />
    </div>
  );
}

function useTeamDateRange(days: number) {
  const [from, setFrom] = useState(() => toISO(addDays(new Date(), -(days - 1))));
  const [to, setTo] = useState(() => todayIsoDate());
  return { from, setFrom, to, setTo };
}

/* ── Leaderboard paging: 10 per page by default, back to page 1 whenever the date range changes
 * (`resetKey`), and clamped so a shorter result never strands the view on an empty page. ── */
function usePagedRows<T>(rows: T[], resetKey: string) {
  const [page, setPage] = useState(1);
  const [pageSize, setPageSize] = useState<number>(PAGE_SIZE_OPTIONS[0]);
  useEffect(() => { setPage(1); }, [resetKey]);
  const current = clampPage(page, rows.length, pageSize);
  return {
    pageRows: paginate(rows, current, pageSize),
    footer: (
      <TablePagination page={current} pageSize={pageSize} total={rows.length} noun="employees"
        onPageChange={setPage} onPageSizeChange={size => { setPageSize(size); setPage(1); }} />
    ),
  };
}

/* ══ ONEHR-106: Team Effort (Avg. Work Hours Leaderboard) ══ */
function EffortRow({ entry }: { entry: TeamEffortEntry }) {
  const fillPct = Math.min(100, entry.avgHoursPerDay * 10);
  return (
    <div style={{ display: 'flex', alignItems: 'center', gap: 10, padding: '11px 18px', borderBottom: '1px solid var(--line)', flexWrap: 'wrap' }}>
      <Avatar userId={entry.employeeUserId} name={entry.fullName} size={30} />
      <div style={{ minWidth: 150 }}>
        <div style={{ fontSize: 12.5, fontWeight: 600, color: 'var(--txt)' }}>{entry.fullName}</div>
        <div style={{ fontSize: 11, color: 'var(--txt-mut)' }}>{entry.designationName ?? '-'}</div>
      </div>
      <div style={{ flex: 1, minWidth: 100 }}>
        <div style={{ height: 8, borderRadius: 999, background: 'var(--raised2)', overflow: 'hidden' }}>
          <div style={{ height: '100%', width: `${fillPct}%`, borderRadius: 999, background: 'linear-gradient(90deg, color-mix(in srgb, var(--brand-bright) 60%, #fff), var(--brand-bright))' }} />
        </div>
      </div>
      <div style={{ fontSize: 11.5, color: 'var(--txt-mut)', whiteSpace: 'nowrap' }}>
        Avg. {entry.avgHoursPerDay.toFixed(1)} hrs/day · {entry.hoursWorked.toFixed(1)}/{entry.expectedHours.toFixed(0)} hrs worked
      </div>
    </div>
  );
}

/* ══ Team Punctuality / On-Time Leaderboard - "on time" == attendance.status PRESENT ══ */
function PunctualityRow({ entry }: { entry: PunctualityLeaderboardEntry }) {
  const fillPct = Math.min(100, entry.percentage);
  return (
    <div className="nf-team-leaderboard-row" style={{ display: 'flex', alignItems: 'center', gap: 10, padding: '11px 18px', borderBottom: '1px solid var(--line)', flexWrap: 'wrap' }}>
      <Avatar userId={entry.employeeUserId} name={entry.fullName} size={30} />
      <div style={{ minWidth: 150 }}>
        <div style={{ fontSize: 12.5, fontWeight: 600, color: 'var(--txt)' }}>{entry.fullName}</div>
        <div style={{ fontSize: 11, color: 'var(--txt-mut)' }}>{entry.designationName ?? '-'}</div>
      </div>
      <div style={{ flex: 1, minWidth: 100 }}>
        <div style={{ height: 8, borderRadius: 999, background: 'var(--raised2)', overflow: 'hidden' }}>
          <div style={{ height: '100%', width: `${fillPct}%`, borderRadius: 999, background: 'linear-gradient(90deg, color-mix(in srgb, var(--ok) 60%, #fff), var(--ok))' }} />
        </div>
      </div>
      <div style={{ fontSize: 11.5, color: 'var(--txt-mut)', whiteSpace: 'nowrap' }}>
        {entry.percentage.toFixed(0)}% on time · {entry.onTimeDays}/{entry.expectedWorkingDays} days
      </div>
    </div>
  );
}

function PunctualitySection({ from, to, token }: { from: string; to: string; token: string }) {
  const { showToast } = useToast();
  const [data, setData] = useState<TeamPunctualityResponse | null>(null);
  const [loading, setLoading] = useState(true);
  const { pageRows, footer } = usePagedRows(data?.leaderboard ?? [], `${from}:${to}`);

  useEffect(() => {
    setLoading(true);
    attendanceApi.teamPunctuality(from, to, token)
      .then(setData)
      .catch(e => showToast('error', e instanceof Error ? e.message : 'Failed to load team punctuality'))
      .finally(() => setLoading(false));
  }, [token, from, to]);

  if (loading || !data) {
    return <div style={{ ...panelStyle, padding: '16px 18px', fontSize: 12.5, color: 'var(--txt-dim)' }}>Loading…</div>;
  }

  if (data.leaderboard.length === 0) {
    return (
      <div style={panelStyle}>
        <div style={panelHeadStyle}><span style={panelTitleStyle}>On-Time Leaderboard</span></div>
        <div style={{ padding: '16px 18px', fontSize: 12.5, color: 'var(--txt-dim)' }}>No employees with working days in this period.</div>
      </div>
    );
  }

  return (
    <div style={{ display: 'flex', flexDirection: 'column', gap: 16 }}>
      <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(160px, 1fr))', gap: 12 }}>
        <KpiCard icon={<CheckCircle2 size={14} />} iconColor="var(--ok)" label="Avg. on time / day"
          value={data.summary.averageEmployeesOnTime.toFixed(1)} note="employees, this range" />
        <KpiCard icon={<AlertTriangle size={14} />} iconColor="var(--risk)" label="Min. on time / day"
          value={data.summary.minimumEmployeesOnTime} note="lowest single day" />
        <KpiCard icon={<Users size={14} />} iconColor="var(--brand-bright)" label="Max. on time / day"
          value={data.summary.maximumEmployeesOnTime} note="highest single day" />
      </div>
      <div style={panelStyle}>
        <div style={panelHeadStyle}>
          <span style={panelTitleStyle}>On-Time Leaderboard</span>
          <span style={panelCountStyle}>{fmtDateShort(from)} to {fmtDateShort(to)}</span>
        </div>
        <div className="nf-team-leaderboard-scroll">
          <div className="nf-team-leaderboard-grid" style={{ display: 'grid', gridTemplateColumns: 'minmax(0,1fr) 320px', gap: 0 }}>
            <div>{pageRows.map(e => <PunctualityRow key={e.employeeUserId} entry={e} />)}</div>
            <div style={{ borderLeft: '1px solid var(--line)' }}>
              <DailyBarChart data={data.daily.map(d => ({ date: d.date, count: d.employeesOnTime }))} color="var(--ok)" />
            </div>
          </div>
        </div>
        {footer}
      </div>
    </div>
  );
}

export function EffortTab({ token }: { token: string }) {
  const { showToast } = useToast();
  const { from, setFrom, to, setTo } = useTeamDateRange(7);
  const [entries, setEntries] = useState<TeamEffortEntry[]>([]);
  const [loading, setLoading] = useState(true);
  const { pageRows, footer } = usePagedRows(entries, `${from}:${to}`);

  useEffect(() => {
    setLoading(true);
    attendanceApi.teamEffort(from, to, token)
      .then(setEntries)
      .catch(e => showToast('error', e instanceof Error ? e.message : 'Failed to load team effort'))
      .finally(() => setLoading(false));
  }, [token, from, to]);

  const avgHrs = entries.length ? entries.reduce((a, e) => a + e.avgHoursPerDay, 0) / entries.length : 0;
  const totalHrs = entries.reduce((a, e) => a + e.hoursWorked, 0);
  const metExpected = entries.filter(e => e.hoursWorked >= e.expectedHours).length;

  return (
    <div className="nf-mt-tab" style={{ display: 'flex', flexDirection: 'column', gap: 16 }}>
      {!loading && entries.length > 0 && (
        <TabTiles items={[
          { icon: <UsersRound size={18} />, label: 'Employees tracked', value: entries.length, sub: 'In this date range', accent: 'var(--brand)' },
          { icon: <Gauge size={18} />, label: 'Avg. hours / day', value: avgHrs.toFixed(1), sub: 'Across the team', accent: 'var(--info)' },
          { icon: <Clock3 size={18} />, label: 'Hours worked', value: totalHrs.toFixed(0), sub: 'Team total', accent: 'var(--ok)' },
          { icon: <CheckCircle2 size={18} />, label: 'Met expected hours', value: metExpected, sub: `of ${entries.length} employees`, accent: 'var(--warn)' },
        ]} />
      )}
      <div style={panelStyle}>
        <div style={panelHeadStyle}>
          <span style={panelTitleStyle}>Avg. Work Hours Leaderboard</span>
          <span style={panelCountStyle}>{fmtDateShort(from)} to {fmtDateShort(to)}</span>
        </div>
        <DateRangeControl from={from} to={to} onFrom={setFrom} onTo={setTo} />
        {loading ? (
          <div style={{ padding: '16px 18px', fontSize: 12.5, color: 'var(--txt-dim)' }}>Loading…</div>
        ) : entries.length === 0 ? (
          <div style={{ padding: '16px 18px', fontSize: 12.5, color: 'var(--txt-dim)' }}>No attendance data for this range.</div>
        ) : (
          <>
            {pageRows.map(e => <EffortRow key={e.employeeUserId} entry={e} />)}
            {footer}
          </>
        )}
      </div>
      <PunctualitySection from={from} to={to} token={token} />
    </div>
  );
}

/* ══ ONEHR-107: Team Negligence Signals ══ */
function LateArrivalRow({ entry }: { entry: TeamLateArrivalEntry }) {
  return (
    <div style={{ display: 'flex', alignItems: 'center', gap: 10, padding: '11px 18px', borderBottom: '1px solid var(--line)' }}>
      <Avatar userId={entry.employeeUserId} name={entry.fullName} size={30} />
      <div style={{ flex: 1, minWidth: 0 }}>
        <div style={{ fontSize: 12.5, fontWeight: 600, color: 'var(--txt)' }}>{entry.fullName}</div>
        <div style={{ fontSize: 11, color: 'var(--txt-mut)' }}>{entry.designationName ?? '-'}</div>
      </div>
      <div style={{ textAlign: 'right' }}>
        <div style={{ fontSize: 12, color: 'var(--txt-mut)' }}>{entry.lateDays} / {entry.activeDays} Late Arrivals</div>
        <div style={{ fontSize: 13, fontWeight: 700, color: 'var(--risk)' }}>{entry.latePct.toFixed(0)}%</div>
      </div>
    </div>
  );
}

function DailyBarChart({ data, color }: { data: { date: string; count: number }[]; color: string }) {
  const max = Math.max(1, ...data.map(d => d.count));
  return (
    <div style={{ display: 'flex', alignItems: 'flex-end', gap: 6, height: 130, padding: '14px 6px 0' }}>
      {data.map(d => (
        <div key={d.date} style={{ flex: 1, display: 'flex', flexDirection: 'column', alignItems: 'center', gap: 4, minWidth: 0 }}>
          <span style={{ fontSize: 9.5, color: 'var(--txt-dim)' }}>{d.count}</span>
          <div style={{
            width: '100%', maxWidth: 26, height: `${(d.count / max) * 90}%`, minHeight: d.count > 0 ? 3 : 0,
            background: color, borderRadius: '3px 3px 0 0',
          }} />
          <span style={{ fontSize: 9, color: 'var(--txt-dim)', whiteSpace: 'nowrap' }}>{fmtDateShort(d.date)}</span>
        </div>
      ))}
    </div>
  );
}

function LeastHoursRow({ entry }: { entry: TeamLeastHoursEntry }) {
  return (
    <div style={{ display: 'flex', alignItems: 'center', gap: 10, padding: '11px 18px', borderBottom: '1px solid var(--line)' }}>
      <Avatar userId={entry.employeeUserId} name={entry.fullName} size={30} />
      <div style={{ flex: 1, minWidth: 0 }}>
        <div style={{ fontSize: 12.5, fontWeight: 600, color: 'var(--txt)' }}>{entry.fullName}</div>
        <div style={{ fontSize: 11, color: 'var(--txt-mut)' }}>{entry.designationName ?? '-'}</div>
      </div>
      <div style={{ textAlign: 'right' }}>
        <div style={{ fontSize: 12, fontWeight: 600, color: 'var(--txt)' }}>Avg. {entry.avgHoursPerDay.toFixed(1)} hrs/day</div>
        <div style={{ fontSize: 11, color: 'var(--txt-mut)' }}>{entry.hoursWorked.toFixed(1)} hrs worked</div>
      </div>
    </div>
  );
}

const BUCKET_COLORS = ['#E4373D', '#E0A93B', '#4C8DD6', '#2FB67C', '#818CF8', '#8B5CF6'];

function HoursDonut({ buckets }: { buckets: { label: string; count: number; pct: number }[] }) {
  let acc = 0;
  const total = buckets.reduce((s, b) => s + b.count, 0);
  const stops = buckets.map((b, i) => {
    const start = acc;
    acc += b.pct;
    return `${BUCKET_COLORS[i]} ${start}% ${acc}%`;
  }).join(', ');
  return (
    <div style={{ display: 'flex', alignItems: 'center', gap: 20, flexWrap: 'wrap', padding: '16px 18px' }}>
      <div style={{ width: 130, height: 130, borderRadius: '50%', flexShrink: 0, background: total > 0 ? `conic-gradient(${stops})` : 'var(--raised2)' }} />
      <div style={{ display: 'flex', flexDirection: 'column', gap: 7 }}>
        {buckets.map((b, i) => (
          <div key={b.label} style={{ display: 'flex', alignItems: 'center', gap: 7, fontSize: 11.5, color: 'var(--txt-mut)' }}>
            <span style={{ width: 9, height: 9, borderRadius: 2, background: BUCKET_COLORS[i], flexShrink: 0 }} />
            {b.label} <b style={{ color: 'var(--txt)' }}>{b.pct.toFixed(0)}%</b>
          </div>
        ))}
      </div>
    </div>
  );
}

function FrequentBreaksRow({ entry }: { entry: TeamFrequentBreaksEntry }) {
  return (
    <div style={{ display: 'flex', alignItems: 'center', gap: 10, padding: '11px 18px', borderBottom: '1px solid var(--line)' }}>
      <Avatar userId={entry.employeeUserId} name={entry.fullName} size={30} />
      <div style={{ flex: 1, minWidth: 0 }}>
        <div style={{ fontSize: 12.5, fontWeight: 600, color: 'var(--txt)' }}>{entry.fullName}</div>
        <div style={{ fontSize: 11, color: 'var(--txt-mut)' }}>{entry.designationName ?? '-'}</div>
      </div>
      <div style={{ textAlign: 'right' }}>
        <div style={{ fontSize: 12, fontWeight: 600, color: 'var(--txt)' }}>{entry.totalBreakHours.toFixed(1)} hrs in {entry.totalBreakCount} breaks</div>
        <div style={{ fontSize: 11, color: 'var(--txt-mut)' }}>Avg. {entry.avgBreaksPerDay.toFixed(1)} breaks/day</div>
      </div>
    </div>
  );
}

function BreaksTrend({ data }: { data: { date: string; avgBreaks: number }[] }) {
  if (data.length === 0) return null;
  const max = Math.max(...data.map(d => d.avgBreaks), 1);
  const point = (i: number, v: number) => {
    const x = data.length === 1 ? 150 : (i / (data.length - 1)) * 280 + 10;
    const y = 130 - (v / max) * 100;
    return [x, y] as const;
  };
  const points = data.map((d, i) => point(i, d.avgBreaks).join(',')).join(' ');
  const trendingUp = data.length > 1 && data[data.length - 1].avgBreaks >= data[0].avgBreaks;
  return (
    <div style={{ padding: '14px 18px' }}>
      <svg viewBox="0 0 300 140" style={{ width: '100%', maxWidth: 360, height: 'auto', display: 'block' }}>
        <line x1="0" y1="130" x2="300" y2="130" stroke="var(--line)" strokeWidth="1" />
        <polyline points={points} fill="none" stroke="var(--info)" strokeWidth="2.5" />
        {data.map((d, i) => {
          const [x, y] = point(i, d.avgBreaks);
          return <circle key={d.date} cx={x} cy={y} r="3.5" fill="var(--info)" />;
        })}
      </svg>
      <div style={{ fontSize: 11, color: 'var(--txt-dim)', marginTop: 6 }}>
        Avg. breaks/day across flagged employees, {trendingUp ? 'trending up' : 'trending down'} this range
      </div>
    </div>
  );
}

export function NegligenceTab({ token }: { token: string }) {
  const { showToast } = useToast();
  const { from, setFrom, to, setTo } = useTeamDateRange(7);
  const [data, setData] = useState<TeamNegligenceResponse | null>(null);
  const [loading, setLoading] = useState(true);

  useEffect(() => {
    setLoading(true);
    attendanceApi.teamNegligence(from, to, token)
      .then(setData)
      .catch(e => showToast('error', e instanceof Error ? e.message : 'Failed to load negligence data'))
      .finally(() => setLoading(false));
  }, [token, from, to]);

  if (loading || !data) {
    return <div style={{ ...panelStyle, padding: '16px 18px', fontSize: 12.5, color: 'var(--txt-dim)' }}>Loading…</div>;
  }

  return (
    <div className="nf-mt-tab" style={{ display: 'flex', flexDirection: 'column', gap: 16 }}>
      <TabTiles items={[
        { icon: <Turtle size={18} />, label: 'Late arrivals', value: data.lateArrivals.length, sub: 'Employees flagged', accent: 'var(--warn)' },
        { icon: <Timer size={18} />, label: 'Least hours worked', value: data.leastHoursWorked.length, sub: 'Employees flagged', accent: 'var(--risk)' },
        { icon: <Coffee size={18} />, label: 'Frequent breaks', value: data.frequentBreaks.length, sub: 'Employees flagged', accent: 'var(--info)' },
      ]} />
      <div style={panelStyle}>
        <div style={panelHeadStyle}>
          <span style={panelTitleStyle}>Late Arrivals</span>
          <span style={panelCountStyle}>{fmtDateShort(from)} to {fmtDateShort(to)}</span>
        </div>
        <DateRangeControl from={from} to={to} onFrom={setFrom} onTo={setTo} />
        {data.lateArrivals.length === 0 ? (
          <div style={{ padding: '16px 18px', fontSize: 12.5, color: 'var(--txt-dim)' }}>No late arrivals in this range.</div>
        ) : (
          <div className="nf-grid-side-collapse" style={{ display: 'grid', gridTemplateColumns: 'minmax(0,1fr) 320px', gap: 0 }}>
            <div>{data.lateArrivals.map(e => <LateArrivalRow key={e.employeeUserId} entry={e} />)}</div>
            <div style={{ borderLeft: '1px solid var(--line)' }}>
              <DailyBarChart data={data.dailyLateCounts.map(d => ({ date: d.date, count: d.count }))} color="var(--risk)" />
            </div>
          </div>
        )}
      </div>

      <div style={panelStyle}>
        <div style={panelHeadStyle}>
          <span style={panelTitleStyle}>Least Hours Worked</span>
          <span style={panelCountStyle}>{fmtDateShort(from)} to {fmtDateShort(to)}</span>
        </div>
        {data.leastHoursWorked.length === 0 ? (
          <div style={{ padding: '16px 18px', fontSize: 12.5, color: 'var(--txt-dim)' }}>No attendance data for this range.</div>
        ) : (
          <div className="nf-grid-side-collapse" style={{ display: 'grid', gridTemplateColumns: 'minmax(0,1fr) 320px', gap: 0 }}>
            <div>{data.leastHoursWorked.slice(0, 5).map(e => <LeastHoursRow key={e.employeeUserId} entry={e} />)}</div>
            <div style={{ borderLeft: '1px solid var(--line)' }}>
              <HoursDonut buckets={data.hoursHistogram} />
            </div>
          </div>
        )}
      </div>

      <div style={panelStyle}>
        <div style={panelHeadStyle}>
          <span style={panelTitleStyle}>Frequent Breaks</span>
          <span style={panelCountStyle}>{fmtDateShort(from)} to {fmtDateShort(to)}</span>
        </div>
        {data.frequentBreaks.length === 0 ? (
          <div style={{ padding: '16px 18px', fontSize: 12.5, color: 'var(--txt-dim)' }}>No breaks recorded in this range.</div>
        ) : (
          <div className="nf-grid-side-collapse" style={{ display: 'grid', gridTemplateColumns: 'minmax(0,1fr) 380px', gap: 0 }}>
            <div>{data.frequentBreaks.map(e => <FrequentBreaksRow key={e.employeeUserId} entry={e} />)}</div>
            <div style={{ borderLeft: '1px solid var(--line)' }}>
              <BreaksTrend data={data.breaksTrend} />
            </div>
          </div>
        )}
      </div>
    </div>
  );
}

/* ══ ONEHR-108: Bulk-Edit Team Shift, Weekly Off & Penalization Policy Assignments ══ */
function BulkButton({ label, disabled, onClick }: { label: string; disabled: boolean; onClick: () => void }) {
  return (
    <button onClick={onClick} disabled={disabled} style={{
      fontSize: 11.5, fontWeight: 600, padding: '7px 12px', borderRadius: 6, cursor: disabled ? 'not-allowed' : 'pointer',
      border: '1px solid var(--line2)', background: disabled ? 'var(--raised2)' : 'var(--shell)', color: disabled ? 'var(--txt-dim)' : 'var(--txt)',
    }}>
      {label}
    </button>
  );
}

const assignmentCellStyle: React.CSSProperties = { padding: '8px 12px', borderBottom: '1px solid var(--line)', fontSize: 12, color: 'var(--txt-mut)' };

interface AssignmentActionResult {
  kind: 'bulk' | 'import';
  succeeded: number;
  failures: { label: string; reason: string }[];
}

export function AssignmentsTab({ token }: { token: string }) {
  const { showToast } = useToast();
  // Same authorities as the endpoints: viewing alone must not offer the bulk updates or the import.
  const can = useCan();
  const canEdit = can('employee_assignments', 'EDIT', 'TEAM');
  const canImport = can('employee_assignments', 'CREATE', 'TEAM');
  const [lookups, setLookups] = useState<AssignmentLookups | null>(null);
  const [rows, setRows] = useState<EmployeeAssignmentRow[]>([]);
  const [loading, setLoading] = useState(true);
  const [filters, setFilters] = useState<AssignmentFilters>({});
  const [search, setSearch] = useState('');
  const [selected, setSelected] = useState<Set<string>>(new Set());
  const [bulkModal, setBulkModal] = useState<null | 'shift' | 'weeklyOff' | 'penalisation'>(null);
  const [bulkPickerValue, setBulkPickerValue] = useState('');
  // Shift and (as of Phase 3) weeklyOff - defaults to today in the org's BUSINESS timezone (see
  // businessTodayIsoDate's own doc comment - matches the backend's own "cannot be in the past"
  // validation of this exact field, unlike the plain UTC-derived todayIsoDate() this page uses
  // for unrelated date ranges elsewhere). A genuinely valid, final choice, never auto-advanced to
  // "the next working day". Still ignored by the penalisation modal, which has no date picker of
  // its own (penalisation allocation has its own separate effective-dating).
  const [bulkEffectiveFrom, setBulkEffectiveFrom] = useState(businessTodayIsoDate());
  const [bulkBusy, setBulkBusy] = useState(false);
  const [importOpen, setImportOpen] = useState(false);
  const [importFile, setImportFile] = useState<File | null>(null);
  const [importBusy, setImportBusy] = useState(false);
  const [lastResult, setLastResult] = useState<AssignmentActionResult | null>(null);

  useEffect(() => {
    employeeAssignmentsApi.lookups(token).then(setLookups).catch(() => {});
  }, [token]);

  const activeFilters = useMemo<AssignmentFilters>(() => ({ ...filters, search: search.trim() || undefined }), [filters, search]);

  function reload() {
    setLoading(true);
    return employeeAssignmentsApi.team(activeFilters, token)
      .then(r => { setRows(r); setSelected(new Set()); })
      .catch(e => showToast('error', e instanceof Error ? e.message : 'Failed to load team assignments'))
      .finally(() => setLoading(false));
  }

  useEffect(() => { reload(); }, [token, filters, search]);

  function toggleSelect(id: string) {
    setSelected(prev => {
      const next = new Set(prev);
      if (next.has(id)) next.delete(id); else next.add(id);
      return next;
    });
  }
  function toggleSelectAll() {
    setSelected(prev => prev.size === rows.length ? new Set() : new Set(rows.map(r => r.employeeUserId)));
  }

  async function applyBulk() {
    if (!bulkModal || !bulkPickerValue || selected.size === 0) return;
    // Shift and weeklyOff: Effective From is required, today or any future date - never a past
    // one. Defense-in-depth: the date input's own `min` already keeps this from happening through
    // normal use - the backend independently rejects it too regardless.
    if ((bulkModal === 'shift' || bulkModal === 'weeklyOff') && (!bulkEffectiveFrom || bulkEffectiveFrom < businessTodayIsoDate())) {
      showToast('error', 'Effective From is required and cannot be in the past.');
      return;
    }
    setBulkBusy(true);
    try {
      const ids = Array.from(selected);
      const fn = bulkModal === 'shift' ? employeeAssignmentsApi.bulkUpdateShift
        : bulkModal === 'weeklyOff' ? employeeAssignmentsApi.bulkUpdateWeeklyOff
        : employeeAssignmentsApi.bulkUpdatePenalisationPolicy;
      const result = await fn(ids, bulkPickerValue, (bulkModal === 'shift' || bulkModal === 'weeklyOff') ? bulkEffectiveFrom : undefined, token);
      showToast(result.failed.length === 0 ? 'success' : 'error',
        `${result.succeededIds.length} updated${result.failed.length ? `, ${result.failed.length} failed` : ''}`);
      setLastResult({
        kind: 'bulk',
        succeeded: result.succeededIds.length,
        failures: result.failed.map(f => ({
          label: rows.find(r => r.employeeUserId === f.employeeUserId)?.fullName ?? f.employeeUserId,
          reason: f.reason,
        })),
      });
      setBulkModal(null);
      setBulkPickerValue('');
      await reload();
    } catch (e) {
      showToast('error', e instanceof Error ? e.message : 'Bulk update failed');
    } finally {
      setBulkBusy(false);
    }
  }

  async function runImport() {
    if (!importFile) return;
    setImportBusy(true);
    try {
      const result = await employeeAssignmentsApi.import(importFile, token);
      showToast(result.failed === 0 ? 'success' : 'error', `${result.succeeded}/${result.totalRows} rows imported`);
      setLastResult({
        kind: 'import',
        succeeded: result.succeeded,
        failures: result.results.filter(r => !r.success)
          .map(r => ({ label: `Row ${r.row} (${r.employeeCode || '-'})`, reason: r.error ?? 'Unknown error' })),
      });
      setImportOpen(false);
      setImportFile(null);
      await reload();
    } catch (e) {
      showToast('error', e instanceof Error ? e.message : 'Import failed');
    } finally {
      setImportBusy(false);
    }
  }

  const pickerOptions = bulkModal === 'shift' ? lookups?.shifts
    : bulkModal === 'weeklyOff' ? lookups?.weeklyOffPolicies
    : lookups?.penalisationPolicies;

  const withShift = rows.filter(r => r.shiftId).length;
  return (
    <div className="nf-mt-tab" style={{ display: 'flex', flexDirection: 'column', gap: 16 }}>
      {!loading && (
        <TabTiles items={[
          { icon: <UsersRound size={18} />, label: 'Team members', value: rows.length, sub: 'Matching these filters', accent: 'var(--brand)' },
          { icon: <Clock3 size={18} />, label: 'Shift assigned', value: withShift, sub: 'Have a shift', accent: 'var(--ok)' },
          { icon: <AlertTriangle size={18} />, label: 'No shift', value: rows.length - withShift, sub: 'Need an assignment', accent: 'var(--warn)' },
          ...(canEdit ? [{ icon: <Layers size={18} />, label: 'Selected', value: selected.size, sub: 'For a bulk update', accent: 'var(--info)' }] : []),
        ]} />
      )}
    <div style={panelStyle}>
      <div style={panelHeadStyle}>
        <span style={panelTitleStyle}>Time Assignments</span>
        <span style={panelCountStyle}>{rows.length} {rows.length === 1 ? 'person' : 'people'}</span>
      </div>

      <div style={{ padding: '12px 18px', borderBottom: '1px solid var(--line)', display: 'flex', gap: 10, flexWrap: 'wrap', alignItems: 'flex-end' }}>
        <div>
          <label style={labelStyle}>Shift</label>
          <select value={filters.shiftId ?? ''} onChange={e => setFilters(f => ({ ...f, shiftId: e.target.value || undefined }))} style={{ ...inputStyle, width: 'auto' }}>
            <option value="">All shifts</option>
            {lookups?.shifts.map(s => <option key={s.id} value={s.id}>{s.name}</option>)}
          </select>
        </div>
        <div>
          <label style={labelStyle}>Weekly off</label>
          <select value={filters.weeklyOffPolicyId ?? ''} onChange={e => setFilters(f => ({ ...f, weeklyOffPolicyId: e.target.value || undefined }))} style={{ ...inputStyle, width: 'auto' }}>
            <option value="">All policies</option>
            {lookups?.weeklyOffPolicies.map(p => <option key={p.id} value={p.id}>{p.name}</option>)}
          </select>
        </div>
        <div>
          <label style={labelStyle}>Penalization policy</label>
          <select value={filters.penalisationPolicyId ?? ''} onChange={e => setFilters(f => ({ ...f, penalisationPolicyId: e.target.value || undefined }))} style={{ ...inputStyle, width: 'auto' }}>
            <option value="">All policies</option>
            {lookups?.penalisationPolicies.map(p => <option key={p.id} value={p.id}>{p.name}</option>)}
          </select>
        </div>
        <div>
          <label style={labelStyle}>Department</label>
          <select value={filters.department ?? ''} onChange={e => setFilters(f => ({ ...f, department: e.target.value || undefined }))} style={{ ...inputStyle, width: 'auto' }}>
            <option value="">All departments</option>
            {lookups?.departments.map(d => <option key={d} value={d}>{d}</option>)}
          </select>
        </div>
        <div>
          <label style={labelStyle}>Location</label>
          <select value={filters.location ?? ''} onChange={e => setFilters(f => ({ ...f, location: e.target.value || undefined }))} style={{ ...inputStyle, width: 'auto' }}>
            <option value="">All locations</option>
            {lookups?.locations.map(l => <option key={l} value={l}>{l}</option>)}
          </select>
        </div>
        <div className="nf-filter-search" style={{ flex: '1 1 260px', maxWidth: 360 }}>
          <Search size={13} />
          <input value={search} onChange={e => setSearch(e.target.value)} placeholder="Search employee…"  />
        </div>
      </div>

      <div style={{ padding: '10px 18px', borderBottom: '1px solid var(--line)', display: 'flex', gap: 8, alignItems: 'center', flexWrap: 'wrap' }}>
        {canEdit && <>
          <BulkButton label="Update Shift" disabled={selected.size === 0} onClick={() => { setBulkModal('shift'); setBulkPickerValue(''); setBulkEffectiveFrom(businessTodayIsoDate()); }} />
          <BulkButton label="Update Weekly Off" disabled={selected.size === 0} onClick={() => { setBulkModal('weeklyOff'); setBulkPickerValue(''); setBulkEffectiveFrom(businessTodayIsoDate()); }} />
          <BulkButton label="Update Penalization Policy" disabled={selected.size === 0} onClick={() => { setBulkModal('penalisation'); setBulkPickerValue(''); }} />
        </>}
        <span style={{ fontSize: 11.5, color: 'var(--txt-mut)' }}>
          Total: <b style={{ color: 'var(--txt)' }}>{rows.length}</b>{selected.size > 0 && <> · {selected.size} selected</>}
        </span>
        <div style={{ flex: 1 }} />
        {canImport && <button onClick={() => setImportOpen(true)} style={{ fontSize: 11.5, fontWeight: 600, padding: '7px 12px', borderRadius: 6, cursor: 'pointer', border: '1px solid transparent', background: 'var(--brand)', color: '#fff' }}>
          Import Shifts &amp; Weekly Offs
        </button>}
      </div>

      {lastResult && (
        <div style={{ padding: '10px 18px', borderBottom: '1px solid var(--line)', background: lastResult.failures.length ? 'rgba(228,55,61,.08)' : 'rgba(47,182,124,.08)' }}>
          <div style={{ fontSize: 12, fontWeight: 600, color: 'var(--txt)', marginBottom: lastResult.failures.length ? 6 : 0 }}>
            {lastResult.kind === 'import' ? 'Import' : 'Bulk update'}: {lastResult.succeeded} succeeded{lastResult.failures.length ? `, ${lastResult.failures.length} failed` : ''}
          </div>
          {lastResult.failures.length > 0 && (
            <div style={{ display: 'flex', flexDirection: 'column', gap: 3 }}>
              {lastResult.failures.map((f, i) => (
                <div key={i} style={{ fontSize: 11.5, color: 'var(--risk)' }}>{f.label}: {f.reason}</div>
              ))}
            </div>
          )}
        </div>
      )}

      <div style={{ overflowX: 'auto' }}>
        <table style={{ width: '100%', borderCollapse: 'collapse' }}>
          <thead>
            <tr>
              {canEdit && <th style={{ padding: '8px 12px', textAlign: 'left' }}>
                <input type="checkbox" checked={rows.length > 0 && selected.size === rows.length} onChange={toggleSelectAll} />
              </th>}
              {['Employee', 'Employee number', 'Department', 'Location', 'Shift type', 'Weekly off', 'Penalization policy'].map(h => (
                <th key={h} style={{ padding: '8px 12px', textAlign: 'left', fontSize: 10.5, fontWeight: 700, color: 'var(--txt-dim)', textTransform: 'uppercase', borderBottom: '1px solid var(--line)', whiteSpace: 'nowrap' }}>{h}</th>
              ))}
            </tr>
          </thead>
          <tbody>
            {loading ? (
              <tr><td colSpan={8} style={{ padding: '16px 18px', fontSize: 12.5, color: 'var(--txt-dim)' }}>Loading…</td></tr>
            ) : rows.length === 0 ? (
              <tr><td colSpan={8} style={{ padding: '16px 18px', fontSize: 12.5, color: 'var(--txt-dim)' }}>No one matches these filters.</td></tr>
            ) : rows.map(r => (
              <tr key={r.employeeUserId}>
                {canEdit && <td style={{ padding: '8px 12px', borderBottom: '1px solid var(--line)' }}>
                  <input type="checkbox" checked={selected.has(r.employeeUserId)} onChange={() => toggleSelect(r.employeeUserId)} />
                </td>}
                <td style={{ padding: '8px 12px', borderBottom: '1px solid var(--line)' }}>
                  <div style={{ display: 'flex', alignItems: 'center', gap: 8 }}>
                    <Avatar userId={r.employeeUserId} name={r.fullName} size={26} />
                    <span style={{ fontSize: 12.5, fontWeight: 600, color: 'var(--txt)' }}>{r.fullName}</span>
                  </div>
                </td>
                <td style={assignmentCellStyle}>{r.employeeCode}</td>
                <td style={assignmentCellStyle}>{r.departmentName ?? '-'}</td>
                <td style={assignmentCellStyle}>{r.locationName ?? '-'}</td>
                <td style={assignmentCellStyle}>
                  {r.shiftName ?? '-'}
                  {r.shiftName && r.shiftStartTime && r.shiftEndTime && (
                    <div style={{ fontSize: 10.5, color: 'var(--txt-dim)', marginTop: 2 }}>
                      {fmtShiftRange(r.shiftStartTime, r.shiftEndTime)}
                      {r.employeeTimezone ? ` · ${r.employeeTimezone}` : ''}
                    </div>
                  )}
                  {r.shiftName && r.shiftEffectiveSince && (
                    <div style={{ fontSize: 10, color: 'var(--txt-dim)', marginTop: 2 }}>
                      Active since {fmtEffectiveDate(r.shiftEffectiveSince)}
                    </div>
                  )}
                  {r.pendingShiftName && (
                    <div style={{
                      display: 'inline-flex', alignItems: 'center', gap: 4, marginTop: 4, fontSize: 10,
                      color: 'var(--info, #3b82f6)', background: 'var(--info-bg, rgba(59,130,246,.10))',
                      border: '1px solid var(--info, #3b82f6)', borderRadius: 4, padding: '2px 6px',
                    }}>
                      Scheduled: {r.pendingShiftName} from {r.pendingShiftEffectiveFrom && fmtEffectiveDate(r.pendingShiftEffectiveFrom)}
                    </div>
                  )}
                </td>
                <td style={assignmentCellStyle}>
                  {r.weeklyOffPolicyName ?? '-'}
                  {r.pendingWeeklyOffPolicyName && (
                    <div style={{
                      display: 'inline-flex', alignItems: 'center', gap: 4, marginTop: 4, fontSize: 10,
                      color: 'var(--info, #3b82f6)', background: 'var(--info-bg, rgba(59,130,246,.10))',
                      border: '1px solid var(--info, #3b82f6)', borderRadius: 4, padding: '2px 6px',
                    }}>
                      Scheduled: {r.pendingWeeklyOffPolicyName} from {r.pendingWeeklyOffPolicyEffectiveFrom && fmtEffectiveDate(r.pendingWeeklyOffPolicyEffectiveFrom)}
                    </div>
                  )}
                </td>
                <td style={assignmentCellStyle}>{r.penalisationPolicyName ?? '-'}</td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>

      {bulkModal && (
        <div style={overlayStyle} onClick={() => !bulkBusy && setBulkModal(null)}>
          <div style={{ ...modalStyle, maxWidth: 380 }} onClick={e => e.stopPropagation()}>
            <div style={{ padding: 18, borderBottom: '1px solid var(--line)', fontWeight: 700, fontFamily: 'Inter, sans-serif', color: 'var(--txt)' }}>
              {bulkModal === 'shift' ? 'Update Shift' : bulkModal === 'weeklyOff' ? 'Update Weekly Off' : 'Update Penalization Policy'}
            </div>
            <div style={{ padding: 18, display: 'flex', flexDirection: 'column', gap: 14 }}>
              <div>
                <label style={labelStyle}>New value for {selected.size} selected {selected.size === 1 ? 'employee' : 'employees'}</label>
                <select value={bulkPickerValue} onChange={e => setBulkPickerValue(e.target.value)} style={inputStyle}>
                  <option value="">Select…</option>
                  {pickerOptions?.map(o => <option key={o.id} value={o.id}>{o.name}</option>)}
                </select>
              </div>
              {(bulkModal === 'shift' || bulkModal === 'weeklyOff') && (
                <div>
                  <label style={labelStyle}>Effective From (required)</label>
                  <input
                    type="date" onClick={openPicker}
                    style={inputStyle}
                    value={bulkEffectiveFrom}
                    min={businessTodayIsoDate()}
                    required
                    onChange={e => setBulkEffectiveFrom(e.target.value)}
                  />
                  {bulkEffectiveFrom && (
                    <div style={{ fontSize: 11.5, color: 'var(--txt-mut)', marginTop: 5 }}>
                      This {bulkModal === 'shift' ? 'shift' : 'weekly off policy'} will become active for the {selected.size === 1 ? 'employee' : 'selected employees'} from {fmtEffectiveDate(bulkEffectiveFrom)}.
                    </div>
                  )}
                </div>
              )}
            </div>
            <div style={{ padding: 18, display: 'flex', gap: 8, borderTop: '1px solid var(--line)' }}>
              <button onClick={() => setBulkModal(null)} disabled={bulkBusy} style={{ flex: 1, fontSize: 12.5, fontWeight: 600, padding: '9px', borderRadius: 6, cursor: 'pointer', border: '1px solid var(--line2)', background: 'var(--raised2)', color: 'var(--txt-mut)' }}>Cancel</button>
              {(() => {
                const disabled = !bulkPickerValue || bulkBusy || ((bulkModal === 'shift' || bulkModal === 'weeklyOff') && !bulkEffectiveFrom);
                return (
                  <button onClick={applyBulk} disabled={disabled} style={{ flex: 1, fontSize: 12.5, fontWeight: 600, padding: '9px', borderRadius: 6, cursor: disabled ? 'not-allowed' : 'pointer', border: 'none', background: 'var(--brand)', color: '#fff' }}>
                    {bulkBusy ? 'Applying…' : 'Apply'}
                  </button>
                );
              })()}
            </div>
          </div>
        </div>
      )}

      {importOpen && (
        <div style={overlayStyle} onClick={() => !importBusy && setImportOpen(false)}>
          <div style={{ ...modalStyle, maxWidth: 420 }} onClick={e => e.stopPropagation()}>
            <div style={{ padding: 18, borderBottom: '1px solid var(--line)', fontWeight: 700, fontFamily: 'Inter, sans-serif', color: 'var(--txt)' }}>Import Shifts &amp; Weekly Offs</div>
            <div style={{ padding: 18, display: 'flex', flexDirection: 'column', gap: 10 }}>
              <div style={{ fontSize: 12, color: 'var(--txt-mut)' }}>
                CSV with columns <code>employee_code,shift_name,shift_effective_from,weekly_off_policy_name,weekly_off_effective_from</code>. Leave a cell blank to leave that field untouched. <code>shift_effective_from</code>/<code>weekly_off_effective_from</code> (YYYY-MM-DD) are each required whenever the matching name column is set, today or any future date, never a past one.
              </div>
              <input type="file" accept=".csv,text/csv" onChange={e => setImportFile(e.target.files?.[0] ?? null)} style={{ fontSize: 12.5, color: 'var(--txt)' }} />
            </div>
            <div style={{ padding: 18, display: 'flex', gap: 8, borderTop: '1px solid var(--line)' }}>
              <button onClick={() => setImportOpen(false)} disabled={importBusy} style={{ flex: 1, fontSize: 12.5, fontWeight: 600, padding: '9px', borderRadius: 6, cursor: 'pointer', border: '1px solid var(--line2)', background: 'var(--raised2)', color: 'var(--txt-mut)' }}>Cancel</button>
              <button onClick={runImport} disabled={!importFile || importBusy} style={{ flex: 1, fontSize: 12.5, fontWeight: 600, padding: '9px', borderRadius: 6, cursor: !importFile || importBusy ? 'not-allowed' : 'pointer', border: 'none', background: 'var(--brand)', color: '#fff' }}>
                {importBusy ? 'Importing…' : 'Import'}
              </button>
            </div>
          </div>
        </div>
      )}
    </div>
    </div>
  );
}

/* ══ ONEHR-109: Attendance Request Reports Library ══ */
interface ReportCardDef {
  key: string;
  title: string;
  description: string;
  // 'attendance-request' (default) uses reportType below; the others each open their own modal
  // backed by an existing, already-implemented team endpoint (no new backend work needed).
  kind?: 'attendance-request' | 'attendance' | 'punctuality' | 'negligence';
  reportType?: AttendanceRequestReportType; // present only for the attendance-request cards with real data
  blockedReason?: string; // present only for the stubbed cards - never silently empty (AC #5)
}

const REPORT_CARDS: ReportCardDef[] = [
  { key: 'reg-summary', title: 'Attendance Regularizations Summary', description: 'Summary of attendance adjustment and regularization requests made by employees.', reportType: 'REGULARIZATION' },
  { key: 'mobile-location', title: 'Mobile Location Punches', description: "Details of employees' location punches along with coordinates.", blockedReason: 'Requires GPS/coordinate punch tracking, not yet built.' },
  { key: 'overtime', title: 'Overtime Requests', description: 'Summary of overtime requests made by employees.', reportType: 'OVERTIME' },
  { key: 'partial-day', title: 'Partial Day Requests', description: 'Summary of partial day requests made by employees.', reportType: 'PARTIAL_DAY' },
  // Reuses Web Clock-In data (there is no separate remote/GPS punch entity), but its promised
  // lat/long coordinates don't exist anywhere in the backend - Coming Soon rather than
  // misrepresenting Web Clock-In rows as location punches.
  { key: 'remote-clockins', title: 'Remote Clock-ins', description: "Details of employees' remote punch (In/Out) along with coordinates.", blockedReason: 'Requires GPS/coordinate tracking on remote punches, not yet built.' },
  { key: 'shift-weeklyoff', title: 'Shift & Weekly Off Requests', description: 'Summary of shift/weekly off requests made by employees.', blockedReason: 'Requires Shift & Weekly Off as a request workflow, not yet built (see the Employee Assignments tab for static assignments).' },
  // No IP address is ever captured for a web clock-in (see WebClockInRequest) - description kept
  // to only what the report actually contains.
  { key: 'web-clockins', title: 'Web Clock-ins', description: "Details of employees' web (remote) clock-ins and clock-outs.", reportType: 'WEB_CLOCK_IN' },
  { key: 'web-clockins-forgot', title: 'Web Clock-ins (includes Forgot ID requests)', description: 'Summary of web clock-ins done by employees.', blockedReason: 'Requires a Forgot ID flag on web clock-ins, not yet built.' },
  // There is no "OD" (on-duty) request type anywhere in the schema - only WFH is backed by real
  // data, distinguished per row by its Full Day / First Half / Second Half mode.
  { key: 'wfh-od', title: 'Working Remotely (WFH/OD) Requests', description: 'Summary of WFH requests made by employees (no separate OD workflow exists today).', reportType: 'WFH_OD' },
];

const ATTENDANCE_REPORT_CARDS: ReportCardDef[] = [
  { key: 'attendance-summary', title: 'Team Attendance Report', description: 'Daily check-in, check-out, worked hours, and status.', kind: 'attendance' },
];

const PUNCTUALITY_REPORT_CARDS: ReportCardDef[] = [
  { key: 'punctuality-summary', title: 'Team Punctuality Report', description: 'On-time leaderboard, on-time days vs. expected working days.', kind: 'punctuality' },
];

const NEGLIGENCE_REPORT_CARDS: ReportCardDef[] = [
  { key: 'negligence-summary', title: 'Team Negligence Report', description: 'Late arrivals, least hours worked, and frequent breaks.', kind: 'negligence' },
];

const REPORT_CATEGORIES = ['Reports Home', 'Attendance Request Reports', 'Attendance Reports', 'Punctuality Reports', 'Negligence Reports', 'Scheduled reports'];

/** Libraries that only ever hold the caller's own direct reports. */
const DIRECT_REPORT_CATEGORIES = ['Attendance Reports', 'Punctuality Reports', 'Negligence Reports'];

const REPORT_CATEGORY_CARDS: Record<string, ReportCardDef[]> = {
  'Reports Home': REPORT_CARDS,
  'Attendance Request Reports': REPORT_CARDS,
  'Attendance Reports': ATTENDANCE_REPORT_CARDS,
  'Punctuality Reports': PUNCTUALITY_REPORT_CARDS,
  'Negligence Reports': NEGLIGENCE_REPORT_CARDS,
};

/** Safe, meaningful .xlsx filename from a report title and date range (no internal IDs). */
function reportFilename(title: string, from: string, to: string): string {
  const slug = title.replace(/[^a-zA-Z0-9]+/g, '_').replace(/^_+|_+$/g, '');
  return `${slug}_${from}_to_${to}.xlsx`;
}

function downloadExcel(sheets: { name: string; rows: Record<string, unknown>[] }[], filename: string) {
  const wb = XLSX.utils.book_new();
  for (const sheet of sheets) {
    const ws = XLSX.utils.json_to_sheet(sheet.rows);
    if (sheet.rows.length > 0) autoSizeColumns(ws, sheet.rows, Object.keys(sheet.rows[0]));
    // Excel sheet names can't contain : \ / ? * [ ] (XLSX.utils.book_append_sheet throws
    // otherwise) - "Working Remotely (WFH/OD) Requests" has a "/", so this can't just slice(0, 31).
    const safeName = sheet.name.replace(/[:\\/?*[\]]/g, '-').slice(0, 31);
    XLSX.utils.book_append_sheet(wb, ws, safeName);
  }
  XLSX.writeFile(wb, filename);
}

/** Raw stored mode value -> display label, matching AttendanceRequestsSection's own option lists. */
const REQUEST_MODE_LABELS: Record<string, string> = {
  LATE_ARRIVE: 'Late Arrival',
  INTERVENING_TIMEOFF: 'Intervening Time-off',
  LEAVING_EARLY: 'Leaving Early',
  FULL_DAY: 'Full Day',
  FIRST_HALF: 'First Half',
  SECOND_HALF: 'Second Half',
};
function modeLabel(mode: string | null): string {
  if (!mode) return '-';
  return REQUEST_MODE_LABELS[mode] ?? mode;
}

interface ReportColumn {
  header: string;
  cell: (r: AttendanceRequestReportRow) => React.ReactNode;
  exportValue: (r: AttendanceRequestReportRow) => unknown;
}

export const REPORT_COLUMN_SETS: Record<string, ReportColumn[]> = {
  // No OT start/end clock time is ever captured - the overtime request modal only takes a date
  // range + hh:mm duration, and requestedStart/requestedEnd are a midnight-anchored placeholder
  // span sized to that duration (see AttendancePage.tsx OvertimeRequestModal.handleSubmit), not
  // real clock times. Showing them here previously surfaced fake "12:00 AM"/"2:00 AM" columns.
  OVERTIME: [
    { header: 'Employee', cell: r => r.fullName ?? '-', exportValue: r => r.fullName ?? '' },
    { header: 'Date', cell: r => fmtDateShort(r.date), exportValue: r => r.date ?? '' },
    { header: 'Overtime Hours', cell: r => r.hours ?? '-', exportValue: r => r.hours ?? '' },
    { header: 'Reason', cell: r => r.reason ?? '-', exportValue: r => r.reason ?? '' },
    { header: 'Status', cell: r => r.status ?? '-', exportValue: r => r.status ?? '' },
  ],
  PARTIAL_DAY: [
    { header: 'Employee', cell: r => r.fullName ?? '-', exportValue: r => r.fullName ?? '' },
    { header: 'Date', cell: r => fmtDateShort(r.date), exportValue: r => r.date ?? '' },
    { header: 'Mode', cell: r => modeLabel(r.requestMode), exportValue: r => modeLabel(r.requestMode) },
    { header: 'Hours', cell: r => r.hours ?? '-', exportValue: r => r.hours ?? '' },
    { header: 'Reason', cell: r => r.reason ?? '-', exportValue: r => r.reason ?? '' },
    { header: 'Status', cell: r => r.status ?? '-', exportValue: r => r.status ?? '' },
  ],
  WFH_OD: [
    { header: 'Employee', cell: r => r.fullName ?? '-', exportValue: r => r.fullName ?? '' },
    { header: 'Date', cell: r => fmtDateShort(r.date), exportValue: r => r.date ?? '' },
    { header: 'Mode', cell: r => modeLabel(r.requestMode), exportValue: r => modeLabel(r.requestMode) },
    { header: 'Day Fraction', cell: r => r.hours ?? '-', exportValue: r => r.hours ?? '' },
    { header: 'Reason', cell: r => r.reason ?? '-', exportValue: r => r.reason ?? '' },
    { header: 'Status', cell: r => r.status ?? '-', exportValue: r => r.status ?? '' },
  ],
};

const DEFAULT_REPORT_COLUMNS: ReportColumn[] = [
  { header: 'Employee', cell: r => r.fullName ?? '-', exportValue: r => r.fullName ?? '' },
  { header: 'Date', cell: r => fmtDateShort(r.date), exportValue: r => r.date ?? '' },
  { header: 'Check In', cell: r => fmtTime(r.checkIn), exportValue: r => fmtTime(r.checkIn) },
  { header: 'Check Out', cell: r => fmtTime(r.checkOut), exportValue: r => fmtTime(r.checkOut) },
  { header: 'Status', cell: r => r.status ?? '-', exportValue: r => r.status ?? '' },
];

function ReportRunModal({ card, token, onClose }: { card: ReportCardDef; token: string; onClose: () => void }) {
  const { showToast } = useToast();
  const { from, setFrom, to, setTo } = useTeamDateRange(30);
  const [rows, setRows] = useState<AttendanceRequestReportRow[] | null>(null);
  const [loading, setLoading] = useState(false);
  const [exporting, setExporting] = useState(false);

  // REGULARIZATION/WEB_CLOCK_IN keep the original Employee/Date/Check In/Check Out/Status shape
  // unchanged; Overtime, Partial Day and WFH_OD get the columns their own real data needs.
  const columns = (card.reportType && REPORT_COLUMN_SETS[card.reportType]) ?? DEFAULT_REPORT_COLUMNS;

  async function run() {
    if (!card.reportType) return;
    setLoading(true);
    try {
      setRows(await reportsApi.attendanceRequests(card.reportType, from, to, token));
    } catch (e) {
      showToast('error', e instanceof Error ? e.message : 'Failed to run report');
    } finally {
      setLoading(false);
    }
  }

  function exportExcel() {
    if (!rows || rows.length === 0) return;
    setExporting(true);
    try {
      // rows already holds the complete result set for the applied from/to range (no client
      // pagination on this table) - the export always matches what Run just fetched.
      const sheetRows = rows.map(r => {
        const record: Record<string, unknown> = {};
        for (const col of columns) record[col.header] = col.exportValue(r);
        return record;
      });
      downloadExcel([{ name: card.title.slice(0, 31), rows: sheetRows }], reportFilename(card.title, from, to));
    } catch {
      showToast('error', 'Unable to download the report. Please try again.');
    } finally {
      setExporting(false);
    }
  }

  // eslint-disable-next-line react-hooks/exhaustive-deps
  useEffect(() => { run(); }, []);

  return createPortal(
    <div className="nf-rm-overlay" onClick={onClose}>
      <div className="nf-rm-dlg" style={{ maxWidth: 640 }} onClick={e => e.stopPropagation()}>
        <div className="nf-rm-head">
          <span className="nf-rm-ico">{(() => { const Ico = CARD_ICONS[card.key] ?? FileBarChart; return <Ico size={18} />; })()}</span>
          <div className="nf-rm-titles">
            <div className="nf-rm-title">{card.title}</div>
            <div className="nf-rm-sub">{card.description}</div>
          </div>
          <button type="button" className="nf-rm-x" aria-label="Close" onClick={onClose}><X size={16} /></button>
        </div>
        <div className="nf-rm-bar">
          <label className="nf-rm-field"><span>From</span><input type="date" onClick={openPicker} value={from} max={to} onChange={e => setFrom(e.target.value)} /></label>
          <label className="nf-rm-field"><span>To</span><input type="date" onClick={openPicker} value={to} min={from} max={todayIsoDate()} onChange={e => setTo(e.target.value)} /></label>
          <button type="button" onClick={run} disabled={loading} className="nf-rm-run">
            {loading ? 'Running…' : 'Run'}
          </button>
          <div style={{ flex: 1 }} />
          <button type="button" onClick={exportExcel} disabled={exporting || !rows || rows.length === 0} className="nf-rm-export">
            {exporting ? 'Exporting…' : 'Export Excel'}
          </button>
        </div>
        <div className="nf-rm-body">
          {loading ? (
            <div className="nf-rm-empty">Loading…</div>
          ) : !rows || rows.length === 0 ? (
            <div className="nf-rm-empty">No requests in this range.</div>
          ) : (
            <table className="nf-rm-table">
              <thead>
                <tr>
                  {columns.map(col => (
                    <th key={col.header}>{col.header}</th>
                  ))}
                </tr>
              </thead>
              <tbody>
                {rows.map((r, i) => (
                  <tr key={i}>
                    {columns.map(col => (
                      <td key={col.header}>{col.cell(r)}</td>
                    ))}
                  </tr>
                ))}
              </tbody>
            </table>
          )}
        </div>
      </div>
    </div>,
    document.body,
  );
}

/** Team Attendance Report - reuses attendanceApi.teamMonth (the same query backing the My Team calendar), no separate attendance calculation. */
function AttendanceReportModal({ card, token, onClose }: { card: ReportCardDef; token: string; onClose: () => void }) {
  const { showToast } = useToast();
  const { from, setFrom, to, setTo } = useTeamDateRange(30);
  const [rows, setRows] = useState<AttendanceRecord[] | null>(null);
  const [loading, setLoading] = useState(false);

  async function run() {
    setLoading(true);
    try {
      setRows(await attendanceApi.teamMonth(from, to, token));
    } catch (e) {
      showToast('error', e instanceof Error ? e.message : 'Unable to generate the report. Please try again.');
    } finally {
      setLoading(false);
    }
  }

  function exportExcel() {
    if (!rows || rows.length === 0) return;
    try {
      const sheetRows = rows.map(r => ({
        'Employee': r.fullName ?? '',
        'Employee ID': r.employeeCode ?? '',
        'Date': r.workDate ?? '',
        'Check In': fmtTime(r.checkInAt),
        'Check Out': fmtTime(r.checkOutAt),
        'Worked Hours': r.workedMinutes != null ? +(r.workedMinutes / 60).toFixed(1) : '',
        'Status': r.status ?? '',
      }));
      downloadExcel([{ name: 'Attendance', rows: sheetRows }], reportFilename(card.title, from, to));
    } catch {
      showToast('error', 'Unable to download the report. Please try again.');
    }
  }

  // eslint-disable-next-line react-hooks/exhaustive-deps
  useEffect(() => { run(); }, []);

  return createPortal(
    <div className="nf-rm-overlay" onClick={onClose}>
      <div className="nf-rm-dlg" style={{ maxWidth: 720 }} onClick={e => e.stopPropagation()}>
        <div className="nf-rm-head">
          <span className="nf-rm-ico">{(() => { const Ico = CARD_ICONS[card.key] ?? FileBarChart; return <Ico size={18} />; })()}</span>
          <div className="nf-rm-titles">
            <div className="nf-rm-title">{card.title}</div>
            <div className="nf-rm-sub">{card.description}</div>
          </div>
          <button type="button" className="nf-rm-x" aria-label="Close" onClick={onClose}><X size={16} /></button>
        </div>
        <div className="nf-rm-bar">
          <label className="nf-rm-field"><span>From</span><input type="date" onClick={openPicker} value={from} max={to} onChange={e => setFrom(e.target.value)} /></label>
          <label className="nf-rm-field"><span>To</span><input type="date" onClick={openPicker} value={to} min={from} max={todayIsoDate()} onChange={e => setTo(e.target.value)} /></label>
          <button type="button" onClick={run} disabled={loading} className="nf-rm-run">
            {loading ? 'Running…' : 'Run'}
          </button>
          <div style={{ flex: 1 }} />
          <button type="button" onClick={exportExcel} disabled={!rows || rows.length === 0} className="nf-rm-export">
            Export Excel
          </button>
        </div>
        <div className="nf-rm-body">
          {loading ? (
            <div className="nf-rm-empty">Generating report…</div>
          ) : !rows || rows.length === 0 ? (
            <div className="nf-rm-empty">No data available for the selected date range.</div>
          ) : (
            <table className="nf-rm-table">
              <thead>
                <tr>
                  {['Employee', 'Date', 'Check In', 'Check Out', 'Worked Hours', 'Status'].map(h => (
                    <th key={h}>{h}</th>
                  ))}
                </tr>
              </thead>
              <tbody>
                {rows.map((r, i) => (
                  <tr key={i}>
                    <td>{r.fullName ?? '-'}</td>
                    <td>{fmtDateShort(r.workDate)}</td>
                    <td>{fmtTime(r.checkInAt)}</td>
                    <td>{fmtTime(r.checkOutAt)}</td>
                    <td>{r.workedMinutes != null ? (r.workedMinutes / 60).toFixed(1) : '-'}</td>
                    <td>{r.status ?? '-'}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          )}
        </div>
      </div>
    </div>,
    document.body,
  );
}

/** Team Punctuality Report - reuses attendanceApi.teamPunctuality's leaderboard (same calculation as the Efforts / Punctuality tab). */
function PunctualityReportModal({ card, token, onClose }: { card: ReportCardDef; token: string; onClose: () => void }) {
  const { showToast } = useToast();
  const { from, setFrom, to, setTo } = useTeamDateRange(30);
  const [data, setData] = useState<TeamPunctualityResponse | null>(null);
  const [loading, setLoading] = useState(false);

  async function run() {
    setLoading(true);
    try {
      setData(await attendanceApi.teamPunctuality(from, to, token));
    } catch (e) {
      showToast('error', e instanceof Error ? e.message : 'Unable to generate the report. Please try again.');
    } finally {
      setLoading(false);
    }
  }

  const rows = data?.leaderboard ?? [];

  function exportExcel() {
    if (rows.length === 0) return;
    try {
      const sheetRows = rows.map(r => ({
        'Employee': r.fullName ?? '',
        'Designation': r.designationName ?? '',
        'On-Time Days': r.onTimeDays,
        'Expected Working Days': r.expectedWorkingDays,
        'Percentage': r.percentage,
      }));
      downloadExcel([{ name: 'Punctuality', rows: sheetRows }], reportFilename(card.title, from, to));
    } catch {
      showToast('error', 'Unable to download the report. Please try again.');
    }
  }

  // eslint-disable-next-line react-hooks/exhaustive-deps
  useEffect(() => { run(); }, []);

  return createPortal(
    <div className="nf-rm-overlay" onClick={onClose}>
      <div className="nf-rm-dlg" style={{ maxWidth: 640 }} onClick={e => e.stopPropagation()}>
        <div className="nf-rm-head">
          <span className="nf-rm-ico">{(() => { const Ico = CARD_ICONS[card.key] ?? FileBarChart; return <Ico size={18} />; })()}</span>
          <div className="nf-rm-titles">
            <div className="nf-rm-title">{card.title}</div>
            <div className="nf-rm-sub">{card.description}</div>
          </div>
          <button type="button" className="nf-rm-x" aria-label="Close" onClick={onClose}><X size={16} /></button>
        </div>
        <div className="nf-rm-bar">
          <label className="nf-rm-field"><span>From</span><input type="date" onClick={openPicker} value={from} max={to} onChange={e => setFrom(e.target.value)} /></label>
          <label className="nf-rm-field"><span>To</span><input type="date" onClick={openPicker} value={to} min={from} max={todayIsoDate()} onChange={e => setTo(e.target.value)} /></label>
          <button type="button" onClick={run} disabled={loading} className="nf-rm-run">
            {loading ? 'Running…' : 'Run'}
          </button>
          <div style={{ flex: 1 }} />
          <button type="button" onClick={exportExcel} disabled={rows.length === 0} className="nf-rm-export">
            Export Excel
          </button>
        </div>
        <div className="nf-rm-body">
          {loading ? (
            <div className="nf-rm-empty">Generating report…</div>
          ) : rows.length === 0 ? (
            <div className="nf-rm-empty">No data available for the selected date range.</div>
          ) : (
            <table className="nf-rm-table">
              <thead>
                <tr>
                  {['Employee', 'Designation', 'On-Time Days', 'Expected Working Days', 'Percentage'].map(h => (
                    <th key={h}>{h}</th>
                  ))}
                </tr>
              </thead>
              <tbody>
                {rows.map((r, i) => (
                  <tr key={i}>
                    <td>{r.fullName ?? '-'}</td>
                    <td>{r.designationName ?? '-'}</td>
                    <td>{r.onTimeDays}</td>
                    <td>{r.expectedWorkingDays}</td>
                    <td>{r.percentage.toFixed(1)}%</td>
                  </tr>
                ))}
              </tbody>
            </table>
          )}
        </div>
      </div>
    </div>,
    document.body,
  );
}

/** Team Negligence Report - reuses attendanceApi.teamNegligence's three panels (same calculation as the Negligence tab); no second negligence calculation. */
function NegligenceReportModal({ card, token, onClose }: { card: ReportCardDef; token: string; onClose: () => void }) {
  const { showToast } = useToast();
  const { from, setFrom, to, setTo } = useTeamDateRange(30);
  const [data, setData] = useState<TeamNegligenceResponse | null>(null);
  const [loading, setLoading] = useState(false);

  async function run() {
    setLoading(true);
    try {
      setData(await attendanceApi.teamNegligence(from, to, token));
    } catch (e) {
      showToast('error', e instanceof Error ? e.message : 'Unable to generate the report. Please try again.');
    } finally {
      setLoading(false);
    }
  }

  const lateArrivals = data?.lateArrivals ?? [];
  const leastHoursWorked = data?.leastHoursWorked ?? [];
  const frequentBreaks = data?.frequentBreaks ?? [];
  const hasData = lateArrivals.length > 0 || leastHoursWorked.length > 0 || frequentBreaks.length > 0;

  function exportExcel() {
    if (!hasData) return;
    try {
      downloadExcel([
        { name: 'Late Arrivals', rows: lateArrivals.map(r => ({ 'Employee': r.fullName ?? '', 'Designation': r.designationName ?? '', 'Late Days': r.lateDays, 'Active Days': r.activeDays, 'Late %': r.latePct })) },
        { name: 'Least Hours Worked', rows: leastHoursWorked.map(r => ({ 'Employee': r.fullName ?? '', 'Designation': r.designationName ?? '', 'Avg Hours-Day': r.avgHoursPerDay, 'Hours Worked': r.hoursWorked })) },
        { name: 'Frequent Breaks', rows: frequentBreaks.map(r => ({ 'Employee': r.fullName ?? '', 'Designation': r.designationName ?? '', 'Total Breaks': r.totalBreakCount, 'Total Break Hours': r.totalBreakHours, 'Avg Breaks-Day': r.avgBreaksPerDay })) },
      ], reportFilename(card.title, from, to));
    } catch {
      showToast('error', 'Unable to download the report. Please try again.');
    }
  }

  // eslint-disable-next-line react-hooks/exhaustive-deps
  useEffect(() => { run(); }, []);

  function miniTable(title: string, headers: string[], body: React.ReactNode) {
    return (
      <div className="nf-rm-sect">
        <div className="nf-rm-sect-title">{title}</div>
        <table className="nf-rm-table">
          <thead>
            <tr>
              {headers.map(h => (
                <th key={h}>{h}</th>
              ))}
            </tr>
          </thead>
          <tbody>{body}</tbody>
        </table>
      </div>
    );
  }

  return createPortal(
    <div className="nf-rm-overlay" onClick={onClose}>
      <div className="nf-rm-dlg" style={{ maxWidth: 760 }} onClick={e => e.stopPropagation()}>
        <div className="nf-rm-head">
          <span className="nf-rm-ico">{(() => { const Ico = CARD_ICONS[card.key] ?? FileBarChart; return <Ico size={18} />; })()}</span>
          <div className="nf-rm-titles">
            <div className="nf-rm-title">{card.title}</div>
            <div className="nf-rm-sub">{card.description}</div>
          </div>
          <button type="button" className="nf-rm-x" aria-label="Close" onClick={onClose}><X size={16} /></button>
        </div>
        <div className="nf-rm-bar">
          <label className="nf-rm-field"><span>From</span><input type="date" onClick={openPicker} value={from} max={to} onChange={e => setFrom(e.target.value)} /></label>
          <label className="nf-rm-field"><span>To</span><input type="date" onClick={openPicker} value={to} min={from} max={todayIsoDate()} onChange={e => setTo(e.target.value)} /></label>
          <button type="button" onClick={run} disabled={loading} className="nf-rm-run">
            {loading ? 'Running…' : 'Run'}
          </button>
          <div style={{ flex: 1 }} />
          <button type="button" onClick={exportExcel} disabled={!hasData} className="nf-rm-export">
            Export Excel
          </button>
        </div>
        <div className="nf-rm-body">
          {loading ? (
            <div className="nf-rm-empty">Generating report…</div>
          ) : !hasData ? (
            <div className="nf-rm-empty">No data available for the selected date range.</div>
          ) : (
            <>
              {lateArrivals.length > 0 && miniTable('Late Arrivals', ['Employee', 'Designation', 'Late Days', 'Active Days', 'Late %'],
                lateArrivals.map((r, i) => (
                  <tr key={i}>
                    <td>{r.fullName ?? '-'}</td>
                    <td>{r.designationName ?? '-'}</td>
                    <td>{r.lateDays}</td>
                    <td>{r.activeDays}</td>
                    <td>{r.latePct.toFixed(1)}%</td>
                  </tr>
                )))}
              {leastHoursWorked.length > 0 && miniTable('Least Hours Worked', ['Employee', 'Designation', 'Avg Hours/Day', 'Hours Worked'],
                leastHoursWorked.map((r, i) => (
                  <tr key={i}>
                    <td>{r.fullName ?? '-'}</td>
                    <td>{r.designationName ?? '-'}</td>
                    <td>{r.avgHoursPerDay.toFixed(1)}</td>
                    <td>{r.hoursWorked.toFixed(1)}</td>
                  </tr>
                )))}
              {frequentBreaks.length > 0 && miniTable('Frequent Breaks', ['Employee', 'Designation', 'Total Breaks', 'Total Break Hours', 'Avg Breaks/Day'],
                frequentBreaks.map((r, i) => (
                  <tr key={i}>
                    <td>{r.fullName ?? '-'}</td>
                    <td>{r.designationName ?? '-'}</td>
                    <td>{r.totalBreakCount}</td>
                    <td>{r.totalBreakHours.toFixed(1)}</td>
                    <td>{r.avgBreaksPerDay.toFixed(1)}</td>
                  </tr>
                )))}
            </>
          )}
        </div>
      </div>
    </div>,
    document.body,
  );
}

function cardIsAvailable(c: ReportCardDef): boolean {
  return !!c.reportType || c.kind === 'attendance' || c.kind === 'punctuality' || c.kind === 'negligence';
}

const CARD_ICONS: Record<string, LucideIcon> = {
  'reg-summary': ClipboardCheck, 'mobile-location': MapPin, overtime: Clock, 'partial-day': Hourglass,
  'remote-clockins': Repeat, 'shift-weeklyoff': CalendarClock, 'web-clockins': LogIn,
  'web-clockins-forgot': LogIn, 'wfh-od': Home, 'attendance-summary': CalendarCheck, 'punctuality-summary': Timer,
  'negligence-summary': AlertTriangle,
};
const CATEGORY_ICONS: Record<string, LucideIcon> = {
  'Reports Home': LayoutGrid, 'Attendance Request Reports': ClipboardCheck, 'Attendance Reports': CalendarCheck,
  'Punctuality Reports': Timer, 'Negligence Reports': AlertTriangle, 'Scheduled reports': CalendarClock,
};

/** Request reports cover the organisation for reports:VIEW:ALL, like the endpoint behind them; the team ones are always direct reports. */
export function reportScopeLabel(card: Pick<ReportCardDef, 'kind'>, organisation: boolean): string {
  return organisation && (!card.kind || card.kind === 'attendance-request') ? 'Whole organisation' : 'Your direct reports';
}

export function ReportsTab({ token, organisation = false, hasReports = true }: {
  token: string;
  /** The caller sees the request reports for everyone. */
  organisation?: boolean;
  /** False for an organisation-wide viewer with no direct reports: the direct-report libraries would always be empty. */
  hasReports?: boolean;
}) {
  const { showToast } = useToast();
  // ?category=… opens straight into a specific report library (ONEHR - My Team AI access), the
  // same deep-link pattern MyTeamPage's own ?tab= already uses - falls back to the original
  // default when absent or unrecognised, so an ordinary /my-team?tab=reports visit is unaffected.
  const [searchParams] = useSearchParams();
  const [category, setCategory] = useState(() => {
    const fromParam = searchParams.get('category');
    return fromParam && REPORT_CATEGORIES.includes(fromParam) ? fromParam : 'Attendance Request Reports';
  });
  const categories = hasReports ? REPORT_CATEGORIES : REPORT_CATEGORIES.filter(c => !DIRECT_REPORT_CATEGORIES.includes(c));
  const [search, setSearch] = useState('');
  const [runningCard, setRunningCard] = useState<ReportCardDef | null>(null);

  const q = search.trim().toLowerCase();
  const categoryCards = REPORT_CATEGORY_CARDS[category] ?? [];
  const filteredCards = categoryCards.filter(c => !q || c.title.toLowerCase().includes(q));
  const readyCount = categoryCards.filter(cardIsAvailable).length;
  const CatIcon = CATEGORY_ICONS[category] ?? FileBarChart;

  function openCard(card: ReportCardDef) {
    if (!cardIsAvailable(card)) {
      showToast('error', card.blockedReason ?? 'Not available yet.');
      return;
    }
    setRunningCard({ ...card, description: `${card.description} Covers: ${reportScopeLabel(card, organisation).toLowerCase()}.` });
  }

  return (
    <div className="nf-rp">
      <div className="nf-rp-grid nf-grid-side-collapse">
        <nav className="nf-rp-side" aria-label="Report categories">
          {categories.map(cat => {
            const Ico = CATEGORY_ICONS[cat] ?? FileBarChart;
            const n = (REPORT_CATEGORY_CARDS[cat] ?? []).length;
            return (
              <button type="button" key={cat} onClick={() => setCategory(cat)} className={category === cat ? 'nf-rp-cat is-on' : 'nf-rp-cat'}>
                <Ico size={15} />
                <span>{cat}</span>
                {n > 0 && <b>{n}</b>}
              </button>
            );
          })}
        </nav>
        <div className="nf-rp-main">
          <div className="nf-rp-head">
            <span className="nf-rp-ico"><CatIcon size={17} /></span>
            <div className="nf-rp-title">
              <span>{category}</span>
              <small>{categoryCards.length === 0 ? 'Nothing here yet' : `${readyCount} of ${categoryCards.length} reports ready to download`}</small>
            </div>
            <div className="nf-filter-search nf-rp-search">
              <Search size={13} />
              <input value={search} onChange={e => setSearch(e.target.value)} placeholder="Search reports…" />
            </div>
          </div>
          <div className="nf-rp-body">
            {category === 'Scheduled reports' ? (
              <div className="nf-rp-empty"><CalendarClock size={22} />Not available yet.</div>
            ) : filteredCards.length === 0 ? (
              <div className="nf-rp-empty"><Search size={22} />No reports match your search.</div>
            ) : (
              <div className="nf-rp-cards">
                {filteredCards.map(c => {
                  const ok = cardIsAvailable(c);
                  const Ico = CARD_ICONS[c.key] ?? FileBarChart;
                  return (
                    <div key={c.key} role="button" tabIndex={0} onClick={() => openCard(c)}
                      onKeyDown={e => { if (e.key === 'Enter' || e.key === ' ') { e.preventDefault(); openCard(c); } }}
                      className={ok ? 'nf-rp-card' : 'nf-rp-card is-soon'}>
                      <div className="nf-rp-card-top">
                        <span className="nf-rp-card-ico"><Ico size={17} /></span>
                        {ok ? <span className="nf-rp-go"><ArrowUpRight size={14} /></span> : <span className="nf-rp-soon">Coming soon</span>}
                      </div>
                      <div className="nf-rp-card-title">{c.title}</div>
                      <div className="nf-rp-card-desc">{c.description}</div>
                      {ok && <div style={{ fontSize: 11, fontWeight: 600, color: 'var(--txt-mut)' }}>Covers: {reportScopeLabel(c, organisation)}</div>}
                      {ok && <div className="nf-rp-card-cta">Run report</div>}
                    </div>
                  );
                })}
              </div>
            )}
          </div>
        </div>
      </div>
      {runningCard?.kind === 'attendance' && <AttendanceReportModal card={runningCard} token={token} onClose={() => setRunningCard(null)} />}
      {runningCard?.kind === 'punctuality' && <PunctualityReportModal card={runningCard} token={token} onClose={() => setRunningCard(null)} />}
      {runningCard?.kind === 'negligence' && <NegligenceReportModal card={runningCard} token={token} onClose={() => setRunningCard(null)} />}
      {runningCard && (!runningCard.kind || runningCard.kind === 'attendance-request') && <ReportRunModal card={runningCard} token={token} onClose={() => setRunningCard(null)} />}
    </div>
  );
}

/* ── "Appreciate your lead" / peer kudos (ONEHR-73) ── */
export interface KudosTarget { userId: string; name: string; }

export function AppreciateButton({ label, onClick, size = 'normal' }: { label: string; onClick: () => void; size?: 'normal' | 'small' }) {
  const small = size === 'small';
  return (
    <button onClick={onClick} style={{
      display: 'flex', alignItems: 'center', justifyContent: 'center', gap: small ? 5 : 6,
      fontSize: small ? 11.5 : 12.5, fontWeight: small ? 600 : 700, whiteSpace: 'nowrap', cursor: 'pointer',
      color: small ? 'var(--txt-mut)' : '#fff',
      background: small ? 'var(--raised2)' : 'var(--brand)',
      border: 'none', borderRadius: small ? 6 : 8, padding: small ? '6px 10px' : '9px 14px',
    }}>
      <Sparkles size={small ? 12 : 14} /> {label}
    </button>
  );
}

const KUDOS_CATEGORIES = ['Great Work', 'Teamwork', 'Leadership', 'Extra Mile'];

export function KudosModal({ target, token, onClose }: { target: KudosTarget | null; token: string; onClose: () => void }) {
  const { showToast } = useToast();
  const [category, setCategory] = useState<string | null>(null);
  const [note, setNote] = useState('');
  const [sending, setSending] = useState(false);

  useEffect(() => {
    if (target) { setCategory(null); setNote(''); setSending(false); }
  }, [target]);

  if (!target) return null;

  async function send() {
    if (!category || !target) return;
    setSending(true);
    try {
      await kudosApi.send({ toUserId: target.userId, category, note: note.trim() || undefined }, token);
      showToast('success', `🎉 Kudos sent to ${target.name}`);
      onClose();
    } catch (e) {
      showToast('error', e instanceof Error ? e.message : 'Could not send kudos');
      setSending(false);
    }
  }

  return createPortal(
    <div className="nf-rm-overlay" onClick={onClose}>
      <div className="nf-rm-dlg" style={{ maxWidth: 480 }} onClick={e => e.stopPropagation()}>
        <div className="nf-rm-head">
          <Avatar userId={target.userId} name={target.name} size={36} />
          <div className="nf-rm-titles">
            <div className="nf-pm-kicker">Appreciating</div>
            <div className="nf-rm-title">{target.name}</div>
          </div>
          <button type="button" className="nf-rm-x" aria-label="Close" onClick={onClose}><X size={16} /></button>
        </div>
        <div className="nf-pm-body">
          <div>
            <div className="nf-pm-sec">What for?</div>
            <div className="nf-pm-choices">
              {KUDOS_CATEGORIES.map(c => (
                <button type="button" key={c} onClick={() => setCategory(c)} className={category === c ? 'nf-pm-choice is-on' : 'nf-pm-choice'}>{c}</button>
              ))}
            </div>
          </div>
          <div>
            <div className="nf-pm-sec">Note (optional)</div>
            <textarea
              value={note}
              onChange={e => setNote(e.target.value)}
              placeholder="e.g. Thanks for jumping on the prod issue last night, huge help!"
              className="nf-pm-area"
            />
          </div>
          <button type="button" onClick={send} disabled={!category || sending} className="nf-pm-send">
            {sending ? 'Sending…' : 'Send Kudos'}
          </button>
        </div>
      </div>
    </div>,
    document.body,
  );
}

/* ── My Team: Peers view (ONEHR-73) ── employee-facing, scoped to colleagues who currently
 * share the caller's manager, not direct reports. Self-contained: fetches its own data so it
 * doesn't disturb MyTeamPage's existing (manager-facing) state below. */
function PeersView({ token }: { token: string }) {
  // Business-zone date (not the UTC-derived todayIsoDate) - the backend roster is keyed on the
  // org business day, and a UTC date is still "yesterday" before 05:30 IST.
  const today = businessTodayIsoDate();
  const user = useAuthStore(s => s.user);
  const role = toShellRole(user?.role);

  const [peers, setPeers] = useState<DirectoryEntry[]>([]);
  const [todayRecords, setTodayRecords] = useState<AttendanceRecord[]>([]);
  const [todayLeave, setTodayLeave] = useState<LeaveRequestRecord[]>([]);
  const [loading, setLoading] = useState(true);

  const [viewDate, setViewDate] = useState(() => { const t = new Date(); return new Date(t.getFullYear(), t.getMonth(), 1); });
  const [monthAttendance, setMonthAttendance] = useState<AttendanceRecord[]>([]);
  const [monthLeave, setMonthLeave] = useState<LeaveRequestRecord[]>([]);
  const [holidays, setHolidays] = useState<HolidayRow[]>([]);
  // See the manager-facing Team calendar's own note on TEAM_CALENDAR_PAGE_SIZE - same reasoning,
  // just for the project-team roster instead of direct reports.
  const [calendarPage, setCalendarPage] = useState(0);

  const [search, setSearch] = useState('');
  const [kudosTarget, setKudosTarget] = useState<KudosTarget | null>(null);
  const [manager, setManager] = useState<KudosTarget | null>(null);
  const [viewingEmployeeDetails, setViewingEmployeeDetails] = useState<DirectoryEntry | null>(null);
  const [showAllNotIn, setShowAllNotIn] = useState(false);
  const [kpiModal, setKpiModal] = useState<null | 'onTime' | 'late' | 'wfh' | 'remote'>(null);
  const [todayWfh, setTodayWfh] = useState<AttendanceRequestRecord[]>([]);
  const [monthWfh, setMonthWfh] = useState<AttendanceRequestRecord[]>([]);

  useEffect(() => {
    directoryApi.myPeers(token).then(setPeers).catch(() => setPeers([]));
    directoryApi.myManager(token)
      // No manager comes back as an empty 200 body (→ {}), not just 204/null - hence `m?.userId`.
      .then(m => setManager(m?.userId ? { userId: m.userId, name: m.fullName } : null))
      .catch(() => setManager(null));
  }, [token]);

  useEffect(() => {
    const load = () => attendanceApi.peers(today, token).then(setTodayRecords).catch(() => setTodayRecords([])).finally(() => setLoading(false));
    load();
    return refetchOnFocus(load);
  }, [token, today]);

  useEffect(() => {
    leaveApi.peers(today, today, token).then(setTodayLeave).catch(() => setTodayLeave([]));
  }, [token, today]);

  useEffect(() => {
    attendanceRequestApi.peerApprovedWfh(today, today, token).then(setTodayWfh).catch(() => setTodayWfh([]));
  }, [token, today]);

  useEffect(() => {
    holidaysApi.listForMyLocation(token).then(setHolidays).catch(() => setHolidays([]));
  }, [token]);

  useEffect(() => {
    const year = viewDate.getFullYear(), month = viewDate.getMonth();
    const from = toISODate(year, month, 1);
    const to = toISODate(year, month, daysInMonth(year, month));
    Promise.all([
      attendanceApi.peersMonth(from, to, token).catch(() => []),
      leaveApi.peers(from, to, token).catch(() => []),
      attendanceRequestApi.peerApprovedWfh(from, to, token).catch(() => []),
    ]).then(([att, lv, wfh]) => { setMonthAttendance(att); setMonthLeave(lv); setMonthWfh(wfh); });
  }, [token, viewDate]);

  const attendanceByEmployee = useMemo(() => new Map(todayRecords.map(r => [r.employeeUserId, r])), [todayRecords]);
  const onLeaveToday = useMemo(() => new Map(todayLeave.map(l => [l.employeeUserId, l])), [todayLeave]);

  interface PeerRow { peer: DirectoryEntry; status: RosterStatus; leaveTypeName: string | undefined; }
  const peerRows: PeerRow[] = useMemo(() => peers.map(p => {
    const record = attendanceByEmployee.get(p.userId);
    const onLeave = onLeaveToday.get(p.userId);
    const status: RosterStatus = onLeave ? 'LEAVE' : !record?.checkInAt ? 'NOT_IN_YET' : !record.checkOutAt ? 'IN' : 'OUT';
    return { peer: p, status, leaveTypeName: onLeave?.leaveTypeName };
  }), [peers, attendanceByEmployee, onLeaveToday]);

  const notInYet = peerRows.filter(r => r.status === 'NOT_IN_YET');
  const onLeaveList = peerRows.filter(r => r.status === 'LEAVE');
  // Employee lists first, counts derived from their length - so a KPI card's modal can never
  // show a different set of people than the number printed on the card (ONEHR-334).
  const onTimeEmployees = useMemo(() => todayRecords.filter(r => r.status === 'PRESENT').map(r => ({ userId: r.employeeUserId, fullName: r.fullName })), [todayRecords]);
  const lateEmployees = useMemo(() => todayRecords.filter(r => r.status === 'LATE').map(r => ({ userId: r.employeeUserId, fullName: r.fullName })), [todayRecords]);
  const remoteClockInEmployees = useMemo(() => todayRecords.filter(r => r.source === 'WEB_REMOTE').map(r => ({ userId: r.employeeUserId, fullName: r.fullName })), [todayRecords]);
  const wfhOnDutyEmployees = useMemo(() => wfhPeopleFrom(todayWfh), [todayWfh]);
  const onTimeCount = onTimeEmployees.length;
  const lateCount = lateEmployees.length;
  const remoteClockInCount = remoteClockInEmployees.length;
  const wfhOnDutyCount = wfhOnDutyEmployees.length;

  const filteredPeers = peerRows.filter(r => {
    const q = search.trim().toLowerCase();
    return !q
      || r.peer.fullName.toLowerCase().includes(q)
      || (r.peer.departmentName ?? '').toLowerCase().includes(q)
      || (r.peer.designationName ?? '').toLowerCase().includes(q);
  });

  const OVERFLOW_LIMIT = 6;

  // ── Redesigned presentation (UI only) - derived from the same state/data as above ──
  const members: MemberRow[] = useMemo(() => peerRows.map(r => ({
    userId: r.peer.userId, fullName: r.peer.fullName, designation: r.peer.designationName,
    department: r.peer.departmentName, active: r.peer.active, status: r.status,
  })), [peerRows]);
  const teamMetrics: TeamMetrics = useMemo(() => ({
    total: peerRows.length,
    checkedIn: peerRows.filter(r => r.status === 'IN' || r.status === 'OUT').length,
    onLeave: onLeaveList.length,
    notIn: notInYet.length,
    loading,
  }), [peerRows, onLeaveList, notInYet, loading]);
  const monthWfhKeys = useMemo(() => wfhDayKeysFrom(monthWfh), [monthWfh]);
  const dayCtx = useMemo(() => buildDayContext({
    today, holidays, leaves: monthLeave, wfhKeys: monthWfhKeys, attendance: monthAttendance,
  }), [today, holidays, monthLeave, monthWfhKeys, monthAttendance]);
  const monthSummary = useMemo(() => summarizeMonth(members, viewDate, dayCtx), [members, viewDate, dayCtx]);
  const quickActions = useMemo(() => buildQuickActions(role, { reportsTab: false }), [role]);
  const renderAvatar: AvatarRenderer = (id, name, size) => <Avatar userId={id} name={name} size={size} />;


  return (
    <div className="mt-root">
      <MyTeamHero userName={user?.fullName} memberLabel="Project Team Members" metrics={teamMetrics}
        subtitle="Here's a quick overview of your project team's attendance and activity today." />


      {/* Reporting manager - "Appreciate your lead" */}
      {manager && (
        <div style={{ ...panelStyle, marginBottom: 20, padding: '14px 18px', display: 'flex', alignItems: 'center', gap: 12, flexWrap: 'wrap' }}>
          <Avatar userId={manager.userId} name={manager.name} size={38} />
          <div style={{ flex: 1, minWidth: 160 }}>
            <div style={{ fontSize: 10.5, fontWeight: 700, color: 'var(--txt-dim)', textTransform: 'uppercase', letterSpacing: '.05em' }}>Your reporting manager</div>
            <div style={{ fontSize: 14, fontWeight: 700, color: 'var(--txt)', fontFamily: 'Inter, sans-serif' }}>{manager.name}</div>
          </div>
          <AppreciateButton label="Appreciate your lead" onClick={() => setKudosTarget(manager)} />
        </div>
      )}

      <div className="mt-trio">
        <TeamStatusCard metrics={teamMetrics} memberLabel="project team members" />
        <AttendanceSummaryCard summary={monthSummary} loading={loading} monthLabel={viewDate.toLocaleDateString('en-US', { month: 'long', year: 'numeric' })} />
        <QuickActionsCard actions={quickActions} />
      </div>

      <TeamCalendarPanel
        subtitle="Attendance status for your project team" memberHeader="Teammate" members={members}
        viewDate={viewDate} onMonthChange={setViewDate} ctx={dayCtx} renderAvatar={renderAvatar}
        page={calendarPage} onPageChange={setCalendarPage} pageSize={TEAM_CALENDAR_PAGE_SIZE} />

      <MemberGridSection
        title={`Project Team (${filteredPeers.length})`}
        subtitle="Avatar, designation, live status, location, department and email, find and reach a teammate without leaving this page."
        search={search} onSearch={setSearch} searchPlaceholder="Search by name, designation, or department…"
      >
        <MemberGrid empty={
          loading ? 'Loading…'
            : peers.length === 0 ? "No project team members found. You don't currently share a manager with anyone else in the system."
            : filteredPeers.length === 0 ? 'No one matches this filter.' : undefined
        }>
          {filteredPeers.map(row => {
            const employment = prettyEmploymentType(row.peer.employmentType);
            return (
              <MemberCard
                key={row.peer.userId}
                avatar={<Avatar userId={row.peer.userId} name={row.peer.fullName} size={44} />}
                name={row.peer.fullName} designation={row.peer.designationName} active={row.peer.active} status={row.status}
                tags={<>
                  {row.peer.departmentName && <Pill>{row.peer.departmentName}</Pill>}
                  {employment && <Pill tone="ok">{employment}</Pill>}
                  {row.status === 'LEAVE' && row.leaveTypeName && <Pill tone="leave">{row.leaveTypeName}</Pill>}
                </>}
                extras={<>
                  {row.peer.locationName && (
                    <div style={{ display: 'flex', alignItems: 'center', gap: 6, fontSize: 11.5, color: 'var(--txt-mut)' }}>
                      <MapPin size={11} /> {row.peer.locationName}
                    </div>
                  )}
                  <div style={{ display: 'flex', alignItems: 'center', gap: 6, fontSize: 11.5, color: 'var(--txt-mut)', overflow: 'hidden' }}>
                    <Mail size={11} style={{ flexShrink: 0 }} />
                    <a href={`mailto:${row.peer.email}`} style={{ color: 'var(--txt-mut)', textDecoration: 'none', overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>{row.peer.email}</a>
                  </div>
                </>}
                secondaryAction={row.peer.active && row.peer.email !== user?.email && (
                  <AppreciateButton label="Appreciate" size="small" onClick={() => setKudosTarget({ userId: row.peer.userId, name: row.peer.fullName })} />
                )}
              />
            );
          })}
        </MemberGrid>
      </MemberGridSection>


      {/* KPI row - fixed 4-column grid (not auto-fit) so 4 cards always fill one row evenly,
       * instead of auto-fit computing more tracks than there are cards and leaving a gap.
       * On mobile (see .nf-kpi-scroll in index.css) this becomes a horizontally scrollable
       * row of fixed-width cards instead of squeezing all 4 into the narrow viewport. */}
      <div className="nf-kpi-scroll" style={{ display: 'grid', gridTemplateColumns: 'repeat(4, 1fr)', gap: 14, marginBottom: 20 }}>
        <KpiCard icon={<CheckCircle2 size={14} />} iconColor="var(--ok)" label="Employees on time" value={loading ? '…' : onTimeCount} note="arrived on schedule" onClick={onTimeCount > 0 ? () => setKpiModal('onTime') : undefined} />
        <KpiCard icon={<Clock size={14} />} iconColor="var(--warn)" label="Late arrivals" value={loading ? '…' : lateCount} note={lateCount > 0 ? 'arrived late today' : 'none today'} onClick={lateCount > 0 ? () => setKpiModal('late') : undefined} />
        <KpiCard icon={<Home size={14} />} iconColor="var(--info)" label="WFH / On duty" value={loading ? '…' : wfhOnDutyCount} note="remote or hybrid today" onClick={wfhOnDutyCount > 0 ? () => setKpiModal('wfh') : undefined} />
        <KpiCard icon={<MapPin size={14} />} iconColor="var(--txt-mut)" label="Remote clock-ins" value={loading ? '…' : remoteClockInCount} note="via Web Clock-In today" onClick={remoteClockInCount > 0 ? () => setKpiModal('remote') : undefined} />
      </div>
      {kpiModal && (
        <KpiEmployeesModal
          title={kpiModal === 'onTime' ? 'Employees On Time' : kpiModal === 'late' ? 'Late Arrivals' : kpiModal === 'wfh' ? 'WFH / On Duty' : 'Remote Clock-ins'}
          description={
            kpiModal === 'onTime' ? `${onTimeCount} employee${onTimeCount === 1 ? '' : 's'} arrived on schedule today`
              : kpiModal === 'late' ? `${lateCount} employee${lateCount === 1 ? '' : 's'} arrived late today`
              : kpiModal === 'wfh' ? `${wfhOnDutyCount} employee${wfhOnDutyCount === 1 ? '' : 's'} remote or hybrid today`
              : `${remoteClockInCount} employee${remoteClockInCount === 1 ? '' : 's'} clocked in via Web Clock-In today`
          }
          people={kpiModal === 'onTime' ? onTimeEmployees : kpiModal === 'late' ? lateEmployees : kpiModal === 'wfh' ? wfhOnDutyEmployees : remoteClockInEmployees}
          onClose={() => setKpiModal(null)}
        />
      )}

      {/* Who's on leave / Not in yet */}
      <div className="nf-grid-2col-collapse" style={{ display: 'grid', gridTemplateColumns: '1fr 1fr', gap: 14, marginBottom: 20 }}>
        <LeaveTodayPanel
          emptyText="No one on your project team is on leave today."
          rows={onLeaveList.map(r => ({ key: r.peer.userId, userId: r.peer.userId, name: r.peer.fullName, leaveType: r.leaveTypeName ?? '', active: r.peer.active }))}
        />
        <NotInYetPanel
          variant="chips"
          limit={OVERFLOW_LIMIT}
          loading={loading}
          emptyText="Everyone's checked in."
          people={notInYet.map(r => ({ userId: r.peer.userId, name: r.peer.fullName }))}
          onPick={userId => { const row = notInYet.find(r => r.peer.userId === userId); if (row) setViewingEmployeeDetails(row.peer); }}
          onViewAll={() => setShowAllNotIn(true)}
        />
      </div>
      {viewingEmployeeDetails && <EmployeeDetailsModal entry={viewingEmployeeDetails} onClose={() => setViewingEmployeeDetails(null)} />}
      {showAllNotIn && (
        <NotInYetListModal
          people={notInYet.map(r => ({ userId: r.peer.userId, fullName: r.peer.fullName }))}
          onSelect={userId => {
            const row = notInYet.find(r => r.peer.userId === userId);
            if (row) setViewingEmployeeDetails(row.peer);
            setShowAllNotIn(false);
          }}
          onClose={() => setShowAllNotIn(false)}
        />
      )}

      <KudosModal target={kudosTarget} token={token} onClose={() => setKudosTarget(null)} />
    </div>
  );
}

/* ══ Regularize & Cancel Penalties ══ */
const PENALTY_STATUS_STYLE: Record<AttendancePenaltyStatus, { bg: string; fg: string }> = {
  PENDING_REVIEW: { bg: 'rgba(228,55,61,.15)', fg: 'var(--risk)' },
  APPLIED: { bg: 'rgba(228,55,61,.15)', fg: 'var(--risk)' },
  CANCELLED: { bg: 'var(--raised2)', fg: 'var(--txt-dim)' },
  REVERSED: { bg: 'rgba(76,141,214,.16)', fg: 'var(--info)' },
  NOT_PENALIZED: { bg: 'var(--raised2)', fg: 'var(--txt-mut)' },
};

function PenaltyStatusBadge({ status }: { status: AttendancePenaltyStatus }) {
  const s = PENALTY_STATUS_STYLE[status];
  return (
    <span style={{ display: 'inline-flex', alignItems: 'center', gap: 5, fontSize: 11.5, fontWeight: 600, padding: '4px 9px 4px 7px', borderRadius: 20, background: s.bg, color: s.fg, whiteSpace: 'nowrap' }}>
      <span style={{ width: 6, height: 6, borderRadius: '50%', background: s.fg, flexShrink: 0 }} />
      {PENALTY_STATUS_LABEL[status]}
    </span>
  );
}

// Discrepancy identifiers (ExceptionType constants). Late Arrival, Early Going, Excess Break and Missing
// Punch rows also appear un-penalized (status NOT_PENALIZED) - see AttendancePenaltyService#list.
const DISCREPANCY_TYPE_OPTIONS = ['NO_ATTENDANCE', 'WORK_HOURS_SHORTAGE', 'LATE_ARRIVAL', 'EARLY_DEPARTURE', 'EXCESS_BREAK', 'MISSING_PUNCH'];
const DISCREPANCY_TYPE_LABEL: Record<string, string> = {
  NO_ATTENDANCE: 'No Attendance', WORK_HOURS_SHORTAGE: 'Work Hours Shortage', LATE_ARRIVAL: 'Late Arrival',
  EARLY_DEPARTURE: 'Early Going', EXCESS_BREAK: 'Excess Break', MISSING_PUNCH: 'Missing Punch',
};

function fmtDateTimeShort(iso?: string | null) {
  if (!iso) return '-';
  return new Date(iso).toLocaleString('en-IN', { day: 'numeric', month: 'short', hour: '2-digit', minute: '2-digit' });
}

/** Read-only - reuses the same regularization data every other approval screen shows. */
function RegularizationHistoryModal({ employeeUserId, employeeName, attendanceDate, token, onClose }: {
  employeeUserId: string; employeeName: string; attendanceDate: string; token: string; onClose: () => void;
}) {
  const { showToast } = useToast();
  const [records, setRecords] = useState<RegularizationRecord[] | null>(null);

  useEffect(() => {
    penaltiesApi.regularizationHistory(employeeUserId, attendanceDate, token)
      .then(setRecords)
      .catch(e => { showToast('error', e instanceof Error ? e.message : 'Failed to load history'); setRecords([]); });
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [employeeUserId, attendanceDate, token]);

  return (
    <div style={overlayStyle} onClick={onClose}>
      <div style={{ ...modalStyle, maxWidth: 520 }} onClick={e => e.stopPropagation()}>
        <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', padding: 18, borderBottom: '1px solid var(--line)' }}>
          <div>
            <div style={{ fontWeight: 700, fontFamily: 'Inter, sans-serif', color: 'var(--txt)' }}>Regularization History</div>
            <div style={{ fontSize: 12, color: 'var(--txt-mut)', marginTop: 2 }}>{employeeName} · {fmtDateShort(attendanceDate)}</div>
          </div>
          <button onClick={onClose} style={{ background: 'none', border: 'none', cursor: 'pointer', color: 'var(--txt-mut)', padding: 5, borderRadius: 6 }}><X size={16} /></button>
        </div>
        <div style={{ maxHeight: 420, overflowY: 'auto' }}>
          {records === null ? (
            <div style={{ padding: 18, fontSize: 12.5, color: 'var(--txt-dim)' }}>Loading…</div>
          ) : records.length === 0 ? (
            <div style={{ padding: 18, fontSize: 12.5, color: 'var(--txt-dim)' }}>No regularization requests on file for this date.</div>
          ) : records.map(r => (
            <div key={r.id} style={{ padding: '14px 18px', borderBottom: '1px solid var(--line)', display: 'flex', flexDirection: 'column', gap: 6 }}>
              <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 8 }}>
                <span style={{ fontSize: 12.5, fontWeight: 600, color: 'var(--txt)' }}>{r.status.replace('_', ' ')}</span>
                <span style={{ fontSize: 11, color: 'var(--txt-dim)' }}>Filed {fmtDateTimeShort(r.createdAt)}</span>
              </div>
              <div style={{ fontSize: 12, color: 'var(--txt-mut)' }}>{r.reason}</div>
              {r.requestedCheckIn && <Row label="Requested check-in" value={fmtTime(r.requestedCheckIn)} />}
              {r.requestedCheckOut && <Row label="Requested check-out" value={fmtTime(r.requestedCheckOut)} />}
              {r.reviewedByName && <Row label="Reviewed by" value={r.reviewedByName} />}
              {r.reviewComment && <Row label="Comment" value={r.reviewComment} />}
            </div>
          ))}
        </div>
      </div>
    </div>
  );
}

export function PenaltiesTab({ token }: { token: string }) {
  const { showToast } = useToast();
  const { from, setFrom, to, setTo } = useTeamDateRange(30);
  const [rows, setRows] = useState<PenaltyRow[]>([]);
  const [loading, setLoading] = useState(true);
  const [status, setStatus] = useState<AttendancePenaltyStatus | ''>('');
  const [discrepancyType, setDiscrepancyType] = useState('');
  const [department, setDepartment] = useState('');
  const [location, setLocation] = useState('');
  const [search, setSearch] = useState('');
  const [selected, setSelected] = useState<Set<string>>(new Set());
  const [cancelOpen, setCancelOpen] = useState(false);
  const [cancelReason, setCancelReason] = useState('');
  const [cancelBusy, setCancelBusy] = useState(false);
  const [lastResult, setLastResult] = useState<{ succeeded: number; failures: { label: string; reason: string }[] } | null>(null);
  const [historyFor, setHistoryFor] = useState<PenaltyRow | null>(null);
  // Cancelling is a write - POST /attendance/penalties/cancel needs attendance:EDIT:TEAM (V234),
  // seeded to the same Manager/HR Admin/Super Admin holders as viewing, so only a custom role
  // granted view-only loses the action.
  const canCancel = hasPermission(useAuthStore(s => s.permissions), 'attendance', 'EDIT', 'TEAM');

  // Department/location option lists - sourced from the Org master data (Super Admin
  // configuration), same as SuperAdminRegularizationPage/PenalizationPolicyAllocationSection,
  // rather than the manager-scoped Employee Assignments lookups endpoint, so HR Admin/Manager
  // see every active configured department/location, not just those on the manager's current
  // direct reports.
  const [departments, setDepartments] = useState<DepartmentRow[]>([]);
  const [locations, setLocations] = useState<LocationRow[]>([]);
  useEffect(() => {
    orgApi.listDepartments(token).then(setDepartments).catch(() => {});
    orgApi.listLocations(token).then(setLocations).catch(() => {});
  }, [token]);

  const filters: PenaltyFilters = useMemo(() => ({
    from, to,
    status: status || undefined,
    discrepancyType: discrepancyType || undefined,
    department: department.trim() || undefined,
    location: location.trim() || undefined,
    search: search.trim() || undefined,
  }), [from, to, status, discrepancyType, department, location, search]);

  function reload() {
    setLoading(true);
    return penaltiesApi.list(filters, token)
      .then(r => { setRows(r); setSelected(new Set()); })
      .catch(e => showToast('error', e instanceof Error ? e.message : 'Failed to load penalties'))
      .finally(() => setLoading(false));
  }

  // eslint-disable-next-line react-hooks/exhaustive-deps
  useEffect(() => { reload(); }, [token, filters]);

  // HR Revert (penalization:REVERT:ALL): waive an applied penalty / reinstate a cancelled one, from its recorded state.
  const penaltyRevert = useRecordRevert('penalization', 'PENALTY', rows.map(r => r.id), () => { void reload(); });

  function toggleSelect(id: string) {
    setSelected(prev => {
      const next = new Set(prev);
      if (next.has(id)) next.delete(id); else next.add(id);
      return next;
    });
  }
  const cancellableRows = rows.filter(r => r.cancellable);
  function toggleSelectAll() {
    setSelected(prev => prev.size === cancellableRows.length
      ? new Set()
      : new Set(cancellableRows.map(r => r.id)));
  }

  async function submitCancel() {
    if (!cancelReason.trim() || selected.size === 0) return;
    setCancelBusy(true);
    try {
      const result = await penaltiesApi.cancel(Array.from(selected), cancelReason.trim(), token);
      showToast(result.failed.length === 0 ? 'success' : 'error',
        `${result.succeededIds.length} cancelled${result.failed.length ? `, ${result.failed.length} failed` : ''}`);
      setLastResult({
        succeeded: result.succeededIds.length,
        failures: result.failed.map(f => ({ label: rows.find(r => r.id === f.id)?.fullName ?? f.id, reason: f.reason })),
      });
      setCancelOpen(false);
      setCancelReason('');
      await reload();
    } catch (e) {
      showToast('error', e instanceof Error ? e.message : 'Cancellation failed');
    } finally {
      setCancelBusy(false);
    }
  }

  const counts = countPenalties(rows);
  return (
    <div className="nf-mt-tab" style={{ display: 'flex', flexDirection: 'column', gap: 16 }}>
      <PenaltyDisputesPanel />
      {!loading && (
        <TabTiles items={[
          { icon: <Gavel size={18} />, label: 'Total records', value: rows.length, sub: 'For these filters', accent: 'var(--brand)' },
          { icon: <ShieldAlert size={18} />, label: 'Applied', value: counts.applied, sub: 'Penalty deducted', accent: 'var(--risk)' },
          { icon: <Ban size={18} />, label: 'Cancelled', value: counts.waived, sub: 'Cancelled or reversed', accent: 'var(--ok)' },
          { icon: <Hourglass size={18} />, label: 'Not penalized', value: counts.notPenalized, sub: 'Incident only, nothing deducted', accent: 'var(--warn)' },
        ]} />
      )}
    <div style={panelStyle}>
      <div style={panelHeadStyle}>
        <span style={panelTitleStyle}>Regularize &amp; Cancel Penalties</span>
        <span style={panelCountStyle}>{rows.length} {rows.length === 1 ? 'record' : 'records'}</span>
      </div>

      <DateRangeControl from={from} to={to} onFrom={setFrom} onTo={setTo} />

      <div style={{ padding: '12px 18px', borderBottom: '1px solid var(--line)', display: 'flex', gap: 10, flexWrap: 'wrap', alignItems: 'flex-end' }}>
        <div>
          <label style={labelStyle}>Status</label>
          <select value={status} onChange={e => setStatus(e.target.value as AttendancePenaltyStatus | '')} style={{ ...inputStyle, width: 'auto' }}>
            <option value="">All statuses</option>
            {PENALTY_STATUS_OPTIONS.map(s => <option key={s} value={s}>{PENALTY_STATUS_LABEL[s]}</option>)}
          </select>
        </div>
        <div>
          <label style={labelStyle}>Attendance discrepancy</label>
          <select value={discrepancyType} onChange={e => setDiscrepancyType(e.target.value)} style={{ ...inputStyle, width: 'auto' }}>
            <option value="">All discrepancies</option>
            {DISCREPANCY_TYPE_OPTIONS.map(d => <option key={d} value={d}>{DISCREPANCY_TYPE_LABEL[d]}</option>)}
          </select>
        </div>
        <div>
          <label style={labelStyle}>Department</label>
          <select value={department} onChange={e => setDepartment(e.target.value)} style={{ ...inputStyle, width: 'auto' }}>
            <option value="">All departments</option>
            {departments.filter(d => d.active).map(d => <option key={d.id} value={d.name}>{d.name}</option>)}
          </select>
        </div>
        <div>
          <label style={labelStyle}>Location</label>
          <select value={location} onChange={e => setLocation(e.target.value)} style={{ ...inputStyle, width: 'auto' }}>
            <option value="">All locations</option>
            {locations.filter(l => l.active).map(l => <option key={l.id} value={l.name}>{l.name}</option>)}
          </select>
        </div>
        <div className="nf-filter-search" style={{ flex: '1 1 260px', maxWidth: 360 }}>
          <Search size={13} />
          <input value={search} onChange={e => setSearch(e.target.value)} placeholder="Search employee…"  />
        </div>
      </div>

      <div style={{ padding: '10px 18px', borderBottom: '1px solid var(--line)', display: 'flex', gap: 8, alignItems: 'center', flexWrap: 'wrap' }}>
        {canCancel && <BulkButton label="Cancel Penalty" disabled={selected.size === 0} onClick={() => { setCancelOpen(true); setCancelReason(''); }} />}
        <span style={{ fontSize: 11.5, color: 'var(--txt-mut)' }}>
          Total: <b style={{ color: 'var(--txt)' }}>{rows.length}</b>{selected.size > 0 && <> · {selected.size} selected</>}
        </span>
        <RecentChangesButton module="penalization" title="Recent penalty changes" onChanged={() => { void reload(); }} style={{ marginLeft: 'auto' }} />
      </div>

      {lastResult && (
        <div style={{ padding: '10px 18px', borderBottom: '1px solid var(--line)', background: lastResult.failures.length ? 'rgba(228,55,61,.08)' : 'rgba(47,182,124,.08)' }}>
          <div style={{ fontSize: 12, fontWeight: 600, color: 'var(--txt)', marginBottom: lastResult.failures.length ? 6 : 0 }}>
            Cancellation: {lastResult.succeeded} succeeded{lastResult.failures.length ? `, ${lastResult.failures.length} failed` : ''}
          </div>
          {lastResult.failures.length > 0 && (
            <div style={{ display: 'flex', flexDirection: 'column', gap: 3 }}>
              {lastResult.failures.map((f, i) => (
                <div key={i} style={{ fontSize: 11.5, color: 'var(--risk)' }}>{f.label}: {f.reason}</div>
              ))}
            </div>
          )}
        </div>
      )}

      <div style={{ overflowX: 'auto' }}>
        <table style={{ width: '100%', borderCollapse: 'collapse' }}>
          <thead>
            <tr>
              <th style={{ padding: '8px 12px', textAlign: 'left' }}>
                <input type="checkbox" checked={cancellableRows.length > 0 && selected.size === cancellableRows.length} onChange={toggleSelectAll} />
              </th>
              {['Employee', 'Incident Date', 'Penalized On', 'Status', 'Location', 'Department', 'Attendance Discrepancy', ''].map(h => (
                <th key={h} style={{ padding: '8px 12px', textAlign: 'left', fontSize: 10.5, fontWeight: 700, color: 'var(--txt-dim)', textTransform: 'uppercase', borderBottom: '1px solid var(--line)', whiteSpace: 'nowrap' }}>{h}</th>
              ))}
            </tr>
          </thead>
          <tbody>
            {loading ? (
              <tr><td colSpan={9} style={{ padding: '16px 18px', fontSize: 12.5, color: 'var(--txt-dim)' }}>Loading…</td></tr>
            ) : rows.length === 0 ? (
              <tr><td colSpan={9} style={{ padding: '16px 18px', fontSize: 12.5, color: 'var(--txt-dim)' }}>No attendance penalties or incidents found for the selected filters.</td></tr>
            ) : rows.map(r => (
              <tr key={r.id}>
                <td style={{ padding: '8px 12px', borderBottom: '1px solid var(--line)' }}>
                  <input type="checkbox" checked={selected.has(r.id)} disabled={!r.cancellable} onChange={() => toggleSelect(r.id)} />
                </td>
                <td style={{ padding: '8px 12px', borderBottom: '1px solid var(--line)' }}>
                  <div style={{ display: 'flex', alignItems: 'center', gap: 8 }}>
                    <Avatar userId={r.employeeUserId} name={r.fullName} size={26} />
                    <div>
                      <div style={{ fontSize: 12.5, fontWeight: 600, color: 'var(--txt)' }}>{r.fullName}</div>
                      <div style={{ fontSize: 10.5, color: 'var(--txt-dim)', fontFamily: 'Inter, sans-serif' }}>{r.employeeCode}</div>
                    </div>
                  </div>
                </td>
                <td style={assignmentCellStyle}>{fmtDateShort(r.incidentDate)}</td>
                <td style={assignmentCellStyle}>{fmtDateTimeShort(r.penalizedOn)}</td>
                <td style={assignmentCellStyle}><PenaltyStatusBadge status={r.status} /></td>
                <td style={assignmentCellStyle}>{r.locationName ?? '-'}</td>
                <td style={assignmentCellStyle}>{r.departmentName ?? '-'}</td>
                <td style={assignmentCellStyle}>{DISCREPANCY_TYPE_LABEL[r.discrepancyType] ?? r.discrepancyType}</td>
                <td style={{ padding: '4px 8px', borderBottom: '1px solid var(--line)', textAlign: 'right' }}>
                  <KebabMenu items={[{ label: 'View Regularization History', onClick: () => setHistoryFor(r) },
                    ...[penaltyRevert.item(r.id, `${r.fullName} · ${fmtDateShort(r.incidentDate)}`)].filter((i): i is NonNullable<typeof i> => i !== null)]} />
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>

      {cancelOpen && (
        <div style={overlayStyle} onClick={() => !cancelBusy && setCancelOpen(false)}>
          <div style={{ ...modalStyle, maxWidth: 420 }} onClick={e => e.stopPropagation()}>
            <div style={{ padding: 18, borderBottom: '1px solid var(--line)', fontWeight: 700, fontFamily: 'Inter, sans-serif', color: 'var(--txt)' }}>
              Cancel {selected.size} {selected.size === 1 ? 'Penalty' : 'Penalties'}
            </div>
            <div style={{ padding: 18 }}>
              <label style={labelStyle}>Reason (required)</label>
              <textarea
                autoFocus
                value={cancelReason}
                onChange={e => setCancelReason(e.target.value)}
                placeholder="Why are these penalties being cancelled?"
                style={{ ...inputStyle, minHeight: 72, resize: 'vertical', fontFamily: 'inherit' }}
              />
            </div>
            <div style={{ padding: 18, display: 'flex', gap: 8, borderTop: '1px solid var(--line)' }}>
              <button onClick={() => setCancelOpen(false)} disabled={cancelBusy} style={{ flex: 1, fontSize: 12.5, fontWeight: 600, padding: '9px', borderRadius: 6, cursor: 'pointer', border: '1px solid var(--line2)', background: 'var(--raised2)', color: 'var(--txt-mut)' }}>Dismiss</button>
              <button onClick={submitCancel} disabled={!cancelReason.trim() || cancelBusy} style={{
                flex: 1, fontSize: 12.5, fontWeight: 600, padding: '9px', borderRadius: 6,
                cursor: !cancelReason.trim() || cancelBusy ? 'not-allowed' : 'pointer', border: 'none',
                background: cancelReason.trim() ? 'var(--brand)' : 'var(--raised2)', color: cancelReason.trim() ? '#fff' : 'var(--txt-dim)',
              }}>
                {cancelBusy ? 'Cancelling…' : 'Confirm Cancel'}
              </button>
            </div>
          </div>
        </div>
      )}

      {penaltyRevert.modal}
      {historyFor && (
        <RegularizationHistoryModal
          employeeUserId={historyFor.employeeUserId}
          employeeName={historyFor.fullName}
          attendanceDate={historyFor.incidentDate}
          token={token}
          onClose={() => setHistoryFor(null)}
        />
      )}
    </div>
    </div>
  );
}

const GROWTH_PREVIEW_LIMIT = 2;
const GROWTH_LEVEL_TONE: Record<string, string> = {
  Beginner: 'var(--txt-dim)', Intermediate: 'var(--info)', Advanced: 'var(--brand-bright)', Expert: 'var(--ok)',
};

function growthParseLocalDate(d: string): Date {
  const [y, m, day] = d.split('-').map(Number);
  return new Date(y, m - 1, day);
}
function growthCertificateStatus(expiry: string | null): string | null {
  if (!expiry) return null;
  const days = (growthParseLocalDate(expiry).getTime() - Date.now()) / 86_400_000;
  if (days < 0) return 'var(--risk)';
  if (days <= 60) return 'var(--warn)';
  return 'var(--ok)';
}
function growthLimit<T>(items: T[], expanded: boolean): { visible: T[]; overflow: number } {
  if (expanded || items.length <= GROWTH_PREVIEW_LIMIT) return { visible: items, overflow: 0 };
  return { visible: items.slice(0, GROWTH_PREVIEW_LIMIT), overflow: items.length - GROWTH_PREVIEW_LIMIT };
}
function growthFmtDate(d: string | null): string {
  if (!d) return '-';
  return growthParseLocalDate(d).toLocaleDateString('en-IN', { day: 'numeric', month: 'short', year: 'numeric' });
}
function growthCertificateStatusLabel(expiry: string | null): { label: string; tone: string } | null {
  if (!expiry) return null;
  const days = (growthParseLocalDate(expiry).getTime() - Date.now()) / 86_400_000;
  if (days < 0) return { label: 'Expired', tone: 'var(--risk)' };
  if (days <= 60) return { label: 'Expiring Soon', tone: 'var(--warn)' };
  return { label: 'Active', tone: 'var(--ok)' };
}

function GrowthDetailRow({ label, children }: { label: string; children: React.ReactNode }) {
  return (
    <div style={{ marginBottom: 14 }}>
      <div style={{ fontSize: 10.5, fontWeight: 700, color: 'var(--txt-mut)', textTransform: 'uppercase', letterSpacing: '.05em', marginBottom: 4 }}>{label}</div>
      <div style={{ fontSize: 13, color: 'var(--txt)' }}>{children}</div>
    </div>
  );
}

function CertificateDetailModal({ cert, onClose }: { cert: CertificateEntry; onClose: () => void }) {
  const status = growthCertificateStatusLabel(cert.expiryDate);
  return (
    <DetailModalShell
      title={cert.name}
      subtitle={status && (
        <span style={{ fontSize: 10, fontWeight: 700, padding: '2px 8px', borderRadius: 20, background: `color-mix(in srgb, ${status.tone} 15%, transparent)`, color: status.tone }}>
          {status.label}
        </span>
      )}
      onClose={onClose}
    >
      <GrowthDetailRow label="Issuing Organization">{cert.issuingOrganization ?? '-'}</GrowthDetailRow>
      <GrowthDetailRow label="Credential ID">{cert.credentialId ?? '-'}</GrowthDetailRow>
      <div style={{ display: 'grid', gridTemplateColumns: '1fr 1fr', gap: 14 }}>
        <GrowthDetailRow label="Issue Date">{growthFmtDate(cert.issueDate)}</GrowthDetailRow>
        <GrowthDetailRow label="Expiry Date">{growthFmtDate(cert.expiryDate)}</GrowthDetailRow>
      </div>
      <GrowthDetailRow label="Credential URL">
        {cert.credentialUrl ? (
          <a href={cert.credentialUrl} target="_blank" rel="noreferrer" style={{ display: 'inline-flex', alignItems: 'center', gap: 5, color: 'var(--brand-bright)', textDecoration: 'none', fontWeight: 600 }}>
            View credential <ExternalLink size={12} />
          </a>
        ) : '-'}
      </GrowthDetailRow>
    </DetailModalShell>
  );
}

function LearningDetailModal({ entry, onClose }: { entry: LearningEntry; onClose: () => void }) {
  return (
    <DetailModalShell
      title={entry.title}
      subtitle={
        <span style={{ fontSize: 10, fontWeight: 700, padding: '2px 8px', borderRadius: 20, background: 'color-mix(in srgb, var(--txt-dim) 15%, transparent)', color: 'var(--txt-dim)' }}>
          {entry.status}
        </span>
      }
      onClose={onClose}
    >
      <div style={{ display: 'grid', gridTemplateColumns: '1fr 1fr', gap: 14 }}>
        <GrowthDetailRow label="Type">{entry.learningType}</GrowthDetailRow>
        <GrowthDetailRow label="Provider">{entry.provider ?? '-'}</GrowthDetailRow>
      </div>
      <div style={{ display: 'grid', gridTemplateColumns: '1fr 1fr', gap: 14 }}>
        <GrowthDetailRow label="Started On">{growthFmtDate(entry.startDate)}</GrowthDetailRow>
        <GrowthDetailRow label="Completed On">{growthFmtDate(entry.completedDate)}</GrowthDetailRow>
      </div>
      {entry.description && <GrowthDetailRow label="Description">{entry.description}</GrowthDetailRow>}
      {entry.skillsDeveloped.length > 0 && (
        <GrowthDetailRow label="Skills Developed">
          <div style={{ display: 'flex', flexWrap: 'wrap', gap: 6 }}>
            {entry.skillsDeveloped.map(s => (
              <span key={s} style={{ fontSize: 11, fontWeight: 600, padding: '3px 9px', borderRadius: 20, background: 'var(--raised)', border: '1px solid var(--line2)', color: 'var(--txt)' }}>{s}</span>
            ))}
          </div>
        </GrowthDetailRow>
      )}
      {entry.certificateName && (
        <div style={{ borderTop: '1px solid var(--line)', paddingTop: 14, marginTop: 4 }}>
          <GrowthDetailRow label="Certificate">{entry.certificateName}</GrowthDetailRow>
          <div style={{ display: 'grid', gridTemplateColumns: '1fr 1fr', gap: 14 }}>
            <GrowthDetailRow label="Issue Date">{growthFmtDate(entry.certificateIssueDate)}</GrowthDetailRow>
            <GrowthDetailRow label="Expiry Date">{growthFmtDate(entry.certificateExpiryDate)}</GrowthDetailRow>
          </div>
          {entry.certificateUrl && (
            <GrowthDetailRow label="Credential URL">
              <a href={entry.certificateUrl} target="_blank" rel="noreferrer" style={{ display: 'inline-flex', alignItems: 'center', gap: 5, color: 'var(--brand-bright)', textDecoration: 'none', fontWeight: 600 }}>
                View credential <ExternalLink size={12} />
              </a>
            </GrowthDetailRow>
          )}
        </div>
      )}
      {entry.notes && <GrowthDetailRow label="Notes">{entry.notes}</GrowthDetailRow>}
    </DetailModalShell>
  );
}

function growthChipStyle(tone?: string): React.CSSProperties {
  return {
    display: 'inline-flex', alignItems: 'center', gap: 5, fontSize: 11, fontWeight: 600,
    padding: '4px 10px', borderRadius: 20, maxWidth: 170,
    background: tone ? `color-mix(in srgb, ${tone} 12%, var(--raised))` : 'var(--raised)',
    border: `1px solid ${tone ? `color-mix(in srgb, ${tone} 30%, var(--line2))` : 'var(--line2)'}`,
    color: 'var(--txt)',
    transition: 'transform .12s ease, box-shadow .12s ease',
  };
}
const GROWTH_CHIP_TEXT_STYLE: React.CSSProperties = { overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' };

function GrowthOverflowChip({ count }: { count: number }) {
  return (
    <span style={{ fontSize: 10.5, fontWeight: 700, padding: '4px 9px', borderRadius: 20, background: 'var(--raised2)', color: 'var(--txt-mut)', border: '1px dashed var(--line2)' }}>
      +{count}
    </span>
  );
}

const GROWTH_CATEGORY_TONE: Record<'skills' | 'certificates' | 'learning', string> = {
  skills: 'var(--brand-bright)', certificates: 'var(--info)', learning: 'var(--warn)',
};

function GrowthColumn({ icon: Icon, label, category, count, empty, children }: {
  icon: LucideIcon; label: string; category: 'skills' | 'certificates' | 'learning'; count: number; empty: boolean; children: React.ReactNode;
}) {
  const tone = GROWTH_CATEGORY_TONE[category];
  return (
    <div style={{ flex: '1 1 190px', minWidth: 170, paddingLeft: 18, borderLeft: '1px solid var(--line)' }}>
      <div style={{ display: 'flex', alignItems: 'center', gap: 7, marginBottom: 9 }}>
        <span style={{
          width: 20, height: 20, borderRadius: 6, flexShrink: 0, display: 'grid', placeItems: 'center',
          background: `color-mix(in srgb, ${tone} 16%, var(--raised2))`, color: tone,
        }}>
          <Icon size={11} />
        </span>
        <span style={{ fontSize: 10.5, fontWeight: 700, color: 'var(--txt-mut)', textTransform: 'uppercase', letterSpacing: '.05em' }}>{label}</span>
        {count > 0 && (
          <span style={{ fontSize: 10, fontWeight: 700, color: 'var(--txt-dim)' }}>({count})</span>
        )}
      </div>
      {empty ? <span style={{ fontSize: 11.5, color: 'var(--txt-dim)' }}>-</span> : (
        <div style={{ display: 'flex', flexWrap: 'wrap', gap: 6 }}>{children}</div>
      )}
    </div>
  );
}

function TeamGrowthRow({ row }: { row: TeamGrowthSummary }) {
  const [expanded, setExpanded] = useState(false);
  const [hovered, setHovered] = useState(false);
  const [selectedCert, setSelectedCert] = useState<CertificateEntry | null>(null);
  const [selectedLearning, setSelectedLearning] = useState<LearningEntry | null>(null);

  const skills = growthLimit(row.skills, expanded);
  const certs = growthLimit(row.certificates, expanded);
  const learning = growthLimit(row.learningEntries, expanded);
  const canExpand = row.skills.length > GROWTH_PREVIEW_LIMIT || row.certificates.length > GROWTH_PREVIEW_LIMIT || row.learningEntries.length > GROWTH_PREVIEW_LIMIT;

  return (
    <div
      onMouseEnter={() => setHovered(true)}
      onMouseLeave={() => setHovered(false)}
      style={{
        position: 'relative', overflow: 'hidden',
        background: hovered
          ? 'linear-gradient(135deg, color-mix(in srgb, var(--brand) 4%, var(--panel)), var(--panel))'
          : 'var(--panel)',
        border: `1px solid ${hovered ? 'color-mix(in srgb, var(--brand) 35%, var(--line))' : 'var(--line)'}`,
        borderRadius: 14, padding: '16px 20px 16px 18px',
        transition: 'box-shadow .18s ease, transform .18s ease, border-color .18s ease, background .18s ease',
        boxShadow: hovered ? '0 10px 28px rgba(0,0,0,.12)' : '0 1px 2px rgba(0,0,0,.03)',
        transform: hovered ? 'translateY(-2px)' : 'none',
      }}
    >
      <div style={{
        position: 'absolute', left: 0, top: 0, bottom: 0, width: 3,
        background: hovered ? 'var(--brand)' : 'var(--line2)', transition: 'background .18s ease',
      }} />
      <div style={{ display: 'flex', alignItems: 'flex-start', gap: 18, flexWrap: 'wrap' }}>
        <div style={{ display: 'flex', alignItems: 'center', gap: 10, minWidth: 170, flexShrink: 0 }}>
          <EmployeeAvatar userId={row.employeeUserId} name={row.employeeName} size={36} fontSize={13} />
          <div>
            <div style={{ fontWeight: 700, color: 'var(--txt)', fontSize: 13.5 }}>{row.employeeName}</div>
            <div style={{ fontSize: 11, color: 'var(--txt-dim)', marginTop: 1 }}>{row.employeeCode}</div>
          </div>
        </div>

        <GrowthColumn icon={Sparkles} label="Skills" category="skills" count={row.skills.length} empty={row.skills.length === 0}>
          {skills.visible.map(s => (
            <span key={s.id} style={growthChipStyle(GROWTH_LEVEL_TONE[s.proficiencyLevel])}>
              <span style={GROWTH_CHIP_TEXT_STYLE}>{s.skillName}</span>
              <span style={{ fontSize: 9, fontWeight: 700, color: GROWTH_LEVEL_TONE[s.proficiencyLevel], flexShrink: 0 }}>{s.proficiencyLevel}</span>
            </span>
          ))}
          {skills.overflow > 0 && <GrowthOverflowChip count={skills.overflow} />}
        </GrowthColumn>

        <GrowthColumn icon={Award} label="Certificates" category="certificates" count={row.certificates.length} empty={row.certificates.length === 0}>
          {certs.visible.map(c => {
            const tone = growthCertificateStatus(c.expiryDate) ?? 'var(--info)';
            return (
              <button key={c.id} onClick={() => setSelectedCert(c)} style={{ ...growthChipStyle(tone), cursor: 'pointer' }}>
                <Award size={11} color={tone} style={{ flexShrink: 0 }} />
                <span style={GROWTH_CHIP_TEXT_STYLE}>{c.name}</span>
              </button>
            );
          })}
          {certs.overflow > 0 && <GrowthOverflowChip count={certs.overflow} />}
        </GrowthColumn>

        <GrowthColumn icon={BookOpen} label="Learning" category="learning" count={row.learningEntries.length} empty={row.learningEntries.length === 0}>
          {learning.visible.map(e => {
            const Icon = e.status === 'Completed' ? CheckCircle2 : e.status === 'Planned' ? Target : Clock;
            const color = e.status === 'Completed' ? 'var(--ok)' : e.status === 'Planned' ? 'var(--info)' : 'var(--warn)';
            return (
              <button key={e.id} onClick={() => setSelectedLearning(e)} style={{ ...growthChipStyle(color), cursor: 'pointer' }}>
                <Icon size={11} color={color} style={{ flexShrink: 0 }} />
                <span style={GROWTH_CHIP_TEXT_STYLE}>{e.title}</span>
              </button>
            );
          })}
          {learning.overflow > 0 && <GrowthOverflowChip count={learning.overflow} />}
        </GrowthColumn>

        {canExpand && (
          <button
            onClick={() => setExpanded(v => !v)}
            aria-label={expanded ? 'Show less' : 'Show all'}
            style={{
              flexShrink: 0, alignSelf: 'center', width: 28, height: 28, display: 'flex', alignItems: 'center', justifyContent: 'center',
              background: expanded ? 'color-mix(in srgb, var(--brand) 14%, transparent)' : 'var(--raised)',
              border: `1px solid ${expanded ? 'var(--brand)' : 'var(--line2)'}`,
              borderRadius: '50%', cursor: 'pointer', color: expanded ? 'var(--brand-bright)' : 'var(--txt-mut)',
              transition: 'background .15s ease, border-color .15s ease, color .15s ease',
            }}
          >
            {expanded ? <ChevronUp size={14} /> : <ChevronDown size={14} />}
          </button>
        )}
      </div>
      {selectedCert && <CertificateDetailModal cert={selectedCert} onClose={() => setSelectedCert(null)} />}
      {selectedLearning && <LearningDetailModal entry={selectedLearning} onClose={() => setSelectedLearning(null)} />}
    </div>
  );
}

// Read-only window into each direct report's own Skills & Expertise / Certificates / Learning &
// Development - surfaced inline per row (chips + a per-row expand/collapse) instead of behind a
// click-through modal, so the roster itself carries the information rather than empty space.
export function SkillsGrowthTab({ token }: { token: string }) {
  const { showToast } = useToast();
  const [rows, setRows] = useState<TeamGrowthSummary[]>([]);
  const [loading, setLoading] = useState(true);
  const [search, setSearch] = useState('');

  useEffect(() => {
    setLoading(true);
    teamGrowthApi.listSummaries(token).then(setRows).catch(e => {
      showToast('error', e instanceof Error ? e.message : 'Could not load team skills & growth');
    }).finally(() => setLoading(false));
  }, [token]);

  if (loading) return <div style={{ color: 'var(--txt-mut)', fontSize: 13 }}>Loading…</div>;
  if (rows.length === 0) return <div style={{ color: 'var(--txt-dim)', fontSize: 13 }}>No direct reports yet.</div>;

  const q = search.trim().toLowerCase();
  const filtered = q
    ? rows.filter(r => r.employeeName.toLowerCase().includes(q) || r.employeeCode.toLowerCase().includes(q))
    : rows;

  return (
    <div className="nf-mt-tab" style={{ display: 'flex', flexDirection: 'column', gap: 14 }}>
      <TabTiles items={[
        { icon: <UsersRound size={18} />, label: 'Employees', value: rows.length, sub: 'Direct reports', accent: 'var(--brand)' },
        { icon: <Target size={18} />, label: 'Skills', value: rows.reduce((a, r) => a + r.skills.length, 0), sub: 'Rated across the team', accent: 'var(--info)' },
        { icon: <Award size={18} />, label: 'Certificates', value: rows.reduce((a, r) => a + r.certificates.length, 0), sub: 'Held by the team', accent: 'var(--ok)' },
        { icon: <BookOpen size={18} />, label: 'Learning', value: rows.reduce((a, r) => a + r.learningEntries.length, 0), sub: 'Courses and trainings', accent: 'var(--warn)' },
      ]} />
      <div className="nf-filter-search" style={{ maxWidth: 360 }}>
        <Search size={13} />
        <input value={search} onChange={e => setSearch(e.target.value)} placeholder="Search employee by name or code…"  />
      </div>
      {filtered.length === 0 ? (
        <div style={{ color: 'var(--txt-dim)', fontSize: 13 }}>No employee matches "{search}".</div>
      ) : (
        filtered.map(r => <TeamGrowthRow key={r.employeeUserId} row={r} />)
      )}
    </div>
  );
}

const ALL_MY_TEAM_TABS: readonly MyTeamTab[] = ['overview', 'effort', 'negligence', 'penalties', 'penalty-analytics', 'assignments', 'growth', 'capacity', 'hybrid', 'reports'];

export default function MyTeamPage() {
  const token = useAuthStore(s => s.token)!;
  const user = useAuthStore(s => s.user);
  const role = toShellRole(user?.role);
  const can = useCan();
  // "Employee" here means "no team responsibility": the roster/calendar below is built on
  // /attendance/team + /attendance/team-month, which require attendance:VIEW:TEAM.
  const isEmployee = !can('attendance', 'VIEW', 'TEAM');
  // Each tab is offered only when the user holds the permission that backs it.
  const canAtt = can('attendance', 'VIEW', 'TEAM');
  const canAttEdit = can('attendance', 'EDIT', 'TEAM');
  const canAssign = can('employee_assignments', 'VIEW', 'TEAM');
  const canPerf = can('skill_ratings', 'VIEW', 'TEAM');
  const canCap = can('project_allocations', 'VIEW', 'TEAM');
  const canReports = can('reports', 'VIEW', 'TEAM');
  // WFH-05: the hybrid roster is for whoever approves attendance requests for a team.
  const canHybrid = can('attendance_requests', 'APPROVE', 'TEAM');
  const [directReportCount, setDirectReportCount] = useState(0);
  const [teamLoaded, setTeamLoaded] = useState(false);
  // Nobody reports to this person, but their permissions cover the whole organisation: they get the tabs
  // that answer organisation-wide, not the ones that only ever show direct reports.
  const orgOnly = teamLoaded && directReportCount === 0;
  const orgTabs = useMemo<readonly MyTeamTab[]>(() => ALL_MY_TEAM_TABS.filter(t => tabCoversOrganisation(t, can)), [can]);
  const allowedTabs = useMemo<readonly MyTeamTab[]>(() => ALL_MY_TEAM_TABS.filter(t => {
    if (orgOnly && orgTabs.length > 0 && !orgTabs.includes(t)) return false;
    switch (t) {
      // Same permission as the endpoint behind it (attendance:VIEW:TEAM); the server picks org or team scope.
      case 'effort': case 'negligence': case 'penalty-analytics': return canAtt;
      case 'penalties': return canAttEdit;
      case 'assignments': return canAssign;
      case 'growth': return canPerf;
      case 'capacity': return canCap;
      case 'reports': return canReports;
      case 'hybrid': return canHybrid;
      default: return true;
    }
  }), [orgOnly, orgTabs, canAtt, canAttEdit, canAssign, canPerf, canCap, canReports, canHybrid]);

  // Business-zone date (not the UTC-derived todayIsoDate) - the backend roster is keyed on the
  // org business day, and a UTC date is still "yesterday" before 05:30 IST.
  const today = businessTodayIsoDate();
  const [searchParams] = useSearchParams();
  const rosterRef = useRef<HTMLDivElement>(null);

  const [tabState, setTabState] = useState<MyTeamTab>(() => {
    const fromParam = searchParams.get('tab');
    if (fromParam && (ALL_MY_TEAM_TABS as readonly string[]).includes(fromParam)) {
      return fromParam as MyTeamTab;
    }
    const saved = sessionStorage.getItem('onehr:myteam:tab');
    if (saved && (ALL_MY_TEAM_TABS as readonly string[]).includes(saved)) {
      return saved as MyTeamTab;
    }
    return 'overview';
  });
  // A ?tab= link or a tab remembered from another role's session can name a tab this role
  // doesn't get - fall back to Overview rather than render a hidden tab's content.
  const tab: MyTeamTab = allowedTabs.includes(tabState) ? tabState : allowedTabs[0] ?? 'overview';

  const setTab = useCallback((newTab: MyTeamTab) => {
    setTabState(newTab);
    sessionStorage.setItem('onehr:myteam:tab', newTab);
  }, []);

  const [directReports, setDirectReports] = useState<DirectReport[]>([]);
  const [todayRecords, setTodayRecords] = useState<AttendanceRecord[]>([]);
  const [todayLeave, setTodayLeave] = useState<LeaveRequestRecord[]>([]);
  const [weekLeave, setWeekLeave] = useState<LeaveRequestRecord[]>([]);
  const [pendingItems, setPendingItems] = useState<ApprovalItem[]>([]);
  const [holidays, setHolidays] = useState<HolidayRow[]>([]);
  const [loading, setLoading] = useState(true);

  const [viewDate, setViewDate] = useState(() => { const t = new Date(); return new Date(t.getFullYear(), t.getMonth(), 1); });
  const [monthAttendance, setMonthAttendance] = useState<AttendanceRecord[]>([]);
  const [monthLeave, setMonthLeave] = useState<LeaveRequestRecord[]>([]);
  // Team calendar pagination - a large team's calendar (one row per report, one column per day of
  // the month) otherwise renders every report at once with no way to jump to a specific person
  // without scrolling past dozens of rows first.
  const [calendarPage, setCalendarPage] = useState(0);

  const [search, setSearch] = useState('');
  const [statusFilter, setStatusFilter] = useState<'all' | 'IN' | 'OUT' | 'NOT_IN_YET' | 'LEAVE'>(() => {
    const s = searchParams.get('status');
    return (['all', 'IN', 'OUT', 'NOT_IN_YET', 'LEAVE'] as string[]).includes(s ?? '') ? (s as any) : 'all';
  });
  const [projectFilter, setProjectFilter] = useState('');
  // employeeUserId -> ids of projects they're allocated to.
  const [projectsByEmployee, setProjectsByEmployee] = useState<Map<string, Set<string>>>(new Map());
  const [projectOptions, setProjectOptions] = useState<{ id: string; name: string }[]>([]);
  const [viewing, setViewing] = useState<RosterRow | null>(null);
  const [kudosTarget, setKudosTarget] = useState<KudosTarget | null>(null);
  const [showAllNotIn, setShowAllNotIn] = useState(false);
  const [kpiModal, setKpiModal] = useState<null | 'teamSize' | 'onTime' | 'late' | 'wfh' | 'remote' | 'attention'>(null);
  const [todayWfh, setTodayWfh] = useState<AttendanceRequestRecord[]>([]);
  const [monthWfh, setMonthWfh] = useState<AttendanceRequestRecord[]>([]);
  const [teamBalances, setTeamBalances] = useState<LeaveBalance[] | null>(null);
  // YE-04: same balance-year switcher as the Leave page (next year from 1 November, expected view).
  // YE-06: the server's leave years (the configured start month); the January rule until they arrive.
  const leaveYear = useLeaveYear(token);
  const balanceYears = useMemo(() => leaveYear ? leaveYear.viewable.map(y => y.year) : viewableBalanceYears(), [leaveYear]);
  const [teamBalanceYear, setTeamBalanceYear] = useState(balanceYears[0]);
  useEffect(() => { setTeamBalanceYear(balanceYears[0]); }, [balanceYears]);
  // Separate from `viewing`/EmployeeDetailModal (the main roster's "View" button, unchanged) -
  // avatars inside the "Not in yet today" card open employment details instead.
  const [viewingEmployeeDetails, setViewingEmployeeDetails] = useState<DirectoryEntry | null>(null);
  const [directory, setDirectory] = useState<DirectoryEntry[]>([]);

  // Direct Reports / Peers toggle (ONEHR-73) - employees always view Peers (Project Team);
  // managers default to Direct Reports unless peers is explicitly selected or they have no reports.
  const [viewMode, setViewModeState] = useState<'direct' | 'peers'>(() => {
    if (isEmployee) return 'peers';
    const saved = sessionStorage.getItem('onehr:myteam:viewMode');
    return saved === 'peers' ? 'peers' : 'direct';
  });

  const setViewMode = useCallback((mode: 'direct' | 'peers') => {
    if (isEmployee) return;
    setViewModeState(mode);
    sessionStorage.setItem('onehr:myteam:viewMode', mode);
  }, [isEmployee]);

  const autoSwitched = useRef(false);

  // Landed here via a dashboard link (e.g. "On Leave" KPI) - scroll straight to the roster
  // instead of leaving the pre-applied filter buried further down the page.
  useEffect(() => {
    if (searchParams.get('status') === 'LEAVE') rosterRef.current?.scrollIntoView({ behavior: 'smooth', block: 'start' });
    // eslint-disable-next-line react-hooks/exhaustive-deps -- run once on mount only
  }, []);

  useEffect(() => {
    if (isEmployee) return;
    dashboardApi.managerDashboard(token)
      .then(d => {
        // Keep inactive direct reports visible (dimmed + badge, see RosterRow render) instead of
        // silently filtering them out - a deactivated report should still read as "no longer
        // active" rather than simply vanishing from the manager's team.
        setDirectReports(d.directReports);
        setDirectReportCount(d.directReportCount);
        setTeamLoaded(true);
        const savedViewMode = sessionStorage.getItem('onehr:myteam:viewMode');
        // A link straight to a tab that covers the organisation is honoured even without direct reports.
        const linkedTab = searchParams.get('tab') as MyTeamTab | null;
        const linkedToOrgTab = linkedTab !== null && orgTabs.includes(linkedTab);
        if (d.directReportCount === 0 && !linkedToOrgTab && (!savedViewMode || orgTabs.length === 0) && !autoSwitched.current) {
          autoSwitched.current = true;
          setViewMode('peers');
        }
      })
      .catch(() => {});
    // eslint-disable-next-line react-hooks/exhaustive-deps -- the tab link is only read on arrival
  }, [token, isEmployee, setViewMode, orgTabs]);

  // Re-fetched whenever the tab regains focus, not only on mount - a manager who keeps My Team
  // open would otherwise keep seeing a report as "Not in yet" long after they checked in.
  useEffect(() => {
    if (isEmployee) return;
    const load = () => attendanceApi.team(today, token).then(setTodayRecords).catch(() => setTodayRecords([])).finally(() => setLoading(false));
    load();
    return refetchOnFocus(load);
  }, [token, today, isEmployee]);

  // Org-wide directory (same unrestricted endpoint the Directory tab itself uses) - backs the
  // "Not in yet today" card's employment-details click-through, since DirectReport itself only
  // carries name/code/designation/department, not location/work mode/employment type/manager.
  useEffect(() => {
    directoryApi.list(token).then(setDirectory).catch(() => setDirectory([]));
  }, [token]);

  useEffect(() => {
    if (isEmployee) return;
    leaveApi.team(today, today, token).then(setTodayLeave).catch(() => setTodayLeave([]));
  }, [token, today, isEmployee]);

  useEffect(() => {
    if (isEmployee) return;
    attendanceRequestApi.teamApprovedWfh(today, today, token).then(setTodayWfh).catch(() => setTodayWfh([]));
  }, [token, today, isEmployee]);

  useEffect(() => {
    if (isEmployee) return;
    projectAllocationsApi.capacity(token).then(rows => {
      const byEmp = new Map<string, Set<string>>();
      const names = new Map<string, string>();
      rows.forEach(r => r.allocations.forEach(a => {
        byEmp.set(r.employeeId, (byEmp.get(r.employeeId) ?? new Set()).add(a.projectId));
        names.set(a.projectId, a.projectName ?? 'Unnamed project');
      }));
      setProjectsByEmployee(byEmp);
      setProjectOptions(prev => {
        const byId = new Map(prev.map(p => [p.id, p]));
        names.forEach((name, id) => byId.set(id, { id, name }));
        return [...byId.values()].sort((a, b) => a.name.localeCompare(b.name));
      });
    }).catch(() => {});
    // Also offer the projects this manager owns, so the filter is populated before anyone is allocated.
    projectsApi.list(token).then(list => {
      setProjectOptions(prev => {
        const byId = new Map(prev.map(p => [p.id, p]));
        list.filter(p => p.status === 'ACTIVE').forEach(p => { if (!byId.has(p.id)) byId.set(p.id, { id: p.id, name: p.name }); });
        return [...byId.values()].sort((a, b) => a.name.localeCompare(b.name));
      });
    }).catch(() => {});
  }, [token, isEmployee]);

  useEffect(() => {
    if (isEmployee) return;
    setTeamBalances(null);
    leaveApi.listTeamBalances(token, teamBalanceYear === balanceYears[0] ? undefined : teamBalanceYear)
      .then(setTeamBalances).catch(() => setTeamBalances([]));
  }, [token, isEmployee, teamBalanceYear, balanceYears]);

  const weekStart = useMemo(() => mondayOf(new Date()), []);
  const weekEnd = useMemo(() => addDays(weekStart, 4), [weekStart]);

  useEffect(() => {
    if (isEmployee) return;
    leaveApi.team(toISO(weekStart), toISO(weekEnd), token).then(setWeekLeave).catch(() => setWeekLeave([]));
  }, [token, weekStart, weekEnd, isEmployee]);

  useEffect(() => {
    if (isEmployee) return;
    approvalCenterApi.listPending(token).then(setPendingItems).catch(() => setPendingItems([]));
  }, [token, isEmployee]);

  useEffect(() => {
    if (isEmployee) return;
    holidaysApi.listForMyLocation(token).then(setHolidays).catch(() => setHolidays([]));
  }, [token, isEmployee]);

  useEffect(() => {
    if (isEmployee) return;
    const year = viewDate.getFullYear(), month = viewDate.getMonth();
    const from = toISODate(year, month, 1);
    const to = toISODate(year, month, daysInMonth(year, month));
    Promise.all([
      attendanceApi.teamMonth(from, to, token).catch(() => []),
      leaveApi.team(from, to, token).catch(() => []),
      attendanceRequestApi.teamApprovedWfh(from, to, token).catch(() => []),
    ]).then(([att, lv, wfh]) => { setMonthAttendance(att); setMonthLeave(lv); setMonthWfh(wfh); });
  }, [token, viewDate, isEmployee]);

  const attendanceByEmployee = useMemo(() => new Map(todayRecords.map(r => [r.employeeUserId, r])), [todayRecords]);
  const directoryByEmployee = useMemo(() => new Map(directory.map(d => [d.userId, d])), [directory]);
  const onLeaveToday = useMemo(() => new Map(todayLeave.map(l => [l.employeeUserId, l])), [todayLeave]);
  const balancesByEmployee = useMemo(() => {
    const m = new Map<string, LeaveBalance[]>();
    (teamBalances ?? []).forEach(b => {
      if (!b.employeeUserId) return;
      const arr = m.get(b.employeeUserId) ?? [];
      arr.push(b);
      m.set(b.employeeUserId, arr);
    });
    return m;
  }, [teamBalances]);
  const ATTENTION_TYPES: RequestType[] = ['LEAVE', 'REGULARIZATION', 'EXPENSE', 'ASSET_REQUEST'];
  // The queue behind this is the caller's whole Approval Center (org-wide for HR), so it is cut down to
  // the direct reports this page is about; the rest is only counted, with a link to where it is decided.
  const { team: attentionItems, others: otherAttention } = useMemo(() => splitAttention(
    pendingItems.filter(i => ATTENTION_TYPES.includes(i.requestType)), new Set(directReports.map(d => d.userId)),
  ), [pendingItems, directReports]);
  const requestsByEmployee = useMemo(() => {
    const m = new Map<string, ApprovalItem[]>();
    attentionItems.forEach(i => { const arr = m.get(i.employeeUserId) ?? []; arr.push(i); m.set(i.employeeUserId, arr); });
    return m;
  }, [attentionItems]);

  const rosterRows: RosterRow[] = useMemo(() => directReports.map(dr => {
    const record = attendanceByEmployee.get(dr.userId);
    const onLeave = onLeaveToday.get(dr.userId);
    const status: RosterStatus = onLeave ? 'LEAVE' : !record?.checkInAt ? 'NOT_IN_YET' : !record.checkOutAt ? 'IN' : 'OUT';
    return {
      dr, record, status,
      isLate: record?.status === 'LATE',
      requests: requestsByEmployee.get(dr.userId) ?? [],
      leaveTypeName: onLeave?.leaveTypeName,
    };
  }), [directReports, attendanceByEmployee, onLeaveToday, requestsByEmployee]);

  const notInYet = rosterRows.filter(r => r.status === 'NOT_IN_YET');
  // Leave-based widgets ("Who's on leave today", "Out this week") key off LeaveRequestRecord,
  // not DirectReport - this maps a leave record's employeeUserId back to whether that direct
  // report is still active, for the same dim + Inactive badge treatment as the roster above.
  const directReportsById = useMemo(() => new Map(directReports.map(dr => [dr.userId, dr])), [directReports]);
  // Employee lists first, counts derived from their length - so a KPI card's modal can never
  // show a different set of people than the number printed on the card (ONEHR-334).
  const onTimeEmployees = useMemo(() => todayRecords.filter(r => r.status === 'PRESENT').map(r => ({ userId: r.employeeUserId, fullName: r.fullName })), [todayRecords]);
  const lateEmployees = useMemo(() => todayRecords.filter(r => r.status === 'LATE').map(r => ({ userId: r.employeeUserId, fullName: r.fullName })), [todayRecords]);
  const remoteClockInEmployees = useMemo(() => todayRecords.filter(r => r.source === 'WEB_REMOTE').map(r => ({ userId: r.employeeUserId, fullName: r.fullName })), [todayRecords]);
  const wfhOnDutyEmployees = useMemo(() => wfhPeopleFrom(todayWfh), [todayWfh]);
  const onTimeCount = onTimeEmployees.length;
  const lateCount = lateEmployees.length;
  const remoteClockInCount = remoteClockInEmployees.length;
  const wfhOnDutyCount = wfhOnDutyEmployees.length;
  // Team size represents the whole roster (inactive reports included, same as the roster/
  // calendar below), so its modal carries the same Inactive badge those already show.
  const teamSizeEmployees: KpiPerson[] = useMemo(() => directReports.map(dr => ({ userId: dr.userId, fullName: dr.fullName, active: dr.active })), [directReports]);
  // "Needs your attention" counts pending REQUESTS, not unique employees (see attentionItems'
  // own definition above) - one row per item, so an employee with two open requests appears
  // twice here too, keeping the modal's row count identical to the number on the card.
  const attentionEmployees: KpiPerson[] = useMemo(() => attentionItems.map(item => ({
    userId: item.employeeUserId,
    fullName: item.employeeName,
    active: directReportsById.get(item.employeeUserId)?.active ?? true,
    badge: <TypeBadge type={item.requestType} cancellation={!!item.leaveCancellation} />,
  })), [attentionItems, directReportsById]);

  const filteredRoster = rosterRows.filter(r => {
    const matchesFilter = statusFilter === 'all' || r.status === statusFilter;
    const q = search.trim().toLowerCase();
    const matchesSearch = !q || r.dr.fullName.toLowerCase().includes(q) || r.dr.employeeCode.toLowerCase().includes(q);
    const matchesProject = !projectFilter || !!projectsByEmployee.get(r.dr.userId)?.has(projectFilter);
    return matchesFilter && matchesSearch && matchesProject;
  });

  function removeAttentionItem(id: string) {
    setPendingItems(prev => prev.filter(i => i.id !== id));
  }

  const monthWfhKeys = useMemo(() => wfhDayKeysFrom(monthWfh), [monthWfh]);

  // ── Out this week ──
  const weekDayDates = [0, 1, 2, 3, 4].map(i => addDays(weekStart, i));

  // Team calendar pagination - clamped rather than reset outright, so switching months doesn't
  // quietly bounce someone mid-team back to page 1; it only steps back when the current page no
  // longer exists at all (e.g. the team shrank).
  const calendarTotalPages = Math.max(1, Math.ceil(directReports.length / TEAM_CALENDAR_PAGE_SIZE));
  const calendarPageSafe = Math.min(calendarPage, calendarTotalPages - 1);


  // ── Redesigned presentation (UI only) - derived from the same state/data as above ──
  const members: MemberRow[] = useMemo(() => rosterRows.map(r => ({
    userId: r.dr.userId, fullName: r.dr.fullName, designation: r.dr.designationName, department: r.dr.departmentName,
    active: r.dr.active, joiningDate: r.dr.joiningDate, status: r.status,
  })), [rosterRows]);
  const teamMetrics: TeamMetrics = useMemo(() => ({
    total: rosterRows.length,
    checkedIn: rosterRows.filter(r => r.status === 'IN' || r.status === 'OUT').length,
    onLeave: rosterRows.filter(r => r.status === 'LEAVE').length,
    notIn: notInYet.length,
    loading,
  }), [rosterRows, notInYet, loading]);
  const dayCtx = useMemo(() => buildDayContext({
    today, holidays, leaves: monthLeave, wfhKeys: monthWfhKeys, attendance: monthAttendance,
  }), [today, holidays, monthLeave, monthWfhKeys, monthAttendance]);
  const monthSummary = useMemo(() => summarizeMonth(members, viewDate, dayCtx), [members, viewDate, dayCtx]);
  const quickActions = useMemo(() => buildQuickActions(role, {
    reportsTab: allowedTabs.includes('reports'), onOpenReports: () => setTab('reports'),
  }), [role, allowedTabs, setTab]);
  const renderAvatar: AvatarRenderer = (id, name, size) => <Avatar userId={id} name={name} size={size} />;


  return (
    <div>
      <div className={viewMode === 'direct' && tab !== 'overview' ? 'nf-page-hdr' : undefined} style={{ display: 'flex', alignItems: viewMode === 'direct' && tab !== 'overview' ? 'center' : 'flex-end', justifyContent: 'space-between', gap: 16, marginBottom: viewMode === 'direct' && tab !== 'overview' ? 18 : 16, flexWrap: 'wrap' }}>
        {/* The redesigned Overview / Project Team views carry their own "My Team" hero title;
            the classic title only shows above the manager-tool tabs, which keep their old layout. */}
        {viewMode === 'direct' && tab !== 'overview' ? (
          <PageTitleBlock icon={Users}>
            <h1 style={{ fontFamily: 'Inter, sans-serif', fontSize: 22, fontWeight: 700, color: 'var(--txt)', margin: '0 0 4px' }}>My Team</h1>
            <p style={{ fontSize: 13, color: 'var(--txt-mut)', margin: 0, maxWidth: '62ch' }}>
              {tabCoversOrganisation(tab, can)
                ? (tab === 'reports'
                  ? 'Request reports cover the whole organisation. Attendance, punctuality and negligence reports cover your direct reports.'
                  : 'This tab covers the whole organisation, because your role does.')
                : "Attendance, leave, and open requests for your direct reports, in one place, so you don't have to check four separate pages to know how your team is doing today."}
            </p>
          </PageTitleBlock>
        ) : <span />}
        {!isEmployee && (directReportCount > 0 || (orgOnly && orgTabs.length > 0)) && (
          // A view toggle (whose team), not page navigation - so a chip group, not tabs.
          <ChipGroup
            ariaLabel="My Team view"
            style={{ flexShrink: 0 }}
            value={viewMode}
            onChange={setViewMode}
            options={[
              { key: 'direct', label: orgOnly ? 'Organisation' : 'Direct Reports', icon: <Users size={13} /> },
              { key: 'peers', label: 'Project Team', icon: <Sparkles size={13} /> },
            ]}
          />
        )}
      </div>

      {viewMode === 'peers' ? (
        <PeersView token={token} />
      ) : (
      <>
      {/* Sub-tabs - Overview is the original page; the rest are ONEHR-106/107/108/109. */}
      <TabBar
        ariaLabel="My Team sections"
        className="nf-tabs-card"
        style={{ marginBottom: 20 }}
        active={tab}
        onChange={setTab}
        tabs={([
          { key: 'overview', label: 'Overview' },
          { key: 'effort', label: 'Efforts / Punctuality' },
          { key: 'negligence', label: 'Negligence' },
          { key: 'penalties', label: 'Regularize & Cancel Penalties' },
          { key: 'penalty-analytics', label: 'Penalty Analytics' },
          { key: 'assignments', label: 'Employee Assignments' },
          { key: 'growth', label: 'Performance' },
          { key: 'capacity', label: 'Capacity' },
          { key: 'hybrid', label: 'Hybrid Roster' },
          { key: 'reports', label: 'Reports' },
        ] satisfies { key: MyTeamTab; label: string }[]).filter(t => allowedTabs.includes(t.key))}
      />

      {tab === 'overview' && (
      <div className="mt-root">
        <MyTeamHero userName={user?.fullName} memberLabel="Total Team Members" metrics={teamMetrics}
          subtitle="Here's a quick overview of your team's attendance and activity today." />
        <div className="mt-trio">
          <TeamStatusCard metrics={teamMetrics} memberLabel="team members" />
          <AttendanceSummaryCard summary={monthSummary} loading={loading} monthLabel={viewDate.toLocaleDateString('en-US', { month: 'long', year: 'numeric' })} />
          <QuickActionsCard actions={quickActions} />
        </div>
        <TeamCalendarPanel
          subtitle="Attendance status for your team" memberHeader="Team Member" members={members}
          viewDate={viewDate} onMonthChange={setViewDate} ctx={dayCtx} renderAvatar={renderAvatar}
          page={calendarPageSafe} onPageChange={setCalendarPage} pageSize={TEAM_CALENDAR_PAGE_SIZE} />

      <div className="nf-grid-side-collapse" style={{ display: 'grid', gridTemplateColumns: 'minmax(0, 1fr) 340px', gap: 16, alignItems: 'flex-start' }}>
        {/* Team members */}
        <div ref={rosterRef} style={{ minWidth: 0 }}>
          <MemberGridSection
            title="Team Members" subtitle="Your direct reports and their details"
            search={search} onSearch={setSearch} searchPlaceholder="Search by name or employee code…"
            chips={(<>
              <select
                aria-label="Filter by project"
                value={projectFilter}
                onChange={e => setProjectFilter(e.target.value)}
                style={{ ...inputStyle, width: 'auto' }}
              >
                <option value="">All projects</option>
                {projectOptions.map(p => <option key={p.id} value={p.id}>{p.name}</option>)}
              </select>
              <ChipGroup
                ariaLabel="Roster status"
                value={statusFilter}
                onChange={setStatusFilter}
                options={[
                  { key: 'all', label: 'All' },
                  { key: 'IN', label: 'In' },
                  { key: 'OUT', label: 'Out' },
                  { key: 'NOT_IN_YET', label: 'Not in yet' },
                  { key: 'LEAVE', label: 'On leave' },
                ]}
              />
              {balanceYears.length > 1 && (
                <ChipGroup
                  ariaLabel="Leave balance year"
                  value={String(teamBalanceYear)}
                  onChange={v => setTeamBalanceYear(Number(v))}
                  options={balanceYears.map(y => ({ key: String(y), label: `Balances ${leaveYearLabel(y)}` }))}
                />
              )}
            </>)}
          >
            <MemberGrid scroll empty={loading ? 'Loading…' : filteredRoster.length === 0 ? 'No one matches this filter.' : undefined}>
              {filteredRoster.map(row => {
                const employment = prettyEmploymentType(directoryByEmployee.get(row.dr.userId)?.employmentType);
                return (
                  <MemberCard
                    key={row.dr.userId}
                    avatar={<Avatar userId={row.dr.userId} name={row.dr.fullName} size={44} />}
                    name={row.dr.fullName} designation={row.dr.designationName} active={row.dr.active} status={row.status}
                    tags={<>
                      {row.dr.departmentName && <Pill>{row.dr.departmentName}</Pill>}
                      {employment && <Pill tone="ok">{employment}</Pill>}
                      {row.isLate && <Pill tone="warn">Late</Pill>}
                      {row.status === 'LEAVE' && row.leaveTypeName && <Pill tone="leave">{row.leaveTypeName}</Pill>}
                    </>}
                    extras={<>
                      <div style={{ color: 'var(--txt-dim)', fontSize: 10.5, fontFamily: 'Inter, sans-serif', marginTop: -4 }}>{row.dr.employeeCode}</div>
                      <LeaveBalanceLine balances={teamBalances === null ? null : balancesByEmployee.get(row.dr.userId) ?? []} year={teamBalanceYear === balanceYears[0] ? undefined : teamBalanceYear} />
                      {row.requests.length > 0 && (
                        <div style={{ display: 'flex', gap: 5, flexWrap: 'wrap' }}>
                          {groupRequestsByType(row.requests).map(({ type, count }) => (
                            <TypeBadge key={type} type={type} count={count} />
                          ))}
                        </div>
                      )}
                    </>}
                    secondaryAction={row.dr.active && (
                      <AppreciateButton label="Appreciate" size="small" onClick={() => setKudosTarget({ userId: row.dr.userId, name: row.dr.fullName })} />
                    )}
                    onViewProfile={() => setViewing(row)}
                  />
                );
              })}
            </MemberGrid>
          </MemberGridSection>
        </div>

        {/* Right column */}
        <div style={{ display: 'flex', flexDirection: 'column', gap: 16 }}>
          <AttentionPanel items={attentionItems} token={token} onDone={removeAttentionItem} others={otherAttention} />

          <div style={panelStyle}>
            <div style={panelHeadStyle}>
              <span style={panelTitleStyle}>Out this week</span>
            </div>
            <div style={{ padding: '14px 18px', display: 'flex', flexDirection: 'column', gap: 12 }}>
              {weekLeave.length === 0 ? (
                <div style={{ fontSize: 12.5, color: 'var(--txt-dim)' }}>No one on your team is out this week.</div>
              ) : weekLeave.map(l => {
                const active = directReportsById.get(l.employeeUserId)?.active ?? true;
                return (
                <div key={l.id} style={{ ...inactiveDimStyle(active), display: 'flex', alignItems: 'center', gap: 10 }}>
                  <div style={{ flex: 1, minWidth: 0 }}>
                    <div style={{ display: 'flex', alignItems: 'center', gap: 6 }}>
                      <div style={{ fontSize: 12.5, fontWeight: 600, color: 'var(--txt)', overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>{l.employeeName}</div>
                      {!active && <StatusBadge active={false} />}
                    </div>
                    <div style={{ fontSize: 11, color: 'var(--txt-dim)' }}>{l.leaveTypeName}</div>
                  </div>
                  <div style={{ display: 'flex', gap: 3, flexShrink: 0 }}>
                    {weekDayDates.map((d, i) => {
                      const on = toISO(d) >= l.startDate && toISO(d) <= l.endDate;
                      return (
                        <div key={i} style={{ width: 18, height: 18, borderRadius: 4, display: 'grid', placeItems: 'center', fontSize: 8.5, fontWeight: 700, background: on ? DAY_COLORS.leave : 'var(--raised2)', color: on ? '#fff' : 'var(--txt-dim)' }}>
                          {WEEK_CHIPS[i]}
                        </div>
                      );
                    })}
                  </div>
                </div>
                );
              })}
            </div>
          </div>
        </div>
      </div>

      {/* KPI row - fixed 6-column grid (not auto-fit) so all 6 cards always fill one row evenly;
       * auto-fit was computing 5 tracks (fit for the viewport), so the 6th card wrapped alone
       * onto its own row and left the rest of that row empty.
       * On mobile (see .nf-kpi-scroll in index.css) this becomes a horizontally scrollable
       * row of fixed-width cards instead of squeezing all 6 into the narrow viewport. */}
      <div className="nf-kpi-scroll" style={{ display: 'grid', gridTemplateColumns: 'repeat(6, 1fr)', gap: 14, marginBottom: 20 }}>
        <KpiCard icon={<Users size={14} />} iconColor="var(--brand-bright)" label="Team size" value={loading ? '…' : directReports.length} note="direct reports" onClick={directReports.length > 0 ? () => setKpiModal('teamSize') : undefined} />
        <KpiCard icon={<CheckCircle2 size={14} />} iconColor="var(--ok)" label="Employees on time" value={loading ? '…' : onTimeCount} note="arrived on schedule" onClick={onTimeCount > 0 ? () => setKpiModal('onTime') : undefined} />
        <KpiCard icon={<Clock size={14} />} iconColor="var(--warn)" label="Late arrivals" value={loading ? '…' : lateCount} note={lateCount > 0 ? 'arrived late today' : 'none today'} onClick={lateCount > 0 ? () => setKpiModal('late') : undefined} />
        <KpiCard icon={<Home size={14} />} iconColor="var(--info)" label="WFH / On duty" value={loading ? '…' : wfhOnDutyCount} note="remote or hybrid today" onClick={wfhOnDutyCount > 0 ? () => setKpiModal('wfh') : undefined} />
        <KpiCard icon={<MapPin size={14} />} iconColor="var(--txt-mut)" label="Remote clock-ins" value={loading ? '…' : remoteClockInCount} note="via Web Clock-In today" onClick={remoteClockInCount > 0 ? () => setKpiModal('remote') : undefined} />
        <KpiCard icon={<AlertTriangle size={14} />} iconColor="var(--brand-bright)" label="Needs your attention" value={loading ? '…' : attentionItems.length} note="pending requests" onClick={attentionItems.length > 0 ? () => setKpiModal('attention') : undefined} />
      </div>
      {kpiModal && (
        <KpiEmployeesModal
          title={
            kpiModal === 'teamSize' ? 'Team Size'
              : kpiModal === 'onTime' ? 'Employees On Time'
              : kpiModal === 'late' ? 'Late Arrivals'
              : kpiModal === 'wfh' ? 'WFH / On Duty'
              : kpiModal === 'remote' ? 'Remote Clock-ins'
              : 'Needs Your Attention'
          }
          description={
            kpiModal === 'teamSize' ? `${directReports.length} direct report${directReports.length === 1 ? '' : 's'}`
              : kpiModal === 'onTime' ? `${onTimeCount} employee${onTimeCount === 1 ? '' : 's'} arrived on schedule today`
              : kpiModal === 'late' ? `${lateCount} employee${lateCount === 1 ? '' : 's'} arrived late today`
              : kpiModal === 'wfh' ? `${wfhOnDutyCount} employee${wfhOnDutyCount === 1 ? '' : 's'} remote or hybrid today`
              : kpiModal === 'remote' ? `${remoteClockInCount} employee${remoteClockInCount === 1 ? '' : 's'} clocked in via Web Clock-In today`
              : `${attentionItems.length} pending request${attentionItems.length === 1 ? '' : 's'}`
          }
          people={
            kpiModal === 'teamSize' ? teamSizeEmployees
              : kpiModal === 'onTime' ? onTimeEmployees
              : kpiModal === 'late' ? lateEmployees
              : kpiModal === 'wfh' ? wfhOnDutyEmployees
              : kpiModal === 'remote' ? remoteClockInEmployees
              : attentionEmployees
          }
          onClose={() => setKpiModal(null)}
        />
      )}

      {/* Who's on leave / Not in yet */}
      <div className="nf-grid-2col-collapse" style={{ display: 'grid', gridTemplateColumns: '1fr 1fr', gap: 14, marginBottom: 20 }}>
        <LeaveTodayPanel
          emptyText="No one on your team is on leave today."
          rows={todayLeave.map(l => ({ key: l.id, userId: l.employeeUserId, name: l.employeeName, leaveType: l.leaveTypeName, active: directReportsById.get(l.employeeUserId)?.active ?? true }))}
        />
        <NotInYetPanel
          variant="list"
          loading={loading}
          emptyText="Everyone has checked in."
          people={notInYet.map(r => ({ userId: r.dr.userId, name: r.dr.fullName }))}
          onPick={userId => { const entry = directoryByEmployee.get(userId); if (entry) setViewingEmployeeDetails(entry); }}
          onViewAll={() => setShowAllNotIn(true)}
        />
      </div>

      {viewing && <EmployeeDetailModal row={viewing} onClose={() => setViewing(null)} />}
      <KudosModal target={kudosTarget} token={token} onClose={() => setKudosTarget(null)} />
      {viewingEmployeeDetails && <EmployeeDetailsModal entry={viewingEmployeeDetails} onClose={() => setViewingEmployeeDetails(null)} />}
      {showAllNotIn && (
        <NotInYetListModal
          people={notInYet.map(r => ({ userId: r.dr.userId, fullName: r.dr.fullName }))}
          onSelect={userId => {
            const entry = directoryByEmployee.get(userId);
            if (entry) setViewingEmployeeDetails(entry);
            setShowAllNotIn(false);
          }}
          onClose={() => setShowAllNotIn(false)}
        />
      )}
      </div>
      )}

      {tab === 'effort' && <EffortTab token={token} />}
      {tab === 'negligence' && <NegligenceTab token={token} />}
      {tab === 'penalties' && <PenaltiesTab token={token} />}
      {tab === 'penalty-analytics' && <PenaltyAnalyticsTab token={token} />}
      {tab === 'assignments' && <AssignmentsTab token={token} />}
      {tab === 'growth' && <SkillsGrowthTab token={token} />}
      {tab === 'capacity' && <TeamCapacityTab token={token} />}
      {tab === 'hybrid' && <WfhRosterTab token={token} />}
      {tab === 'reports' && <ReportsTab token={token} organisation={tabCoversOrganisation('reports', can)} hasReports={!orgOnly} />}
      </>
      )}
    </div>
  );
}
