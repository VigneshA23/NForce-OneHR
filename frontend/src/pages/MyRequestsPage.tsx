import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { usePaged } from '../components/usePaged';
import { TablePagination } from '../components/TablePagination';
import { halfDayEdgesLabel, partialDayLabel, yearBreakdownLabel } from '../utils/leaveDays';
import { cancellationLine } from '../utils/leaveCancel';
import { leaveTypeLabel } from '../utils/optionalHolidays';
import PageTitleBlock from '../components/PageTitleBlock';
import DashTile from '../components/DashTile';
import { createPortal } from 'react-dom';
import { Link, useSearchParams } from 'react-router-dom';
import {
  AlertCircle, CheckCircle2, CalendarClock, CalendarDays, ClipboardList, ClockAlert, Eye, House, Hourglass, Inbox, Layers, Timer, X,
  Plus, ChevronDown, Search, ArrowRight, Send, Smile, Clock, XCircle, UserCheck, Sun, type LucideIcon,
} from 'lucide-react';
import { useAuthStore } from '../store/authStore';
import { myRequestsApi, type MyRequestItem, type RequestType } from '../api/myRequests';
import { attendanceRequestApi } from '../api/attendanceRequests';
import { formatDurationMinutes } from '../context/TimeFormatContext';
import { subscribeToNewNotifications } from '../lib/notificationEvents';
import { TabBar } from '../components/TabBar';
import './RequestsPage.css';
import { ApprovalSteps } from '../components/leave/ApprovalSteps';
import { UpdatedTag, latestSubmitted } from '../components/leave/UpdatedTag';

// Every notification type the backend emits for a decision on one of this page's request types
// (see NotificationService) - mirrors the LEAVE_APPROVED/LEAVE_REJECTED pattern LeavePage already
// uses to react to the app-wide notification poll (Shell's bell) instead of running its own
// separate polling loop. WFH/PARTIAL_DAY are both decided through AttendanceRequestService, which
// emits ATTENDANCE_REQUEST_APPROVED/REJECTED for either.
const REQUEST_DECISION_NOTIFICATION_TYPES = new Set([
  'LEAVE_APPROVED', 'LEAVE_REJECTED', 'LEAVE_CANCELLED', 'LEAVE_CANCELLATION_REJECTED',
  'REGULARIZATION_APPROVED', 'REGULARIZATION_PARTIALLY_APPROVED', 'REGULARIZATION_REJECTED',
  'ATTENDANCE_REQUEST_APPROVED', 'ATTENDANCE_REQUEST_REJECTED', 'ATTENDANCE_REQUEST_CANCELLED',
  'OVERTIME_APPROVED', 'OVERTIME_REJECTED',
]);

/** Tabs / badges: a request type, plus Comp-Off (a leave request of type COMP_OFF shown as its own kind). */
type Tab = RequestType | 'COMP_OFF';
const tabOf = (i: MyRequestItem): Tab => i.requestType === 'LEAVE' && i.leaveTypeCode === 'COMP_OFF' ? 'COMP_OFF' : i.requestType;

const TYPE_LABELS: Record<Tab, string> = {
  COMP_OFF: 'Comp-Off',
  LEAVE: 'Leave',
  REGULARIZATION: 'Attendance Reg.',
  WFH: 'Work From Home',
  PARTIAL_DAY: 'Partial Day',
  OVERTIME: 'Overtime',
};

// Presentational only — icon + tone class per request type (see RequestsPage.css).
const TYPE_ICONS: Record<Tab, LucideIcon> = {
  COMP_OFF: CalendarClock,
  LEAVE: CalendarDays,
  REGULARIZATION: ClockAlert,
  WFH: House,
  PARTIAL_DAY: Hourglass,
  OVERTIME: Timer,
};

const TYPE_TONES: Record<Tab, string> = {
  COMP_OFF: 'tone-teal',
  LEAVE: 'tone-indigo',
  REGULARIZATION: 'tone-warn',
  WFH: 'tone-info',
  PARTIAL_DAY: 'tone-teal',
  OVERTIME: 'tone-rose',
};

// Second line under the Type column's main label - the request's own specific flavor. Leave has
// a real one (the leave type); the rest don't carry a further subtype in the data model, so this
// is just a fixed, short descriptor matching how the reference design labels them.
function typeSubLabel(item: MyRequestItem): string {
  if (item.requestType === 'LEAVE') return item.leaveTypeName ? leaveTypeLabel(item.leaveTypeName, item.leaveHolidayName) : 'Leave';
  if (item.requestType === 'REGULARIZATION') return 'Regularization';
  if (item.requestType === 'WFH') return 'WFH';
  if (item.requestType === 'PARTIAL_DAY') return 'Partial Day';
  return 'Regular';
}

// Where "+ New Request" / the Quick Actions sidebar send each request type - Leave has its own
// page; WFH/Partial Day/Overtime are all submitted from the Attendance page's own insight-tile
// buttons (no deep-link query param exists for those yet, so this lands the employee on the page
// rather than auto-opening the modal).
const NEW_REQUEST_LINKS: { type: Tab; label: string; path: string; hint: string }[] = [
  { type: 'LEAVE', label: 'Apply Leave', path: '/leave', hint: 'Time off for one or more days' },
  { type: 'COMP_OFF', label: 'Comp-Off Request', path: '/leave', hint: 'Leave against extra hours worked' },
  { type: 'WFH', label: 'WFH Request', path: '/attendance', hint: 'Work from home for a day' },
  { type: 'PARTIAL_DAY', label: 'Partial Day', path: '/attendance', hint: 'A few hours, not a full day' },
  { type: 'OVERTIME', label: 'Overtime', path: '/attendance', hint: 'Claim extra hours worked' },
];

function TypeIcon({ type, size = 17 }: { type: Tab; size?: number }) {
  const Icon = TYPE_ICONS[type];
  return <span className={`nf-rq-type-icon ${TYPE_TONES[type]}`}><Icon size={size} /></span>;
}

function TypeBadge({ item }: { item: MyRequestItem }) {
  return (
    <div className="nf-rq-type">
      <TypeIcon type={tabOf(item)} />
      <div>
        <div className="nf-rq-type-label">{TYPE_LABELS[tabOf(item)]}</div>
        <div className="nf-rq-type-sub">{typeSubLabel(item)}</div>
      </div>
    </div>
  );
}

const STATUS_TONES: Record<string, string> = {
  PENDING: 'tone-warn',
  // Regularization-only: manager stage approved, awaiting HR/Super Admin final approval.
  PARTIALLY_APPROVED: 'tone-info',
  APPROVED: 'tone-ok',
  REJECTED: 'tone-risk',
  // WFH / Partial Day: taken back by the employee (pending) or cancelled (approved), by them or by HR.
  WITHDRAWN: 'tone-mute',
  CANCELLED: 'tone-mute',
  // Leave-only: a read-only row for leave debited by an attendance penalty (LeaveService#penaltyDeductionRows).
  PENALIZED: 'tone-risk',
  // LV-08 (leave): a cancellation waiting for the manager; withdrawn while pending; every day cancelled.
  CANCEL_REQUESTED: 'tone-warn',
};

function StatusBadge({ status }: { status: string }) {
  return (
    <span className={`nf-rq-badge ${STATUS_TONES[status] ?? 'tone-mute'}`}>
      {status.replace(/_/g, ' ')}
    </span>
  );
}

// `s` is either a plain date ("2026-10-20", from leaveStartDate/attendanceDate) or a full ISO
// instant ("2026-10-06T08:03:54...", from createdAt/decidedAt). A plain date has no timezone, so
// `new Date("2026-10-20")` parses it as UTC midnight - displaying it in a negative-offset zone
// rolls it back a day. Parsing its Y/M/D into a *local* Date avoids that; a real timestamp already
// carries its own offset/Z, so it's left to parse normally.
function fmtDate(s?: string | null) {
  if (!s) return '-';
  const d = s.includes('T')
    ? new Date(s)
    : (([y, m, day]) => new Date(y, m - 1, day))(s.split('-').map(Number));
  return d.toLocaleDateString('en-IN', { day: 'numeric', month: 'short', year: 'numeric' });
}

function fmtTime(s?: string | null) {
  if (!s) return '-';
  return new Date(s).toLocaleTimeString('en-IN', { hour: '2-digit', minute: '2-digit' });
}

/** Overtime's requested duration ("Overtime Hours") - derived from requestedCheckIn/Out rather
 * than shown as raw clock times, since the employee-facing concept is hours claimed, not when. */
function fmtOvertimeHours(startIso?: string | null, endIso?: string | null) {
  if (!startIso || !endIso) return '-';
  const minutes = Math.round((new Date(endIso).getTime() - new Date(startIso).getTime()) / 60000);
  if (minutes <= 0) return '-';
  const h = Math.floor(minutes / 60);
  const m = minutes % 60;
  return h > 0 ? `${h}h ${m}m` : `${m}m`;
}

// The single date that makes a request "happen on" a day - leave uses its start date, everything
// else (regularization/WFH/partial day/overtime) is already a single-day attendance record.
function itemDate(item: MyRequestItem): string | undefined {
  return item.requestType === 'LEAVE' ? item.leaveStartDate : item.attendanceDate;
}

// ── Type-aware row detail summary ─────────────────────────

function SummaryLine({ children }: { children: React.ReactNode }) {
  return (
    <div className="nf-rq-summary-line">
      <CalendarDays size={11} aria-hidden="true" />
      <span>{children}</span>
    </div>
  );
}

function ItemDetail({ item }: { item: MyRequestItem }) {
  if (item.requestType === 'LEAVE') {
    return (
      <div className="nf-rq-summary">
        <div className="nf-rq-strong">{leaveTypeLabel(item.leaveTypeName ?? 'Leave', item.leaveHolidayName)}</div>
        <SummaryLine>
          {item.leaveStartDate}{item.leaveStartDate !== item.leaveEndDate ? ` to ${item.leaveEndDate}` : ''}
          {' '}({item.leaveTotalDays} day{item.leaveTotalDays !== 1 ? 's' : ''}{item.leaveHalfDay ? ', half' : ''}{halfDayEdgesLabel(item.leaveStartSession, item.leaveEndSession) ? `, ${halfDayEdgesLabel(item.leaveStartSession, item.leaveEndSession)}` : ''})
        </SummaryLine>
      </div>
    );
  }
  if (item.requestType === 'REGULARIZATION') {
    const missing = item.requestedCheckIn && item.requestedCheckOut ? 'Check-in & check-out'
      : item.requestedCheckIn ? 'Check-in' : 'Check-out';
    return (
      <div className="nf-rq-summary">
        <div className="nf-rq-strong">Regularization</div>
        <SummaryLine>{item.attendanceDate} · Missing: {missing}</SummaryLine>
      </div>
    );
  }
  if (item.requestType === 'WFH' || item.requestType === 'PARTIAL_DAY') {
    return (
      <div className="nf-rq-summary">
        <div className="nf-rq-strong">{TYPE_LABELS[tabOf(item)]}</div>
        <SummaryLine>
          {item.attendanceDate}
          {item.requestType === 'PARTIAL_DAY' && item.partialDayHours != null && ` (${formatDurationMinutes(Math.round(item.partialDayHours * 60))})`}
        </SummaryLine>
      </div>
    );
  }
  if (item.requestType === 'OVERTIME') {
    return (
      <div className="nf-rq-summary">
        <div className="nf-rq-strong">Overtime</div>
        <SummaryLine>
          {item.attendanceDate} · {item.requestedCheckIn ? fmtTime(item.requestedCheckIn) : '-'} to {item.requestedCheckOut ? fmtTime(item.requestedCheckOut) : '-'}
        </SummaryLine>
      </div>
    );
  }
  return null;
}

// ── Request Overview (ring stats) ─────────────────────────
// Clickable: picking a ring filters the table below to that status group (click the active one
// again, or "Total", to clear it) - makes the overview a real shortcut instead of a static summary.

export type StatusFilter = 'ALL' | 'PENDING' | 'APPROVED' | 'REJECTED';

const RING_ACCENT: Record<string, string> = {
  'tone-indigo': 'var(--info)', 'tone-warn': 'var(--warn)', 'tone-ok': 'var(--ok)', 'tone-risk': 'var(--risk)',
};
const RING_ICON: Record<string, React.ReactNode> = {
  'tone-indigo': <ClipboardList size={20} />, 'tone-warn': <Hourglass size={20} />, 'tone-ok': <CheckCircle2 size={20} />, 'tone-risk': <AlertCircle size={20} />,
};

// Same tile as the Home dashboard (components/DashTile). Still a button: picking one filters the table below.
export function StatRing({ value, total, pct, label, short, caption, tone, active, onClick }: {
  value: number; total: number; pct: number; label: string; short?: string; caption: string; tone: string;
  active: boolean; onClick: () => void;
}) {
  return (
    <DashTile
      icon={RING_ICON[tone] ?? <ClipboardList size={20} />} accent={RING_ACCENT[tone] ?? 'var(--brand)'}
      label={<><span className="nf-rq-lbl-full">{label}</span><span className="nf-rq-lbl-short">{short ?? label}</span></>} value={String(value)} sub={`${caption} · ${pct}%`}
      active={active} onClick={onClick}
      title={`${label}: ${value} of ${total} request${total !== 1 ? 's' : ''} (${pct}%)`}
    />
  );
}

function RequestOverviewCard({ items, statusFilter, onFilter }: {
  items: MyRequestItem[]; statusFilter: StatusFilter; onFilter: (f: StatusFilter) => void;
}) {
  const total = items.length;
  const pending = items.filter(i => i.status === 'PENDING' || i.status === 'PARTIALLY_APPROVED').length;
  const approved = items.filter(i => i.status === 'APPROVED').length;
  const needsAction = items.filter(i => i.status === 'REJECTED').length;
  const pct = (n: number) => (total > 0 ? Math.round((n / total) * 100) : 0);
  const toggle = (f: StatusFilter) => onFilter(statusFilter === f ? 'ALL' : f);

  return (
    <div className="nf-rq-panel nf-rq-overview">
      <div className="nf-rq-panel-head">
        <div>
          <h3 className="nf-rq-panel-title"><ClipboardList size={16} aria-hidden="true" />Request Overview</h3>
          <div className="nf-rq-panel-meta">Track your requests at a glance - click a stat to filter</div>
        </div>
      </div>
      <div className="nf-rq-panel-body nf-rq-ring-row nf-rq-ring-row--one">
        <StatRing value={total} total={total} pct={100} label="Total Requests" short="Total" caption="All time" tone="tone-indigo"
          active={statusFilter === 'ALL'} onClick={() => onFilter('ALL')} />
        <StatRing value={pending} total={total} pct={pct(pending)} label="Pending" short="Pending" caption="Awaiting action" tone="tone-warn"
          active={statusFilter === 'PENDING'} onClick={() => toggle('PENDING')} />
        <StatRing value={approved} total={total} pct={pct(approved)} label="Approved" short="Granted" caption="Granted" tone="tone-ok"
          active={statusFilter === 'APPROVED'} onClick={() => toggle('APPROVED')} />
        <StatRing value={needsAction} total={total} pct={pct(needsAction)} label="Needs Action" short="Action" caption="Requires your attention" tone="tone-risk"
          active={statusFilter === 'REJECTED'} onClick={() => toggle('REJECTED')} />
      </div>
    </div>
  );
}

// ── Next Request (soonest upcoming approved request) ──────

// Small flat-style palm-tree-on-island illustration - decorative only (aria-hidden), colors are
// fixed rather than theme-driven since it's meant to read as a little vacation/time-off scene
// regardless of the user's chosen accent color.
// Carries its own sky background (a gradient tile, clipped to rounded corners) rather than
// floating bare shapes on the panel - those light pastel cloud/sun colors had no readable
// backdrop against a dark-theme panel before, just loose washed-out blobs. Self-contained like a
// little postcard, it now reads the same way in both themes regardless of --panel's own color.
function PalmIslandIllustration() {
  return (
    <svg width="104" height="84" viewBox="0 0 104 84" aria-hidden="true" focusable="false">
      <defs>
        <linearGradient id="nfRqSky" x1="0" y1="0" x2="0" y2="1">
          <stop offset="0%" stopColor="#8FD3F4" />
          <stop offset="100%" stopColor="#D6F0FA" />
        </linearGradient>
        <clipPath id="nfRqSkyClip"><rect width="104" height="84" rx="14" /></clipPath>
      </defs>
      <g clipPath="url(#nfRqSkyClip)">
        <rect width="104" height="84" fill="url(#nfRqSky)" />
        <circle cx="34" cy="26" r="13" fill="#FFE39A" />
        <ellipse cx="78" cy="20" rx="18" ry="11" fill="#FFFFFF" fillOpacity={0.75} />
        <ellipse cx="18" cy="48" rx="16" ry="10" fill="#FFFFFF" fillOpacity={0.55} />
        <ellipse cx="52" cy="76" rx="48" ry="10" fill="#1583C7" />
        <ellipse cx="55" cy="70" rx="24" ry="9" fill="#1F9D5C" />
        <path d="M55 70 C53 50 60 36 66 26" stroke="#8B5E3C" strokeWidth="4.5" fill="none" strokeLinecap="round" />
        <g fill="#1FAE7A">
          <path d="M66 26 C57 21 50 23 45 30 C54 28 61 28 66 26 Z" />
          <path d="M66 26 C61 17 54 13 45 15 C52 19 60 23 66 26 Z" />
          <path d="M66 26 C69 15 77 11 86 15 C79 19 72 23 66 26 Z" />
          <path d="M66 26 C73 23 80 25 85 32 C78 30 72 28 66 26 Z" />
          <path d="M66 26 C63 17 65 10 72 5 C70 14 68 21 66 26 Z" />
        </g>
      </g>
    </svg>
  );
}

function computeNextRequest(items: MyRequestItem[]): MyRequestItem | null {
  // Local calendar date, not toISOString's UTC one - late evening in a negative-offset zone would
  // otherwise compare against tomorrow's UTC date and could drop today's own approved request.
  const now = new Date();
  const todayIso = `${now.getFullYear()}-${String(now.getMonth() + 1).padStart(2, '0')}-${String(now.getDate()).padStart(2, '0')}`;
  const upcoming = items
    .filter(i => i.status === 'APPROVED')
    .map(i => ({ item: i, date: itemDate(i) }))
    .filter((x): x is { item: MyRequestItem; date: string } => !!x.date && x.date >= todayIso)
    .sort((a, b) => a.date.localeCompare(b.date));
  return upcoming[0]?.item ?? null;
}

function NextRequestCard({ item, onView }: { item: MyRequestItem | null; onView: () => void }) {
  return (
    <div className="nf-rq-panel nf-rq-next">
      <div className="nf-rq-panel-head">
        <h3 className="nf-rq-panel-title"><CalendarDays size={16} aria-hidden="true" />Next Request</h3>
        {item && <span className="nf-rq-badge tone-brand">Upcoming</span>}
      </div>
      <div className="nf-rq-panel-body nf-rq-next-body">
        {item ? (
          <>
            <div className="nf-rq-next-info">
              <div className="nf-rq-next-title">{item.requestType === 'LEAVE' ? leaveTypeLabel(item.leaveTypeName ?? 'Leave', item.leaveHolidayName) : TYPE_LABELS[item.requestType]}</div>
              <div className="nf-rq-next-date">
                {fmtDate(itemDate(item))}
                {item.requestType === 'LEAVE' && item.leaveTotalDays != null && ` (${item.leaveTotalDays} day${item.leaveTotalDays !== 1 ? 's' : ''})`}
              </div>
              <div className="nf-rq-next-pill"><span className="nf-rq-next-dot" aria-hidden="true" />Upcoming</div>
              <div className="nf-rq-next-sub">Enjoy your time off!</div>
            </div>
            <PalmIslandIllustration />
            <button type="button" className="nf-rq-next-arrow" aria-label="View request details" onClick={onView}>
              <ArrowRight size={15} />
            </button>
          </>
        ) : (
          <div className="nf-rq-next-empty">No upcoming approved requests.</div>
        )}
      </div>
    </div>
  );
}

// ── "+ New Request" dropdown ──────────────────────────────

function NewRequestMenu() {
  const [open, setOpen] = useState(false);
  const [anchorRect, setAnchorRect] = useState<DOMRect | null>(null);
  const btnRef = useRef<HTMLButtonElement>(null);
  const menuRef = useRef<HTMLDivElement>(null);

  function toggleOpen() {
    if (!open && btnRef.current) setAnchorRect(btnRef.current.getBoundingClientRect());
    setOpen(o => !o);
  }

  // Portaled to <body> (see below): .nf-rq-header is `overflow: hidden` (to round its own
  // corners), which clips a plain absolutely-positioned child the instant it extends past the
  // header's own edge - same class of bug EditModal had with .nf-profile-card's hover transform.
  // Button and menu live in different DOM subtrees once portaled, so the outside-click check
  // tests both refs rather than one ancestor `contains()`.
  useEffect(() => {
    if (!open) return;
    function onDocClick(e: MouseEvent) {
      const target = e.target as Node;
      if (btnRef.current?.contains(target)) return;
      if (menuRef.current?.contains(target)) return;
      setOpen(false);
    }
    document.addEventListener('mousedown', onDocClick);
    return () => document.removeEventListener('mousedown', onDocClick);
  }, [open]);

  return (
    <div className="nf-rq-new-request">
      <button ref={btnRef} type="button" className="nf-rq-btn nf-rq-btn--primary nf-rq-btn--pill" onClick={toggleOpen}>
        <Plus size={15} /> New Request <ChevronDown size={14} />
      </button>
      {open && anchorRect && createPortal(
        <div
          ref={menuRef}
          className="nf-rq-new-request-menu"
          role="menu"
          style={{ position: 'fixed', top: anchorRect.bottom + 8, left: Math.max(8, anchorRect.right - 290) }}
        >
          <div className="nf-rq-new-request-head">Raise a new request</div>
          {NEW_REQUEST_LINKS.map(l => (
            <Link key={l.type} to={l.path} role="menuitem" className={`nf-rq-new-request-item ${TYPE_TONES[l.type]}`} onClick={() => setOpen(false)}>
              <TypeIcon type={l.type} size={17} />
              <span className="nf-rq-new-request-txt">
                <span className="nf-rq-new-request-label">{l.label}</span>
                <span className="nf-rq-new-request-hint">{l.hint}</span>
              </span>
              <ArrowRight size={14} className="nf-rq-new-request-go" aria-hidden="true" />
            </Link>
          ))}
        </div>,
        document.body
      )}
    </div>
  );
}

// ── Sidebar: Quick Actions + Need Help ────────────────────

function QuickActionsPanel() {
  return (
    <div className="nf-rq-panel">
      <div className="nf-rq-panel-head">
        <div>
          <h3 className="nf-rq-panel-title">Quick Actions</h3>
          <div className="nf-rq-panel-meta">Need to raise a new request?</div>
        </div>
      </div>
      <div className="nf-rq-panel-body nf-rq-quick-grid">
        {NEW_REQUEST_LINKS.map(l => {
          const Icon = TYPE_ICONS[l.type];
          return (
            <Link key={l.type} to={l.path} className={`nf-rq-quick-tile ${TYPE_TONES[l.type]}`}>
              <span className="nf-rq-quick-tile-icon"><Icon size={17} /></span>
              <span className="nf-rq-quick-tile-label">{l.label}</span>
            </Link>
          );
        })}
      </div>
    </div>
  );
}

function NeedHelpPanel() {
  return (
    <div className="nf-rq-help-stack">
      <div className="nf-rq-panel nf-rq-help">
        <Send size={62} className="nf-rq-help-decor" aria-hidden="true" />
        <div className="nf-rq-panel-body">
          <div className="nf-rq-help-title">Need Help?</div>
          <div className="nf-rq-help-text">Check policy, FAQs or contact the HR team for support.</div>
          <Link to="/help" className="nf-rq-btn nf-rq-btn--primary nf-rq-btn--pill nf-rq-btn--block">
            Go to Help &amp; Guidance <ArrowRight size={14} />
          </Link>
        </div>
      </div>
      <div className="nf-rq-panel nf-rq-encourage">
        <div className="nf-rq-panel-body nf-rq-encourage-body">
          <span className="nf-rq-encourage-text">You&apos;re doing great!</span>
          <Smile size={28} aria-hidden="true" />
        </div>
      </div>
    </div>
  );
}

// ── Detail modal (read-only) ───────────────────────────────

type Fact = { icon: LucideIcon; label: string; value: string; wide?: boolean };

function requestFacts(item: MyRequestItem): Fact[] {
  if (item.requestType === 'LEAVE') {
    const partial = partialDayLabel(item.leaveDurationType, item.leaveHours, item.leaveTotalDays);
    const range = `${fmtDate(item.leaveStartDate)}${item.leaveStartDate !== item.leaveEndDate ? ` to ${fmtDate(item.leaveEndDate)}` : ''}${item.leaveHalfDay ? ' (half day)' : ''}${halfDayEdgesLabel(item.leaveStartSession, item.leaveEndSession) ? ` (${halfDayEdgesLabel(item.leaveStartSession, item.leaveEndSession)})` : ''}${partial ? ` (${partial})` : ''}`;
    return [
      { icon: Layers, label: 'Leave type', value: item.leaveTypeName ? leaveTypeLabel(item.leaveTypeName, item.leaveHolidayName) : '-' },
      { icon: Sun, label: 'Days', value: `${item.leaveTotalDays ?? '-'}${yearBreakdownLabel(item.leaveDaysByYear) ? ` (${yearBreakdownLabel(item.leaveDaysByYear)})` : ''}` },
      { icon: CalendarDays, label: 'Dates', value: range, wide: true },
    ];
  }
  if (item.requestType === 'REGULARIZATION') {
    return [
      { icon: CalendarDays, label: 'Attendance date', value: fmtDate(item.attendanceDate), wide: true },
      { icon: Clock, label: 'Requested check-in', value: item.requestedCheckIn ? fmtTime(item.requestedCheckIn) : 'Not provided' },
      { icon: Clock, label: 'Requested check-out', value: item.requestedCheckOut ? fmtTime(item.requestedCheckOut) : 'Not provided' },
    ];
  }
  if (item.requestType === 'OVERTIME') {
    return [
      { icon: CalendarDays, label: 'Date', value: fmtDate(item.attendanceDate) },
      { icon: Timer, label: 'Overtime hours', value: fmtOvertimeHours(item.requestedCheckIn, item.requestedCheckOut) },
    ];
  }
  const facts: Fact[] = [{ icon: CalendarDays, label: 'Date', value: fmtDate(item.attendanceDate) }];
  if (item.requestType === 'PARTIAL_DAY') {
    facts.push({ icon: Timer, label: 'Duration', value: item.partialDayHours != null ? (formatDurationMinutes(Math.round(item.partialDayHours * 60)) ?? '-') : '-' });
  }
  return facts;
}

function RequestDetailModal({ item, onClose }: { item: MyRequestItem; onClose: () => void }) {
  // Same per-type field set as before; Reason is pulled out into its own quoted block below.
  const reason = item.requestType === 'LEAVE' ? item.leaveReason : item.regularizationReason;
  const facts = requestFacts(item);
  // LV-08: a cancelled (or cancel-requested) leave was approved first; its cancellations follow as further steps.
  // WFH-04: a withdrawn or cancelled WFH / Partial Day request is shown as taken back.
  const isLeave = item.requestType === 'LEAVE';
  const wasApproved = item.status === 'APPROVED' || item.status === 'CANCEL_REQUESTED' || (item.status === 'CANCELLED' && isLeave);
  const takenBack = item.status === 'CANCELLED' && !isLeave;
  const decided = wasApproved || takenBack || item.status === 'REJECTED' || item.status === 'PENALIZED' || item.status === 'WITHDRAWN';
  const tone = wasApproved ? 'tone-ok' : STATUS_TONES[item.status] ?? 'tone-mute';
  const StepIcon = wasApproved ? CheckCircle2 : item.status === 'REJECTED' || item.status === 'PENALIZED' || takenBack || item.status === 'WITHDRAWN' ? XCircle : Hourglass;
  const stepTitle = wasApproved ? 'Approved'
    : takenBack ? (item.statusBeforeCancel === 'APPROVED' ? 'Cancelled after approval' : 'Cancelled')
    : item.status === 'REJECTED' ? 'Rejected'
    : item.status === 'WITHDRAWN' ? 'Withdrawn by you'
    : item.status === 'PENALIZED' ? 'Leave deducted by attendance penalty'
    : item.status === 'PARTIALLY_APPROVED' ? 'Manager approved, awaiting final approval'
    : 'Awaiting decision';
  const cancellations = (item.leaveCancellations ?? []).filter(c => c.status !== 'WITHDRAWN');

  return createPortal(
    <div className="nf-rq-overlay">
      <div className="nf-rq-modal" role="dialog" aria-modal="true" aria-labelledby="nf-rq-modal-title">
        <div className="nf-rq-modal-head nf-rq-md-head">
          <div style={{ display: 'flex', alignItems: 'center', gap: 14, minWidth: 0, flex: 1 }}>
            <TypeIcon type={item.requestType} size={20} />
            <div style={{ minWidth: 0 }}>
              <h2 id="nf-rq-modal-title" className="nf-rq-modal-title">{TYPE_LABELS[item.requestType]} request</h2>
              <div className="nf-rq-modal-sub">
                Submitted on {fmtDate(item.createdAt)}{item.editedAt && <> · Updated on {fmtDate(item.editedAt)}</>}
              </div>
            </div>
          </div>
          <StatusBadge status={item.status} />
          <button onClick={onClose} className="nf-rq-close" aria-label="Close"><X size={16} /></button>
        </div>

        <div className="nf-rq-modal-body nf-rq-md-body">
          <div className="nf-rq-md-facts">
            {facts.map((f) => (
              <div key={f.label} className={`nf-rq-md-fact${f.wide ? ' wide' : ''}`}>
                <span className="nf-rq-md-fact-ico"><f.icon size={16} /></span>
                <div className="nf-rq-md-fact-txt">
                  <div className="nf-rq-field-label">{f.label}</div>
                  <div className="nf-rq-field-value">{f.value}</div>
                </div>
              </div>
            ))}
          </div>

          <div>
            <div className="nf-rq-section-label">Reason</div>
            <div className="nf-rq-quote">{reason ?? '-'}</div>
          </div>

          <div>
            <div className="nf-rq-section-label">Progress</div>
            <ol className="nf-rq-md-steps">
              <li className="nf-rq-md-step is-done">
                <span className="nf-rq-md-dot tone-ok"><Send size={13} /></span>
                <div>
                  <div className="nf-rq-md-step-t">Submitted</div>
                  <div className="nf-rq-md-step-s">
                    {fmtDate(item.createdAt)}{item.editedAt && <> · updated {fmtDate(item.editedAt)}</>}
                  </div>
                </div>
              </li>
              <li className={`nf-rq-md-step ${decided ? 'is-done' : 'is-now'}`}>
                <span className={`nf-rq-md-dot ${tone}`}><StepIcon size={13} /></span>
                <div className="nf-rq-md-step-main">
                  <div className="nf-rq-md-step-t">{stepTitle}</div>
                  {(item.leaveApprovalSteps?.length ?? 0) > 0 && (
                    <div style={{ margin: '6px 0' }}><ApprovalSteps steps={item.leaveApprovalSteps} compact /></div>
                  )}
                  {decided && (item.decidedByName || item.decidedAt) && (
                    <div className="nf-rq-md-step-s">
                      <UserCheck size={12} /> {item.decidedByName ?? 'System'}{item.decidedAt ? ` on ${fmtDate(item.decidedAt)}` : ''}
                    </div>
                  )}
                  {item.decisionReason && (
                    <div className={`nf-rq-md-decision ${tone}`}>
                      <div className="nf-rq-field-label">{takenBack ? 'Reason' : 'Decision reason'}</div>
                      <div className="nf-rq-field-value">{item.decisionReason}</div>
                    </div>
                  )}
                </div>
              </li>
              {cancellations.map(c => (
                <li key={c.id} className={`nf-rq-md-step ${c.status === 'PENDING' ? 'is-now' : 'is-done'}`}>
                  <span className={`nf-rq-md-dot ${c.status === 'PENDING' ? 'tone-warn' : c.status === 'REJECTED' ? 'tone-risk' : 'tone-mute'}`}>
                    {c.status === 'PENDING' ? <Hourglass size={13} /> : <XCircle size={13} />}
                  </span>
                  <div className="nf-rq-md-step-main">
                    <div className="nf-rq-md-step-t">{c.status === 'PENDING' ? 'Cancellation requested' : c.status === 'REJECTED' ? 'Cancellation not approved' : 'Cancelled'}</div>
                    <div className="nf-rq-md-step-s">{cancellationLine(c)}</div>
                    <div className="nf-rq-md-step-s">Reason: {c.reason}</div>
                  </div>
                </li>
              ))}
            </ol>
          </div>
        </div>

        <div className="nf-rq-modal-foot">
          <button onClick={onClose} className="nf-rq-btn nf-rq-btn--ghost">Close</button>
        </div>
      </div>
    </div>,
    document.body,
  );
}

// WFH-04: withdraw a pending request or cancel an approved one. A past date is HR's to cancel, so the
// employee is told that instead of being offered a button that would fail.
function cancelLabel(item: MyRequestItem): string | null {
  if (item.requestType !== 'WFH' && item.requestType !== 'PARTIAL_DAY') return null;
  if (item.cancelAction === 'WITHDRAW') return 'Withdraw';
  if (item.cancelAction === 'CANCEL') return 'Cancel';
  return null;
}

function CancelRequestModal({ item, token, onClose, onDone }: {
  item: MyRequestItem; token: string; onClose: () => void; onDone: (message: string) => void;
}) {
  const withdrawing = item.cancelAction === 'WITHDRAW';
  const [reason, setReason] = useState('');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const noun = TYPE_LABELS[item.requestType];

  const submit = async () => {
    setBusy(true);
    setError(null);
    try {
      await attendanceRequestApi.cancel(item.id, reason.trim() || undefined, token);
      onDone(withdrawing ? `${noun} request withdrawn. Your quota is restored.` : `${noun} request cancelled. Your quota is restored.`);
    } catch (e) {
      setError(e instanceof Error ? e.message : 'Could not complete this. Please try again.');
      setBusy(false);
    }
  };

  return createPortal(
    <div className="nf-rq-overlay">
      <div className="nf-rq-modal" role="dialog" aria-modal="true" aria-labelledby="nf-rq-cancel-title" style={{ maxWidth: 480 }}>
        <div className="nf-rq-modal-head">
          <h2 id="nf-rq-cancel-title" className="nf-rq-modal-title">{withdrawing ? 'Withdraw request' : 'Cancel request'}</h2>
          <button onClick={onClose} className="nf-rq-close" aria-label="Close"><X size={16} /></button>
        </div>
        <div className="nf-rq-modal-body" style={{ display: 'flex', flexDirection: 'column', gap: 12 }}>
          <div>
            {noun} on <strong>{fmtDate(item.attendanceDate)}</strong>.{' '}
            {withdrawing
              ? 'It has not been reviewed yet, so it is withdrawn at once and your approver is told.'
              : 'It was approved. Cancelling restores your quota and tells your manager.'}
          </div>
          <label className="nf-rq-field-label" htmlFor="nf-rq-cancel-reason">Reason (optional)</label>
          <textarea id="nf-rq-cancel-reason" className="nf-rq-input" rows={3} value={reason} onChange={e => setReason(e.target.value)}
            placeholder="Why are you taking this back?" style={{ width: '100%', resize: 'vertical', fontFamily: 'inherit', fontSize: 13, boxSizing: 'border-box' }} />
          {error && <div role="alert" data-testid="cancel-error" style={{ color: 'var(--risk, #e5484d)', fontSize: 13 }}>{error}</div>}
        </div>
        <div className="nf-rq-modal-foot">
          <button onClick={onClose} className="nf-rq-btn nf-rq-btn--ghost" disabled={busy}>Keep request</button>
          <button onClick={submit} className="nf-rq-btn nf-rq-btn--outline" disabled={busy} data-testid="cancel-confirm">
            {busy ? 'Working…' : withdrawing ? 'Withdraw request' : 'Cancel request'}
          </button>
        </div>
      </div>
    </div>,
    document.body,
  );
}

// ── Main page ─────────────────────────────────────────────

const ALL_TYPES: Tab[] = ['LEAVE', 'COMP_OFF', 'REGULARIZATION', 'WFH', 'PARTIAL_DAY', 'OVERTIME'];
const SKELETON_ROWS = 5;
type SortOrder = 'latest' | 'oldest';

export default function MyRequestsPage() {
  const token = useAuthStore(s => s.token)!;
  const [searchParams] = useSearchParams();
  const [items, setItems] = useState<MyRequestItem[]>([]);
  const [loading, setLoading] = useState(true);
  const [typeFilter, setTypeFilter] = useState<Tab | 'ALL'>(() => {
    const t = searchParams.get('type');
    return (ALL_TYPES as string[]).includes(t ?? '') ? (t as Tab) : 'ALL';
  });
  const [search, setSearch] = useState('');
  const [sortOrder, setSortOrder] = useState<SortOrder>('latest');
  const [statusFilter, setStatusFilter] = useState<StatusFilter>('ALL');
  const [viewing, setViewing] = useState<MyRequestItem | null>(null);
  const [cancelling, setCancelling] = useState<MyRequestItem | null>(null);
  const [notice, setNotice] = useState<string | null>(null);

  useEffect(() => {
    myRequestsApi.list(token)
      .then(setItems)
      .finally(() => setLoading(false));
  }, [token]);

  // Re-fetch without disturbing `loading` (no full-page skeleton flash on a background refresh) -
  // same pattern as LeavePage's refreshLeaveData. Overlap-safe: a refresh that arrives while one
  // is already in flight is coalesced into a single trailing re-run rather than firing a second
  // concurrent request.
  const refreshInFlightRef = useRef(false);
  const refreshQueuedRef = useRef(false);
  const refreshItems = useCallback(async () => {
    if (refreshInFlightRef.current) { refreshQueuedRef.current = true; return; }
    refreshInFlightRef.current = true;
    try {
      setItems(await myRequestsApi.list(token));
    } finally {
      refreshInFlightRef.current = false;
      if (refreshQueuedRef.current) {
        refreshQueuedRef.current = false;
        refreshItems();
      }
    }
  }, [token]);

  // React to this employee's own request decisions as the app-wide notification poll (Shell)
  // detects them, so the table/badges here don't stay stale for the rest of the session when a
  // manager acts on a request while this page remains open. Notifications for other employees
  // never reach this listener - the backend's /api/notifications endpoints are scoped to the
  // authenticated caller - and unrelated notification types (expense/asset/help-content/...) are
  // filtered out and never trigger a refresh. Unsubscribes on unmount.
  useEffect(() => {
    return subscribeToNewNotifications(items => {
      if (items.some(n => REQUEST_DECISION_NOTIFICATION_TYPES.has(n.type))) {
        refreshItems();
      }
    });
  }, [refreshItems]);

  const byType = typeFilter === 'ALL' ? items : items.filter(i => tabOf(i) === typeFilter);
  const byStatus = statusFilter === 'ALL' ? byType
    : statusFilter === 'PENDING' ? byType.filter(i => i.status === 'PENDING' || i.status === 'PARTIALLY_APPROVED')
    : byType.filter(i => i.status === statusFilter);

  const searched = useMemo(() => {
    const q = search.trim().toLowerCase();
    if (!q) return byStatus;
    return byStatus.filter(i => {
      const haystack = [TYPE_LABELS[tabOf(i)], i.leaveTypeName, i.leaveReason, i.regularizationReason, i.attendanceDate, i.status]
        .filter(Boolean).join(' ').toLowerCase();
      return haystack.includes(q);
    });
  }, [byStatus, search]);

  const filtered = useMemo(() => {
    // By the date the Submitted column shows: an edited leave request sorts by the date it was changed.
    const sorted = [...searched].sort((a, b) => Date.parse(latestSubmitted(a)) - Date.parse(latestSubmitted(b)));
    if (sortOrder === 'latest') sorted.reverse();
    return sorted;
  }, [searched, sortOrder]);
  const reqPaged = usePaged(filtered);

  const counts: Record<string, number> = { ALL: items.length };
  ALL_TYPES.forEach(t => { counts[t] = items.filter(i => tabOf(i) === t).length; });

  const nextRequest = useMemo(() => computeNextRequest(items), [items]);

  return (
    <div className="nf-rq">
      <div className="nf-rq-header nf-page-hdr">
        <PageTitleBlock icon={ClipboardList} style={{ position: 'relative' }}>
            <h1 className="nf-rq-title">My Requests</h1>
            <p className="nf-rq-subtitle">All your submitted leave and attendance requests in one place.</p>
        </PageTitleBlock>
        <NewRequestMenu />
      </div>

      <div className="nf-rq-overview-row">
        <RequestOverviewCard items={items} statusFilter={statusFilter} onFilter={setStatusFilter} />
        <NextRequestCard item={nextRequest} onView={() => nextRequest && setViewing(nextRequest)} />
      </div>

      <div className="nf-rq-split">
        <div className="nf-rq-card">
          {/* Type filter bar: one line at any width, the tab names shrink away before the tabs wrap */}
          <div className="nf-rq-tabs-box">
            <TabBar
              ariaLabel="Filter by request type"
              className="nf-tabs-card nf-rq-tabs"
              active={typeFilter}
              onChange={setTypeFilter}
              tabs={(['ALL', ...ALL_TYPES] as const).map(t => {
                const Icon = t === 'ALL' ? Layers : TYPE_ICONS[t];
                return { key: t, label: <span className="nf-rq-tab-label">{t === 'ALL' ? 'All' : TYPE_LABELS[t]}</span>, icon: <Icon size={14} />, count: counts[t] };
              })}
            />
          </div>

          <div className="nf-rq-filters">
            <div className="nf-rq-search">
              <Search size={15} />
              <input
                className="nf-rq-input"
                type="text"
                placeholder="Search requests…"
                value={search}
                onChange={e => setSearch(e.target.value)}
              />
            </div>
            <select className="nf-rq-select" value={sortOrder} onChange={e => setSortOrder(e.target.value as SortOrder)}>
              <option value="latest">Sort by: Latest</option>
              <option value="oldest">Sort by: Oldest</option>
            </select>
          </div>

          {loading ? (
            <div className="nf-rq-table-wrap" style={{ borderTop: 'none' }} aria-busy="true">
              <span className="nf-rq-sr-only">Loading…</span>
              <table className="nf-rq-table">
                <tbody>
                  {Array.from({ length: SKELETON_ROWS }).map((_, i) => (
                    <tr key={i} className="nf-rq-skel-row">
                      <td className="nf-rq-td-lead"><span className="nf-rq-skel" style={{ width: 140 }} /></td>
                      <td><span className="nf-rq-skel" style={{ width: 220 }} /></td>
                      <td><span className="nf-rq-skel" style={{ width: 80 }} /></td>
                      <td><span className="nf-rq-skel" style={{ width: 90 }} /></td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          ) : filtered.length === 0 ? (
            <div className="nf-rq-empty">
              <div className="nf-rq-empty-icon"><Inbox size={24} /></div>
              <div className="nf-rq-empty-title">
                {items.length === 0 ? "You haven't submitted any requests yet." : 'No requests match.'}
              </div>
              <div className="nf-rq-empty-text">
                {items.length === 0 ? 'Requests you submit for leave and attendance will show up here.' : 'Try a different filter or search term.'}
              </div>
            </div>
          ) : (
            <div className="nf-rq-table-wrap" style={{ borderTop: 'none' }}>
              <table className="nf-rq-table">
                <thead>
                  <tr>
                    {['Type', 'Summary', 'Status', 'Submitted'].map(h => <th key={h}>{h}</th>)}
                    <th className="nf-rq-th-actions"><span className="nf-rq-sr-only">Actions</span></th>
                  </tr>
                </thead>
                <tbody>
                  {/* No row-level onClick (unlike HelpDeskAdminPage's own table, which shares this
                      CSS) - the details view opens only from "View Details" now, so the inherited
                      row cursor/hover styling is overridden to not imply the whole row is clickable. */}
                  {reqPaged.pageRows.map(item => (
                    <tr key={`${item.requestType}:${item.id}`} style={{ cursor: 'default' }}>
                      <td className="nf-rq-td-lead" data-label="Type"><TypeBadge item={item} /></td>
                      <td data-label="Summary"><ItemDetail item={item} /></td>
                      <td data-label="Status"><StatusBadge status={item.status} /></td>
                      <td data-label="Submitted" className="nf-rq-nowrap">
                        <div className="nf-rq-strong">{fmtDate(latestSubmitted(item))}</div>
                        <div className="nf-rq-sub">{fmtTime(latestSubmitted(item))}</div>
                        {item.editedAt && <div style={{ marginTop: 5 }}><UpdatedTag submittedOn={fmtDate(item.createdAt)} /></div>}
                      </td>
                      <td className="nf-rq-td-actions">
                        <div className="nf-rq-actions-col">
                          <button
                            type="button"
                            className="nf-rq-btn nf-rq-btn--outline nf-rq-btn--sm nf-rq-view-btn"
                            onClick={() => setViewing(item)}
                            style={{ justifyContent: 'center' }}
                          >
                            <Eye size={14} /> <span className="nf-rq-view-btn-label">View Details</span><span className="nf-rq-view-btn-short">View</span>
                          </button>
                          {cancelLabel(item) && (
                            <button type="button" className="nf-rq-btn nf-rq-btn--ghost nf-rq-btn--sm" data-testid="cancel-request"
                              onClick={() => setCancelling(item)} style={{ justifyContent: 'center', border: '1px solid var(--line2)' }}>
                              {cancelLabel(item)}
                            </button>
                          )}
                          {item.cancelAction === 'HR_ONLY' && (
                            <span className="nf-rq-sub" data-testid="hr-only-note" style={{ textAlign: 'center', fontSize: 11.5 }}>Only HR can cancel</span>
                          )}
                        </div>
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
              <TablePagination {...reqPaged.pagerProps} noun="requests" />
            </div>
          )}
        </div>

        <div className="nf-rq-stack">
          <QuickActionsPanel />
          <NeedHelpPanel />
        </div>
      </div>

      {notice && (
        <div role="status" data-testid="cancel-notice" style={{ position: 'fixed', bottom: 20, left: '50%', transform: 'translateX(-50%)', zIndex: 1000,
          background: 'var(--raised, #1f2937)', color: 'var(--txt, #fff)', border: '1px solid var(--line2, #334155)', borderRadius: 10, padding: '10px 16px', fontSize: 13, maxWidth: 'calc(100vw - 32px)' }}>
          {notice}
        </div>
      )}
      {cancelling && (
        <CancelRequestModal item={cancelling} token={token} onClose={() => setCancelling(null)}
          onDone={(m) => { setCancelling(null); setNotice(m); refreshItems(); window.setTimeout(() => setNotice(null), 4000); }} />
      )}
      {viewing && (
        <RequestDetailModal item={viewing} onClose={() => setViewing(null)} />
      )}
    </div>
  );
}
