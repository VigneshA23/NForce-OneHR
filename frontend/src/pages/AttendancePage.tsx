import { useCallback, useEffect, useImperativeHandle, useLayoutEffect, useMemo, useRef, useState, forwardRef, useId, cloneElement, isValidElement } from 'react';
import PageTitleBlock from '../components/PageTitleBlock';
import { PersonCell, PersonCellById } from '../components/PersonCell';
import { createPortal } from 'react-dom';
import './attendanceModals.css';
import './attendanceRequests.css';
import MyPenaltiesSection from './attendance/MyPenaltiesSection';
import { RequestDrawer, RdSection, RdFacts, RdRows, RdQuote, RdDecision, RdActionForm } from './attendance/RequestDrawer';
import { Link, useSearchParams } from 'react-router-dom';
import * as XLSX from 'xlsx';
import { Clock, LogIn, LogOut, CheckCircle2, CalendarPlus, CalendarDays, Pencil, ShieldCheck, X, ChevronLeft, ChevronRight, Download, Eye, Turtle, Laptop, Home, Sun, FileText, User, ArrowDownLeft, ArrowUpRight, Wifi, Info, AlertCircle, XCircle, Mountain, MapPin, PartyPopper, Building2, UsersRound, Search, Moon, Plane, TriangleAlert, CircleCheck, BadgeCheck, Hourglass, Target, Scale, type LucideIcon } from 'lucide-react';
import {
  attendanceApi, regularizationApi,
  type AttendanceRecord,
  type AttendanceStatus,
  type TodayAttendance,
  type AttendanceConfig,
  type RegularizationRecord,
  type SubmitRegularizationPayload,
  type RegularizationBalance,
  type Punch,
  isOffOfficeNetwork,
  offNetworkDetail,
} from '../api/attendance';
import {
  attendanceRequestApi,
  type AttendanceRequestRecord,
  type AttendanceRequestType,
  type PartialDayMode,
  type PartialDayBalance,
  type WfhDayMode,
  type WfhPolicyForEmployee,
  type WfhRangePreview,
  type SubmitAttendanceRequestPayload,
} from '../api/attendanceRequests';
import { wfhBlackoutApi, type WfhBlackoutWindow } from '../api/wfhBlackout';
import { overtimeRequestApi, type OvertimeRequestRecord, type OvertimeWindow } from '../api/overtimeRequests';
import { overtimeNotOpenReason } from '../lib/overtimeWindow';
import { compOffApi } from '../api/compOff';
import { usePreviewMode } from '../lib/previewMode';
import { webClockInApi, type WebClockInRecord } from '../api/webClockIn';
import { directoryApi, type DirectoryEntry } from '../api/directory';
import { AttendancePolicyModal } from '../components/AttendancePolicyModal';
import { canRegularizeMissingDay, isAbsentDay } from '../lib/attendanceDays';
import { WebClockInRequestModal } from '../components/WebClockInRequestModal';
import { ChipGroup, TabBar } from '../components/TabBar';
import { holidaysApi, type HolidayRow } from '../api/holidays';
import { leaveApi, type LeaveRequestRecord } from '../api/leave';
import { profileApi } from '../api/profile';
import { useAuthStore } from '../store/authStore';
import { useToast } from '../context/ToastContext';
import { useRecordRevert } from '../components/revert/RevertActions';
import { toShellRole, type Role } from '../lib/nav.config';
import { hasPermission } from '../lib/permissions';
import { useCan } from '../lib/access';
import type { MyPermissionsResponse } from '../api/me';
import { previewRegularizations, previewAttendanceRequests, previewOvertimeRequests, previewRoster, previewRosterEmails } from './attendance-ui-preview/attendancePreviewData';
import { subscribeToNewNotifications } from '../lib/notificationEvents';
import { TimeFormatProvider, useTimeFormat, formatLateBySeconds } from '../context/TimeFormatContext';
import { formatHhmmInput } from '../utils/hhmmInput';
import { minutesSinceMidnight, secondsBetween, shiftMarkerPositions, segmentBarPosition, breakMarkerPosition, resolveWorkdayWindow, punchCalendarDateIfDiffers } from '../utils/shiftMarkers';
import { computeWorkedMinutesFromPunches, msToMinuteEpoch } from '../utils/workedMinutes';
import LiveClock from '../components/LiveClock';
import { groupWfhRequests as groupWfhRequestRows, wfhGroupStatus as wfhGroupStatusOf } from '../utils/wfhGroups';

// ─── Formatting helpers ───────────────────────────────────────────────────────
// Server timestamps are wall-clock strings in the business timezone (no offset), so they are
// formatted by slicing rather than via `new Date()` - that would re-interpret them in the
// browser's zone and shift the displayed time.
// formatTime/formatDuration themselves now live in TimeFormatContext (12h/24h-aware) - every
// consumer on this page pulls them from useTimeFormat() instead of a plain module function.

/** Index-aligned with JS Date#getDay() (0=Sunday) → java.time.DayOfWeek name, for weeklyOffDays. */
const DOW_NAMES = ['SUNDAY', 'MONDAY', 'TUESDAY', 'WEDNESDAY', 'THURSDAY', 'FRIDAY', 'SATURDAY'];

// minutesSinceMidnight now lives in ../utils/shiftMarkers (shared with the shift-boundary-marker
// positioning it also backs) - re-exported here via the import above so every existing call site
// on this page is unaffected.

function formatDay(isoDate: string): string {
  const [y, m, d] = isoDate.split('-').map(Number);
  return new Date(y, m - 1, d).toLocaleDateString(undefined, {
    weekday: 'short', day: 'numeric', month: 'short', year: 'numeric',
  });
}

/** Compact "14 Aug" form - for the "View Available Balance" table's Period column. */
function formatShortDay(isoDate: string): string {
  const [y, m, d] = isoDate.split('-').map(Number);
  return new Date(y, m - 1, d).toLocaleDateString(undefined, { day: 'numeric', month: 'short' });
}

function monthStartIso(isoDate: string): string {
  const [y, m] = isoDate.split('-').map(Number);
  return isoOf(y, m - 1, 1);
}

function monthEndIso(isoDate: string): string {
  const [y, m] = isoDate.split('-').map(Number);
  return isoOf(y, m - 1, daysInMonth(y, m - 1));
}

/** Parses a zone-less server timestamp into epoch ms using the same fixed reference frame. */
function wallClockMs(iso: string): number {
  const [datePart, timePart = '00:00:00'] = iso.split('T');
  const [y, mo, d] = datePart.split('-').map(Number);
  const [h, mi, s] = timePart.split(':').map((v) => Math.floor(Number(v)));
  return Date.UTC(y, mo - 1, d, h, mi, s || 0);
}

function todayIsoDate(): string {
  return new Date().toISOString().slice(0, 10);
}

/** The latest of any number of ISO timestamps (nulls/undefined ignored), or null if none are set
 * - used to combine a normal session's own checkOutAt with any Web Clock-Out(s) the same work
 * day, since Web Clock-Out never writes the shared Attendance record's own checkOutAt (see
 * WebClockInService's own class Javadoc) and the displayed Check Out must reflect whichever of
 * the two actually happened most recently, however many Normal/Web cycles occurred in between. */
function latestIso(...candidates: (string | null | undefined)[]): string | null {
  const valid = candidates.filter((v): v is string => !!v);
  if (valid.length === 0) return null;
  return valid.reduce((latest, cur) => (wallClockMs(cur) > wallClockMs(latest) ? cur : latest));
}

/**
 * The day's required effective minutes - the employee's assigned shift duration (wrapping past
 * midnight for overnight shifts). Same calc as ExceptionService.computeEffectiveHoursPercent on
 * the backend, kept in sync so "100% effective hours" means the same thing on both sides. Every
 * employee is expected to always have an assigned Shift (a hard DB invariant - see
 * AttendanceConfigResponse's own Javadoc), so config.shiftEnd is null only before the config
 * fetch resolves, never for a real employee thereafter - there is deliberately no other fallback
 * here (the old global full-day-min-hours target was removed as dead code once that invariant
 * shipped).
 */
export function fullDayTargetMinutesFor(config: AttendanceConfig | null): number | null {
  // shiftStart/shiftEnd are independently nullable (see AttendanceConfig's own doc comment) -
  // both are required for a meaningful duration, so guard both rather than only shiftEnd.
  if (!config?.shiftStart || !config?.shiftEnd) return null;
  const startMin = minutesSinceMidnight(`${todayIsoDate()}T${config.shiftStart}`) ?? 0;
  const endMin = minutesSinceMidnight(`${todayIsoDate()}T${config.shiftEnd}`) ?? 0;
  return endMin <= startMin ? endMin + 1440 - startMin : endMin - startMin;
}

/**
 * Pending Approvals' date filter - empty/null `iso` means "no filter, show every date." ONEHR
 * bug report: this used to only "jump" the page containing the nearest request on/before the
 * picked date, without ever actually filtering `rows`, so a table visibly headed by a date
 * picker still showed a mix of surrounding dates instead of exactly the one selected.
 */
export function filterByAttendanceDate<T extends { attendanceDate: string }>(rows: T[], iso: string): T[] {
  return iso ? rows.filter(r => r.attendanceDate === iso) : rows;
}

/** Whether a day's worked minutes reached 100% of its required effective hours target. */
function hasMetFullEffectiveHours(workedMinutes: number | null | undefined, config: AttendanceConfig | null): boolean {
  const target = fullDayTargetMinutesFor(config);
  return target != null && workedMinutes != null && workedMinutes >= target;
}

// Requirement 1 (date-window restriction): Employee/Manager/HR may only pick today or one of
// the previous REGULARIZATION_LOOKBACK_DAYS-1 days (today counts as one of the allowed days -
// e.g. 7 with today=19th allows the 19th through the 13th, blocks the 12th onward). Super Admin
// is exempt (no restriction). This mirrors RegularizationService.validateLookbackWindow on the
// backend, which is the source of truth and enforces the same rule server-side - this is a UX
// convenience only, not the actual security boundary, since the API rejects out-of-window dates
// regardless.
const REGULARIZATION_LOOKBACK_DAYS = 7;

/** "13 Aug 2026" - matches RegularizationService's NOTIFICATION_DATE_FMT ("d MMM yyyy") so the
 * cutoff date in the lookback-window error reads identically on both sides. */
function formatCutoffDay(isoDate: string): string {
  const [y, m, d] = isoDate.split('-').map(Number);
  return new Date(y, m - 1, d).toLocaleDateString('en-GB', { day: 'numeric', month: 'short', year: 'numeric' });
}

/** ISO date N days before today, in the browser's local calendar. */
function isoDaysAgo(n: number): string {
  const d = new Date();
  d.setDate(d.getDate() - n);
  return isoOf(d.getFullYear(), d.getMonth(), d.getDate());
}

// ─── Month-calendar helpers ────────────────────────────────────────────────────
function pad2(n: number): string {
  return String(n).padStart(2, '0');
}

function isoOf(year: number, month: number, day: number): string {
  return `${year}-${pad2(month + 1)}-${pad2(day)}`;
}

function daysInMonth(year: number, month: number): number {
  return new Date(year, month + 1, 0).getDate();
}

function calendarMonthLabel(year: number, month: number): string {
  return new Date(year, month, 1).toLocaleDateString(undefined, { month: 'long', year: 'numeric' });
}

/** Sun-first grid of day numbers for a month, padded with nulls to full weeks. */
function buildCalendarCells(year: number, month: number): (number | null)[] {
  const firstDow = new Date(year, month, 1).getDay();
  const total = daysInMonth(year, month);
  const cells: (number | null)[] = Array(firstDow).fill(null);
  for (let d = 1; d <= total; d++) cells.push(d);
  while (cells.length % 7 !== 0) cells.push(null);
  return cells;
}

/** Expands an inclusive date range into individual ISO date strings. */
function expandDateRange(startIso: string, endIso: string): string[] {
  const dates: string[] = [];
  let cur = new Date(`${startIso}T00:00:00`);
  const end = new Date(`${endIso}T00:00:00`);
  while (cur <= end) {
    dates.push(isoOf(cur.getFullYear(), cur.getMonth(), cur.getDate()));
    cur = new Date(cur.getFullYear(), cur.getMonth(), cur.getDate() + 1);
  }
  return dates;
}

/** Regularization timestamps come back with an offset, so a plain slice is safe here. */
function fmtDateTime(dt: string | null) {
  if (!dt) return '-';
  return dt.replace('T', ' ').slice(0, 16);
}

// ─── 12-hour time text input (Partial Day "Leave at" etc.) ────────────────────
// A single free-text field - not separate hour/minute/AM-PM dropdowns. Keystrokes are
// masked into "H:MM AM/PM" as the user types, and the result is validated against a
// strict 12-hour pattern before it's allowed to become a server timestamp.

type Period = 'AM' | 'PM';
interface TimeValue { hour: string; minute: string; period: Period | ''; }

/** True only when hour, minute, and AM/PM are all present. */
function isTimeValueComplete(t: TimeValue): boolean {
  return !!(t.hour && t.minute && t.period);
}

// "9:30 AM", "09:30am", "5:45 PM" - 1-12 hour, exactly 2-digit minute, AM/PM
// case-insensitive with or without a space before it.
const TIME_TEXT_PATTERN = /^(0?[1-9]|1[0-2]):([0-5][0-9])\s?([AaPp][Mm])$/;

/** Parses free-typed text into a TimeValue, or null if it isn't (yet) a complete valid time. */
function parseTimeText(text: string): TimeValue | null {
  const match = TIME_TEXT_PATTERN.exec(text.trim());
  if (!match) return null;
  return { hour: String(parseInt(match[1], 10)), minute: match[2], period: match[3].toUpperCase() as Period };
}

/** A complete TimeValue + an ISO date -> a server-shaped "YYYY-MM-DDTHH:mm:ss" datetime. */
function timeValueToIso(date: string, t: TimeValue): string {
  let hour24 = parseInt(t.hour, 10) % 12;
  if (t.period === 'PM') hour24 += 12;
  return `${date}T${pad2(hour24)}:${t.minute}:00`;
}

/** Inverse of timeValueToIso's clock-time formatting - for pre-filling a manual entry field
 * from a previously-submitted request's stored requestedCheckIn/Out. */
function isoToTimeText(iso: string | null | undefined): string {
  if (!iso) return '';
  const timePart = iso.slice(11, 16);
  if (timePart.length < 5) return '';
  const [hStr, minute] = timePart.split(':');
  let hour = Number(hStr);
  const period: Period = hour >= 12 ? 'PM' : 'AM';
  hour = hour % 12 || 12;
  return `${hour}:${minute} ${period}`;
}

/**
 * Masks raw keystrokes into "H:MM AM/PM" as the user types: auto-inserts the ':' once the
 * typed hour is unambiguous, and completes a typed "A"/"P" to "AM"/"PM" - but only while
 * characters are being added, so backspacing through the suffix still clears it.
 */
function maskTimeInput(raw: string, previous: string): string {
  const deleting = raw.length < previous.length;
  const upper = raw.toUpperCase();
  const digits = upper.replace(/[^0-9]/g, '').slice(0, 4);
  const letter = upper.match(/[AP]/)?.[0];

  let hourPart = digits;
  let minutePart = '';
  if (digits.length > 1) {
    const firstTwo = parseInt(digits.slice(0, 2), 10);
    if (firstTwo >= 1 && firstTwo <= 12) {
      hourPart = digits.slice(0, 2);
      minutePart = digits.slice(2, 4);
    } else {
      hourPart = digits.slice(0, 1);
      minutePart = digits.slice(1, 3);
    }
  }

  let out = hourPart;
  if (digits.length > hourPart.length) out += ':' + minutePart;
  if (letter) out += (out ? ' ' : '') + (deleting ? letter : letter + 'M');
  return out;
}

/** Single masked text field for a 12-hour time - replaces separate hour/minute/AM-PM dropdowns. */
function TimeTextInput({ label, value, touched, onChange, onBlur, requiredMessage }: {
  label: string; value: string; touched: boolean; onChange: (text: string) => void; onBlur: () => void;
  /** Overrides the empty-field message - e.g. Keka's exact "Time is required" wording. */
  requiredMessage?: string;
}) {
  const empty = value.trim() === '';
  const invalidFormat = !empty && !parseTimeText(value);
  const showError = touched && (empty || invalidFormat);
  return (
    <Field label={label}>
      <input
        type="text"
        inputMode="text"
        maxLength={8}
        placeholder="e.g. 09:30 AM"
        style={{ ...inputStyle, ...(showError ? { borderColor: 'var(--risk)' } : {}) }}
        value={value}
        onChange={e => onChange(maskTimeInput(e.target.value, value))}
        onBlur={onBlur}
      />
      {showError && (
        <div style={fieldErrorStyle}>
          {empty ? (requiredMessage ?? 'This field is required.') : 'Enter a valid 12-hour time, e.g. 09:30 AM or 5:45 PM.'}
        </div>
      )}
    </Field>
  );
}

/** Groups rows by attendance-date month, newest month first, rows within a month newest first. */
function groupByMonth<T extends { attendanceDate: string }>(rows: T[]): Array<[string, T[]]> {
  const map = new Map<string, T[]>();
  for (const r of rows) {
    const key = r.attendanceDate.slice(0, 7); // yyyy-MM
    (map.get(key) ?? map.set(key, []).get(key)!).push(r);
  }
  return [...map.entries()]
    .sort((a, b) => b[0].localeCompare(a[0]))
    .map(([key, group]) => [key, [...group].sort((a, b) => b.attendanceDate.localeCompare(a.attendanceDate))]);
}

function monthLabel(key: string): string {
  const [y, m] = key.split('-').map(Number);
  return new Date(y, m - 1, 1).toLocaleDateString(undefined, { month: 'long', year: 'numeric' });
}

// Plain month names for the My Requests month selector - filters by calendar month across
// all years, independent of the (year+month) grouping headings groupByMonth/monthLabel drive.
const MONTH_NAMES = [
  'January', 'February', 'March', 'April', 'May', 'June',
  'July', 'August', 'September', 'October', 'November', 'December',
];

const STATUS_COLORS: Record<AttendanceStatus, string> = {
  PRESENT: 'var(--ok)',
  LATE: 'var(--warn)',
  HALF_DAY: 'var(--info)',
  ABSENT: 'var(--risk)',
  MISSING_CHECKOUT: 'var(--risk)',
  // Deliberately not the red used for ABSENT/MISSING_CHECKOUT: approved leave is an accounted-for
  // day, and colouring it like a no-show is what made HR chase people who did nothing wrong.
  ON_LEAVE: '#8B7BD6',
};

const STATUS_LABELS: Record<AttendanceStatus, string> = {
  PRESENT: 'Present',
  LATE: 'Late',
  HALF_DAY: 'Half Day',
  ABSENT: 'Absent',
  MISSING_CHECKOUT: 'Missing Check-Out',
  ON_LEAVE: 'On Leave',
};

const REGULARIZATION_STATUS_COLOR: Record<string, string> = {
  PENDING: 'var(--warn)', PARTIALLY_APPROVED: 'var(--info)', APPROVED: 'var(--ok)', REJECTED: 'var(--risk)',
};

/**
 * A request still in flight AND actionable by the current viewer - the only combination
 * approve/reject/bulk actions can act on; APPROVED/REJECTED are always terminal.
 *
 * PENDING is the manager stage - actionable by whoever it's assigned to (or the HR/Super Admin
 * override). PARTIALLY_APPROVED is manager-stage-complete, awaiting HR/Super Admin final
 * approval - a Manager's Approve/Reject on it would be rejected server-side (see
 * RegularizationService.approve/reject, which only lets SUPER_ADMIN/HR_ADMIN act on
 * PARTIALLY_APPROVED), so those buttons are hidden for Manager rather than shown-then-failing
 * (Requirement 2.3). HR and Super Admin keep seeing them, unchanged.
 */
function isActionableRequest(r: RegularizationRecord, isManager: boolean) {
  if (r.status === 'PENDING') return true;
  if (r.status === 'PARTIALLY_APPROVED') return !isManager;
  return false;
}

// Compact muted bar instead of a text em dash - a full-width "-" reads as heavy, uneven noise down a
// table column. role=img + label keeps it announced as "no data" to screen readers.
const dash = (
  <span role="img" aria-label="No data" style={{ display: 'inline-block', width: 8, height: 2, borderRadius: 1, background: 'var(--txt-dim)', opacity: 0.45, verticalAlign: 'middle' }} />
);
// A recorded day with no check-in/check-out punch (forgot to swipe, etc.) reads more clearly as
// "Missing" than a bare dash - used specifically for the Check In/Check Out fields on a day that
// does have an attendance record, as opposed to `dash`'s generic "nothing to show here" meaning.
const missingPunch = <span style={{ color: 'var(--txt-dim)' }}>Missing</span>;

const thStyle: React.CSSProperties = {
  padding: '11px 12px', textAlign: 'left', fontSize: 10.5, fontWeight: 800,
  color: 'var(--brand)', textTransform: 'uppercase', letterSpacing: '.09em',
  borderBottom: '1px solid color-mix(in srgb, var(--brand) 22%, var(--line))', whiteSpace: 'nowrap',
  background: 'color-mix(in srgb, var(--brand) 7%, var(--raised))',
};
const tdStyle: React.CSSProperties = {
  padding: '10px 12px', fontSize: 12, color: 'var(--txt-mut)',
  borderBottom: '1px solid var(--line)', verticalAlign: 'middle',
};
// Attendance Requests / Overtime Requests tables (className "nf-req-table", inside an
// "nf-req-wrap" container). They sit in the page's left column (~620px at a 1280px viewport,
// ~790px at 1440px), so - same approach as the Attendance Log - they use `table-layout: fixed` +
// a percentage colgroup (ReqColGroup) to honor the panel's width instead of sizing to content,
// with headers allowed to wrap. When the container is too narrow for the columns to stay
// legible, a container query in index.css restacks each row into a labelled card (every td
// carries its column name in data-label), so nothing needs sideways scrolling.
const reqTableStyle: React.CSSProperties = { width: '100%', borderCollapse: 'collapse', tableLayout: 'fixed' };
const reqThStyle: React.CSSProperties = { ...thStyle, padding: '9px 8px', whiteSpace: 'normal', verticalAlign: 'bottom', lineHeight: 1.35 };
const reqTdStyle: React.CSSProperties = { ...tdStyle, padding: '10px 8px', overflowWrap: 'break-word' };
const panelStyle: React.CSSProperties = {
  background: 'var(--panel)', border: '1px solid var(--line)', borderRadius: 8, overflow: 'hidden',
  boxShadow: '0 1px 2px rgba(0,0,0,.06), 0 8px 20px -12px rgba(0,0,0,.25)',
};
const dateInputStyle: React.CSSProperties = {
  background: 'var(--raised)', color: 'var(--txt)', border: '1px solid var(--line2)',
  borderRadius: 6, padding: '6px 9px', fontSize: 12,
};

const overlayStyle: React.CSSProperties = { position: 'fixed', inset: 0, background: 'rgba(4,6,12,.62)', backdropFilter: 'blur(6px)', WebkitBackdropFilter: 'blur(6px)', display: 'flex', alignItems: 'center', justifyContent: 'center', zIndex: 500 };
// Clean dialog card: plain panel, thin border, generous radius, soft shadow. (Deliberately NOT the tile
// look - no side bar, no colour fade.)
const modalStyle: React.CSSProperties = {
  background: 'var(--panel)', border: '1px solid var(--line)', borderRadius: 18,
  width: '94vw', maxWidth: 480, maxHeight: '92vh', overflowY: 'auto',
  boxShadow: '0 24px 64px -16px rgba(0,0,0,.55)',
};
const inputStyle: React.CSSProperties = { width: '100%', background: 'var(--shell)', border: '1px solid var(--line2)', borderRadius: 10, padding: '10px 12px', color: 'var(--txt)', fontSize: 12.5, boxSizing: 'border-box', outline: 'none' };
const labelStyle: React.CSSProperties = { display: 'block', fontSize: 10.5, fontWeight: 600, color: 'var(--txt-mut)', marginBottom: 5, textTransform: 'uppercase', letterSpacing: '.06em' };
const fieldErrorStyle: React.CSSProperties = { fontSize: 10.5, color: 'var(--risk)', marginTop: 4 };

// ─── Shared bits ──────────────────────────────────────────────────────────────

/**
 * Closes a popover on any click outside `ref`'s element - the "View Available Balance"/"View
 * Details" popovers below (Regularization, WFH, Partial Day) otherwise only close via their own
 * toggle button. `onOutside` is expected to be a stable state setter (e.g. `() =>
 * setShowBalance(false)`), so it's read once at mount rather than re-subscribing every render.
 */
function useCloseOnOutsideClick(ref: React.RefObject<HTMLElement | null>, onOutside: () => void) {
  useEffect(() => {
    function onMouseDown(e: MouseEvent) {
      if (ref.current && !ref.current.contains(e.target as Node)) onOutside();
    }
    document.addEventListener('mousedown', onMouseDown);
    return () => document.removeEventListener('mousedown', onMouseDown);
    // eslint-disable-next-line react-hooks/exhaustive-deps -- onOutside is a stable setter for the component's lifetime
  }, [ref]);
}

/** Pulsing placeholder rows for a panel mid-fetch - reuses the existing nf-hero-pulse keyframe
 * (AttendanceHeroBanner's own skeleton) instead of a plain "Loading…" string, so the layout
 * doesn't visibly pop in once data arrives. */
function PanelSkeleton({ rows = 3 }: { rows?: number }) {
  return (
    <div style={{ display: 'flex', flexDirection: 'column', gap: 8, padding: '4px 0' }}>
      {Array.from({ length: rows }).map((_, i) => (
        <div key={i} style={{
          height: 14, borderRadius: 4, background: 'var(--raised2)',
          width: i === rows - 1 ? '60%' : '100%',
          animation: 'nf-hero-pulse 1.4s ease-in-out infinite',
        }} />
      ))}
    </div>
  );
}

function StatusPill({ status }: { status: AttendanceStatus | null }) {
  if (!status) return dash;
  const color = STATUS_COLORS[status] ?? 'var(--txt-mut)';
  return (
    <span style={{
      display: 'inline-flex', alignItems: 'center', gap: 5,
      fontSize: 10.5, fontWeight: 700, color,
      background: `color-mix(in srgb, ${color} 14%, var(--raised))`, border: `1px solid color-mix(in srgb, ${color} 30%, var(--line))`,
      borderRadius: 5, padding: '2.5px 7px', whiteSpace: 'nowrap',
    }}>
      <span style={{ width: 5, height: 5, borderRadius: '50%', background: color, flexShrink: 0 }} />
      {STATUS_LABELS[status] ?? status}
    </span>
  );
}

/**
 * Arrival-time lateness, shown independently of the day's overall status - a short day
 * overrides `status` to HALF_DAY (see AttendanceService.checkOut), which would otherwise hide
 * the fact that the person also arrived late. `lateByMinutes` is stored regardless of that
 * override, so this reads straight from it instead of gating on `status === 'LATE'`.
 */
/**
 * Late is grace-aware: `minutes` is stored raw (time past shift start, no grace forgiveness -
 * see AttendanceService.checkIn), so a check-in inside the grace window still has minutes > 0
 * and must NOT show as late here. `minutes > graceMinutes` is exactly the backend's own
 * `isLate` check (past shiftStart + graceMinutes) re-derived from data already on hand,
 * without needing `status` (which HALF_DAY can override - see AttendanceService.checkOut). This
 * gate is deliberately still minute-based (unchanged) - only the displayed TEXT below is
 * seconds-precise, computed directly from `checkInAt`/`shiftStartAt` (both already on
 * AttendanceResponse, resolved against the record's own snapshotted Shift - see
 * shiftMarkers.ts's secondsBetween) rather than the whole-minute `minutes` figure, so "Late by
 * 50m" (49m55s previously rounded up) reads as "Late by 49m 55s" instead. Falls back to the
 * coarser minute-only text when either timestamp is missing (a legacy record).
 */
function LateBadge({ minutes, checkInAt, shiftStartAt, graceMinutes, workedMinutes, config }: {
  minutes: number | null | undefined; checkInAt?: string | null; shiftStartAt?: string | null;
  graceMinutes: number | null | undefined;
  workedMinutes?: number | null; config?: AttendanceConfig | null;
}) {
  const { formatDuration } = useTimeFormat();
  const grace = graceMinutes ?? 10;
  if (!minutes || minutes <= grace) return null;
  const fullDay = hasMetFullEffectiveHours(workedMinutes, config ?? null);
  const seconds = checkInAt && shiftStartAt ? secondsBetween(shiftStartAt, checkInAt) : null;
  const text = (seconds != null ? formatLateBySeconds(seconds) : null) ?? formatDuration(minutes);
  return (
    <div style={{ display: 'flex', alignItems: 'center', gap: 6, fontSize: 11, fontWeight: 600, color: '#E0A93B' }}>
      {!fullDay && <Turtle size={18} aria-label="Late" style={{ flexShrink: 0 }} />} Late by {text}
    </div>
  );
}

function RegularizationStatusPill({ status }: { status: string }) {
  const color = REGULARIZATION_STATUS_COLOR[status] ?? 'var(--txt-mut)';
  return (
    <span data-status={status} style={{
      display: 'inline-flex', alignItems: 'center', gap: 5,
      fontSize: 10.5, fontWeight: 700, color,
      background: `color-mix(in srgb, ${color} 14%, var(--raised))`, border: `1px solid color-mix(in srgb, ${color} 30%, var(--line))`,
      borderRadius: 5, padding: '2.5px 7px',
    }}>
      <span style={{ width: 5, height: 5, borderRadius: '50%', background: color, flexShrink: 0 }} />
      {/* Zero-width space after "_" gives e.g. PARTIALLY_APPROVED a wrap point in a narrow table column. */}
      {status.replace(/_/g, '_​')}
    </span>
  );
}

/**
 * Every check-in/check-out session for a single day, grouped by source - normal Check-In/Out and
 * Web Check-In/Out each get their own labeled section (reuses PunchSourceGroup, same grouping
 * DayPunchIntervals already uses for past days), rather than one flat interleaved list that hides
 * which entries came from where. The combined worked-time total itself is unaffected - that still
 * comes from AttendanceService.recomputeCombinedWorkedMinutes and is shown elsewhere on this page
 * as a single figure; this only changes how the per-punch list is grouped for display.
 * `refreshKey` exists solely so the caller can force a re-fetch after a punch: `date`/`token`
 * alone never change when a new punch happens today, so without it this list would only ever
 * reflect whatever was on file when the panel first mounted, not the punch that just happened.
 */
function PunchHistoryList({ date, token, refreshKey, isPreviewMode = false }: { date: string; token: string; refreshKey?: unknown; isPreviewMode?: boolean }) {
  const [punches, setPunches] = useState<Punch[] | null>(null);
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    let cancelled = false;
    setPunches(null);
    setError(null);
    if (isPreviewMode) {
      // Mirrors mockPunchesFor's "2 days ago" lunch-break split for a live demo; every other day
      // (including today's still-open session) is a single session, so this list stays empty
      // (a single session adds nothing beyond the bookends already shown above - see below).
      setPunches(daysAgoFromToday(date) === 2 ? mockPunchesFor(mockAttendanceRecord(date, { checkInAt: `${date}T09:05:00` })) : []);
      return;
    }
    attendanceApi.punches(date, token)
      .then((p) => { if (!cancelled) setPunches(p); })
      .catch((err) => { if (!cancelled) setError(err instanceof Error ? err.message : 'Failed to load punch history'); });
    return () => { cancelled = true; };
  }, [date, token, refreshKey, isPreviewMode]);

  if (error) {
    return <div style={{ fontSize: 11, color: 'var(--risk)' }}>Punch history: {error}</div>;
  }
  if (punches === null) {
    return <div style={{ fontSize: 11, color: 'var(--txt-dim)' }}>Loading punch history…</div>;
  }
  if (punches.length === 0) return null;

  // Oldest first, matching the Keka reference (earliest punch at top, latest at bottom) - the
  // API doesn't guarantee an order, so this is display-only, not a data change.
  const sortedPunches = [...punches].sort((a, b) => a.checkInAt.localeCompare(b.checkInAt));
  const officeSessions = sortedPunches.filter(p => p.source !== 'WEB_REMOTE').map(p => ({ key: p.id, checkInAt: p.checkInAt, checkOutAt: p.checkOutAt, note: p.note }));
  const webSessions = sortedPunches.filter(p => p.source === 'WEB_REMOTE').map(p => ({ key: p.id, checkInAt: p.checkInAt, checkOutAt: p.checkOutAt, note: p.note }));

  // Every punch - including a single still-open office session right after the first
  // check-in of the day - is shown here; the only suppression is the "no punches yet"
  // empty case handled above (punches.length === 0).
  return (
    <div>
      <div style={{ display: 'flex', alignItems: 'center', gap: 4, fontSize: 9.5, color: 'var(--txt-dim)', textTransform: 'uppercase', letterSpacing: '.06em', marginBottom: 8 }}>
        <Clock size={10.5} /> Punch History
      </div>
      <div style={{ display: 'flex', flexDirection: 'column', gap: 10 }}>
        <PunchSourceGroup label="Check-In / Check-Out" sessions={officeSessions} workDate={date} />
        <PunchSourceGroup label="Web Check-In / Check-Out (Work From Home)" sessions={webSessions} workDate={date} />
      </div>
    </div>
  );
}

function SourceTag({ source }: { source: string | null }) {
  if (!source) return dash;
  const label = source === 'REGULARIZATION' ? 'Regularized' : source === 'WEB_REMOTE' ? 'Web Remote' : 'System';
  return <span>{label}</span>;
}

function SectionHeading({ title, hint }: { title: string; hint?: string }) {
  return (
    <div style={{ marginBottom: 10 }}>
      <h2 style={{
        fontFamily: 'Inter, sans-serif', fontSize: 13, fontWeight: 700,
        color: 'var(--txt)', margin: 0,
      }}>{title}</h2>
      {hint && <p style={{ fontSize: 11, color: 'var(--txt-dim)', marginTop: 3 }}>{hint}</p>}
    </div>
  );
}

function Field({ label, children }: { label: string; children: React.ReactNode }) {
  const id = useId();
  const boxRef = useRef<HTMLDivElement>(null);
  const only = isValidElement(children) ? (children as React.ReactElement<{ id?: string }>) : null;
  const native = !!only && typeof only.type === 'string' && ['input', 'select', 'textarea'].includes(only.type);
  return (
    <div ref={boxRef}>
      <label htmlFor={native ? (only!.props.id ?? id) : undefined} style={{ ...labelStyle, cursor: 'pointer' }}
        onClick={native ? undefined : () => boxRef.current?.querySelector<HTMLElement>('input,select,textarea')?.focus()}>{label}</label>
      {native ? cloneElement(only!, { id: only!.props.id ?? id }) : children}
    </div>
  );
}

/** A date field opens its calendar wherever it is clicked, not only on the small icon. */
const openPicker = (e: React.MouseEvent<HTMLInputElement>) => { try { e.currentTarget.showPicker?.(); } catch { /* not allowed here: the field still takes typing */ } };

/** Picks a header icon from the dialog title - presentation only. */
function modalIconFor(title: string): LucideIcon {
  const t = title.toLowerCase();
  if (t.includes('check out') || t.includes('check-out') || t.includes('clock-out')) return LogOut;
  if (t.includes('web') || t.includes('clock-in') || t.includes('check-in')) return Wifi;
  if (t.includes('work from home') || t.includes('wfh')) return Home;
  if (t.includes('partial')) return Sun;
  if (t.includes('regulariz')) return Pencil;
  if (t.includes('overtime')) return Clock;
  if (t.includes('approve')) return CheckCircle2;
  if (t.includes('reject')) return XCircle;
  if (t.includes('policy')) return ShieldCheck;
  if (t.includes('detail') || t.includes('attendance')) return CalendarDays;
  return FileText;
}

/** One-line helper under a popup title - presentation only. */
function modalSubtitleFor(title: string): string | null {
  const t = title.toLowerCase();
  if (t.startsWith('request attendance regularization')) return 'Correct a missed or wrong punch for a past day.';
  if (t.startsWith('edit regularization')) return 'Update your pending regularization request.';
  if (t === 'work from home') return 'Request remote work for one or more days.';
  if (t.startsWith('request partial day')) return 'Late arrival, early leaving or time off during the shift.';
  if (t.startsWith('web clock-in')) return 'Add a short note about where you are working from.';
  if (t.startsWith('check out')) return 'This closes out your working day.';
  return null;
}

function ModalHeader({ title, onClose }: { title: string; onClose: () => void }) {
  const Icon = modalIconFor(title);
  const sub = modalSubtitleFor(title);
  return (
    <div className="nf-am-head">
      <span className="nf-am-ico"><Icon size={19} /></span>
      <div className="nf-am-titles">
        <div className="nf-am-title">{title}</div>
        {sub && <div className="nf-am-sub">{sub}</div>}
      </div>
      <button onClick={onClose} aria-label="Close" className="nf-modal-close nf-am-x">
        <X size={16} />
      </button>
    </div>
  );
}

/**
 * ONE consistent detail-interaction shell for the Attendance dashboard - a right-side sliding
 * drawer, used by every "click for more detail" interaction added across Today, Attendance
 * Health, the KPI tiles, and the Attendance Log (replacing what used to be several different
 * centered modals for the same kind of read-only detail view). Action forms (Regularize, Web
 * Clock-In, Partial Day, etc.) are unaffected - those keep the existing centered `overlayStyle`/
 * `modalStyle` modal, since they're a different interaction (a submission, not a detail read).
 * Reuses `.nf-drawer-responsive` (already defined for other drawers in the app) so it goes
 * near-full-width on mobile without introducing a new breakpoint convention.
 */
function DetailDrawer({ title, onClose, children }: { title: string; onClose: () => void; children: React.ReactNode }) {
  useEffect(() => {
    function onKeyDown(e: KeyboardEvent) {
      if (e.key === 'Escape') onClose();
    }
    document.addEventListener('keydown', onKeyDown);
    const prevOverflow = document.body.style.overflow;
    document.body.style.overflow = 'hidden';
    return () => {
      document.removeEventListener('keydown', onKeyDown);
      document.body.style.overflow = prevOverflow;
    };
  }, [onClose]);

  // Portaled straight to document.body: several ancestors up the Attendance dashboard carry a
  // `.nf-section-enter` entrance animation, and a completed CSS animation that touched
  // `transform` leaves a resolved (identity) transform on the element - which, per the CSS
  // spec, makes that ancestor a new containing block for `position: fixed` descendants. Nested
  // normally, the drawer would render clipped to wherever it was mounted instead of the actual
  // viewport edge. Portaling escapes that entirely, the same way the page's own hover tooltip
  // (TimelineBar) already does.
  return createPortal(
    <div
      style={{ position: 'fixed', inset: 0, background: 'rgba(0,0,0,.5)', zIndex: 500 }}
      onClick={onClose}
    >
      <div
        role="dialog"
        aria-modal="true"
        aria-label={title}
        className="nf-drawer-panel nf-drawer-responsive"
        onClick={(e) => e.stopPropagation()}
        style={{
          position: 'fixed', top: 0, right: 0, bottom: 0, width: 420, maxWidth: '94vw',
          background: 'var(--panel)', borderLeft: '1px solid var(--line)',
          boxShadow: '-16px 0 44px rgba(0,0,0,.4)', display: 'flex', flexDirection: 'column',
          zIndex: 501, overflowY: 'auto',
        }}
      >
        <ModalHeader title={title} onClose={onClose} />
        <div style={{ padding: '6px 22px 24px', flex: 1, display: 'flex', flexDirection: 'column' }}>{children}</div>
      </div>
    </div>,
    document.body,
  );
}

/**
 * Keka's exact "Oh No!!" hard-stop error card - used for every submit-time validation failure
 * across the request modals (past date, over the per-request duration ceiling, missing
 * required fields), so there's one consistent error presentation instead of a plain text line.
 * Dismissible; never blocks the fields behind it from being edited.
 */
function OhNoError({ message, onDismiss }: { message: string; onDismiss: () => void }) {
  return (
    <div style={{ display: 'flex', alignItems: 'flex-start', gap: 10, background: 'rgba(228,55,61,.08)', border: '1px solid rgba(228,55,61,.3)', borderRadius: 9, padding: '11px 12px' }}>
      <div style={{ width: 20, height: 20, borderRadius: '50%', background: '#E4373D', color: '#fff', display: 'flex', alignItems: 'center', justifyContent: 'center', flexShrink: 0, marginTop: 1 }}>
        <X size={12} strokeWidth={3} />
      </div>
      <div style={{ flex: 1, minWidth: 0 }}>
        <div style={{ fontWeight: 700, color: '#E4373D', fontSize: 12.5, marginBottom: 2 }}>Oh No!!</div>
        <div style={{ fontSize: 12, color: 'var(--txt-mut)', lineHeight: 1.4 }}>{message}</div>
      </div>
      <button onClick={onDismiss} style={{ background: 'none', border: 'none', cursor: 'pointer', color: 'var(--txt-dim)', padding: 2, display: 'flex', flexShrink: 0 }}>
        <X size={14} />
      </button>
    </div>
  );
}

// ─── Tooltip (hover-only, portal-rendered) ─────────────────────────────────────
// No tooltip component exists in this project and no UI library (MUI/Radix/Antd/etc.) is
// installed, so this is a minimal from-scratch implementation matching the page's existing
// inline-style conventions. Rendered through a portal so it always sits above any local
// overflow/z-index context (table scroll containers, modals) rather than being clipped by them.
function Tooltip({ content, children }: { content: React.ReactNode; children: React.ReactNode }) {
  const [coords, setCoords] = useState<{ top: number; left: number; placement: 'top' | 'bottom' } | null>(null);
  const anchorRef = useRef<HTMLSpanElement>(null);
  const TOOLTIP_MAX_WIDTH = 340;
  const GAP = 8;

  function show() {
    const el = anchorRef.current;
    if (!el) return;
    const rect = el.getBoundingClientRect();
    // Prefer above; fall back to below only when there isn't reasonably enough headroom -
    // exact fit is re-checked after render isn't needed since the tooltip is capped/wrapped.
    const placement: 'top' | 'bottom' = rect.top >= 120 + GAP ? 'top' : 'bottom';
    const maxLeft = Math.max(GAP, window.innerWidth - GAP - TOOLTIP_MAX_WIDTH);
    const left = Math.min(Math.max(rect.left, GAP), maxLeft);
    setCoords({ top: placement === 'top' ? rect.top - GAP : rect.bottom + GAP, left, placement });
  }
  function hide() {
    setCoords(null);
  }

  return (
    <>
      <span
        ref={anchorRef}
        onMouseEnter={show}
        onMouseLeave={hide}
        onFocus={show}
        onBlur={hide}
        style={{ display: 'block', minWidth: 0, maxWidth: '100%' }}
      >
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
            padding: '8px 11px',
            fontSize: 11.5,
            lineHeight: 1.5,
            whiteSpace: 'pre-wrap',
            wordBreak: 'break-word',
            overflowWrap: 'anywhere',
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

/** Column widths for a fixed-layout request table - see reqTableStyle. */
function ReqColGroup({ widths }: { widths: string[] }) {
  return <colgroup>{widths.map((w, i) => <col key={i} style={{ width: w }} />)}</colgroup>;
}

/** Single-line, ellipsis-truncated text with a hover tooltip revealing the full content. */
function TruncatedText({ text, style }: { text: string | null | undefined; style?: React.CSSProperties }) {
  if (!text) return dash;
  return (
    <Tooltip content={text}>
      <span style={{ display: 'block', overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap', maxWidth: '100%', ...style }}>
        {text}
      </span>
    </Tooltip>
  );
}

// ─── Request Regularization Modal (create or edit-while-pending) ──────────────
// A Selected Date / Shift Timings header, editable Corrected Check-in / Corrected Check-out
// fields (pre-filled from the day's on-file attendance record when one exists, blank otherwise
// - a date with no attendance record at all never blocks submission, only requires at least one
// of the two corrected times), a fixed "exempt this day from penalty" statement, a
// remaining-balance readout with View Details, and a single required Note. No "Assign To" field
// - the backend always routes to the employee's current reporting manager.
function RequestModal({ onClose, onSaved, token, editing, approvedDates, isSuperAdmin, initialDate }: {
  onClose: () => void;
  onSaved: (r: RegularizationRecord) => void;
  token: string;
  editing?: RegularizationRecord;
  /** Attendance dates that already have an APPROVED regularization - resubmission is blocked. */
  approvedDates: Set<string>;
  /** Super Admin is exempt from the date-window restriction below (Requirement 1). */
  isSuperAdmin: boolean;
  /** Pre-selects a date on a fresh (non-editing) request - e.g. opened from a specific day's Attendance Log entry. */
  initialDate?: string;
}) {
  const { showToast } = useToast();
  const { formatDuration } = useTimeFormat();
  const today = todayIsoDate();
  // Earliest attendance date the request window allows - not enforced via the date picker's
  // min/max (any date remains pickable there), only as a submit-time check below (and by the
  // backend, which is the actual source of truth). Super Admin has no lower bound at all - "any
  // number of previous days" per Requirement 1.
  const minDate = isSuperAdmin ? undefined : isoDaysAgo(REGULARIZATION_LOOKBACK_DAYS - 1);
  // No pre-join dates - applies to everyone, including Super Admin (unlike the lookback window
  // above): there's simply no attendance to correct before the employee existed. Mirrors
  // RegularizationService.assertNotBeforeJoiningDate, the actual boundary.
  const [joiningDate, setJoiningDate] = useState<string | null>(null);
  useEffect(() => {
    profileApi.get(token).then((p) => setJoiningDate(p.joiningDate)).catch(() => setJoiningDate(null));
  }, [token]);
  const [attendanceDate, setAttendanceDate] = useState(editing?.attendanceDate ?? initialDate ?? today);
  const [reason, setReason] = useState(editing?.reason ?? '');
  // No manual approver selection and no "Assign To" display - the backend always routes to
  // the employee's current reporting manager (EmployeeManagerHistory) when managerUserId is
  // omitted from the submit payload below.
  const [loadingPunch, setLoadingPunch] = useState(false);
  // Manual fallback for a date with no attendance record on file at all (e.g. a missed punch) -
  // pre-filled from the request being edited, if any, so re-opening an edit never loses a
  // manually-entered time.
  const [manualCheckInText, setManualCheckInText] = useState(isoToTimeText(editing?.requestedCheckIn));
  const [manualCheckOutText, setManualCheckOutText] = useState(isoToTimeText(editing?.requestedCheckOut));
  const [balance, setBalance] = useState<RegularizationBalance | null>(null);
  const [showBalanceDetails, setShowBalanceDetails] = useState(false);
  const balanceDetailsRef = useRef<HTMLDivElement>(null);
  useCloseOnOutsideClick(balanceDetailsRef, () => setShowBalanceDetails(false));
  const [submitting, setSubmitting] = useState(false);
  const [submitAttempted, setSubmitAttempted] = useState(false);
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    regularizationApi.balance(token).then(setBalance).catch(() => setBalance(null));
  }, [token]);

  // Punch lookup: what's already on file for the chosen date, if anything - used only to seed
  // the editable Corrected Check-in/Check-out fields below with a starting value. Re-seeds
  // whenever the date changes: prefers this same request's own previously-submitted correction
  // (when editing a request already filed for this exact date) over the day's on-file punch, and
  // falls back to blank when neither exists - never blocks on a date with no punch at all.
  useEffect(() => {
    if (!attendanceDate) return;
    let cancelled = false;
    setLoadingPunch(true);
    const seedFromEditing = editing?.attendanceDate === attendanceDate;
    attendanceApi.punchForDate(attendanceDate, token)
      .then((punch) => {
        if (cancelled) return;
        setManualCheckInText(isoToTimeText(seedFromEditing ? editing?.requestedCheckIn : punch?.checkInAt));
        setManualCheckOutText(isoToTimeText(seedFromEditing ? editing?.requestedCheckOut : punch?.checkOutAt));
      })
      .catch(() => {
        if (cancelled) return;
        setManualCheckInText(isoToTimeText(seedFromEditing ? editing?.requestedCheckIn : null));
        setManualCheckOutText(isoToTimeText(seedFromEditing ? editing?.requestedCheckOut : null));
      })
      .finally(() => { if (!cancelled) setLoadingPunch(false); });
    return () => { cancelled = true; };
    // eslint-disable-next-line react-hooks/exhaustive-deps -- `editing` is a stable prop for the modal's lifetime
  }, [attendanceDate, token]);

  const manualCheckInValue = parseTimeText(manualCheckInText);
  const manualCheckOutValue = parseTimeText(manualCheckOutText);
  const checkInInvalid = !!manualCheckInText.trim() && !manualCheckInValue;
  const checkOutInvalid = !!manualCheckOutText.trim() && !manualCheckOutValue;
  const hasManualEntry = !!manualCheckInValue || !!manualCheckOutValue;

  // Total Hours readout - only once both corrected times are entered. Checkout at or before
  // checkin's clock time on the same date means it rolls into the next calendar day (same
  // overnight-shift assumption the backend applies in RegularizationService.resolveTimes).
  const checkInMinutes = manualCheckInValue ? minutesSinceMidnight(timeValueToIso(attendanceDate, manualCheckInValue)) : null;
  const checkOutMinutes = manualCheckOutValue ? minutesSinceMidnight(timeValueToIso(attendanceDate, manualCheckOutValue)) : null;
  const totalMinutes = checkInMinutes != null && checkOutMinutes != null
    ? (checkOutMinutes <= checkInMinutes ? checkOutMinutes + 1440 - checkInMinutes : checkOutMinutes - checkInMinutes)
    : null;

  // A date that already has an APPROVED regularization can't be re-requested - editing that
  // same request (its own date, unchanged) is not a duplicate.
  const dateAlreadyApproved = !!attendanceDate
    && attendanceDate !== editing?.attendanceDate
    && approvedDates.has(attendanceDate);

  // Requirement 1: Employee/Manager/HR can only submit for a date within the last
  // REGULARIZATION_LOOKBACK_DAYS days (today counts as one) - checked only here, at submit
  // time, not via the date picker (which allows picking any date freely). Super Admin never
  // trips this check. The backend re-validates the same rule regardless - see
  // RegularizationService.validateLookbackWindow.
  const dateOutsideWindow = !isSuperAdmin && !!attendanceDate && !!minDate && attendanceDate < minDate;
  const beforeJoiningDate = !!attendanceDate && !!joiningDate && attendanceDate < joiningDate;

  async function handleSubmit(e: React.FormEvent) {
    e.preventDefault();
    setSubmitAttempted(true);

    const dateMissing = !attendanceDate;
    const reasonMissing = !reason.trim();

    if (dateMissing || reasonMissing) {
      setError('Fill in every required field shown above.');
      return;
    }
    // These three are shown inline instead (see the submitAttempted-gated fields above) - just
    // block the network call here rather than duplicating the same text into the dismissible
    // banner too. Mirrors WFH's prior-notice check in AttendanceRequestModal.
    if (dateAlreadyApproved || beforeJoiningDate || dateOutsideWindow) return;
    if (checkInInvalid || checkOutInvalid) {
      setError('Enter a valid 12-hour time, e.g. 09:30 AM or 5:45 PM.');
      return;
    }
    if (!hasManualEntry) {
      setError('Enter a Corrected Check-in or Corrected Check-out time.');
      return;
    }
    setSubmitting(true); setError(null);
    try {
      const payload: SubmitRegularizationPayload = {
        attendanceDate,
        requestedCheckIn: manualCheckInValue ? timeValueToIso(attendanceDate, manualCheckInValue) : undefined,
        requestedCheckOut: manualCheckOutValue ? timeValueToIso(attendanceDate, manualCheckOutValue) : undefined,
        reason: reason.trim(),
      };
      const saved = editing
        ? await regularizationApi.update(editing.id, payload, token)
        : await regularizationApi.submit(payload, token);
      onSaved(saved);
      showToast('success', editing ? 'Regularization request updated' : 'Regularization request submitted');
      onClose();
    } catch (err) {
      const msg = err instanceof Error ? err.message : 'Submission failed';
      setError(msg);
      showToast('error', msg);
    } finally { setSubmitting(false); }
  }

  return createPortal(
    <div style={overlayStyle}>
      <div className="nf-modal" style={modalStyle}>
        <ModalHeader title={editing ? 'Edit Regularization Request' : 'Request Attendance Regularization'} onClose={onClose} />
        <form onSubmit={handleSubmit} style={{ padding: 24, display: 'flex', flexDirection: 'column', gap: 14 }}>
          {error && <div style={{ color: 'var(--risk)', background: 'rgba(228,55,61,.08)', border: '1px solid rgba(228,55,61,.2)', borderRadius: 6, padding: '10px 14px', fontSize: 12.5 }}>{error}</div>}
          <div>
            <Field label="Selected Date (required)">
              <input type="date" onClick={openPicker} style={inputStyle} value={attendanceDate}
                onChange={e => { setAttendanceDate(e.target.value); setSubmitAttempted(false); }} />
            </Field>
            {submitAttempted && !attendanceDate && <div style={fieldErrorStyle}>Attendance Date is required.</div>}
            {submitAttempted && dateAlreadyApproved && <div style={fieldErrorStyle}>Already raised regularization for this date.</div>}
            {submitAttempted && beforeJoiningDate && joiningDate && (
              <div style={fieldErrorStyle}>You joined on {formatCutoffDay(joiningDate)}. You cannot request regularization for a date before that.</div>
            )}
            {submitAttempted && !beforeJoiningDate && dateOutsideWindow && minDate && (
              <div style={fieldErrorStyle}>You are not allowed to apply regularization for this date after {formatCutoffDay(minDate)}.</div>
            )}
          </div>

          <div>
            <div style={{ display: 'flex', gap: 16, flexWrap: 'wrap' }}>
              <div style={{ flex: 1, minWidth: 140 }}>
                <Field label="Corrected Check-in">
                  <input type="text" inputMode="text" maxLength={8} placeholder="e.g. 09:30 AM" disabled={loadingPunch}
                    style={{ ...inputStyle, ...(checkInInvalid ? { borderColor: 'var(--risk)' } : {}) }}
                    value={manualCheckInText}
                    onChange={e => setManualCheckInText(maskTimeInput(e.target.value, manualCheckInText))} />
                </Field>
                {checkInInvalid && <div style={fieldErrorStyle}>Enter a valid 12-hour time, e.g. 09:30 AM.</div>}
              </div>
              <div style={{ flex: 1, minWidth: 140 }}>
                <Field label="Corrected Check-out">
                  <input type="text" inputMode="text" maxLength={8} placeholder="e.g. 06:30 PM" disabled={loadingPunch}
                    style={{ ...inputStyle, ...(checkOutInvalid ? { borderColor: 'var(--risk)' } : {}) }}
                    value={manualCheckOutText}
                    onChange={e => setManualCheckOutText(maskTimeInput(e.target.value, manualCheckOutText))} />
                </Field>
                {checkOutInvalid && <div style={fieldErrorStyle}>Enter a valid 12-hour time, e.g. 06:30 PM.</div>}
              </div>
            </div>
            {totalMinutes != null && (
              <div style={{ fontSize: 12, color: 'var(--txt-mut)', marginTop: 6 }}>
                Total Hours: <strong style={{ color: 'var(--txt)' }}>{formatDuration(totalMinutes)}</strong>
              </div>
            )}
            {submitAttempted && !hasManualEntry && !checkInInvalid && !checkOutInvalid && (
              <div style={fieldErrorStyle}>Enter a Corrected Check-in or Corrected Check-out time.</div>
            )}
          </div>

          <div className="nf-am-callout" style={{ display: 'flex', alignItems: 'center', gap: 10 }}>
            <input type="radio" checked readOnly aria-label="Raise regularization request" />
            <span style={{ fontSize: 12.5, color: 'var(--txt)' }}>
              Raise regularization request to exempt this day from penalization policy.
            </span>
          </div>

          <div ref={balanceDetailsRef} style={{ position: 'relative' }}>
            <div className="nf-am-balance" style={{ fontSize: 12, color: 'var(--txt-mut)', display: 'flex', alignItems: 'center', gap: 6 }}>
              <Info size={13} />
              {balance ? (
                balance.unlimited
                  ? <>Remaining balance: <strong style={{ color: 'var(--txt)' }}>Unlimited</strong></>
                  : <>Remaining balance: <strong style={{ color: 'var(--txt)' }}>{balance.remainingCount} request{balance.remainingCount === 1 ? '' : 's'}</strong></>
              ) : 'Remaining balance: -'}
              {balance && !balance.unlimited && (
                <button type="button" onClick={() => setShowBalanceDetails((s) => !s)}
                  style={{ background: 'none', border: 'none', color: 'var(--brand)', fontSize: 12, fontWeight: 600, cursor: 'pointer', padding: 0 }}>
                  View Details
                </button>
              )}
            </div>
            {showBalanceDetails && balance && !balance.unlimited && (
              <div style={{ position: 'absolute', top: '100%', left: 0, marginTop: 6, zIndex: 30, background: 'var(--panel)', border: '1px solid var(--line)', borderRadius: 9, boxShadow: '0 8px 24px rgba(0,0,0,.35)', minWidth: 260, overflow: 'hidden' }}>
                <table style={{ width: '100%', borderCollapse: 'collapse', fontSize: 11.5 }}>
                  <thead>
                    <tr>
                      <th style={{ textAlign: 'left', padding: '8px 12px', color: 'var(--txt-dim)', fontWeight: 600, borderBottom: '1px solid var(--line)' }}>Period</th>
                      <th style={{ textAlign: 'right', padding: '8px 12px', color: 'var(--txt-dim)', fontWeight: 600, borderBottom: '1px solid var(--line)' }}>Balance</th>
                    </tr>
                  </thead>
                  <tbody>
                    <tr>
                      <td style={{ padding: '8px 12px', color: 'var(--txt)' }}>
                        {formatShortDay(monthStartIso(attendanceDate))} - {formatShortDay(monthEndIso(attendanceDate))}
                      </td>
                      <td style={{ padding: '8px 12px', color: 'var(--txt)', textAlign: 'right' }}>
                        {balance.remainingCount}/{balance.limitCount} requests
                      </td>
                    </tr>
                  </tbody>
                </table>
              </div>
            )}
          </div>

          <Field label="Note (required)">
            <textarea
              style={{ ...inputStyle, minHeight: 80, resize: 'vertical', fontFamily: 'inherit' }}
              value={reason}
              onChange={e => setReason(e.target.value)}
              placeholder="Enter note"
            />
            {submitAttempted && !reason.trim() && <div style={fieldErrorStyle}>Note is required.</div>}
          </Field>

          <div className="nf-modal-actions" style={{ display: 'flex', gap: 10, justifyContent: 'flex-end', ['--nf-modal-pad' as string]: '24px' }}>
            <button type="button" onClick={onClose} style={{ background: 'var(--raised2)', color: 'var(--txt-mut)', border: '1px solid var(--line2)', borderRadius: 7, padding: '9px 18px', fontSize: 12.5, cursor: 'pointer' }}>Cancel</button>
            {/* Never disabled for dateAlreadyApproved/beforeJoiningDate/dateOutsideWindow - those
                are policy violations surfaced only after a Request click (see submitAttempted),
                same as WFH's prior-notice check; disabling here would block the very click that's
                supposed to reveal them. */}
            <button type="submit" disabled={submitting || loadingPunch}
              style={{
                background: 'var(--brand)', color: '#fff', border: 'none', borderRadius: 7, padding: '9px 20px', fontSize: 12.5, fontWeight: 600,
                cursor: (submitting || loadingPunch) ? 'not-allowed' : 'pointer',
                opacity: (submitting || loadingPunch) ? 0.7 : 1,
              }}>
              {submitting ? 'Saving…' : editing ? 'Save Changes' : 'Request'}
            </button>
          </div>
        </form>
      </div>
    </div>,
    document.body,
  );
}

/**
 * Full, unclamped text block - no ellipsis, no hover-tooltip dependency. Long text wraps
 * naturally within the modal's width. Used for Reason/Comments in the details popup, where the
 * complete content must always be visible (unlike the table cells, which still use
 * TruncatedText - this component is deliberately separate from that one).
 */
function FullText({ text, style }: { text: string | null | undefined; style?: React.CSSProperties }) {
  if (!text) return <>{dash}</>;
  return (
    <div style={{ whiteSpace: 'pre-wrap', wordBreak: 'break-word', overflowWrap: 'anywhere', ...style }}>
      {text}
    </div>
  );
}

// ─── Request Details Modal (read-only - replaces the old Comments table column) ──────
function RequestDetailsModal({ request, onClose }: { request: RegularizationRecord; onClose: () => void }) {
  const { formatTime, formatDuration } = useTimeFormat();
  // Mirrors ReviewerCell's logic: who's responsible for the *next* action while still in
  // flight (assigned manager while PENDING, whichever HR/Super Admin queue while
  // PARTIALLY_APPROVED), or who made the final call once resolved.
  const approverLabel = request.status === 'PENDING' ? 'Current Approver'
    : request.status === 'PARTIALLY_APPROVED' ? 'Awaiting Final Approval From'
    : request.status === 'APPROVED' ? 'Approved By' : 'Rejected By';
  const approverName = request.status === 'PENDING' || request.status === 'PARTIALLY_APPROVED'
    ? request.assignedApproverName : request.reviewedByName;

  return createPortal(
    <div style={overlayStyle}>
      <div className="nf-modal" style={{ ...modalStyle, maxWidth: 460, overflowX: 'hidden' }}>
        <ModalHeader title="Regularization Request Details" onClose={onClose} />
        <div style={{ padding: 24, display: 'flex', flexDirection: 'column', gap: 16, maxWidth: '100%', overflowX: 'hidden' }}>
          <div style={{ display: 'flex', gap: 20, flexWrap: 'wrap' }}>
            <div>
              <div style={labelStyle}>Date</div>
              <div style={{ fontSize: 13, fontWeight: 600, color: 'var(--txt)' }}>{formatDay(request.attendanceDate)}</div>
            </div>
            <div>
              <div style={labelStyle}>Status</div>
              <RegularizationStatusPill status={request.status} />
            </div>
          </div>
          <div style={{ display: 'flex', gap: 20, flexWrap: 'wrap' }}>
            <div>
              <div style={labelStyle}>Requested In</div>
              <div style={{ fontSize: 13, color: 'var(--txt)' }}>{formatTime(request.requestedCheckIn) ?? dash}</div>
            </div>
            <div>
              <div style={labelStyle}>Requested Out</div>
              <div style={{ fontSize: 13, color: 'var(--txt)' }}>{formatTime(request.requestedCheckOut) ?? dash}</div>
            </div>
            <div>
              <div style={labelStyle}>Total Hours</div>
              <div style={{ fontSize: 13, color: 'var(--txt)' }}>{formatDuration(request.totalMinutes) ?? dash}</div>
            </div>
          </div>
          <div style={{ maxWidth: '100%', minWidth: 0 }}>
            <div style={labelStyle}>Reason</div>
            <FullText text={request.reason} style={{ fontSize: 12.5, color: 'var(--txt-mut)' }} />
          </div>
          <div>
            <div style={labelStyle}>{approverLabel}</div>
            <div style={{ fontSize: 13, color: 'var(--txt)' }}>{approverName ?? dash}</div>
          </div>
          {/* Two-stage audit trail - shown once each stage has actually happened, so a
              still-PENDING request shows neither and a fully-APPROVED one shows both. */}
          {request.approvedByName && (
            <div style={{ display: 'flex', gap: 20, flexWrap: 'wrap' }}>
              <div>
                <div style={labelStyle}>Approved By (Manager)</div>
                <div style={{ fontSize: 13, color: 'var(--txt)' }}>{request.approvedByName}</div>
              </div>
              <div>
                <div style={labelStyle}>Approved At</div>
                <div style={{ fontSize: 13, color: 'var(--txt)' }}>{fmtDateTime(request.approvedAt)}</div>
              </div>
            </div>
          )}
          {request.finalApprovedByName && (
            <div style={{ display: 'flex', gap: 20, flexWrap: 'wrap' }}>
              <div>
                <div style={labelStyle}>Final Approved By</div>
                <div style={{ fontSize: 13, color: 'var(--txt)' }}>{request.finalApprovedByName}</div>
              </div>
              <div>
                <div style={labelStyle}>Final Approved At</div>
                <div style={{ fontSize: 13, color: 'var(--txt)' }}>{fmtDateTime(request.finalApprovedAt)}</div>
              </div>
            </div>
          )}
          <div style={{ maxWidth: '100%', minWidth: 0 }}>
            <div style={labelStyle}>Comments</div>
            <FullText text={request.reviewComment} style={{ fontSize: 12.5, color: 'var(--txt-mut)' }} />
          </div>
          <div style={{ display: 'flex', justifyContent: 'flex-end' }}>
            <button onClick={onClose} style={{ background: 'var(--raised2)', color: 'var(--txt-mut)', border: '1px solid var(--line2)', borderRadius: 7, padding: '9px 18px', fontSize: 12.5, cursor: 'pointer' }}>Close</button>
          </div>
        </div>
      </div>
    </div>,
    document.body,
  );
}

// ─── Approve Confirmation Modal ────────────────────────────────────────────────
function ConfirmApproveModal({ request, onClose, onApproved, token }: {
  request: RegularizationRecord; onClose: () => void; onApproved: (r: RegularizationRecord) => void; token: string;
}) {
  const { showToast } = useToast();
  const { formatTime } = useTimeFormat();
  const [comment, setComment] = useState('');
  const [submitting, setSubmitting] = useState(false);

  async function handleConfirm() {
    setSubmitting(true);
    try {
      const updated = await regularizationApi.approve(request.id, token, comment.trim() || undefined);
      onApproved(updated);
      showToast('success', 'Request approved and attendance record updated');
      onClose();
    } catch (err) {
      showToast('error', err instanceof Error ? err.message : 'Approve failed');
      setSubmitting(false);
    }
  }

  return createPortal(
    <div style={overlayStyle}>
      <div className="nf-modal" style={{ ...modalStyle, maxWidth: 420 }}>
        <ModalHeader title={`Approve · ${request.employeeName}`} onClose={onClose} />
        <div style={{ padding: 24 }}>
          <div style={{ fontSize: 12.5, color: 'var(--txt-mut)', marginBottom: 14 }}>
            {formatDay(request.attendanceDate)} · {formatTime(request.requestedCheckIn) ?? dash} → {formatTime(request.requestedCheckOut) ?? dash}
          </div>
          <Field label="Comment (optional)">
            <textarea
              style={{ ...inputStyle, minHeight: 70, resize: 'vertical', fontFamily: 'inherit' }}
              value={comment}
              onChange={e => setComment(e.target.value)}
              placeholder="Optional note for the employee"
            />
          </Field>
          <div style={{ display: 'flex', gap: 10, justifyContent: 'flex-end', marginTop: 16 }}>
            <button onClick={onClose} style={{ background: 'var(--raised2)', color: 'var(--txt-mut)', border: '1px solid var(--line2)', borderRadius: 7, padding: '9px 18px', fontSize: 12.5, cursor: 'pointer' }}>Cancel</button>
            <button onClick={handleConfirm} disabled={submitting} style={{ background: '#2FB67C', color: '#fff', border: 'none', borderRadius: 7, padding: '9px 20px', fontSize: 12.5, fontWeight: 600, cursor: submitting ? 'not-allowed' : 'pointer', opacity: submitting ? 0.7 : 1 }}>
              {submitting ? 'Approving…' : 'Confirm Approval'}
            </button>
          </div>
        </div>
      </div>
    </div>,
    document.body,
  );
}

// ─── Reject Modal ──────────────────────────────────────────────────────────────
function RejectModal({ request, onClose, onRejected, token }: { request: RegularizationRecord; onClose: () => void; onRejected: (r: RegularizationRecord) => void; token: string }) {
  const { showToast } = useToast();
  const [comment, setComment] = useState('');
  const [submitting, setSubmitting] = useState(false);
  const [error, setError] = useState<string | null>(null);

  async function handleReject() {
    if (!comment.trim()) { setError('A comment is required when rejecting a request.'); return; }
    setSubmitting(true); setError(null);
    try {
      const updated = await regularizationApi.reject(request.id, comment.trim(), token);
      onRejected(updated);
      showToast('success', 'Request rejected');
      onClose();
    } catch (err) {
      const msg = err instanceof Error ? err.message : 'Reject failed';
      setError(msg);
      showToast('error', msg);
    } finally { setSubmitting(false); }
  }

  return createPortal(
    <div style={overlayStyle}>
      <div className="nf-modal" style={{ ...modalStyle, maxWidth: 420 }}>
        <ModalHeader title={`Reject · ${request.employeeName}`} onClose={onClose} />
        <div style={{ padding: 24 }}>
          {error && <div style={{ color: 'var(--risk)', marginBottom: 14, fontSize: 12.5 }}>{error}</div>}
          <Field label="Reason for rejection (required)">
            <textarea
              style={{ ...inputStyle, minHeight: 80, resize: 'vertical', fontFamily: 'inherit' }}
              value={comment}
              onChange={e => setComment(e.target.value)}
              placeholder="Explain why this request is being rejected"
            />
          </Field>
          <div style={{ display: 'flex', gap: 10, justifyContent: 'flex-end', marginTop: 16 }}>
            <button onClick={onClose} style={{ background: 'var(--raised2)', color: 'var(--txt-mut)', border: '1px solid var(--line2)', borderRadius: 7, padding: '9px 18px', fontSize: 12.5, cursor: 'pointer' }}>Cancel</button>
            <button onClick={handleReject} disabled={submitting} style={{ background: '#C0392B', color: '#fff', border: 'none', borderRadius: 7, padding: '9px 20px', fontSize: 12.5, fontWeight: 600, cursor: submitting ? 'not-allowed' : 'pointer', opacity: submitting ? 0.7 : 1 }}>
              {submitting ? 'Rejecting…' : 'Reject Request'}
            </button>
          </div>
        </div>
      </div>
    </div>,
    document.body,
  );
}

// ─── Bulk Approve / Bulk Reject Modal ──────────────────────────────────────────
// Comment is optional for bulk-approve (mirrors ConfirmApproveModal) and required for
// bulk-reject (mirrors RejectModal) - same validation split as the single-item actions.
function BulkActionModal({ action, ids, token, onClose, onDone }: {
  action: 'APPROVE' | 'REJECT';
  ids: string[];
  token: string;
  onClose: () => void;
  onDone: () => void;
}) {
  const { showToast } = useToast();
  const [comment, setComment] = useState('');
  const [submitting, setSubmitting] = useState(false);
  const [error, setError] = useState<string | null>(null);

  async function handleConfirm() {
    if (action === 'REJECT' && !comment.trim()) {
      setError('A comment is required when rejecting requests.');
      return;
    }
    setSubmitting(true); setError(null);
    try {
      const result = action === 'APPROVE'
        ? await regularizationApi.bulkApprove(ids, token, comment.trim() || undefined)
        : await regularizationApi.bulkReject(ids, comment.trim(), token);
      const verb = action === 'APPROVE' ? 'approved' : 'rejected';
      if (result.succeededIds.length > 0) {
        showToast('success', `${result.succeededIds.length} request${result.succeededIds.length === 1 ? '' : 's'} ${verb}`);
      }
      if (result.failed.length > 0) {
        showToast('error', `${result.failed.length} failed: ${result.failed[0].reason}${result.failed.length > 1 ? ` (+${result.failed.length - 1} more)` : ''}`);
      }
      onDone();
      onClose();
    } catch (err) {
      const msg = err instanceof Error ? err.message : 'Bulk action failed';
      setError(msg);
      showToast('error', msg);
    } finally { setSubmitting(false); }
  }

  const isReject = action === 'REJECT';
  return createPortal(
    <div style={overlayStyle}>
      <div className="nf-modal" style={{ ...modalStyle, maxWidth: 420 }}>
        <ModalHeader title={`${isReject ? 'Reject' : 'Approve'} ${ids.length} Request${ids.length === 1 ? '' : 's'}`} onClose={onClose} />
        <div style={{ padding: 24 }}>
          {error && <div style={{ color: 'var(--risk)', marginBottom: 14, fontSize: 12.5 }}>{error}</div>}
          <div style={{ fontSize: 12.5, color: 'var(--txt-mut)', marginBottom: 14 }}>
            This will {isReject ? 'reject' : 'approve'} {ids.length} selected request{ids.length === 1 ? '' : 's'}. Each is processed independently, so one failure won't affect the others.
          </div>
          <Field label={isReject ? 'Reason for rejection (required)' : 'Comment (optional)'}>
            <textarea
              style={{ ...inputStyle, minHeight: 80, resize: 'vertical', fontFamily: 'inherit' }}
              value={comment}
              onChange={e => setComment(e.target.value)}
              placeholder={isReject ? 'Explain why these requests are being rejected' : 'Optional note applied to every selected request'}
            />
          </Field>
          <div style={{ display: 'flex', gap: 10, justifyContent: 'flex-end', marginTop: 16 }}>
            <button onClick={onClose} style={{ background: 'var(--raised2)', color: 'var(--txt-mut)', border: '1px solid var(--line2)', borderRadius: 7, padding: '9px 18px', fontSize: 12.5, cursor: 'pointer' }}>Cancel</button>
            <button
              onClick={handleConfirm}
              disabled={submitting}
              style={{ background: isReject ? '#C0392B' : '#2FB67C', color: '#fff', border: 'none', borderRadius: 7, padding: '9px 20px', fontSize: 12.5, fontWeight: 600, cursor: submitting ? 'not-allowed' : 'pointer', opacity: submitting ? 0.7 : 1 }}
            >
              {submitting ? 'Processing…' : `Confirm Bulk ${isReject ? 'Reject' : 'Approve'}`}
            </button>
          </div>
        </div>
      </div>
    </div>,
    document.body,
  );
}

/** Day roster used by both the Manager and HR views. */
const ROSTER_PAGE_SIZE = 10;

function RosterTable({ rows, loading, emptyMessage, emails }: {
  rows: AttendanceRecord[]; loading: boolean; emptyMessage: string;
  /** E-mail per employee userId (from the People Directory); a missing one just shows a dash. */
  emails?: Record<string, string>;
}) {
  const { formatTime, formatDuration } = useTimeFormat();
  const [page, setPage] = useState(0);
  // Rows arrive fresh on every date change (see DayRoster's effect) - reset to page 1 whenever
  // the underlying list changes so a stale page index can't point past the new row count.
  useEffect(() => { setPage(0); }, [rows]);

  const totalPages = Math.ceil(rows.length / ROSTER_PAGE_SIZE);
  const paged = rows.slice(page * ROSTER_PAGE_SIZE, (page + 1) * ROSTER_PAGE_SIZE);

  return (
    <div style={panelStyle}>
      {loading ? (
        <div style={{ padding: 40, textAlign: 'center', color: 'var(--txt-dim)' }}>Loading…</div>
      ) : rows.length === 0 ? (
        <div style={{ padding: 48, textAlign: 'center' }}>
          <div style={{ fontSize: 14, color: 'var(--txt-mut)', marginBottom: 8 }}>Nothing to show</div>
          <div style={{ fontSize: 12.5, color: 'var(--txt-dim)' }}>{emptyMessage}</div>
        </div>
      ) : (
        <>
          {/* overflowX only - the table's own vertical scroll (if any, from the page's normal
              flow) is untouched; pagination replaces unbounded row growth, not the scrollbar. */}
          <div style={{ overflowX: 'auto' }}>
            <table style={{ width: '100%', borderCollapse: 'collapse' }}>
              <thead>
                <tr>
                  {['Name', 'Email', 'Check In', 'Check Out', 'Timezone', 'Hours', 'Status', 'Source'].map((h) => (
                    <th key={h} style={thStyle}>{h}</th>
                  ))}
                </tr>
              </thead>
              <tbody>
                {paged.map((r) => (
                  <tr key={r.employeeUserId}>
                    <td style={tdStyle}>
                      <PersonCell userId={r.employeeUserId} name={r.fullName} code={r.employeeCode} />
                    </td>
                    <td className={emails?.[r.employeeUserId] ? 'nf-email-accent' : undefined} style={tdStyle}>{emails?.[r.employeeUserId] ?? dash}</td>
                    {/* sessionStartedAt is the latest check-in of the day; checkInAt is fixed to
                        the day's first one and never updated on a same-day checkout+checkin
                        resume - see AttendanceService.checkIn. Same fallback as
                        AttendanceHeroBanner/the employee's own view. */}
                    <td style={tdStyle}>{formatTime(r.sessionStartedAt ?? r.checkInAt) ?? dash}</td>
                    <td style={tdStyle}>{formatTime(r.checkOutAt) ?? dash}</td>
                    {/* r.timezone is this employee's OWN effective timezone (locked in at their
                        check-in), not the viewer's · shown explicitly so an HR/Admin/Manager
                        viewing someone in a different timezone always knows which zone the Check
                        In/Out times above belong to. */}
                    <td style={{ ...tdStyle, fontSize: 11, color: 'var(--txt-dim)' }}>{r.timezone ?? dash}</td>
                    <td style={tdStyle}>{formatDuration(r.workedMinutes) ?? dash}</td>
                    <td style={tdStyle}><StatusPill status={r.status} /></td>
                    <td style={tdStyle}><SourceTag source={r.source} /></td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>

          {totalPages > 1 && (
            <div style={{ padding: '12px 14px', borderTop: '1px solid var(--line)', display: 'flex', alignItems: 'center', gap: 10, justifyContent: 'space-between', flexWrap: 'wrap' }}>
              <span style={{ fontSize: 11.5, color: 'var(--txt-mut)' }}>
                Showing {page * ROSTER_PAGE_SIZE + 1} to {Math.min((page + 1) * ROSTER_PAGE_SIZE, rows.length)} of {rows.length}
              </span>
              <div style={{ display: 'flex', gap: 4 }}>
                <button
                  disabled={page === 0}
                  onClick={() => setPage((p) => p - 1)}
                  style={{ padding: '5px 10px', background: 'var(--raised)', border: '1px solid var(--line2)', borderRadius: 5, cursor: page === 0 ? 'not-allowed' : 'pointer', opacity: page === 0 ? .4 : 1, color: 'var(--txt)', display: 'flex', alignItems: 'center' }}
                >
                  <ChevronLeft size={13} />
                </button>
                {Array.from({ length: Math.min(totalPages, 7) }, (_, i) => {
                  const p = totalPages <= 7 ? i : page <= 3 ? i : page >= totalPages - 4 ? totalPages - 7 + i : page - 3 + i;
                  return (
                    <button
                      key={p}
                      onClick={() => setPage(p)}
                      style={{ padding: '5px 10px', minWidth: 32, background: page === p ? 'var(--brand)' : 'var(--raised)', border: `1px solid ${page === p ? 'var(--brand)' : 'var(--line2)'}`, borderRadius: 5, cursor: 'pointer', color: page === p ? '#fff' : 'var(--txt)', fontSize: 11.5, fontWeight: page === p ? 700 : 400 }}
                    >
                      {p + 1}
                    </button>
                  );
                })}
                <button
                  disabled={page === totalPages - 1}
                  onClick={() => setPage((p) => p + 1)}
                  style={{ padding: '5px 10px', background: 'var(--raised)', border: '1px solid var(--line2)', borderRadius: 5, cursor: page === totalPages - 1 ? 'not-allowed' : 'pointer', opacity: page === totalPages - 1 ? .4 : 1, color: 'var(--txt)', display: 'flex', alignItems: 'center' }}
                >
                  <ChevronRight size={13} />
                </button>
              </div>
            </div>
          )}
        </>
      )}
    </div>
  );
}

// ─── Month summary tile ────────────────────────────────────────────────────────
/**
 * Clickable when `onClick` is given (every KPI tile on the Attendance dashboard) - renders as a
 * real <button> in that case so it's keyboard-accessible, otherwise a plain div (no dashboard
 * caller currently omits onClick, but the prop stays optional so the component isn't forced to
 * always be interactive).
 */
function MonthStatTile({ label, value, hint, icon: Icon, accent = 'var(--brand)', onClick }: {
  label: string; value: string; hint: string; icon: LucideIcon; accent?: string; onClick?: () => void;
}) {
  const Tag = onClick ? 'button' : 'div';
  return (
    <Tag
      onClick={onClick}
      className="nf-insight-tile nf-section-enter"
      style={{
        // Rounded card, thick accent bar down the left edge, and a soft fade from the panel color
        // into a tint of the accent toward the bottom-right corner.
        background: `linear-gradient(135deg, var(--panel) 0%, var(--panel) 35%, color-mix(in srgb, ${accent} 16%, var(--panel)) 100%)`,
        border: `1px solid color-mix(in srgb, ${accent} 24%, var(--line))`, borderLeft: `6px solid ${accent}`, borderRadius: 18,
        boxShadow: `0 6px 18px -10px color-mix(in srgb, ${accent} 55%, transparent)`, padding: '14px 16px 12px 14px',
        display: 'flex', flexDirection: 'column', gap: 6, textAlign: 'left', width: '100%',
        font: 'inherit', cursor: onClick ? 'pointer' : 'default',
      }}
    >
      <div style={{ display: 'flex', alignItems: 'flex-start', justifyContent: 'space-between', gap: 8 }}>
        <div style={{ fontSize: 11, fontWeight: 800, color: 'var(--txt-dim)', textTransform: 'uppercase', letterSpacing: '.07em', lineHeight: 1.3, paddingTop: 2, minWidth: 0, overflowWrap: 'anywhere' }}>
          {label}
        </div>
        <div className="nf-stat-icon" style={{
          borderRadius: 13, display: 'flex', alignItems: 'center', justifyContent: 'center', flexShrink: 0,
          background: `color-mix(in srgb, ${accent} 14%, var(--panel))`, border: `1px solid color-mix(in srgb, ${accent} 22%, transparent)`,
          boxShadow: `0 4px 10px -6px color-mix(in srgb, ${accent} 60%, transparent)`,
        }}>
          <Icon size={20} style={{ color: accent }} />
        </div>
      </div>
      <div style={{ display: 'flex', alignItems: 'baseline', flexWrap: 'wrap', gap: '4px 8px', minWidth: 0 }}>
        <span className="nf-stat-value" style={{ fontWeight: 800, color: 'var(--txt)', fontFamily: '"Space Grotesk", sans-serif', lineHeight: 1, whiteSpace: 'nowrap' }}>
          {value}
        </span>
      </div>
      <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 6 }}>
        <span style={{ fontSize: 11, color: 'var(--txt-dim)' }}>{hint}</span>
        {onClick && <ChevronRight size={13} style={{ color: 'var(--txt-dim)', flexShrink: 0 }} />}
      </div>
    </Tag>
  );
}

type KpiKind = 'PRESENT' | 'WORKED_HOURS' | 'LATE' | 'ABSENT' | 'LEAVE_HOLIDAY';

/**
 * Detail drawer opened by clicking a KPI tile - every field here is read straight off data the
 * dashboard already fetched (monthRecords/holidayByDate/leaveByDate), just filtered per-kind and
 * listed out; no new API calls, no new business logic. In preview mode the same mock
 * monthRecords/holiday/leave maps MyAttendance already builds are passed straight through.
 */
function KpiDetailModal({ kind, monthLabel, monthRecords, absentDays, leaveHolidayEntries, config, onClose }: {
  kind: KpiKind;
  monthLabel: string;
  monthRecords: AttendanceRecord[];
  /** Newest first; null while the calendar's leave, holidays and weekly offs are not known yet. */
  absentDays: string[] | null;
  leaveHolidayEntries: { iso: string; label: string; kind: 'Holiday' | 'Leave' }[];
  config: AttendanceConfig | null;
  onClose: () => void;
}) {
  const { formatTime, formatDuration } = useTimeFormat();

  const TITLES: Record<KpiKind, string> = {
    PRESENT: 'Days Present', WORKED_HOURS: 'Worked Hours', LATE: 'Late Arrivals',
    ABSENT: 'Absent Days', LEAVE_HOLIDAY: 'Leave & Holidays',
  };

  const sorted = [...monthRecords].sort((a, b) => b.workDate.localeCompare(a.workDate));
  const presentRecords = sorted.filter((r) => r.checkInAt);
  const lateRecords = sorted.filter((r) => r.status === 'LATE');
  const workedTotal = presentRecords.reduce((sum, r) => sum + (r.workedMinutes ?? 0), 0);

  const rowStyle: React.CSSProperties = { display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 12, padding: '9px 0', borderTop: '1px solid var(--line)' };
  const emptyStyle: React.CSSProperties = { padding: '18px 0', textAlign: 'center', fontSize: 12.5, color: 'var(--txt-dim)' };

  let body: React.ReactNode;
  if (kind === 'PRESENT' || kind === 'WORKED_HOURS') {
    const list = presentRecords;
    body = (
      <>
        {kind === 'WORKED_HOURS' && (
          <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'baseline', marginBottom: 4 }}>
            <span style={{ fontSize: 11.5, color: 'var(--txt-mut)' }}>Total this month</span>
            <span style={{ fontSize: 20, fontWeight: 700, color: 'var(--txt)', fontFamily: '"Space Grotesk", sans-serif' }}>{formatDuration(workedTotal) ?? '0m'}</span>
          </div>
        )}
        {list.length === 0 ? <div style={emptyStyle}>No present days recorded for {monthLabel}.</div> : list.map((r) => (
          <div key={r.workDate} style={rowStyle}>
            <div>
              <div style={{ fontSize: 12.5, fontWeight: 600, color: 'var(--txt)' }}>{formatDay(r.workDate)}</div>
              <div style={{ fontSize: 11, color: 'var(--txt-dim)', marginTop: 2 }}>
                {formatTime(r.checkInAt) ?? dash} to {formatTime(r.checkOutAt) ?? dash}
              </div>
            </div>
            <div style={{ textAlign: 'right' }}>
              <div style={{ fontSize: 13, fontWeight: 700, color: 'var(--txt)' }}>{formatDuration(r.workedMinutes) ?? dash}</div>
              <div style={{ marginTop: 3 }}><StatusPill status={r.status} /></div>
            </div>
          </div>
        ))}
      </>
    );
  } else if (kind === 'LATE') {
    body = lateRecords.length === 0 ? <div style={emptyStyle}>No late arrivals in {monthLabel}.</div> : lateRecords.map((r) => (
      <div key={r.workDate} style={rowStyle}>
        <div>
          <div style={{ fontSize: 12.5, fontWeight: 600, color: 'var(--txt)' }}>{formatDay(r.workDate)}</div>
          <div style={{ fontSize: 11, color: 'var(--txt-dim)', marginTop: 2 }}>
            Checked in {formatTime(r.checkInAt) ?? dash}{config?.shiftStart ? ` · expected ${formatTime(`${r.workDate}T${config.shiftStart}`)}` : ''}
          </div>
        </div>
        <div style={{ display: 'flex', alignItems: 'center', gap: 5, color: '#E0A93B', fontSize: 12, fontWeight: 700 }}>
          <Turtle size={14} /> {formatDuration(r.lateByMinutes) ?? dash} late
        </div>
      </div>
    ));
  } else if (kind === 'ABSENT') {
    body = absentDays === null ? <div style={emptyStyle}>Absences could not be worked out right now.</div>
      : absentDays.length === 0 ? <div style={emptyStyle}>No absences in {monthLabel}.</div> : absentDays.map((iso) => (
      <div key={iso} style={rowStyle}>
        <div style={{ fontSize: 12.5, fontWeight: 600, color: 'var(--txt)' }}>{formatDay(iso)}</div>
        <StatusPill status="ABSENT" />
      </div>
    ));
  } else {
    body = leaveHolidayEntries.length === 0 ? <div style={emptyStyle}>No leave or holidays in {monthLabel}.</div> : leaveHolidayEntries.map((e) => (
      <div key={e.iso} style={rowStyle}>
        <div style={{ fontSize: 12.5, fontWeight: 600, color: 'var(--txt)' }}>{formatDay(e.iso)}</div>
        <span style={{
          ...DAY_TAG_STYLE, marginTop: 0,
          background: e.kind === 'Holiday' ? 'rgba(76,141,214,.15)' : 'rgba(47,182,124,.15)',
          color: e.kind === 'Holiday' ? '#4C8DD6' : '#2FB67C',
        }}>
          {e.kind === 'Holiday' ? e.label : e.label}
        </span>
      </div>
    ));
  }

  return (
    <DetailDrawer title={TITLES[kind]} onClose={onClose}>
      <div style={{ fontSize: 11, color: 'var(--txt-dim)', marginBottom: 4 }}>{monthLabel}</div>
      {body}
    </DetailDrawer>
  );
}

export interface DayInfo {
  iso: string;
  day: number;
  isFuture: boolean;
  /** Before the employee's own joining date - never shown, same treatment as isFuture. */
  isBeforeJoining: boolean;
  isToday: boolean;
  isWeekend: boolean;
  holidayName?: string;
  leaveTypeName?: string;
  /** Leave debited by a still-active attendance penalty on this day, e.g. "1 day(s) Annual Leave" -
   * from the PENALIZED rows LeaveService#penaltyDeductionRows adds to the employee's leave list. */
  penaltyLeaveDeduction?: string;
  /** Only ever set when the request is APPROVED - pending/rejected requests get no calendar mark. */
  regularization?: RegularizationRecord;
  /** Only ever set when the WFH/Partial Day request is APPROVED. */
  attendanceRequest?: AttendanceRequestRecord;
  record?: AttendanceRecord;
  /** A past working day with nothing recorded (lib/attendanceDays). Left unset until leave, holidays and weekly offs are loaded. */
  isAbsent?: boolean;
}

const DAY_TAG_STYLE: React.CSSProperties = {
  display: 'inline-block', fontSize: 9.5, fontWeight: 700, padding: '1px 5px', borderRadius: 4,
  textTransform: 'uppercase', letterSpacing: '.03em', marginTop: 4, whiteSpace: 'nowrap',
};

/** Compact calendar-cell model for a day: the primary status (holiday > leave > regularization >
 * WFH/partial day > penalized > attendance status > weekly-off, the same precedence the cell's
 * old labelled pill used) plus the detail lines revealed on hover/focus. Presentation only - it
 * reads DayInfo and never decides a status itself. */
interface DayCellIndicator {
  label: string;
  color: string;
  /** Kept for the legend/mark: 'ring' = weekly-off (dashed), 'square' = holiday/leave, else solid. */
  shape: 'dot' | 'ring' | 'square';
  icon: LucideIcon;
  /** One short line shown in the cell itself (worked hours, "No check-out", "Off"…). */
  caption: string;
  details: string[];
}

const STATUS_ICONS: Record<AttendanceStatus, LucideIcon> = {
  PRESENT: CircleCheck, LATE: Turtle, HALF_DAY: Clock, ABSENT: XCircle, MISSING_CHECKOUT: LogOut, ON_LEAVE: Plane,
};

function dayCellIndicator(info: DayInfo, fmt: { time: (iso: string | null) => string | null; duration: (m: number | null) => string | null }): DayCellIndicator | null {
  const details: string[] = [];
  const rec = info.record;
  if (info.holidayName) details.push(info.holidayName);
  if (info.leaveTypeName) details.push(info.leaveTypeName);
  if (info.attendanceRequest) {
    details.push(info.attendanceRequest.requestType === 'WFH' ? 'Work from home approved' : 'Partial day approved');
  }
  if (rec?.status && STATUS_LABELS[rec.status]) details.push(STATUS_LABELS[rec.status]);
  if (rec?.checkInAt) {
    const inOut = `${fmt.time(rec.checkInAt) ?? 'No check-in'} to ${fmt.time(rec.checkOutAt) ?? 'no check-out'}`;
    const worked = rec.workedMinutes != null ? ` · ${fmt.duration(rec.workedMinutes)}` : '';
    details.push(`${inOut}${worked}`);
  }
  if (rec?.lateByMinutes) details.push(`Late by ${rec.lateByMinutes}m`);
  if (info.penaltyLeaveDeduction) details.push(`Leave deducted (penalty): ${info.penaltyLeaveDeduction}`);

  const workedCaption = rec?.workedMinutes != null ? (fmt.duration(rec.workedMinutes) ?? '') : '';
  const make = (label: string, color: string, shape: DayCellIndicator['shape'], icon: LucideIcon, caption: string): DayCellIndicator => ({
    label, color, shape, icon, caption,
    // The primary label already heads the tooltip, so drop any identical detail line.
    details: details.filter((d) => d !== label),
  });
  if (info.holidayName) return make('Holiday', '#4C8DD6', 'square', PartyPopper, 'Holiday');
  if (info.leaveTypeName) return make('Leave', '#2FB67C', 'square', Plane, 'Leave');
  if (info.regularization) return make('Regularization', '#2FB67C', 'dot', BadgeCheck, workedCaption || 'Regularized');
  if (info.attendanceRequest) {
    return info.attendanceRequest.requestType === 'WFH'
      ? make('WFH', '#4C8DD6', 'dot', Laptop, workedCaption || 'WFH')
      : make('Partial Day', '#E0A93B', 'dot', Hourglass, workedCaption || 'Partial');
  }
  if (rec?.penalized) return make('Penalized', '#E08A83', 'dot', TriangleAlert, workedCaption || 'Penalized');
  if (rec?.status) {
    const caption = rec.status === 'MISSING_CHECKOUT' ? 'No check-out' : rec.status === 'ABSENT' ? 'Absent' : workedCaption || (STATUS_LABELS[rec.status] ?? '');
    return make(STATUS_LABELS[rec.status] ?? rec.status, STATUS_COLORS[rec.status] ?? 'var(--txt-dim)', 'dot', STATUS_ICONS[rec.status] ?? CircleCheck, caption);
  }
  if (info.isAbsent) return make('Absent', STATUS_COLORS.ABSENT, 'dot', STATUS_ICONS.ABSENT, 'Absent');
  if (rec) return null;
  if (info.isWeekend) return make('Weekly-off', '#9BA1AC', 'ring', Moon, 'Off');
  return null;
}

function formatLongDay(isoDate: string): string {
  const [y, m, d] = isoDate.split('-').map(Number);
  return new Date(y, m - 1, d).toLocaleDateString(undefined, { weekday: 'short', day: 'numeric', month: 'short', year: 'numeric' });
}

function CalendarStatusMark({ indicator, size = 16 }: { indicator: Pick<DayCellIndicator, 'color' | 'shape'>; size?: number }) {
  // A short rounded bar; weekly-off is dashed so the cue isn't hue alone.
  const dashed = indicator.shape === 'ring';
  return (
    <span
      aria-hidden="true"
      style={{
        width: size, height: 4, flexShrink: 0, borderRadius: 2, display: 'inline-block',
        background: dashed ? 'transparent' : indicator.color,
        borderTop: dashed ? `3px dashed ${indicator.color}` : 'none',
        opacity: dashed ? 0.8 : 1,
      }}
    />
  );
}

/** Hover/focus detail card for a calendar day. Portaled and measured after render so it stays
 * inside the viewport on every edge (flips below when there's no headroom, clamps horizontally). */
function CalendarDayTip({ anchor, iso, indicator }: { anchor: DOMRect; iso: string; indicator: DayCellIndicator }) {
  const ref = useRef<HTMLDivElement>(null);
  const [pos, setPos] = useState<{ top: number; left: number } | null>(null);
  useLayoutEffect(() => {
    const el = ref.current;
    if (!el) return;
    const GAP = 8, MARGIN = 8;
    const { width, height } = el.getBoundingClientRect();
    const above = anchor.top - GAP - height >= MARGIN;
    const top = above ? anchor.top - GAP - height : Math.min(anchor.bottom + GAP, window.innerHeight - MARGIN - height);
    const centered = anchor.left + anchor.width / 2 - width / 2;
    const left = Math.max(MARGIN, Math.min(centered, window.innerWidth - MARGIN - width));
    setPos({ top: Math.max(MARGIN, top), left });
  }, [anchor, indicator]);
  return createPortal(
    <div
      ref={ref}
      role="tooltip"
      style={{
        position: 'fixed', top: pos?.top ?? 0, left: pos?.left ?? 0, visibility: pos ? 'visible' : 'hidden',
        width: 'max-content', maxWidth: 'min(260px, calc(100vw - 16px))', pointerEvents: 'none', zIndex: 1000,
        background: 'var(--raised2)', color: 'var(--txt)', border: '1px solid var(--line2)', borderRadius: 9,
        padding: '9px 12px', boxShadow: '0 10px 28px rgba(0,0,0,.38)', fontSize: 11.5, lineHeight: 1.45,
        overflowWrap: 'anywhere',
      }}
    >
      <div style={{ display: 'flex', alignItems: 'center', gap: 7, fontWeight: 700, fontSize: 12.5 }}>
        <CalendarStatusMark indicator={indicator} size={12} />
        {indicator.label}
      </div>
      <div style={{ color: 'var(--txt-dim)', marginTop: 2 }}>{formatLongDay(iso)}</div>
      {indicator.details.length > 0 && (
        <div style={{ marginTop: 6, paddingTop: 6, borderTop: '1px solid var(--line)', display: 'flex', flexDirection: 'column', gap: 2, color: 'var(--txt-mut)' }}>
          {indicator.details.map((d, i) => <span key={i}>{d}</span>)}
        </div>
      )}
    </div>,
    document.body,
  );
}

/** Legend for the calendar's status marks - same colors as dayCellIndicator, with the same
 * shape cue (dot / square / ring) so the legend never relies on hue alone. */
const CALENDAR_LEGEND: { label: string; color: string; shape: DayCellIndicator['shape'] }[] = [
  { label: 'Present', color: STATUS_COLORS.PRESENT, shape: 'dot' },
  { label: 'Late', color: STATUS_COLORS.LATE, shape: 'dot' },
  { label: 'Half Day', color: STATUS_COLORS.HALF_DAY, shape: 'dot' },
  { label: 'Absent', color: STATUS_COLORS.ABSENT, shape: 'dot' },
  { label: 'Holiday', color: '#4C8DD6', shape: 'square' },
  { label: 'Leave', color: '#2FB67C', shape: 'square' },
  { label: 'Weekly-off', color: '#9BA1AC', shape: 'ring' },
];

function MonthCalendar({
  year, month, dayInfo, selectedDate, onSelect, onPrev, onNext, onToday,
}: {
  year: number; month: number;
  dayInfo: (day: number) => DayInfo;
  selectedDate: string | null;
  onSelect: (iso: string) => void;
  onPrev: () => void;
  onNext: () => void;
  onToday?: () => void;
}) {
  const cells = useMemo(() => buildCalendarCells(year, month), [year, month]);
  const { formatTime, formatDuration } = useTimeFormat();
  const now = new Date();
  const isCurrentMonth = year === now.getFullYear() && month === now.getMonth();
  // One tooltip for the whole grid - hover and keyboard focus both set it.
  const [tip, setTip] = useState<{ iso: string; anchor: DOMRect; indicator: DayCellIndicator } | null>(null);
  const fmt = useMemo(() => ({ time: formatTime, duration: formatDuration }), [formatTime, formatDuration]);

  return (
    <div className="nf-section-enter" style={panelStyle}>
      <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', padding: '12px 16px', borderBottom: '1px solid var(--line)' }}>
        <span style={{ fontFamily: '"Space Grotesk", sans-serif', fontWeight: 700, fontSize: 14, color: 'var(--txt)' }}>
          {calendarMonthLabel(year, month)}
        </span>
        <div style={{ display: 'flex', gap: 6 }}>
          {onToday && (
            <button
              onClick={onToday}
              disabled={isCurrentMonth}
              aria-label="Jump to current month"
              style={{
                background: 'var(--raised)', border: '1px solid var(--line2)', borderRadius: 6, padding: '4px 10px',
                cursor: isCurrentMonth ? 'default' : 'pointer', color: isCurrentMonth ? 'var(--txt-dim)' : 'var(--txt-mut)',
                fontSize: 11, fontWeight: 600, opacity: isCurrentMonth ? 0.6 : 1,
              }}
            >
              Today
            </button>
          )}
          <button onClick={onPrev} aria-label="Previous month" style={{ background: 'var(--raised)', border: '1px solid var(--line2)', borderRadius: 6, padding: '4px 8px', cursor: 'pointer', color: 'var(--txt-mut)', display: 'flex' }}>
            <ChevronLeft size={14} />
          </button>
          <button onClick={onNext} aria-label="Next month" style={{ background: 'var(--raised)', border: '1px solid var(--line2)', borderRadius: 6, padding: '4px 8px', cursor: 'pointer', color: 'var(--txt-mut)', display: 'flex' }}>
            <ChevronRight size={14} />
          </button>
        </div>
      </div>
      <div style={{ display: 'flex', flexWrap: 'wrap', gap: '5px 14px', padding: '10px 16px', borderBottom: '1px solid var(--line)' }}>
        {CALENDAR_LEGEND.map((l) => (
          <span key={l.label} style={{ display: 'flex', alignItems: 'center', gap: 5, fontSize: 10.5, color: 'var(--txt-dim)' }}>
            <CalendarStatusMark indicator={l} size={12} />
            {l.label}
          </span>
        ))}
      </div>
      <div style={{ padding: 12 }}>
        <div style={{ display: 'grid', gridTemplateColumns: 'repeat(7, minmax(0, 1fr))', gap: 6, marginBottom: 6 }}>
          {['Sun', 'Mon', 'Tue', 'Wed', 'Thu', 'Fri', 'Sat'].map((d) => (
            <div key={d} style={{ fontSize: 10, fontWeight: 700, color: 'var(--txt-dim)', textTransform: 'uppercase', textAlign: 'center', letterSpacing: '.05em' }}>
              {d}
            </div>
          ))}
        </div>
        <div style={{ display: 'grid', gridTemplateColumns: 'repeat(7, minmax(0, 1fr))', gap: 6 }}>
          {cells.map((day, i) => {
            if (day == null) return <div key={i} />;
            const info = dayInfo(day);
            const selected = selectedDate === info.iso;
            const disabled = info.isFuture || info.isBeforeJoining;
            const indicator = info.isBeforeJoining ? null : dayCellIndicator(info, fmt);
            const reveal = (el: HTMLElement) => {
              if (indicator) setTip({ iso: info.iso, anchor: el.getBoundingClientRect(), indicator });
            };
            return (
              <button
                key={i}
                type="button"
                className="nf-cal-cell"
                onClick={() => !disabled && onSelect(info.iso)}
                onMouseEnter={(e) => reveal(e.currentTarget)}
                onMouseLeave={() => setTip(null)}
                onFocus={(e) => reveal(e.currentTarget)}
                onBlur={() => setTip(null)}
                disabled={disabled}
                aria-label={`${formatLongDay(info.iso)}${indicator ? `: ${[indicator.label, ...indicator.details].join(', ')}` : ''}`}
                aria-pressed={selected}
                style={{
                  height: 72, borderRadius: 14, padding: '8px 9px 7px 8px',
                  textAlign: 'left',
                  background: selected
                    ? 'linear-gradient(135deg, var(--panel) 0%, color-mix(in srgb, var(--brand) 20%, var(--panel)) 100%)'
                    : indicator ? `linear-gradient(135deg, var(--panel) 0%, var(--panel) 30%, color-mix(in srgb, ${indicator.color} ${info.isWeekend && !info.record ? 10 : 18}%, var(--panel)) 100%)` : 'var(--raised)',
                  border: info.isToday || selected
                    ? '1.5px solid var(--brand)'
                    : `1px solid ${indicator ? `color-mix(in srgb, ${indicator.color} 24%, var(--line))` : 'var(--line)'}`,
                  borderLeft: `4px solid ${info.isToday || selected ? 'var(--brand)' : indicator ? indicator.color : 'var(--line2)'}`,
                  boxShadow: info.isToday ? '0 0 0 3px color-mix(in srgb, var(--brand) 16%, transparent)' : indicator && !(info.isWeekend && !info.record) ? `0 5px 12px -9px color-mix(in srgb, ${indicator.color} 60%, transparent)` : 'none',
                  cursor: disabled ? 'default' : 'pointer',
                  opacity: disabled ? 0.45 : 1,
                  display: 'flex', flexDirection: 'column', justifyContent: 'space-between', alignItems: 'stretch',
                  minWidth: 0, width: '100%', position: 'relative', overflow: 'hidden',
                }}
              >
                <span style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 4 }}>
                  <span style={{ fontSize: 13.5, fontWeight: 700, lineHeight: 1, color: info.isWeekend && !info.record ? 'var(--txt-dim)' : 'var(--txt)' }}>
                    {day}
                  </span>
                  {indicator && (
                    <span aria-hidden="true" style={{
                      width: 24, height: 24, borderRadius: 8, flexShrink: 0, display: 'flex', alignItems: 'center', justifyContent: 'center', color: indicator.color,
                      background: `color-mix(in srgb, ${indicator.color} 16%, var(--panel))`, border: `1px solid color-mix(in srgb, ${indicator.color} 22%, transparent)`,
                    }}>
                      <indicator.icon size={13} />
                    </span>
                  )}
                </span>
                <span style={{ fontSize: 10.5, fontWeight: 600, lineHeight: 1.2, marginBottom: 2, color: indicator ? `color-mix(in srgb, ${indicator.color} 78%, var(--txt))` : 'transparent', whiteSpace: 'nowrap', overflow: 'hidden', textOverflow: 'ellipsis' }}>
                  {indicator?.caption || ' '}
                </span>
              </button>
            );
          })}
        </div>
      </div>
      {tip && <CalendarDayTip anchor={tip.anchor} iso={tip.iso} indicator={tip.indicator} />}
    </div>
  );
}

// ─── My attendance (punch card + attendance calendar) ─────────────────────────

// WFH-07: the Partial Day allowance, modes and notice come from the employee's WFH policy (the balance call
// returns them). The backend is the authoritative enforcement; the client only gives early feedback.

// WFH-01 / WFH-03: Work From Home limits, notice, durations, restricted days and approval are the policy HR
// configures (fetched with the request form), not constants here. The server enforces them and answers a
// preview of the chosen dates; this form shows what it says. The date picker itself is never disabled (see Keka's
// calendar UX): a problem date is flagged when the employee tries to submit.
const trimDays = (n: number) => String(Math.round(n * 100) / 100);

const WFH_SINGLE_DAY_MODE_OPTIONS: { value: WfhDayMode; label: string }[] = [
  { value: 'FULL_DAY', label: 'Full Day' },
  { value: 'FIRST_HALF', label: 'First Half' },
  { value: 'SECOND_HALF', label: 'Second Half' },
];

/** Module-level (not a component-scoped closure) so WfhDetailDrawer can call it directly. */
/** What each date of a multi-day request is called in the detail panel. */
const WFH_DATE_STATUS_LABEL: Record<string, string> = {
  PENDING: 'Pending', APPROVED: 'Approved', REJECTED: 'Rejected', WITHDRAWN: 'Withdrawn', CANCELLED: 'Cancelled',
};
function wfhDayModeLabel(mode: string | null): string {
  return WFH_SINGLE_DAY_MODE_OPTIONS.find((o) => o.value === mode)?.label ?? 'Full Day';
}
/** One WFH date's length: the saved fraction, else 0.5 for a First/Second Half and 1 for anything else. */
function wfhRecordDays(r: { wfhDayFraction: number | null; partialDayMode: string | null }): number {
  if (r.wfhDayFraction != null) return Number(r.wfhDayFraction);
  return r.partialDayMode === 'FIRST_HALF' || r.partialDayMode === 'SECOND_HALF' ? 0.5 : 1;
}
/** "1 Day", "0.5 Day", "2.5 Days": the real total of a WFH batch, so half days are not shown as whole days. */
function wfhDaysText(records: { wfhDayFraction: number | null; partialDayMode: string | null }[]): string {
  const total = records.reduce((sum, r) => sum + wfhRecordDays(r), 0);
  const shown = Number.isInteger(total) ? String(total) : String(Math.round(total * 100) / 100);
  return `${shown} Day${total > 1 ? 's' : ''}`;
}
type WfhRangeMode = 'FULL_DAYS' | 'CUSTOM';
const WFH_RANGE_MODE_OPTIONS: { value: WfhRangeMode; label: string }[] = [
  { value: 'FULL_DAYS', label: 'Full Days' },
  { value: 'CUSTOM', label: 'Custom' },
];

/**
 * Keka's "Notify" field - search and pick a specific colleague to alert about this request.
 * Purely informational (distinct from the Assign To approver above it) - per product rule, only
 * shown to people without team responsibility, not managers/HR.
 */
function NotifyEmployeeField({ token, value, onChange }: {
  token: string;
  value: DirectoryEntry | null;
  onChange: (entry: DirectoryEntry | null) => void;
}) {
  // Shown to people without team responsibility (no attendance:VIEW:TEAM), not to managers/HR.
  const showNotify = !useCan()('attendance', 'VIEW', 'TEAM');
  const [query, setQuery] = useState('');
  const [directory, setDirectory] = useState<DirectoryEntry[]>([]);
  const [open, setOpen] = useState(false);

  useEffect(() => {
    if (!showNotify) return;
    directoryApi.list(token).then(setDirectory).catch(() => setDirectory([]));
  }, [token, showNotify]);

  if (!showNotify) return null;

  const matches = query.trim()
    ? directory
        .filter((d) => d.active !== false)
        .filter((d) => d.fullName.toLowerCase().includes(query.trim().toLowerCase()) || d.email.toLowerCase().includes(query.trim().toLowerCase()))
        .slice(0, 8)
    : [];

  return (
    <Field label="Notify (optional)">
      {value ? (
        <div style={{ ...inputStyle, display: 'flex', alignItems: 'center', justifyContent: 'space-between' }}>
          <span>{value.fullName}</span>
          <button onClick={() => onChange(null)} style={{ background: 'none', border: 'none', cursor: 'pointer', color: 'var(--txt-mut)', display: 'flex' }}>
            <X size={14} />
          </button>
        </div>
      ) : (
        <div style={{ position: 'relative' }}>
          <input
            value={query}
            onChange={(e) => { setQuery(e.target.value); setOpen(true); }}
            onFocus={() => setOpen(true)}
            onBlur={() => setTimeout(() => setOpen(false), 150)}
            placeholder="Search employee…"
            style={inputStyle}
          />
          {open && matches.length > 0 && (
            <div style={{ position: 'absolute', top: '100%', left: 0, right: 0, zIndex: 20, background: 'var(--panel)', border: '1px solid var(--line)', borderRadius: 7, marginTop: 4, maxHeight: 180, overflowY: 'auto', boxShadow: '0 8px 24px rgba(0,0,0,.3)' }}>
              {matches.map((m) => (
                <div
                  key={m.userId}
                  onMouseDown={(e) => { e.preventDefault(); onChange(m); setQuery(''); setOpen(false); }}
                  style={{ padding: '8px 10px', fontSize: 12, cursor: 'pointer', color: 'var(--txt)' }}
                >
                  {m.fullName} <span style={{ color: 'var(--txt-dim)', fontSize: 10.5 }}>({m.email})</span>
                </div>
              ))}
            </div>
          )}
        </div>
      )}
    </Field>
  );
}

/**
 * Adds/subtracts minutes from a "HH:mm[:ss]" time-of-day string, wrapping past midnight - same
 * crossing-midnight reasoning as TodaysTimingsPanel. Returns a fake ISO string so the existing
 * zone-less formatTime() can render it.
 */
function shiftClockTime(hhmmss: string, deltaMinutes: number): string {
  const base = minutesSinceMidnight(`2000-01-01T${hhmmss}`) ?? 0;
  const total = (((base + deltaMinutes) % 1440) + 1440) % 1440;
  const h = Math.floor(total / 60);
  const m = total % 60;
  return `2000-01-01T${String(h).padStart(2, '0')}:${String(m).padStart(2, '0')}:00`;
}

const PARTIAL_DAY_MODE_OPTIONS: { value: PartialDayMode; label: string }[] = [
  { value: 'LATE_ARRIVE', label: 'Late Arrival' },
  { value: 'INTERVENING_TIMEOFF', label: 'Intervening Time-off' },
  { value: 'LEAVING_EARLY', label: 'Leaving Early' },
];

/** Keka's fixed duration presets for Intervening Time-off's "for" dropdown. */
const INTERVENING_DURATION_OPTIONS = [15, 30, 45, 60, 90, 120];

// ─── Attendance Request (WFH / Partial Day) submit modal ──────────────────────
// No manual approver selection - the backend always routes to the employee's current reporting
// manager (see resolveAssignedApprover in AttendanceRequestService) when managerUserId is
// omitted from the payload. Partial Day itself is one request type with three Keka-reference
// sub-modes (radio), not three separate request types - see PARTIAL_DAY_MODE_OPTIONS /
// AttendanceRequestService. WFH supports a day-type (Full Day/First Half/Second Half, or Custom
// per boundary day for a 2-day range) - see WFH_SINGLE_DAY_MODE_OPTIONS / WFH_RANGE_MODE_OPTIONS.
function AttendanceRequestModal({ presetType, onClose, onSaved, token, initialDate }: {
  presetType?: AttendanceRequestType;
  onClose: () => void;
  onSaved: (r: AttendanceRequestRecord) => void;
  token: string;
  /** Pre-selects a date - e.g. opened from a specific day's Attendance Log entry. */
  initialDate?: string;
}) {
  const { showToast } = useToast();
  const { formatTime } = useTimeFormat();
  const [requestType, setRequestType] = useState<AttendanceRequestType>(presetType ?? 'WFH');
  // WFH supports a Keka-style multi-day From/To range (one request submitted per day in the
  // range - the backend model is single-day only, same pattern as OvertimeRequestModal's
  // fromDate/toDate/expandDateRange). Partial Day is inherently single-day, so it only ever
  // reads `fromDate` and never shows the "To" field - see the Partial Day mode block below.
  const [fromDate, setFromDate] = useState(initialDate ?? todayIsoDate());
  const [toDate, setToDate] = useState(initialDate ?? todayIsoDate());
  // Partial Day's date can't be a range - keep `toDate` pinned to it so a later switch back to
  // WFH doesn't resurrect a stale range from before the switch.
  useEffect(() => {
    if (requestType === 'PARTIAL_DAY') setToDate(fromDate);
  }, [requestType, fromDate]);
  // WFH day-type: a single day picks Full Day/First Half/Second Half directly; a 2-day range
  // picks Full Days (every day counts as a full day) or Custom (the from-day and to-day are each
  // independently Full Day/First Half/Second Half - there's no "day in between" since the range
  // is expected to be short; any days between are full days).
  const [wfhSingleMode, setWfhSingleMode] = useState<WfhDayMode>('FULL_DAY');
  const [wfhRangeModeTab, setWfhRangeMode] = useState<WfhRangeMode>('FULL_DAYS');
  const [wfhCustomFromMode, setWfhCustomFromMode] = useState<WfhDayMode>('FIRST_HALF');
  const [wfhCustomToMode, setWfhCustomToMode] = useState<WfhDayMode>('SECOND_HALF');
  const [wfhPolicyView, setWfhPolicyView] = useState<WfhPolicyForEmployee | null>(null);
  const [wfhJustification, setWfhJustification] = useState('');
  const [wfhAnchorReason, setWfhAnchorReason] = useState('');
  // WFH-06: the blackout dates that apply to the employee, and the message when a blocked date was picked.
  const [wfhBlackouts, setWfhBlackouts] = useState<WfhBlackoutWindow[]>([]);
  const [wfhBlackoutPicked, setWfhBlackoutPicked] = useState<string | null>(null);
  // WFH-03: what the server says this range would do (working days, skipped dates, any rule it breaks).
  const [wfhPreview, setWfhPreview] = useState<WfhRangePreview | null>(null);
  // The server's reason is shown once the dates are changed (or Submit is pressed), not the moment the form opens.
  const [wfhDatesTouched, setWfhDatesTouched] = useState(false);
  const [showWfhBalance, setShowWfhBalance] = useState(false);
  const wfhBalanceRef = useRef<HTMLDivElement>(null);
  useCloseOnOutsideClick(wfhBalanceRef, () => setShowWfhBalance(false));
  const [partialDayMode, setPartialDayMode] = useState<PartialDayMode>('LATE_ARRIVE');
  const [partialDayMinutes, setPartialDayMinutes] = useState('60');
  // Intervening Time-off only - Keka anchors this mode to an explicit clock time ("Will leave
  // at") rather than a duration relative to the shift boundary, since the break can start
  // anywhere during the day.
  const [leaveAtText, setLeaveAtText] = useState('');
  const [leaveAtTouched, setLeaveAtTouched] = useState(false);
  const [reason, setReason] = useState('');
  // No manual approver selection - the backend always routes to the employee's current
  // reporting manager (EmployeeManagerHistory) when managerUserId is omitted from the payload.
  const [notifyEntry, setNotifyEntry] = useState<DirectoryEntry | null>(null);
  const [config, setConfig] = useState<AttendanceConfig | null>(null);
  const [balance, setBalance] = useState<PartialDayBalance | null>(null);
  const [showBalance, setShowBalance] = useState(false);
  const partialBalanceRef = useRef<HTMLDivElement>(null);
  useCloseOnOutsideClick(partialBalanceRef, () => setShowBalance(false));
  const [submitting, setSubmitting] = useState(false);
  const [error, setError] = useState<string | null>(null);
  // Gates the prior-notice banner below: stays hidden until the employee actually attempts to
  // submit, rather than firing the moment an invalid date is picked.
  const [submitAttempted, setSubmitAttempted] = useState(false);
  // Dates that already carry a non-rejected (PENDING/APPROVED) WFH request - one WFH request
  // per date is enforced, unlike Partial Day, which allows several same-day requests as long as
  // their combined minutes stay within the monthly cap (see the backend's mirrored check in
  // AttendanceRequestService.submit, the actual boundary - this is purely early UX feedback).

  useEffect(() => {
    attendanceApi.config(token).then(setConfig).catch(() => setConfig(null));
  }, [token]);

  useEffect(() => {
    if (requestType !== 'PARTIAL_DAY' || !fromDate) { setBalance(null); return; }
    attendanceRequestApi.partialDayBalance(fromDate, token).then(setBalance).catch(() => setBalance(null));
  }, [requestType, fromDate, token]);

  useEffect(() => {
    if (requestType !== 'WFH' || !fromDate) { setWfhPolicyView(null); return; }
    attendanceRequestApi.wfhPolicy(fromDate, token).then(setWfhPolicyView).catch(() => setWfhPolicyView(null));
  }, [requestType, fromDate, token]);

  // Keka-style day count for the WFH From/To range - empty (not just zero) when To precedes
  // From, so the count badge and the submit validation below agree on what counts as invalid.
  const dateList = useMemo(
    () => requestType === 'WFH'
      ? (toDate >= fromDate ? expandDateRange(fromDate, toDate) : [])
      : (fromDate ? [fromDate] : []),
    [requestType, fromDate, toDate],
  );

  /** Which WFH day-type applies to the Nth date in dateList, per the single/range mode above. */
  const wfhModeForIndex = useCallback((index: number): WfhDayMode => {
    if (dateList.length <= 1) return wfhSingleMode;
    if (wfhRangeModeTab === 'FULL_DAYS') return 'FULL_DAY';
    if (index === 0) return wfhCustomFromMode;
    return index === dateList.length - 1 ? wfhCustomToMode : 'FULL_DAY';
  }, [dateList.length, wfhSingleMode, wfhRangeModeTab, wfhCustomFromMode, wfhCustomToMode]);

  // The policy decides which durations are offered. Until it loads, offer all of them and let the server decide.
  const wfhPolicy = wfhPolicyView?.policy ?? null;
  const wfhAllowedModes: WfhDayMode[] = wfhPolicy?.allowedModes ?? ['FULL_DAY', 'FIRST_HALF', 'SECOND_HALF'];
  const wfhModeOptions = WFH_SINGLE_DAY_MODE_OPTIONS.filter((o) => wfhAllowedModes.includes(o.value));
  const wfhFullDayAllowed = wfhAllowedModes.includes('FULL_DAY');
  const wfhRangeOptions = wfhFullDayAllowed ? WFH_RANGE_MODE_OPTIONS : WFH_RANGE_MODE_OPTIONS.filter((o) => o.value === 'CUSTOM');
  const wfhAllowedKey = wfhAllowedModes.join(',');
  useEffect(() => {
    const first = wfhAllowedModes[0];
    if (!first) return;
    if (!wfhAllowedModes.includes(wfhSingleMode)) setWfhSingleMode(first);
    if (!wfhAllowedModes.includes(wfhCustomFromMode)) setWfhCustomFromMode(first);
    if (!wfhAllowedModes.includes(wfhCustomToMode)) setWfhCustomToMode(wfhAllowedModes[wfhAllowedModes.length - 1]);
    if (!wfhAllowedModes.includes('FULL_DAY')) setWfhRangeMode('CUSTOM');
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [wfhAllowedKey]);

  const wfhDayFraction = (mode: WfhDayMode) => mode === 'FULL_DAY' ? 1 : 0.5;

  // One request for the range: a single day uses the chosen duration, a range is full days or a half day at either end.
  const wfhRangeMode: WfhDayMode = dateList.length <= 1 ? wfhSingleMode : 'FULL_DAY';
  const wfhFirstMode: WfhDayMode | undefined = dateList.length > 1 && wfhRangeMode === 'FULL_DAY' && wfhRangeModeTab === 'CUSTOM' ? wfhCustomFromMode : undefined;
  const wfhLastMode: WfhDayMode | undefined = dateList.length > 1 && wfhRangeModeTab === 'CUSTOM' ? wfhCustomToMode : undefined;

  useEffect(() => {
    if (requestType !== 'WFH' || !fromDate || !toDate || toDate < fromDate) { setWfhPreview(null); return; }
    let live = true;
    const timer = window.setTimeout(() => {
      attendanceRequestApi.previewWfhRange({
        fromDate, toDate, mode: wfhRangeMode, firstDayMode: wfhFirstMode, lastDayMode: wfhLastMode, reason: reason.trim() || 'preview',
      }, token).then((p) => { if (live) setWfhPreview(p); }).catch(() => { if (live) setWfhPreview(null); });
    }, 300);
    return () => { live = false; window.clearTimeout(timer); };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [requestType, fromDate, toDate, wfhRangeMode, wfhFirstMode, wfhLastMode, token]);

  const wfhPreviewOk = requestType === 'WFH' && !!wfhPreview && !wfhPreview.error;
  // Every date in the range is a week-off or holiday: nothing can be requested, so no count or balance is shown.
  const wfhNoWorkingDay = requestType === 'WFH' && !!wfhPreview?.error && /no working day/i.test(wfhPreview.error);
  const totalWfhDays = requestType !== 'WFH' || wfhNoWorkingDay ? 0
    : wfhPreviewOk ? (wfhPreview as WfhRangePreview).totalDays
    : dateList.reduce((sum, _d, i) => sum + wfhDayFraction(wfhModeForIndex(i)), 0);

  // wfhPriorNoticeViolation mirrors the backend's own hard check in
  // AttendanceRequestService.submit - it's independent of submitAttempted so handleSubmit can
  // block on it synchronously even on the very first click (setSubmitAttempted's update isn't
  // visible in this same closure until the next render). wfhPriorNoticeMessage is the UI-facing
  // gated version: the date field itself is never disabled, but an invalid pick isn't flagged
  // until Submit is actually clicked. After that first attempt, it does stay live: fixing the
  // date clears it, picking another invalid one re-shows it immediately.
  // WFH-03: the server decides, because only it knows which dates in the range are week-offs or holidays (and
  // those are skipped, so a rule that only bites on one of them must not block the request).
  const wfhDateProblemText = requestType === 'WFH' ? (wfhPreview?.error ?? null) : null;
  const wfhPriorNoticeViolation = !!wfhDateProblemText;
  const wfhPriorNoticeMessage = wfhDateProblemText && (submitAttempted || wfhDatesTouched) ? wfhDateProblemText : null;

  useEffect(() => {
    if (requestType !== 'WFH') return;
    let live = true;
    wfhBlackoutApi.mine(token).then(r => live && setWfhBlackouts(r)).catch(() => live && setWfhBlackouts([]));
    return () => { live = false; };
  }, [requestType, token]);
  const blackoutOn = (date: string) => wfhBlackouts.find(b => date >= b.startDate && date <= b.endDate);
  const blackoutDay = (s: string) => { const [y, m, d] = s.split('-').map(Number); return new Date(y, m - 1, d).toLocaleDateString('en-IN', { day: 'numeric', month: 'short', year: 'numeric' }); };
  const blackoutSpan = (b: WfhBlackoutWindow) => b.startDate === b.endDate ? blackoutDay(b.startDate) : `${blackoutDay(b.startDate)} to ${blackoutDay(b.endDate)}`;
  // A blocked date cannot be picked: the field keeps its last value and says why.
  const pickWfhDate = (value: string, set: (v: string) => void) => {
    const hit = value ? blackoutOn(value) : undefined;
    if (hit) { setWfhBlackoutPicked(`${blackoutDay(value)} is not available: ${hit.reason}.`); return; }
    setWfhBlackoutPicked(null);
    setWfhDatesTouched(true);
    set(value);
  };

  // Limits: the tightest of week, month and year decides what is left. A blank limit is unlimited.
  const wfhLimitRows = wfhPolicyView ? [
    { label: 'This week', limit: wfhPolicyView.policy.limitPerWeek, used: wfhPolicyView.usedThisWeek, left: wfhPolicyView.remainingThisWeek, word: 'week' },
    { label: 'This month', limit: wfhPolicyView.policy.limitPerMonth, used: wfhPolicyView.usedThisMonth, left: wfhPolicyView.remainingThisMonth, word: 'month' },
    { label: 'This year', limit: wfhPolicyView.policy.limitPerYear, used: wfhPolicyView.usedThisYear, left: wfhPolicyView.remainingThisYear, word: 'year' },
  ] : [];
  const wfhTightestLeft = wfhLimitRows.reduce<number | null>((m, r) => r.left == null ? m : (m == null ? r.left : Math.min(m, r.left)), null);
  // Over a limit across the whole range, as the server counts it; allowed only with a justification.
  const wfhOverLimitReasons = wfhPreviewOk ? (wfhPreview as WfhRangePreview).overLimitReasons : [];
  const wfhNeedsJustification = wfhPreviewOk && (wfhPreview as WfhRangePreview).requiresJustification;
  // WFH-05: some of the days are office (anchor) days for the employee, so a reason is needed and the approver sees a flag.
  const wfhAnchorDates = wfhPreviewOk ? ((wfhPreview as WfhRangePreview).anchorDates ?? []) : [];
  const wfhAnchorNames = wfhPreviewOk ? (wfhPreview as WfhRangePreview).anchorDayNames ?? null : null;
  const wfhNeedsAnchorReason = wfhAnchorDates.length > 0;

  // Reset mode-specific fields on switch so a stale value from one mode (e.g. a free-typed
  // number) never leaks into another mode's different widget (e.g. the fixed-option dropdown).
  useEffect(() => {
    setPartialDayMinutes('60');
    setLeaveAtText('');
    setLeaveAtTouched(false);
  }, [partialDayMode]);

  const partialDayHours = Number(partialDayMinutes) / 60;
  const remainingMinutes = balance && balance.remainingHours != null ? Math.round(balance.remainingHours * 60) : null;
  const limitMinutes = balance && balance.limitHours != null ? Math.round(balance.limitHours * 60) : null;
  // null while loading or when the policy has no monthly cap
  const partialCapMinutes = limitMinutes;
  const partialModeOptions = PARTIAL_DAY_MODE_OPTIONS.filter((o) => !balance?.allowedModes || balance.allowedModes.includes(o.value));
  const partialNoticeDays = balance?.noticeDays ?? 0;
  // If the policy for the picked date does not allow the chosen mode, move to the first one it does.
  useEffect(() => {
    if (partialModeOptions.length > 0 && !partialModeOptions.some((o) => o.value === partialDayMode)) setPartialDayMode(partialModeOptions[0].value);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [balance]);

  const leaveAtValue = parseTimeText(leaveAtText);
  const timeRequiredError = partialDayMode === 'INTERVENING_TIMEOFF' && leaveAtTouched
    && (!leaveAtValue || !isTimeValueComplete(leaveAtValue));

  // Keka's blue/green computed line - only meaningful for the two edge modes, since Intervening
  // Time-off happens mid-day and doesn't shift the reported arrival/departure clock time (it gets
  // its own balance table instead - see the "View Available Balance" popover below).
  const computedMessage = useMemo(() => {
    const minutes = Number(partialDayMinutes);
    if (!config?.shiftStart || !minutes || minutes <= 0) return null;
    if (partialDayMode === 'LATE_ARRIVE') {
      return `You will have to reach office by ${formatTime(shiftClockTime(config.shiftStart, minutes))}`;
    }
    if (partialDayMode === 'LEAVING_EARLY' && config.shiftEnd) {
      return `You can leave office at ${formatTime(shiftClockTime(config.shiftEnd, -minutes))}`;
    }
    return null;
  }, [config, partialDayMode, partialDayMinutes, formatTime]);

  /** The actual API call - invoked directly when within balance, or from the confirmation
   * dialog when the employee chooses to submit anyway despite exceeding it. */
  async function doSubmit() {
    setSubmitting(true);
    setError(null);
    try {
      // One request per day in the range - Partial Day's dateList is always exactly [fromDate].
      // Submitted sequentially (not Promise.all) so WFH's hard monthly-balance check on the
      // backend sees each prior day's row already committed before checking the next.
      if (requestType === 'WFH') {
        // WFH-03: one request for the whole range. The server skips week-offs and holidays, checks the policy across
        // every day and saves them together, so a range is never left half made.
        const result = await attendanceRequestApi.submitWfhRange({
          fromDate, toDate, mode: wfhRangeMode, firstDayMode: wfhFirstMode, lastDayMode: wfhLastMode, reason: reason.trim(),
          notifyUserId: notifyEntry?.userId || undefined,
          overLimitJustification: wfhNeedsJustification ? wfhJustification.trim() : undefined,
          anchorExceptionReason: wfhNeedsAnchorReason ? wfhAnchorReason.trim() : undefined,
        }, token);
        const n = result.requests.length;
        const outcome = result.autoApproved ? 'approved automatically' : 'submitted for approval';
        const skippedNote = result.skipped.length > 0 ? ` (${result.skipped.length} non-working day${result.skipped.length === 1 ? '' : 's'} skipped)` : '';
        showToast('success', n > 1 ? `Work From Home request for ${n} days ${outcome}${skippedNote}` : `Work From Home request ${outcome}`);
        result.requests.forEach(onSaved);
        onClose();
        return;
      }
      const created: AttendanceRequestRecord[] = [];
      for (let i = 0; i < dateList.length; i++) {
        const date = dateList[i];
        const payload: SubmitAttendanceRequestPayload = {
          requestType,
          requestDate: date,
          reason: reason.trim(),
          partialDayHours,
          partialDayMode,
          notifyUserId: notifyEntry?.userId || undefined,
        };
        created.push(await attendanceRequestApi.submit(payload, token));
      }
      const typeLabel = 'Partial Day';
      const approvedByPolicy = created.length > 0 && created.every((r) => r.autoApproved);
      const outcome = approvedByPolicy ? 'approved automatically' : 'submitted for approval';
      showToast('success', created.length > 1 ? `${created.length} ${typeLabel} requests ${outcome}` : `${typeLabel} request ${outcome}`);
      created.forEach(onSaved);
      onClose();
    } catch (err) {
      const msg = err instanceof Error ? err.message : 'Failed to submit request';
      setError(msg);
      showToast('error', msg);
    } finally {
      setSubmitting(false);
    }
  }

  async function handleSubmit() {
    setSubmitAttempted(true);
    if (!reason.trim()) { setError('Reason is required'); return; }
    // Any date is selectable while typing (no min/max on the field) - validated only now, at
    // submit time.
    if (requestType === 'WFH' && toDate < fromDate) {
      setError('To date must be on or after From date');
      return;
    }
    // WFH may be back-dated when the policy allows it; that is checked below against the policy.
    if (requestType !== 'WFH' && fromDate < todayIsoDate()) {
      setError('Cannot request for past dates');
      return;
    }
    // Uses the submitAttempted-independent flag, not wfhPriorNoticeMessage - this runs in the
    // same click that just called setSubmitAttempted(true) above, whose update isn't visible in
    // this closure until the next render. The banner itself (see wfhPriorNoticeMessage) is what
    // surfaces this to the employee; block the network call here without duplicating the text
    // into the dismissible submit-error banner too.
    if (wfhPriorNoticeViolation) return;
    if (requestType === 'WFH' && wfhOverLimitReasons.length > 0) {
      if (!wfhNeedsJustification) { setError(wfhOverLimitReasons[0]); return; }
      if (!wfhJustification.trim()) {
        setError('This request is over your Work From Home limit. Add a justification: HR will be notified.');
        return;
      }
    }
    if (requestType === 'WFH' && wfhNeedsAnchorReason && !wfhAnchorReason.trim()) {
      setError('Add a reason for working from home on an office day. Your approver will see it flagged.');
      return;
    }
    if (requestType === 'PARTIAL_DAY' && (!partialDayMinutes || Number(partialDayMinutes) <= 0)) {
      setError('Duration must be greater than zero');
      return;
    }
    // Blocks once this request's own minutes would push the month's total past the cap - not
    // just once the allowance is already fully used, which let a single request larger than the
    // whole monthly cap (e.g. 200 minutes against a 120-minute allowance) through untouched.
    // Mirrors the hard check AttendanceRequestService.submit enforces server-side.
    const partialDayLimitMinutes = partialCapMinutes ?? Number.MAX_SAFE_INTEGER;
    // Checked independently of remainingMinutes/balance (which may still be loading or have
    // failed to load) so an absurd value (e.g. 999999999999) is rejected immediately client-side
    // instead of only being caught once the request round-trips to the server.
    if (requestType === 'PARTIAL_DAY' && partialCapMinutes != null && Number(partialDayMinutes) > partialDayLimitMinutes) {
      setError(`You are not allowed to raise a request for more than ${partialDayLimitMinutes} minutes.`);
      return;
    }
    if (requestType === 'PARTIAL_DAY' && remainingMinutes != null && Number(partialDayMinutes) > remainingMinutes) {
      // Only claim the allowance is "used up" when it actually is (remainingMinutes <= 0) -
      // e.g. 0/120 used, requesting 200 minutes in one shot isn't "you've used your 120
      // minutes", it's simply asking for more than the cap allows in a single request.
      setError(remainingMinutes <= 0
        ? `You have used your ${partialDayLimitMinutes} minutes. You are not allowed to raise a request for more than ${partialDayLimitMinutes} minutes.`
        : `You are not allowed to raise a request for more than ${partialDayLimitMinutes} minutes.`);
      return;
    }
    if (partialDayMode === 'INTERVENING_TIMEOFF' && requestType === 'PARTIAL_DAY') {
      setLeaveAtTouched(true);
      if (!leaveAtValue || !isTimeValueComplete(leaveAtValue)) {
        setError('Time is required');
        return;
      }
    }
    setError(null);
    await doSubmit();
  }

  const partialDayModeLabel = partialDayMode === 'LATE_ARRIVE' ? 'Will come late by'
    : partialDayMode === 'LEAVING_EARLY' ? 'Will leave early by'
    : 'Will leave at';

  // Balance is intentionally not part of this - insufficient balance never disables Submit,
  // it's confirmed at click time instead (see handleSubmit).
  const canSubmit = !!reason.trim() && !submitting
    && (requestType !== 'PARTIAL_DAY' || (!timeRequiredError && Number(partialDayMinutes) > 0
      && (partialCapMinutes == null || Number(partialDayMinutes) <= partialCapMinutes)));

  return createPortal(
    <div style={overlayStyle}>
      <div className="nf-modal" style={{ ...modalStyle, maxWidth: 440 }}>
        <ModalHeader title={presetType === 'WFH' ? 'Work From Home' : presetType === 'PARTIAL_DAY' ? 'Request Partial Day' : 'New Attendance Request'} onClose={onClose} />
        <div style={{ padding: 20, display: 'flex', flexDirection: 'column', gap: 12 }}>
          {error && <OhNoError message={error} onDismiss={() => setError(null)} />}
          {!presetType && (
            <Field label="Request Type">
              <select value={requestType} onChange={(e) => setRequestType(e.target.value as AttendanceRequestType)} style={inputStyle}>
                <option value="WFH">Work From Home</option>
                <option value="PARTIAL_DAY">Partial Day</option>
              </select>
            </Field>
          )}
          {requestType === 'WFH' ? (
            <>
              <div style={{ display: 'flex', gap: 12, alignItems: 'flex-end', flexWrap: 'wrap' }}>
                <div style={{ flex: '1 1 130px', minWidth: 0 }}>
                  <Field label="From">
                    <input type="date" value={fromDate} onClick={openPicker} onChange={(e) => pickWfhDate(e.target.value, setFromDate)} aria-invalid={!!wfhBlackoutPicked} style={{ ...inputStyle, cursor: 'pointer' }} />
                  </Field>
                </div>
                <div style={{ fontSize: 12, color: 'var(--txt-dim)', paddingBottom: 10, whiteSpace: 'nowrap' }}>
                  {wfhPreviewOk ? `${(wfhPreview as WfhRangePreview).days.length} working day${(wfhPreview as WfhRangePreview).days.length === 1 ? '' : 's'}` : dateList.length > 0 ? `${dateList.length} day${dateList.length > 1 ? 's' : ''}` : '-'}
                </div>
                <div style={{ flex: '1 1 130px', minWidth: 0 }}>
                  <Field label="To">
                    {/* No min/max - same reasoning as From above: any date stays pickable, and
                        toDate < fromDate / range-length / prior-notice are all validated
                        reactively (see wfhPriorNoticeMessage and handleSubmit) instead of
                        disabling calendar dates. */}
                    <input type="date" value={toDate} onClick={openPicker}
                      onChange={(e) => pickWfhDate(e.target.value, setToDate)} aria-invalid={!!wfhBlackoutPicked} style={{ ...inputStyle, cursor: 'pointer' }} />
                  </Field>
                </div>
              </div>

              {wfhBlackoutPicked && (
                <div role="alert" data-testid="wfh-blackout-picked" style={{ fontSize: 12, lineHeight: 1.5, color: 'var(--txt)', background: 'color-mix(in srgb, var(--risk) 10%, var(--panel))', border: '1px solid color-mix(in srgb, var(--risk) 35%, var(--line))', borderRadius: 8, padding: '8px 12px' }}>
                  {wfhBlackoutPicked}
                </div>
              )}
              {wfhBlackouts.length > 0 && (
                <div data-testid="wfh-blackout-list" style={{ fontSize: 12, lineHeight: 1.55, color: 'var(--txt-mut)', background: 'var(--raised)', border: '1px solid var(--line)', borderRadius: 8, padding: '8px 12px' }}>
                  <strong style={{ color: 'var(--txt)' }}>Work From Home is not available on:</strong>
                  {wfhBlackouts.slice(0, 4).map(b => <div key={b.id}>{blackoutSpan(b)}: {b.reason}</div>)}
                  {wfhBlackouts.length > 4 && <div>and {wfhBlackouts.length - 4} more</div>}
                </div>
              )}

              {/* Non-dismissible, but only shown after a Submit attempt (see submitAttempted) -
                  the date fields above are never disabled/greyed for a too-soon date; picking
                  one only surfaces this notice once the employee tries to submit. */}
              {wfhPriorNoticeMessage && (
                <div style={{ display: 'flex', alignItems: 'flex-start', gap: 8, background: 'rgba(228,55,61,.08)', border: '1px solid rgba(228,55,61,.25)', borderRadius: 7, padding: '9px 12px', fontSize: 12, color: 'var(--risk)', lineHeight: 1.5 }}>
                  <AlertCircle size={14} style={{ flexShrink: 0, marginTop: 1 }} />
                  <span>{wfhPriorNoticeMessage}</span>
                </div>
              )}

              {dateList.length === 1 && wfhModeOptions.length > 1 && (
                <FilterTabs value={wfhSingleMode} onChange={setWfhSingleMode} options={wfhModeOptions} />
              )}
              {dateList.length > 1 && (
                <>
                  {wfhRangeOptions.length > 1 && <FilterTabs value={wfhRangeModeTab} onChange={setWfhRangeMode} options={wfhRangeOptions} />}
                  {wfhRangeModeTab === 'CUSTOM' && (
                    <div style={{ display: 'flex', gap: 12 }}>
                      <div style={{ flex: 1 }}>
                        <Field label={`From ${formatShortDay(dateList[0])}`}>
                          <select value={wfhCustomFromMode} onChange={(e) => setWfhCustomFromMode(e.target.value as WfhDayMode)} style={inputStyle}>
                            {wfhModeOptions.map((opt) => <option key={opt.value} value={opt.value}>{opt.label}</option>)}
                          </select>
                        </Field>
                      </div>
                      <div style={{ flex: 1 }}>
                        <Field label={`To ${formatShortDay(dateList[dateList.length - 1])}`}>
                          <select value={wfhCustomToMode} onChange={(e) => setWfhCustomToMode(e.target.value as WfhDayMode)} style={inputStyle}>
                            {wfhModeOptions.map((opt) => <option key={opt.value} value={opt.value}>{opt.label}</option>)}
                          </select>
                        </Field>
                      </div>
                    </div>
                  )}
                </>
              )}

              {dateList.length > 0 && !wfhNoWorkingDay && (
                <div style={{ fontSize: 12, color: 'var(--txt-mut)' }}>
                  You are requesting for <strong style={{ color: 'var(--txt)' }}>{trimDays(totalWfhDays)}</strong> day{totalWfhDays <= 1 ? '' : 's'} of work from home
                </div>
              )}
              {wfhPreviewOk && (wfhPreview as WfhRangePreview).skipped.length > 0 && (
                <div data-testid="wfh-skipped" style={{ fontSize: 12, color: 'var(--txt-mut)', lineHeight: 1.5 }}>
                  Skipped automatically: {(wfhPreview as WfhRangePreview).skipped.map((k) => `${formatShortDay(k.date)} (${k.reason === 'HOLIDAY' ? 'holiday' : 'week-off'})`).join(', ')}
                </div>
              )}
              {!wfhNoWorkingDay && <div ref={wfhBalanceRef} style={{ position: 'relative' }}>
                <div className="nf-am-balance" style={{ fontSize: 12, color: 'var(--txt-mut)', display: 'flex', alignItems: 'center', gap: 6 }}>
                  <Info size={13} />
                  Remaining balance: <strong style={{ color: 'var(--txt)' }}>{!wfhPolicyView ? '-' : wfhTightestLeft == null ? 'Unlimited' : trimDays(wfhTightestLeft)}</strong>{wfhTightestLeft != null && ' days'}
                  <button type="button" onClick={() => setShowWfhBalance((v) => !v)}
                    style={{ display: 'flex', alignItems: 'center', background: 'none', border: 'none', color: 'var(--brand)', fontSize: 12, fontWeight: 600, cursor: 'pointer', padding: 0 }}>
                    View Details
                  </button>
                </div>
                {showWfhBalance && (
                  <div style={{ position: 'absolute', top: '100%', left: 0, marginTop: 6, zIndex: 30, background: 'var(--panel)', border: '1px solid var(--line)', borderRadius: 9, boxShadow: '0 8px 24px rgba(0,0,0,.35)', minWidth: 260, overflow: 'hidden' }}>
                    {!wfhPolicyView ? (
                      <div style={{ padding: 12, fontSize: 12, color: 'var(--txt-mut)' }}>Loading balance…</div>
                    ) : (
                      <table style={{ width: '100%', borderCollapse: 'collapse', fontSize: 12 }}>
                        <thead>
                          <tr>
                            <th style={{ textAlign: 'left', padding: '8px 12px', color: 'var(--txt-dim)', fontWeight: 600, borderBottom: '1px solid var(--line)' }}>Period</th>
                            <th style={{ textAlign: 'right', padding: '8px 12px', color: 'var(--txt-dim)', fontWeight: 600, borderBottom: '1px solid var(--line)' }}>Balance</th>
                          </tr>
                        </thead>
                        <tbody>
                          {wfhLimitRows.map((r) => (
                            <tr key={r.label}>
                              <td style={{ padding: '8px 12px', color: 'var(--txt)' }}>{r.label}</td>
                              <td style={{ padding: '8px 12px', color: 'var(--txt)', textAlign: 'right' }}>
                                {r.limit == null ? 'Unlimited' : `${trimDays(r.left ?? 0)}/${trimDays(r.limit)} days`}
                              </td>
                            </tr>
                          ))}
                        </tbody>
                      </table>
                    )}
                  </div>
                )}
              </div>}
              {wfhNeedsJustification && (
                <div data-testid="wfh-over-limit" style={{ display: 'flex', flexDirection: 'column', gap: 8, background: 'color-mix(in srgb, var(--warn) 10%, var(--panel))', border: '1px solid color-mix(in srgb, var(--warn) 35%, var(--line))', borderRadius: 8, padding: '10px 12px' }}>
                  <div style={{ fontSize: 12, color: 'var(--txt)', lineHeight: 1.5 }}>
                    {wfhOverLimitReasons[0]} You can still submit it with a justification. HR will be notified.
                  </div>
                  <Field label="Justification (required)">
                    <textarea
                      style={{ ...inputStyle, minHeight: 64, resize: 'vertical', fontFamily: 'inherit' }}
                      value={wfhJustification}
                      onChange={(e) => setWfhJustification(e.target.value)}
                      placeholder="Why is this request needed over your limit?"
                    />
                  </Field>
                </div>
              )}
              {wfhNeedsAnchorReason && (
                <div data-testid="wfh-anchor-day" style={{ display: 'flex', flexDirection: 'column', gap: 8, background: 'color-mix(in srgb, var(--info) 10%, var(--panel))', border: '1px solid color-mix(in srgb, var(--info) 35%, var(--line))', borderRadius: 8, padding: '10px 12px' }}>
                  <div style={{ fontSize: 12, color: 'var(--txt)', lineHeight: 1.5 }}>
                    {wfhAnchorNames ? `Your team is in the office on ${wfhAnchorNames}.` : 'Some of these dates are office days for your team.'}{' '}
                    {wfhAnchorDates.length === 1 ? '1 date in this request is an office day.' : `${wfhAnchorDates.length} dates in this request are office days.`}{' '}
                    You can still ask for Work From Home on {wfhAnchorDates.length === 1 ? 'it' : 'them'} with a reason. Your approver will see it flagged.
                  </div>
                  <Field label="Reason for an office day (required)">
                    <textarea
                      style={{ ...inputStyle, minHeight: 64, resize: 'vertical', fontFamily: 'inherit' }}
                      value={wfhAnchorReason}
                      onChange={(e) => setWfhAnchorReason(e.target.value)}
                      placeholder="Why do you need to work from home on an office day?"
                    />
                  </Field>
                </div>
              )}
              {wfhPolicy && (
                <div data-testid="wfh-your-policy" style={{ fontSize: 12, color: 'var(--txt-mut)' }}>
                  Your Work From Home policy: <strong style={{ color: 'var(--txt)' }}>{wfhPolicy.name}</strong>
                  {wfhPolicyView?.source === 'ALLOCATION' ? ' (assigned to you)' : wfhPolicyView?.source === 'RULE' ? ` (by rule${wfhPolicyView.ruleName ? `: ${wfhPolicyView.ruleName}` : ''})` : ''}
                </div>
              )}
              {wfhPolicy && wfhPolicy.approvalMode !== 'MANAGER_APPROVAL' && (
                <div style={{ fontSize: 12, color: 'var(--txt-mut)' }}>
                  {wfhPolicy.approvalMode === 'AUTO_APPROVE'
                    ? 'Work From Home is approved automatically under your policy.'
                    : 'Work From Home is approved automatically when it is within your limits; otherwise your manager reviews it.'}
                </div>
              )}
              <div style={{ fontSize: 12, color: 'var(--txt-mut)' }}>
                Clock in is necessary on WFH days to avoid being marked absent.
              </div>
            </>
          ) : (
            <Field label="Select Date">
              <input type="date" value={fromDate} onClick={openPicker} onChange={(e) => setFromDate(e.target.value)} style={{ ...inputStyle, cursor: 'pointer' }} />
            </Field>
          )}
          {requestType === 'PARTIAL_DAY' && (
            <>
              {config?.shiftStart && (
                <div style={{ fontSize: 12, color: 'var(--txt-mut)' }}>
                  Shift timing: {formatTime(`${todayIsoDate()}T${config.shiftStart}`)}
                  {config.shiftEnd && <> to {formatTime(`${todayIsoDate()}T${config.shiftEnd}`)}</>}
                </div>
              )}
              <div style={{ display: 'flex', gap: 14, flexWrap: 'wrap' }}>
                {partialModeOptions.map((opt) => (
                  <label key={opt.value} style={{ display: 'flex', alignItems: 'center', gap: 6, fontSize: 12, color: 'var(--txt)', cursor: 'pointer' }}>
                    <input type="radio" name="partialDayMode" checked={partialDayMode === opt.value} onChange={() => setPartialDayMode(opt.value)} />
                    {opt.label}
                  </label>
                ))}
              </div>
              {partialNoticeDays > 0 && (
                <div data-testid="partial-day-notice" style={{ fontSize: 12, color: 'var(--txt-mut)' }}>
                  Your policy needs {partialNoticeDays} {partialNoticeDays === 1 ? 'day' : 'days'} notice for a Partial Day request.
                </div>
              )}
              {partialDayMode === 'INTERVENING_TIMEOFF' ? (
                <div style={{ display: 'flex', alignItems: 'flex-end', gap: 10, flexWrap: 'wrap' }}>
                  <div style={{ flex: '1 1 140px' }}>
                    <TimeTextInput
                      label={partialDayModeLabel}
                      value={leaveAtText}
                      touched={leaveAtTouched}
                      onChange={setLeaveAtText}
                      onBlur={() => setLeaveAtTouched(true)}
                      requiredMessage="Time is required"
                    />
                  </div>
                  <Field label="For">
                    <select value={partialDayMinutes} onChange={(e) => setPartialDayMinutes(e.target.value)} style={{ ...inputStyle, width: 110 }}>
                      {INTERVENING_DURATION_OPTIONS.map((m) => (
                        <option key={m} value={m}>{m} minutes</option>
                      ))}
                    </select>
                  </Field>
                </div>
              ) : (
                <Field label={partialDayModeLabel}>
                  <div style={{ display: 'flex', alignItems: 'center', gap: 8 }}>
                    <input
                      type="number" min="1" max={partialCapMinutes ?? undefined} step="1" inputMode="numeric" value={partialDayMinutes}
                      // Digits only - `type="number"` still lets the browser accept a typed "."
                      // (e.g. "120.333"), so decimals are stripped here rather than relying on
                      // step="1" alone, which only rounds spinner clicks, not free-typed input.
                      onChange={(e) => setPartialDayMinutes(e.target.value.replace(/[^0-9]/g, ''))}
                      onKeyDown={(e) => { if (e.key === '.' || e.key === ',') e.preventDefault(); }}
                      onPaste={(e) => {
                        const pasted = e.clipboardData.getData('text');
                        if (/[.,]/.test(pasted)) {
                          e.preventDefault();
                          setPartialDayMinutes((pasted.match(/[0-9]+/g) ?? []).join(''));
                        }
                      }}
                      style={{ ...inputStyle, width: 100 }}
                    />
                    <span style={{ fontSize: 12, color: 'var(--txt-mut)' }}>minutes</span>
                  </div>
                  {partialCapMinutes != null && Number(partialDayMinutes) > partialCapMinutes && (
                    <div style={fieldErrorStyle}>You are not allowed to raise a request for more than {partialCapMinutes} minutes.</div>
                  )}
                </Field>
              )}
              {computedMessage && (
                <div style={{ background: 'var(--raised)', border: '1px solid var(--line2)', borderRadius: 7, padding: '8px 10px', fontSize: 12, color: 'var(--txt)' }}>
                  {computedMessage}
                </div>
              )}
              <div ref={partialBalanceRef} style={{ position: 'relative' }}>
                <button
                  onClick={() => setShowBalance((v) => !v)}
                  style={{ display: 'flex', alignItems: 'center', gap: 5, background: 'none', border: 'none', color: 'var(--brand)', fontSize: 12, fontWeight: 600, cursor: 'pointer', padding: 0 }}
                >
                  <Info size={13} /> View Available Balance
                </button>
                {showBalance && (
                  <div style={{ position: 'absolute', top: '100%', left: 0, marginTop: 6, zIndex: 30, background: 'var(--panel)', border: '1px solid var(--line)', borderRadius: 9, boxShadow: '0 8px 24px rgba(0,0,0,.35)', minWidth: 260, overflow: 'hidden' }}>
                    {!balance ? (
                      <div style={{ padding: 12, fontSize: 12, color: 'var(--txt-mut)' }}>Loading balance…</div>
                    ) : (
                      <table style={{ width: '100%', borderCollapse: 'collapse', fontSize: 12 }}>
                        <thead>
                          <tr>
                            <th style={{ textAlign: 'left', padding: '8px 12px', color: 'var(--txt-dim)', fontWeight: 600, borderBottom: '1px solid var(--line)' }}>Period</th>
                            <th style={{ textAlign: 'right', padding: '8px 12px', color: 'var(--txt-dim)', fontWeight: 600, borderBottom: '1px solid var(--line)' }}>Balance</th>
                          </tr>
                        </thead>
                        <tbody>
                          <tr>
                            <td style={{ padding: '8px 12px', color: 'var(--txt)' }}>{formatShortDay(fromDate)}</td>
                            <td style={{ padding: '8px 12px', color: 'var(--txt)', textAlign: 'right' }}>{limitMinutes == null ? 'Unlimited' : `${remainingMinutes}/${limitMinutes} minutes`}</td>
                          </tr>
                          <tr>
                            <td style={{ padding: '8px 12px', color: 'var(--txt)' }}>{formatShortDay(monthStartIso(fromDate))} - {formatShortDay(monthEndIso(fromDate))}</td>
                            <td style={{ padding: '8px 12px', color: 'var(--txt)', textAlign: 'right' }}>{limitMinutes == null ? 'Unlimited' : `${remainingMinutes}/${limitMinutes} minutes`}</td>
                          </tr>
                        </tbody>
                      </table>
                    )}
                  </div>
                )}
              </div>
            </>
          )}
          <Field label="Reason (required)">
            <textarea
              style={{ ...inputStyle, minHeight: 70, resize: 'vertical', fontFamily: 'inherit' }}
              value={reason}
              onChange={(e) => setReason(e.target.value)}
              placeholder="Why are you requesting this?"
              autoFocus
            />
          </Field>
          <NotifyEmployeeField token={token} value={notifyEntry} onChange={setNotifyEntry} />
          <div className="nf-modal-actions" style={{ display: 'flex', gap: 10, justifyContent: 'flex-end' }}>
            <button onClick={onClose} style={{ background: 'var(--raised2)', color: 'var(--txt-mut)', border: '1px solid var(--line2)', borderRadius: 7, padding: '9px 16px', fontSize: 12.5, cursor: 'pointer' }}>Cancel</button>
            <button
              onClick={handleSubmit}
              disabled={!canSubmit}
              style={{ background: 'var(--brand)', color: '#fff', border: 'none', borderRadius: 7, padding: '9px 18px', fontSize: 12.5, fontWeight: 600, cursor: !canSubmit ? 'not-allowed' : 'pointer', opacity: canSubmit ? 1 : 0.55 }}
            >
              {submitting ? 'Submitting…' : 'Submit for Approval'}
            </button>
          </div>
        </div>
      </div>
    </div>,
    document.body,
  );
}

// ─── Today's Timings ────────────────────────────────────────────────────────────
// config.shiftStart/shiftEnd are both null for an employee with no effective Shift assignment
// (ONEHR-355: a valid, permanent state, not an invariant violation) - see this component's own
// null-guard below and fullDayTargetMinutesFor's own comment. The break-used/break-budget
// progress bar this panel used to show was removed along with app.attendance.daily-break-budget-minutes
// (Workstream B): it was
// a display-only denominator with no enforcement and no other config to source it from (Shift's
// own per-shift breakMinutes is a separate, admin-metadata concept - not an org-wide live budget).
// Break used time itself (real, computed from actual punch gaps) is still shown, just without a
// target/percentage to compare it against.
//
// Presentational-only redesign: same inputs/derivations as before (fullDayTargetMinutesFor,
// progressPct, breakUsed/breakBudget), rendered as a large radial-progress "Today" hero instead
// of two thin bars, per the Attendance UI/UX redesign brief. `checkInAt`/`checkedOut` below are
// read straight off the same `today` prop every other Actions/Log component already reads.
const RING_RADIUS = 42;
const RING_CIRCUMFERENCE = 2 * Math.PI * RING_RADIUS;

/** Converts a UTC epoch back into the same zone-less "wall clock" ISO shape formatTime expects
 * (mirrors wallClockMs's own Date.UTC reference frame, just run in reverse). */
function wallClockIsoFromMs(ms: number): string {
  const d = new Date(ms);
  return `${d.getUTCFullYear()}-${pad2(d.getUTCMonth() + 1)}-${pad2(d.getUTCDate())}T${pad2(d.getUTCHours())}:${pad2(d.getUTCMinutes())}:${pad2(d.getUTCSeconds())}`;
}

function TodaysTimingsPanel({ today, config, workedMinutesToday }: {
  today: TodayAttendance | null;
  config: AttendanceConfig | null;
  workedMinutesToday: number | null;
}) {
  const { formatTime, formatDuration } = useTimeFormat();
  // Every sub-row below opens the same "Today's Attendance" detail - they're all facets of the
  // one `today` record already on hand, so one drawer with the full breakdown is more honest
  // than fragmenting it into several drawers that would just repeat each other's data.
  const [detailOpen, setDetailOpen] = useState(false);

  const fullDayTargetMinutes = fullDayTargetMinutesFor(config);
  const progressPct = fullDayTargetMinutes && workedMinutesToday != null
    ? Math.min(100, Math.round((workedMinutesToday / fullDayTargetMinutes) * 100))
    : 0;
  const breakUsed = today?.breakUsedMinutes;

  const checkInAt = today?.record?.checkInAt ?? null;
  const checkedOut = !!today?.record?.checkOutAt;

  const statusLabel = !checkInAt
    ? 'Not checked in yet'
    : checkedOut
      ? 'Day complete'
      : progressPct >= 100
        ? 'Full day reached'
        : 'Working normally';
  // Teal-green throughout while checked in (matches the reference's progress ring/bar) - only
  // "not checked in yet" falls back to a neutral dim color. Late/at-risk states are already
  // called out separately via LateBadge (warn/orange), so this ring never needs to carry that.
  const statusColor = !checkInAt ? 'var(--txt-dim)' : 'var(--ok)';

  const expectedOut = checkInAt && fullDayTargetMinutes != null && !checkedOut
    ? formatTime(wallClockIsoFromMs(wallClockMs(checkInAt) + fullDayTargetMinutes * 60000))
    : null;
  const remainingMinutes = fullDayTargetMinutes != null && workedMinutesToday != null && !checkedOut
    ? Math.max(0, fullDayTargetMinutes - workedMinutesToday)
    : null;
  const workMode = today?.record?.workMode;
  const workModeLabel = workMode === 'REMOTE' ? 'Remote' : workMode === 'HYBRID' ? 'Hybrid' : workMode === 'ONSITE' ? 'Office' : null;

  const ringOffset = RING_CIRCUMFERENCE * (1 - progressPct / 100);

  return (
    <div className="nf-section-enter" style={{
      ...panelStyle, position: 'relative', overflow: 'hidden', borderRadius: 20,
      background: 'linear-gradient(135deg, var(--panel) 0%, var(--panel) 40%, color-mix(in srgb, var(--brand) 12%, var(--panel)) 100%)',
      border: '1px solid color-mix(in srgb, var(--brand) 24%, var(--line))',
      boxShadow: '0 8px 22px -12px color-mix(in srgb, var(--brand) 55%, transparent)',
      padding: '16px 18px', display: 'flex', flexDirection: 'column', gap: 12,
    }}>
      <button
        type="button"
        className="nf-clickable"
        onClick={() => setDetailOpen(true)}
        aria-label="View today's check-in status details"
        style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', background: 'none', border: 'none', padding: '4px 6px', margin: '-4px -6px', textAlign: 'left', font: 'inherit' }}
      >
        <span style={{ display: 'flex', alignItems: 'center', gap: 10, fontSize: 11, fontWeight: 800, color: 'var(--txt-dim)', textTransform: 'uppercase', letterSpacing: '.07em' }}>
          <span style={{ width: 34, height: 34, borderRadius: 11, display: 'flex', alignItems: 'center', justifyContent: 'center', color: 'var(--brand)', background: 'color-mix(in srgb, var(--brand) 14%, var(--panel))', border: '1px solid color-mix(in srgb, var(--brand) 22%, transparent)', boxShadow: '0 4px 10px -6px color-mix(in srgb, var(--brand) 60%, transparent)' }}>
            <Clock size={17} />
          </span>
          Today
        </span>
        <span style={{ display: 'flex', alignItems: 'center', gap: 6, fontSize: 11.5, fontWeight: 700, color: statusColor }}>
          <span className={checkInAt && !checkedOut ? 'nf-hero-status-dot' : undefined} style={{ width: 6, height: 6, borderRadius: '50%', background: statusColor, flexShrink: 0 }} />
          {statusLabel}
        </span>
      </button>

      <button
        type="button"
        className="nf-clickable"
        onClick={() => setDetailOpen(true)}
        aria-label="View today's working-progress breakdown"
        style={{ display: 'flex', alignItems: 'center', gap: 16, background: 'none', border: 'none', padding: '4px 6px', margin: '-4px -6px', textAlign: 'left', font: 'inherit', cursor: 'pointer' }}
      >
        <div style={{ position: 'relative', width: 96, height: 96, flexShrink: 0 }}>
          <svg width={96} height={96} viewBox="0 0 96 96" style={{ transform: 'rotate(-90deg)' }}>
            <circle cx={48} cy={48} r={RING_RADIUS} fill="none" stroke="var(--raised2)" strokeWidth={8} />
            <circle
              className="nf-ring-progress"
              cx={48} cy={48} r={RING_RADIUS} fill="none" stroke={statusColor} strokeWidth={8} strokeLinecap="round"
              strokeDasharray={RING_CIRCUMFERENCE} strokeDashoffset={ringOffset}
            />
          </svg>
          <div style={{ position: 'absolute', inset: 0, display: 'flex', flexDirection: 'column', alignItems: 'center', justifyContent: 'center' }}>
            <span style={{ fontSize: 15, fontWeight: 700, color: 'var(--txt)', fontFamily: '"Space Grotesk", sans-serif', lineHeight: 1 }}>{progressPct}%</span>
            <span style={{ fontSize: 9, color: 'var(--txt-dim)', marginTop: 2 }}>of day</span>
          </div>
        </div>
        <div style={{ display: 'flex', flexDirection: 'column', gap: 6, minWidth: 0 }}>
          <div>
            <div style={{ fontSize: 20, fontWeight: 700, color: 'var(--txt)', fontFamily: '"Space Grotesk", sans-serif', lineHeight: 1.1 }}>
              {formatTime(checkInAt) ?? dash}
            </div>
            <div style={{ fontSize: 10.5, color: 'var(--txt-dim)' }}>Check-in</div>
          </div>
          <div style={{ fontSize: 12, color: 'var(--txt-mut)' }}>
            <span style={{ fontWeight: 700, color: 'var(--txt)' }}>{formatDuration(workedMinutesToday) ?? dash}</span>
            {fullDayTargetMinutes != null && <> / {formatDuration(fullDayTargetMinutes)}</>}
          </div>
          {workModeLabel && (
            <div style={{ display: 'flex', alignItems: 'center', gap: 4, fontSize: 10.5, color: 'var(--txt-dim)' }}>
              <MapPin size={11} /> {workModeLabel}
            </div>
          )}
        </div>
      </button>

      {/* Working-progress bar (same progressPct as the ring, just a second at-a-glance read) +
          a small "keep going" note · purely presentational, derived from data already above;
          hidden below ~1300px where there isn't room for a third column without crowding. */}
      <div className="nf-hero-midrow">
        <div style={{ width: '100%', maxWidth: 620, display: 'flex', flexDirection: 'column', gap: 7, justifyContent: 'center' }}>
          <div style={{ display: 'flex', alignItems: 'baseline', justifyContent: 'space-between' }}>
            <span style={{ fontSize: 11, fontWeight: 700, color: 'var(--txt-mut)' }}>Working Progress</span>
            <span style={{ fontSize: 12.5, fontWeight: 700, color: 'var(--txt)' }}>
              {formatDuration(workedMinutesToday) ?? dash}{fullDayTargetMinutes != null && <span style={{ color: 'var(--txt-dim)', fontWeight: 500 }}> / {formatDuration(fullDayTargetMinutes)}</span>}
            </span>
          </div>
          <div style={{ height: 8, borderRadius: 4, background: 'var(--raised2)', overflow: 'hidden' }}>
            <div style={{ height: '100%', width: `${progressPct}%`, background: 'var(--ok)', borderRadius: 4, transition: 'width .4s' }} />
          </div>
          <div style={{ textAlign: 'right', fontSize: 11, fontWeight: 700, color: 'var(--ok)' }}>{progressPct}%</div>
        </div>

        {/* Live animated clock in place of the old decorative line (see components/LiveClock.tsx):
            real-time hands, ripple rings, an orbiting dot - CSS transform animation only, and it
            stops under prefers-reduced-motion. Display only. */}
        <div className="nf-workprogress-flow" style={{ display: 'flex', alignItems: 'center', justifyContent: 'flex-end' }}>
          {/* No box, border or shadow: the clock is drawn straight onto the card so it merges into it.
              The wrapper is square and crops the clock's wide drawing to its dial, so the face is as
              large as possible; it sits at the right end of the row, where the card has the most room. */}
          <div style={{ position: 'relative', width: 'clamp(184px, 16vw, 208px)', aspectRatio: '1 / 1', overflow: 'hidden' }}>
            <div style={{ position: 'absolute', top: 0, bottom: 0, left: '50%', aspectRatio: '200 / 120', transform: 'translateX(-50%)' }}>
              <LiveClock />
            </div>
          </div>
        </div>

        <div
          className="nf-hero-keepgoing"
          style={{ justifySelf: 'center', width: 150, display: 'flex', flexDirection: 'column', alignItems: 'center', justifyContent: 'center', textAlign: 'center', gap: 5, padding: '8px 14px', borderLeft: '1px solid var(--line)' }}
        >
          <Mountain size={20} style={{ color: 'var(--ok)' }} />
          <div style={{ fontSize: 11.5, fontWeight: 700, color: 'var(--txt)' }}>{progressPct >= 100 ? 'Great job!' : 'Keep going!'}</div>
          <div style={{ fontSize: 9.5, color: 'var(--txt-dim)', lineHeight: 1.3 }}>You're on track for today's goal.</div>
        </div>
      </div>

      {/* config.shiftStart is null for a NO_SHIFT_ASSIGNED employee (a valid, permanent state) -
          omitted rather than rendering a garbled "Shift starts  · grace 0m"; never fabricates a
          fallback start time. */}
      {config?.shiftStart && (
        <div style={{ fontSize: 11, color: 'var(--txt-dim)' }}>
          {config.shiftEnd
            ? <>Shift {formatTime(`${todayIsoDate()}T${config.shiftStart}`)} to {formatTime(`${todayIsoDate()}T${config.shiftEnd}`)} · grace {config.lateGraceMinutes}m</>
            : <>Shift starts {formatTime(`${todayIsoDate()}T${config.shiftStart}`)} · grace {config.lateGraceMinutes}m</>}
        </div>
      )}

      <div style={{ display: 'flex', alignItems: 'stretch', gap: 10 }}>
        <button
          type="button"
          className="nf-clickable"
          onClick={() => setDetailOpen(true)}
          aria-label="View today's break details"
          style={{ background: 'linear-gradient(135deg, var(--panel) 0%, color-mix(in srgb, var(--warn) 14%, var(--panel)) 100%)', border: '1px solid color-mix(in srgb, var(--warn) 24%, var(--line))', borderLeft: '4px solid var(--warn)', borderRadius: 14, padding: '9px 12px', margin: 0, textAlign: 'left', font: 'inherit', flex: 1, minWidth: 0 }}
        >
          <div style={{ fontSize: 9.5, color: 'var(--txt-dim)', textTransform: 'uppercase', letterSpacing: '.06em', marginBottom: 3 }}>Break used</div>
          <span style={{ fontSize: 11.5, fontWeight: 600, color: 'var(--txt)' }}>{breakUsed != null ? `${breakUsed}m` : dash}</span>
        </button>
        <button
          type="button"
          className="nf-clickable"
          onClick={() => setDetailOpen(true)}
          aria-label="View today's remaining working time"
          style={{ background: 'linear-gradient(135deg, var(--panel) 0%, color-mix(in srgb, var(--brand) 14%, var(--panel)) 100%)', border: '1px solid color-mix(in srgb, var(--brand) 24%, var(--line))', borderLeft: '4px solid var(--brand)', borderRadius: 14, padding: '9px 12px', margin: 0, textAlign: 'left', font: 'inherit', flex: 1, minWidth: 0 }}
        >
          <div style={{ fontSize: 9.5, color: 'var(--txt-dim)', textTransform: 'uppercase', letterSpacing: '.06em', marginBottom: 3 }}>Remaining</div>
          <div style={{ fontSize: 12.5, fontWeight: 700, color: 'var(--txt)' }}>{remainingMinutes != null ? formatDuration(remainingMinutes) : dash}</div>
        </button>
        <button
          type="button"
          className="nf-clickable"
          onClick={() => setDetailOpen(true)}
          aria-label="View today's expected checkout details"
          style={{ background: 'linear-gradient(135deg, var(--panel) 0%, color-mix(in srgb, var(--ok) 14%, var(--panel)) 100%)', border: '1px solid color-mix(in srgb, var(--ok) 24%, var(--line))', borderLeft: '4px solid var(--ok)', borderRadius: 14, padding: '9px 12px', margin: 0, textAlign: 'left', font: 'inherit', flex: 1, minWidth: 0 }}
        >
          <div style={{ fontSize: 9.5, color: 'var(--txt-dim)', textTransform: 'uppercase', letterSpacing: '.06em', marginBottom: 3 }}>Expected out</div>
          <div style={{ fontSize: 12.5, fontWeight: 700, color: 'var(--txt)' }}>{expectedOut ?? dash}</div>
        </button>
      </div>

      {detailOpen && (
        <DetailDrawer title="Today's Attendance" onClose={() => setDetailOpen(false)}>
          <div style={{ display: 'flex', flexDirection: 'column', gap: 14 }}>
            <div style={{ display: 'flex', alignItems: 'center', gap: 8 }}>
              <span style={{ width: 8, height: 8, borderRadius: '50%', background: statusColor, flexShrink: 0 }} />
              <span style={{ fontSize: 14, fontWeight: 700, color: 'var(--txt)' }}>{statusLabel}</span>
            </div>
            <div style={{ display: 'grid', gridTemplateColumns: 'repeat(2, 1fr)', gap: 14 }}>
              <div>
                <div style={{ fontSize: 10, color: 'var(--txt-dim)', textTransform: 'uppercase', letterSpacing: '.05em', marginBottom: 3 }}>Check-in</div>
                <div style={{ fontSize: 15, fontWeight: 700, color: 'var(--txt)' }}>{formatTime(checkInAt) ?? dash}</div>
              </div>
              <div>
                <div style={{ fontSize: 10, color: 'var(--txt-dim)', textTransform: 'uppercase', letterSpacing: '.05em', marginBottom: 3 }}>Check-out</div>
                <div style={{ fontSize: 15, fontWeight: 700, color: 'var(--txt)' }}>{formatTime(today?.record?.checkOutAt ?? null) ?? dash}</div>
              </div>
              <div>
                <div style={{ fontSize: 10, color: 'var(--txt-dim)', textTransform: 'uppercase', letterSpacing: '.05em', marginBottom: 3 }}>Worked so far</div>
                <div style={{ fontSize: 15, fontWeight: 700, color: 'var(--txt)' }}>{formatDuration(workedMinutesToday) ?? dash}</div>
              </div>
              <div>
                <div style={{ fontSize: 10, color: 'var(--txt-dim)', textTransform: 'uppercase', letterSpacing: '.05em', marginBottom: 3 }}>Target</div>
                <div style={{ fontSize: 15, fontWeight: 700, color: 'var(--txt)' }}>{fullDayTargetMinutes != null ? formatDuration(fullDayTargetMinutes) : dash}</div>
              </div>
              <div>
                <div style={{ fontSize: 10, color: 'var(--txt-dim)', textTransform: 'uppercase', letterSpacing: '.05em', marginBottom: 3 }}>Break used</div>
                <div style={{ fontSize: 15, fontWeight: 700, color: 'var(--txt)' }}>{breakUsed != null ? `${breakUsed}m` : dash}</div>
              </div>
              <div>
                <div style={{ fontSize: 10, color: 'var(--txt-dim)', textTransform: 'uppercase', letterSpacing: '.05em', marginBottom: 3 }}>Remaining</div>
                <div style={{ fontSize: 15, fontWeight: 700, color: 'var(--txt)' }}>{remainingMinutes != null ? formatDuration(remainingMinutes) : dash}</div>
              </div>
              <div>
                <div style={{ fontSize: 10, color: 'var(--txt-dim)', textTransform: 'uppercase', letterSpacing: '.05em', marginBottom: 3 }}>Expected out</div>
                <div style={{ fontSize: 15, fontWeight: 700, color: 'var(--txt)' }}>{expectedOut ?? dash}</div>
              </div>
            </div>
            {today?.record?.lateByMinutes != null && (
              <LateBadge minutes={today.record.lateByMinutes} graceMinutes={config?.lateGraceMinutes} workedMinutes={workedMinutesToday} config={config} />
            )}
            {config?.shiftStart && (
              <div style={{ fontSize: 12, color: 'var(--txt-mut)', paddingTop: 10, borderTop: '1px solid var(--line)' }}>
                {config.shiftName && <div style={{ fontWeight: 600, color: 'var(--txt)', marginBottom: 3 }}>{config.shiftName}</div>}
                {config.shiftEnd
                  ? <>Shift {formatTime(`${todayIsoDate()}T${config.shiftStart}`)} to {formatTime(`${todayIsoDate()}T${config.shiftEnd}`)} · grace {config.lateGraceMinutes}m{config.shiftBreakMinutes ? ` · ${config.shiftBreakMinutes}m break` : ''}</>
                  : <>Shift starts {formatTime(`${todayIsoDate()}T${config.shiftStart}`)} · grace {config.lateGraceMinutes}m</>}
              </div>
            )}
          </div>
        </DetailDrawer>
      )}
    </div>
  );
}

// ─── Quick Actions ──────────────────────────────────────────────────────────────
/**
 * Check-in / Check-out / Web Check-In - no manager approval needed. All three, plus the
 * calendar's own Today's-workday Check In/Check Out buttons and Today's Timings, are driven by
 * the exact same `today: TodayAttendance` (MyAttendance's state, refreshed via
 * `refreshTodayAndMonth`) so every entry point reflects one consistent attendance state - see
 * MyAttendance's `punch`/`refreshTodayAndMonth`. Checking in here calls the identical
 * attendanceApi.checkIn used by the calendar panel (so the late-arrival penalty applies the
 * same way regardless of which button was clicked); Web Check-In still goes through
 * webClockInApi.submit since it alone carries a reason, and the normal session's checkout is
 * always the one shared `onCheckOut` - nothing calls attendanceApi.checkOut from anywhere else
 * on this page. WebCheckInAction below DOES call webClockInApi.checkOut, for its own
 * independent Web session (deliberately separate from the normal session's own checkout - see
 * WebClockInService's class Javadoc); that was previously missing entirely (the button just sat
 * disabled forever once a Web session opened), fixed to mirror AttendanceHeroBanner's own
 * WebClockInRow.
 */
interface CheckInStateProps {
  actionStyle: React.CSSProperties;
  today: TodayAttendance | null;
  loading: boolean;
  submitting: boolean;
  onCheckIn: () => Promise<void>;
  onCheckOut: () => Promise<void>;
}

function CheckInAction({ actionStyle, today, loading, submitting, onCheckIn, onCheckOut }: CheckInStateProps) {
  const { formatTime } = useTimeFormat();
  const [confirmingCheckout, setConfirmingCheckout] = useState(false);

  function handlePrimaryClick() {
    // Checking out gets a confirmation popup since it closes out the day; checking in
    // still happens directly, no confirmation needed.
    if (today?.canCheckOut) {
      setConfirmingCheckout(true);
      return;
    }
    if (today?.canCheckIn) {
      onCheckIn();
    }
  }

  async function handleConfirmCheckout() {
    try {
      await onCheckOut();
    } finally {
      setConfirmingCheckout(false);
    }
  }

  const dayComplete = !!today && !today.canCheckIn && !today.canCheckOut;
  const disablePrimary = loading || submitting || dayComplete;
  const label = dayComplete
    ? `Checked out${today?.record?.checkOutAt ? ` at ${formatTime(today.record.checkOutAt)}` : ''}`
    : today?.canCheckOut ? 'Check-out' : 'Check-in';

  return (
    <>
      <button
        className="nf-insight-tile"
        onClick={handlePrimaryClick}
        disabled={disablePrimary}
        style={{ ...actionStyle, opacity: disablePrimary ? 0.6 : 1, cursor: disablePrimary ? 'default' : 'pointer' }}
      >
        <Laptop size={14} style={{ color: 'var(--brand)' }} /> {loading ? 'Check-in' : label}
      </button>
      {confirmingCheckout && createPortal(
        <div style={overlayStyle}>
          <div className="nf-modal" style={{ ...modalStyle, maxWidth: 380 }}>
            <ModalHeader title="Check out?" onClose={() => setConfirmingCheckout(false)} />
            <div style={{ padding: 20, display: 'flex', flexDirection: 'column', gap: 16 }}>
              <p style={{ margin: 0, fontSize: 12.5, color: 'var(--txt-mut)', lineHeight: 1.5 }}>
                Are you sure you want to check out?
              </p>
              <div className="nf-modal-actions" style={{ display: 'flex', gap: 10, justifyContent: 'flex-end' }}>
                <button
                  onClick={() => setConfirmingCheckout(false)}
                  disabled={submitting}
                  style={{ background: 'var(--raised2)', color: 'var(--txt-mut)', border: '1px solid var(--line2)', borderRadius: 7, padding: '9px 16px', fontSize: 12.5, cursor: submitting ? 'not-allowed' : 'pointer' }}
                >
                  Cancel
                </button>
                <button
                  onClick={handleConfirmCheckout}
                  disabled={submitting}
                  style={{ background: 'var(--brand)', color: '#fff', border: 'none', borderRadius: 7, padding: '9px 18px', fontSize: 12.5, fontWeight: 600, cursor: submitting ? 'not-allowed' : 'pointer', opacity: submitting ? 0.7 : 1 }}
                >
                  {submitting ? 'Checking out…' : 'OK'}
                </button>
              </div>
            </div>
          </div>
        </div>,
      document.body)}
    </>
  );
}

/**
 * Distinct from the one-click Check-in above: for an ad-hoc remote/WFH day where the employee
 * wants to record why they're checking in off-site (mirrors Keka's Web Clock-In request, which
 * requires a reason). Web Clock-In is independent of the normal Check-In/Check-Out session (see
 * WebClockInService's own class Javadoc) - it stays enabled regardless of today.canCheckIn/
 * canCheckOut, and is only disabled while a Web session is already open (mirrors the backend's
 * own "already checked in" guard in WebClockInService.submit). Once submitted, refreshes the same
 * shared `today` - so either button immediately reflects in the other, and checkout (handled
 * solely by CheckInAction's toggle above) works no matter which one opened the day.
 */
function WebCheckInAction({ token, actionStyle, today, loading, onSubmitted }: {
  token: string;
  actionStyle: React.CSSProperties;
  today: TodayAttendance | null;
  loading: boolean;
  onSubmitted: () => Promise<unknown>;
}) {
  const isPreview = usePreviewMode(); // design-review mock: never call the API
  const { showToast } = useToast();
  const { formatTime } = useTimeFormat();
  const [open, setOpen] = useState(false);
  const [reason, setReason] = useState('');
  const [busy, setBusy] = useState(false);
  const [checkingOut, setCheckingOut] = useState(false);
  // Whether this employee has ANY Web Clock-In cycle on file today - a note is mandatory only
  // for the very first cycle of the resolved work day (enforced server-side); every later cycle
  // needs no note at all, so this click can skip the modal entirely. Mirrors
  // AttendanceHeroBanner's WebClockInRow.
  const [isFirstCycleToday, setIsFirstCycleToday] = useState(true);
  // The currently-open Web session (not yet checked out), if any - not just a boolean: this
  // button must offer Web Clock-Out once one is open (mirrors AttendanceHeroBanner's
  // WebClockInRow, which already does this on the Dashboard - this Actions-panel button used to
  // just sit disabled forever with no way to check out from here once open). No approval/review
  // status at all anymore (see WebClockInService's own class Javadoc).
  const [openWeb, setOpenWeb] = useState<WebClockInRecord | null>(null);
  // Synchronous re-entrancy guards - the `disabled`/`busy`/`checkingOut` state alone only blocks
  // a real click once React has committed the re-render, which isn't guaranteed before a second
  // click (rapid double-click, a slow/blocked main thread) reaches these handlers. A ref
  // mutation takes effect immediately, with no render/paint dependency.
  const busyRef = useRef(false);
  const checkingOutRef = useRef(false);

  // Returns the fetch's own promise (not fire-and-forget) - submitReason/handleWebCheckOut below
  // await this before releasing their re-entrancy guard, so the button never re-enables while
  // still showing stale openWeb/isFirstCycleToday state. A bare (unreturned) `.then(...)` call
  // here would make `await refreshMine()` resolve immediately without actually waiting for it.
  const refreshMine = useCallback(() => {
    // Filtered by the business/Location-zone work date (today.workDate) - never the browser's
    // own UTC calendar date, which can disagree with it near midnight or whenever the employee's
    // device zone differs from their assigned Location's zone.
    const businessTodayIso = today?.workDate;
    if (!businessTodayIso || isPreview) { setIsFirstCycleToday(true); setOpenWeb(null); return Promise.resolve(); }
    return webClockInApi.mine(token).then((list: WebClockInRecord[]) => {
      const todays = list.filter(r => r.workDate === businessTodayIso);
      setIsFirstCycleToday(todays.length === 0);
      setOpenWeb(todays.find(r => !r.checkedOutAt) ?? null);
    }).catch(() => { setIsFirstCycleToday(true); setOpenWeb(null); });
  }, [token, today, isPreview]);

  useEffect(() => { refreshMine(); }, [refreshMine]);

  const disabled = loading || !!openWeb;

  async function submitReason(trimmed: string | undefined) {
    if (busyRef.current) return;
    busyRef.current = true;
    setBusy(true);
    try {
      const created = await webClockInApi.submit(trimmed, token);
      await onSubmitted();
      // Awaited (not fire-and-forget) - refreshMine is what sets openWeb, which is what flips
      // this button to Web Clock-Out. Releasing busyRef/busy in the finally below before this
      // resolves would re-enable the button while it still shows the pre-submit "Web Check-In"
      // label, letting a rapid second click fire a genuine duplicate request. Mirrors
      // CheckInAction's punch() in this same file, which awaits its own refresh the same way.
      await refreshMine();
      const at = formatTime(created.requestedCheckIn);
      showToast('success', `Checked in ${at ? `at ${at}` : 'successfully'}`);
      setOpen(false);
      setReason('');
    } catch (err) {
      showToast('error', err instanceof Error ? err.message : 'Action failed');
    } finally {
      busyRef.current = false;
      setBusy(false);
    }
  }

  function handleSubmit() {
    const trimmed = reason.trim();
    if (!trimmed) {
      showToast('error', 'Please enter a comment for the web clock-in request');
      return;
    }
    submitReason(trimmed);
  }

  async function handleWebCheckOut() {
    if (checkingOutRef.current) return;
    checkingOutRef.current = true;
    setCheckingOut(true);
    try {
      const resp = await webClockInApi.checkOut(token);
      await onSubmitted();
      // Same reasoning as submitReason above - awaited so checkingOutRef/checkingOut only
      // release once openWeb has actually cleared, not before.
      await refreshMine();
      const at = formatTime(resp.checkedOutAt);
      showToast('success', `Checked out ${at ? `at ${at}` : 'successfully'}`);
    } catch (err) {
      showToast('error', err instanceof Error ? err.message : 'Web clock-out failed');
    } finally {
      checkingOutRef.current = false;
      setCheckingOut(false);
    }
  }

  if (openWeb) {
    return (
      <button
        onClick={handleWebCheckOut}
        disabled={checkingOut}
        style={{ ...actionStyle, opacity: checkingOut ? 0.6 : 1, cursor: checkingOut ? 'default' : 'pointer' }}
      >
        <LogOut size={14} style={{ color: 'var(--brand)' }} />
        {checkingOut ? 'Web clocking out…' : `Web Clock-Out (since ${formatTime(openWeb.requestedCheckIn) ?? '-'})`}
      </button>
    );
  }

  return (
    <>
      <button
        className="nf-insight-tile"
        onClick={() => (isFirstCycleToday ? setOpen(true) : submitReason(undefined))}
        disabled={disabled || busy}
        style={{ ...actionStyle, opacity: (disabled || busy) ? 0.6 : 1, cursor: (disabled || busy) ? 'default' : 'pointer' }}
      >
        <Wifi size={14} style={{ color: 'var(--brand)' }} /> {busy ? 'Checking in…' : 'Web Check-In'}
      </button>
      {open && createPortal(
        <div style={overlayStyle}>
          <div className="nf-modal" style={{ ...modalStyle, maxWidth: 480 }}>
            <ModalHeader title='Web Clock-In Request' onClose={() => !busy && setOpen(false)} />
            <div style={{ padding: 20, display: 'flex', flexDirection: 'column', gap: 10 }}>
              <p style={{ margin: 0, fontSize: 12.5, color: 'var(--txt-mut)', lineHeight: 1.5 }}>
                Adding a comment is required for a web clock-in request.
              </p>
              <div>
                <textarea
                  value={reason}
                  onChange={(e) => setReason(e.target.value.slice(0, 1024))}
                  rows={4}
                  autoFocus
                  maxLength={1024}
                  style={{ width: '100%', resize: 'vertical', border: '1px solid var(--line2)', borderRadius: 7, padding: '9px 10px', fontSize: 12.5, background: 'var(--raised)', color: 'var(--txt)', fontFamily: 'inherit' }}
                />
                <div style={{ textAlign: 'right', fontSize: 10.5, color: 'var(--txt-mut)', marginTop: 4 }}>
                  {reason.length} / 1024
                </div>
              </div>
              <div className="nf-modal-actions" style={{ display: 'flex', gap: 10, justifyContent: 'flex-end' }}>
                <button
                  onClick={() => setOpen(false)}
                  disabled={busy}
                  style={{ background: 'var(--raised2)', color: 'var(--txt-mut)', border: '1px solid var(--line2)', borderRadius: 7, padding: '9px 16px', fontSize: 12.5, cursor: busy ? 'not-allowed' : 'pointer' }}
                >
                  Cancel
                </button>
                <button
                  onClick={handleSubmit}
                  disabled={busy || !reason.trim()}
                  style={{ background: 'var(--brand)', color: '#fff', border: 'none', borderRadius: 7, padding: '9px 18px', fontSize: 12.5, fontWeight: 600, cursor: (busy || !reason.trim()) ? 'not-allowed' : 'pointer', opacity: (busy || !reason.trim()) ? 0.7 : 1 }}
                >
                  {busy ? 'Confirming…' : 'Confirm'}
                </button>
              </div>
            </div>
          </div>
        </div>,
      document.body)}
    </>
  );
}

function QuickActionsPanel({ token, today, todayLoading, submitting, onCheckIn, onCheckOut, onWebCheckInSubmitted }: {
  token: string;
  today: TodayAttendance | null;
  todayLoading: boolean;
  submitting: boolean;
  onCheckIn: () => Promise<void>;
  onCheckOut: () => Promise<void>;
  onWebCheckInSubmitted: () => Promise<unknown>;
}) {
  const [modal, setModal] = useState<'WFH' | 'PARTIAL_DAY' | 'POLICY' | null>(null);

  const actionStyle: React.CSSProperties = {
    display: 'flex', alignItems: 'center', gap: 8, background: 'var(--raised)', border: '1px solid var(--line2)',
    borderRadius: 7, padding: '9px 11px', fontSize: 12.5, color: 'var(--txt)', cursor: 'pointer', fontWeight: 600, width: '100%',
    textAlign: 'left' as const, transition: 'border-color .15s, background .15s, transform .1s',
    // The panel stretches to the Today card's height; the buttons share that height evenly instead of
    // leaving a blank area under the last one.
    flex: '1 1 auto',
  };

  return (
    <div className="nf-section-enter nf-quick-actions" style={{ ...panelStyle, padding: '16px 18px', display: 'flex', flexDirection: 'column', gap: 7 }}>
      <span style={{ display: 'flex', alignItems: 'center', gap: 7, fontSize: 10.5, fontWeight: 700, color: 'var(--txt-dim)', textTransform: 'uppercase', letterSpacing: '.07em', marginBottom: 2 }}>
        <ShieldCheck size={12} style={{ color: 'var(--ok)' }} /> Quick Actions
      </span>
      <CheckInAction actionStyle={actionStyle} today={today} loading={todayLoading} submitting={submitting} onCheckIn={onCheckIn} onCheckOut={onCheckOut} />
      <WebCheckInAction token={token} actionStyle={actionStyle} today={today} loading={todayLoading} onSubmitted={onWebCheckInSubmitted} />
      <button className="nf-insight-tile" style={actionStyle} onClick={() => setModal('WFH')}>
        <Home size={14} style={{ color: 'var(--brand)' }} /> Work From Home
      </button>
      <button className="nf-insight-tile" style={actionStyle} onClick={() => setModal('PARTIAL_DAY')}>
        <Sun size={14} style={{ color: 'var(--brand)' }} /> Partial Day Request
      </button>
      <button className="nf-insight-tile" style={actionStyle} onClick={() => setModal('POLICY')}>
        <FileText size={14} style={{ color: 'var(--brand)' }} /> Attendance Policy
      </button>
      {/* Portaled to document.body, like DetailDrawer: this panel carries `.nf-section-enter`
          (its finished transform animation makes it the containing block for position: fixed
          descendants) and overflow: hidden, so nested here the modals rendered inside the panel
          and were clipped - hiding their Submit/Cancel buttons. Web Check-In/Check-Out's own
          modals (WebCheckInAction/CheckInAction) are portaled the same way. */}
      {(modal === 'WFH' || modal === 'PARTIAL_DAY') && createPortal(
        <AttendanceRequestModal
          presetType={modal}
          token={token}
          onClose={() => setModal(null)}
          onSaved={() => { /* toast already shown by the modal itself */ }}
        />,
        document.body,
      )}
      {modal === 'POLICY' && createPortal(
        <AttendancePolicyModal token={token} onClose={() => setModal(null)} />,
        document.body,
      )}
    </div>
  );
}

// ─── Attendance Log: per-day visual timeline ───────────────────────────────────
// One 24-hour axis per day, with a clickable presence bar per punch session - supports
// multiple check-in/out blocks per day (e.g. a lunch break) when the real per-day punches
// have been fetched (see MyAttendance's punchesByDate cache); falls back to the day's single
// checkIn/checkOut pair otherwise. Never rendered for leave/holiday/weekly-off days - those
// show a plain text label instead, since a timeline would be misleading there.

/** Sum of gaps between consecutive closed punch sessions - mirrors AttendanceService's break calc. */
function computeBreakMinutesFromPunches(punches: Punch[]): number {
  let total = 0;
  for (let i = 0; i < punches.length - 1; i++) {
    const gapStart = punches[i].checkOutAt;
    const gapEnd = punches[i + 1].checkInAt;
    if (gapStart && gapEnd) {
      // Punches are sorted by checkInAt only (see the backend's PunchResponse ordering), but a
      // Web Clock-In/Out session can genuinely overlap a normal Check-In/Out session in real
      // time (they're independent - see WebClockInService's own class Javadoc), so an adjacent
      // pair here can have gapEnd before gapStart. That's a real overlap, not a negative-length
      // break - floor each interval at 0 rather than letting a negative gap corrupt the day's
      // total (and ultimately render as e.g. "-48m").
      total += Math.max(0, Math.round((wallClockMs(gapEnd) - wallClockMs(gapStart)) / 60000));
    }
  }
  return total;
}

interface RowMetrics {
  /** True only for today's row while still checked in - the only case worked minutes are still live. */
  openSession: boolean;
  effectiveMinutes: number | null;
  breakMinutes: number | null;
  grossMinutes: number | null;
}

/**
 * Effective/Break/Gross for one Attendance Log row. Gross = Effective + Break (elapsed incl.
 * breaks). businessTodayIso is TodayAttendanceResponse.workDate - the business/Location-zone
 * work date - never the browser's own UTC calendar date, which can disagree with it near
 * midnight or whenever the employee's device zone differs from their assigned Location's zone.
 */
function computeRowMetrics(info: DayInfo, punches: Punch[] | undefined, workedMinutesToday: number | null, businessTodayIso: string | undefined, standardBreak = 0): RowMetrics {
  if (!info.record?.checkInAt) {
    return { openSession: false, effectiveMinutes: null, breakMinutes: null, grossMinutes: null };
  }
  const openSession = info.iso === businessTodayIso && !info.record.checkOutAt;
  const effectiveMinutes = openSession ? workedMinutesToday : (info.record.workedMinutes ?? null);
  let breakMinutes = punches ? computeBreakMinutesFromPunches(punches) : 0;
  // The part of the standard break the server took off beyond the gaps between sessions.
  if (punches && !openSession && effectiveMinutes != null) {
    const deducted = (computeWorkedMinutesFromPunches(punches, null) ?? effectiveMinutes) - effectiveMinutes;
    if (deducted > 0 && deducted <= standardBreak) breakMinutes += deducted;
  }
  const grossMinutes = effectiveMinutes != null ? effectiveMinutes + breakMinutes : null;
  return { openSession, effectiveMinutes, breakMinutes, grossMinutes };
}

/** One presence bar - purely presentational, no interactivity (the timeline is visual-only). */
/**
 * One presence bar, proportionally positioned/sized against the 24-hour track. Hovering shows a
 * small "Logged in HH:MM - HH:MM" tooltip centered directly above the bar - no click, no extra
 * day-details content here (that lives behind the row's View button instead).
 */
function TimelineBar({ checkInAt, checkOutAt, leftPct, widthPct }: {
  checkInAt: string; checkOutAt: string | null; leftPct: number; widthPct: number;
}) {
  const { formatTime } = useTimeFormat();
  const [coords, setCoords] = useState<{ top: number; left: number } | null>(null);
  const barRef = useRef<HTMLDivElement>(null);

  function show() {
    const rect = barRef.current?.getBoundingClientRect();
    if (!rect) return;
    setCoords({ top: rect.top - 6, left: rect.left + rect.width / 2 });
  }
  function hide() {
    setCoords(null);
  }

  const label = `Logged in ${formatTime(checkInAt) ?? '-'} - ${checkOutAt ? formatTime(checkOutAt) : 'now'}`;

  return (
    <>
      <div
        ref={barRef}
        onMouseEnter={show}
        onMouseLeave={hide}
        style={{
          position: 'absolute', left: `${leftPct}%`, width: `${widthPct}%`, minWidth: 3,
          top: 0, height: '100%',
          background: checkOutAt ? 'var(--brand)' : '#E0A93B',
          borderRadius: 3,
        }}
      />
      {coords && createPortal(
        <div
          role="tooltip"
          style={{
            position: 'fixed', top: coords.top, left: coords.left, transform: 'translate(-50%, -100%)',
            background: 'var(--raised2)', color: 'var(--txt)', border: '1px solid var(--line2)', borderRadius: 6,
            padding: '5px 9px', fontSize: 11, fontWeight: 600, whiteSpace: 'nowrap',
            boxShadow: '0 6px 18px rgba(0,0,0,.35)', zIndex: 1000, pointerEvents: 'none',
          }}
        >
          {label}
          <div style={{
            position: 'absolute', bottom: -4, left: '50%', transform: 'translateX(-50%)',
            width: 0, height: 0, borderLeft: '4px solid transparent', borderRight: '4px solid transparent',
            borderTop: '4px solid var(--raised2)',
          }} />
        </div>,
        document.body,
      )}
    </>
  );
}

/**
 * One break marker - the gap between two closed punch sessions, rendered as its own hoverable
 * segment (rather than empty space) so a break reads as calculated/intentional, not just an
 * absence of data. Mirrors TimelineBar's tooltip mechanics but with a distinct pale, flat fill
 * and "Break HH:MM - HH:MM" wording, matching Keka's own attendance-visual break callout.
 */
function BreakTimelineMarker({ breakStart, breakEnd, leftPct, widthPct }: {
  breakStart: string; breakEnd: string; leftPct: number; widthPct: number;
}) {
  const { formatTime } = useTimeFormat();
  const [coords, setCoords] = useState<{ top: number; left: number } | null>(null);
  const barRef = useRef<HTMLDivElement>(null);

  function show() {
    const rect = barRef.current?.getBoundingClientRect();
    if (!rect) return;
    setCoords({ top: rect.top - 6, left: rect.left + rect.width / 2 });
  }
  function hide() {
    setCoords(null);
  }

  const label = `Break ${formatTime(breakStart) ?? '-'} - ${formatTime(breakEnd) ?? '-'}`;

  // Fluid width (fills whatever the cell/card gives it) instead of a fixed 140-220px - the
  // table/card layouts below size this column themselves, and a fixed min-width was exactly
  // what forced horizontal scrolling on narrower viewports.
  return (
    <>
      <div
        ref={barRef}
        onMouseEnter={show}
        onMouseLeave={hide}
        style={{
          position: 'absolute', left: `${leftPct}%`, width: `${widthPct}%`, minWidth: 3,
          top: 0, height: '100%',
          background: 'var(--txt-dim)',
          opacity: 0.4, borderRadius: 3,
        }}
      />
      {coords && createPortal(
        <div
          role="tooltip"
          style={{
            position: 'fixed', top: coords.top, left: coords.left, transform: 'translate(-50%, -100%)',
            background: 'var(--raised2)', color: 'var(--txt)', border: '1px solid var(--line2)', borderRadius: 6,
            padding: '5px 9px', fontSize: 11, fontWeight: 600, whiteSpace: 'nowrap',
            boxShadow: '0 6px 18px rgba(0,0,0,.35)', zIndex: 1000, pointerEvents: 'none',
          }}
        >
          {label}
          <div style={{
            position: 'absolute', bottom: -4, left: '50%', transform: 'translateX(-50%)',
            width: 0, height: 0, borderLeft: '4px solid transparent', borderRight: '4px solid transparent',
            borderTop: '4px solid var(--raised2)',
          }} />
        </div>,
        document.body,
      )}
    </>
  );
}

/**
 * One scheduled-shift-boundary marker (start or end) - a small, subtle triangle sitting on top of
 * the same workday-window track the actual-attendance bar is drawn on (see AttendanceTimeline), so
 * an employee can compare "when I was scheduled" against "when I actually showed up" at a glance.
 * Purely an overlay: it never redraws, resizes, or replaces the actual-attendance TimelineBar
 * itself. `leftPct` comes from shiftMarkerPositions, the exact same workday-window basis
 * TimelineBar itself is positioned on (workdayStartAt -> workdayEndAt, never 00:00-24:00 - see
 * shiftMarkers.ts), so the two always line up correctly. Hover shows a small "Shift start/end
 * HH:MM" tooltip, mirroring TimelineBar's own tooltip mechanics.
 */
function ShiftBoundaryMarker({ label, leftPct }: { label: string; leftPct: number }) {
  const [coords, setCoords] = useState<{ top: number; left: number } | null>(null);
  const markerRef = useRef<HTMLDivElement>(null);

  function show() {
    const rect = markerRef.current?.getBoundingClientRect();
    if (!rect) return;
    setCoords({ top: rect.top - 6, left: rect.left + rect.width / 2 });
  }
  function hide() {
    setCoords(null);
  }

  return (
    <>
      <div
        ref={markerRef}
        onMouseEnter={show}
        onMouseLeave={hide}
        style={{
          position: 'absolute', left: `${leftPct}%`, top: -3, transform: 'translateX(-50%)',
          width: 0, height: 0,
          borderLeft: '3.5px solid transparent', borderRight: '3.5px solid transparent',
          borderTop: '5px solid var(--txt-dim)', opacity: 0.85,
        }}
      />
      {coords && createPortal(
        <div
          role="tooltip"
          style={{
            position: 'fixed', top: coords.top, left: coords.left, transform: 'translate(-50%, -100%)',
            background: 'var(--raised2)', color: 'var(--txt)', border: '1px solid var(--line2)', borderRadius: 6,
            padding: '5px 9px', fontSize: 11, fontWeight: 600, whiteSpace: 'nowrap',
            boxShadow: '0 6px 18px rgba(0,0,0,.35)', zIndex: 1000, pointerEvents: 'none',
          }}
        >
          {label}
          <div style={{
            position: 'absolute', bottom: -4, left: '50%', transform: 'translateX(-50%)',
            width: 0, height: 0, borderLeft: '4px solid transparent', borderRight: '4px solid transparent',
            borderTop: '4px solid var(--raised2)',
          }} />
        </div>,
        document.body,
      )}
    </>
  );
}

/** Compact, column-filling 24-hour presence timeline. Bars are proportional to actual login/logout duration; hovering a bar shows a small tooltip (see TimelineBar). No day-details content lives here - that's behind the row's View button. */
// Compact overall track height - keep every element below (placeholder text, the hour-tick
// axis, the track bar, and the session/break markers) sized off this one constant so they
// all stay vertically centered and in proportion if it ever changes again.
const ATTENDANCE_VISUAL_HEIGHT = 14;
const attendanceVisualPlaceholderStyle: React.CSSProperties = {
  display: 'flex', alignItems: 'center', height: ATTENDANCE_VISUAL_HEIGHT, width: '100%', fontSize: 12, color: 'var(--txt-dim)',
};

/** Days that show only a one-line note (company holiday, on leave, full-day weekly-off) instead of a punch timeline. */
export function isLogNoteRow(info: DayInfo): boolean {
  return !!((info.holidayName && !info.record) || info.leaveTypeName || (info.isWeekend && !info.record && !info.attendanceRequest));
}

// That one-line note: dark, semi-bold. With `centered` (the wide table) it is placed in the middle of the whole
// Logs & Requests container, not just its own column: the table wrapper (.nf-log-table-view) is the positioning box.
const logNoteTextStyle: React.CSSProperties = { fontSize: 12, fontWeight: 600, color: 'var(--txt)', whiteSpace: 'nowrap' };
const logNoteCenteredStyle: React.CSSProperties = {
  ...logNoteTextStyle, position: 'absolute', left: '50%', transform: 'translateX(-50%)', maxWidth: '60%',
  overflow: 'hidden', textOverflow: 'ellipsis',
};

export function AttendanceTimeline({ info, punches, punchesLoading, centered = false }: {
  info: DayInfo; punches: Punch[] | undefined; punchesLoading: boolean;
  /** Wide-table rows only: centre the one-line note across the whole container (see logNoteCenteredStyle). */
  centered?: boolean;
}) {
  const { formatTime } = useTimeFormat();
  if (isLogNoteRow(info)) {
    const text = info.holidayName && !info.record ? `Company holiday · ${info.holidayName}`
      : info.leaveTypeName ? `On leave · ${info.leaveTypeName}`
      : 'Full day Weekly-off';
    return centered
      ? <div style={{ height: ATTENDANCE_VISUAL_HEIGHT }}><span title={text} style={logNoteCenteredStyle}>{text}</span></div>
      : <div style={{ ...attendanceVisualPlaceholderStyle, ...logNoteTextStyle, justifyContent: 'center', textAlign: 'center' }}>{text}</div>;
  }
  const record = info.record;
  if (!record?.checkInAt) {
    return <div style={attendanceVisualPlaceholderStyle}>{dash}</div>;
  }
  if (punchesLoading) {
    return <div style={attendanceVisualPlaceholderStyle}>Loading…</div>;
  }

  // Real per-session punches (supports multiple blocks/day) when the fetch has resolved;
  // otherwise fall back to the day's single check-in/out pair rather than showing nothing.
  const segments: { key: string; checkInAt: string; checkOutAt: string | null }[] =
    punches && punches.length > 0
      ? punches.map((p) => ({ key: p.id, checkInAt: p.checkInAt, checkOutAt: p.checkOutAt }))
      : [{ key: info.iso, checkInAt: record.checkInAt, checkOutAt: record.checkOutAt }];

  // The track's own coordinate system: workdayStartAt -> workdayEndAt (per ShiftDayPolicy, via
  // AttendanceResponse.workdayStartAt/workdayEndAt) - NEVER a fixed 00:00-24:00 calendar day, so
  // a post-midnight punch still lands to the right of the shift-start marker instead of wrapping
  // back to the track's own left edge. See shiftMarkers.ts's own header comment.
  const workdayWindow = resolveWorkdayWindow(record.workDate, record.workdayStartAt, record.workdayEndAt);
  const trackHours = Math.ceil(workdayWindow.totalMinutes / 60);

  // Scheduled shift start/end markers - null for a legacy record predating the shift snapshot
  // (see AttendanceResponse.shiftStartAt's own doc comment), in which case none are drawn.
  const markers = shiftMarkerPositions(record.shiftStartAt, record.shiftEndAt, workdayWindow);

  return (
    <div style={{ position: 'relative', height: ATTENDANCE_VISUAL_HEIGHT, width: '100%' }}>
      {/* No workday-boundary tooltip here by design - the workday window is already represented
          visually by the track's own extent/background and the shift-boundary markers below;
          a separate "Workday HH:MM - HH:MM" hover on top of that was confusing and carried no
          attendance information of its own, so it's intentionally not reinstated (see the
          Attendance UI correction spec's "Remove confusing workday hover" requirement). Hover
          behavior for actual attendance (TimelineBar) and breaks (BreakTimelineMarker) is
          untouched. */}
      <div style={{ position: 'absolute', left: 0, right: 0, top: 5, height: 4, background: 'var(--raised2)', borderRadius: 2 }} />
      {Array.from({ length: trackHours + 1 }).map((_, i) => (
        <div key={i} style={{ position: 'absolute', left: `${Math.min(100, (i * 60 / workdayWindow.totalMinutes) * 100)}%`, top: 2, width: 1, height: 10, background: 'var(--line2)', opacity: i % 6 === 0 ? 0.8 : 0.35 }} />
      ))}
      {segments.map((seg, i) => {
        const position = segmentBarPosition(seg.checkInAt, seg.checkOutAt, workdayWindow);
        if (!position) return null;
        return (
          <TimelineBar key={seg.key ?? i} leftPct={position.leftPct} widthPct={position.widthPct} checkInAt={seg.checkInAt} checkOutAt={seg.checkOutAt} />
        );
      })}
      {/* Breaks - the gap between one session's checkOutAt and the next session's checkInAt,
          same pairing computeBreakMinutesFromPunches sums for the "Break Taken" column. Rendered
          as its own hoverable marker (not just empty space) so the break reads as calculated,
          matching Keka's "Break HH:MM - HH:MM" callout on its attendance visual. */}
      {segments.slice(0, -1).map((seg, i) => {
        const next = segments[i + 1];
        if (!seg.checkOutAt || !next?.checkInAt) return null;
        const position = breakMarkerPosition(seg.checkOutAt, next.checkInAt, workdayWindow);
        if (!position) return null;
        return (
          <BreakTimelineMarker
            key={`break-${seg.key}`}
            breakStart={seg.checkOutAt}
            breakEnd={next.checkInAt}
            leftPct={position.leftPct}
            widthPct={position.widthPct}
          />
        );
      })}
      {/* Scheduled shift start/end - small triangle markers overlaid on the same track, so the
          actual-attendance bar(s) above can be compared at a glance against when the shift was
          actually scheduled. Never redraws or replaces the bar itself. */}
      {markers && (
        <>
          <ShiftBoundaryMarker label={`Shift start ${formatTime(record.shiftStartAt!) ?? '-'}`} leftPct={markers.startPct} />
          <ShiftBoundaryMarker label={`Shift end ${formatTime(record.shiftEndAt!) ?? '-'}`} leftPct={markers.endPct} />
        </>
      )}
    </div>
  );
}

/** Shift name/timing for the selected day + Regularize/Apply Partial Day actions, shown in the
 * existing View/details side panel (reuses RequestModal/AttendanceRequestModal - see MyAttendance's
 * regularizeDate/partialDayDate state). */
function DayShiftAndActions({ info, config, onRegularize, onApplyPartialDay }: {
  info: DayInfo; config: AttendanceConfig | null; onRegularize: () => void; onApplyPartialDay: () => void;
}) {
  const { formatTime } = useTimeFormat();
  return (
    <div style={{ display: 'flex', flexDirection: 'column', gap: 7 }}>
      {config?.shiftName && (
        <div>
          <div style={{ fontSize: 9.5, color: 'var(--txt-dim)', textTransform: 'uppercase', letterSpacing: '.06em', marginBottom: 3 }}>Shift</div>
          <div style={{ fontSize: 12.5, fontWeight: 600, color: 'var(--txt)' }}>{config.shiftName}</div>
          {config.shiftStart && config.shiftEnd && (
            <div style={{ fontSize: 11.5, color: 'var(--txt-mut)', marginTop: 2 }}>
              {formatTime(`${info.iso}T${config.shiftStart}`)} - {formatTime(`${info.iso}T${config.shiftEnd}`)}
              {config.shiftBreakMinutes ? ` · ${config.shiftBreakMinutes}m break` : ''}
            </div>
          )}
        </div>
      )}
      <div style={{ display: 'flex', gap: 16, flexWrap: 'wrap' }}>
        <button
          onClick={onRegularize}
          style={{ display: 'flex', alignItems: 'center', gap: 5, background: 'none', border: 'none', padding: 0, color: 'var(--brand)', fontSize: 11.5, fontWeight: 600, cursor: 'pointer' }}
        >
          <Pencil size={11} /> Regularize
        </button>
        <button
          onClick={onApplyPartialDay}
          style={{ display: 'flex', alignItems: 'center', gap: 5, background: 'none', border: 'none', padding: 0, color: 'var(--brand)', fontSize: 11.5, fontWeight: 600, cursor: 'pointer' }}
        >
          <Pencil size={11} /> Apply Partial Day
        </button>
        <Link
          to={requestLeaveHref(info.iso)}
          style={{ display: 'flex', alignItems: 'center', gap: 5, padding: 0, color: 'var(--brand)', fontSize: 11.5, fontWeight: 600, textDecoration: 'none' }}
        >
          <CalendarPlus size={11} /> Request Leave
        </Link>
      </div>
    </div>
  );
}

/** The Leave page with its Request Leave form open and this day filled in as the start and end date (still changeable). */
function requestLeaveHref(iso: string): string {
  return `/leave?applyFor=${iso}`;
}

/** " (9 Sep)" appended to a punch's formatted time when its own calendar date differs from the
 * attendance row's own {@code workDate} - see {@link punchCalendarDateIfDiffers}'s own doc
 * comment for why (a legitimate post-midnight punch must stay visually distinct from a same-day
 * one at the same clock time). Empty string when they match, so a same-day punch renders exactly
 * as it always has. Reuses the existing {@link formatShortDay} formatter (already used elsewhere
 * on this page for a compact day label) rather than introducing another one. */
function punchDateSuffix(iso: string, workDate: string): string {
  const differing = punchCalendarDateIfDiffers(iso, workDate);
  return differing ? ` (${formatShortDay(differing)})` : '';
}

/** Shown only when the office-network check ran and failed (null = office network not configured). */
function OffNetworkTag({ inOffice, ip }: { inOffice?: boolean | null; ip?: string | null }) {
  if (inOffice == null) return null;
  return (
    <Tooltip content={`${inOffice ? 'Punched on the office Wi-Fi' : 'Not on the office network'}${ip ? ` (IP ${ip})` : ''}`}>
      <span style={{ fontSize: 9.5, fontWeight: 700, color: inOffice ? 'var(--ok)' : 'var(--warn)', border: '1px solid currentColor', borderRadius: 3, padding: '0 4px', letterSpacing: '.04em' }}>
        {inOffice ? 'OFFICE WI-FI' : 'OFF-NETWORK'}
      </span>
    </Tooltip>
  );
}

/** One source's block of sessions within DayPunchIntervals - mirrors Keka's per-source grouping
 * (its own company-name section for normal punches, a separate "Web Clock In" section).
 * `workDate` is the attendance row's own authoritative workDate (never re-derived here - see
 * {@link punchDateSuffix}) so a session whose check-in/check-out lands on a different calendar
 * date (a post-midnight continuation of this same logical workday) renders with a date qualifier
 * instead of being indistinguishable from a same-day punch. */
function PunchSourceGroup({ label, sessions, workDate, cards = false }: {
  label: string;
  sessions: { key: string; checkInAt: string; checkOutAt: string | null; note?: string | null;
    checkInIp?: string | null; checkInInOffice?: boolean | null; checkOutIp?: string | null; checkOutInOffice?: boolean | null }[];
  workDate: string;
  /** Drawer look: every session is its own outlined row instead of a bare line. */
  cards?: boolean;
}) {
  const { formatTime } = useTimeFormat();
  if (sessions.length === 0) return null;
  return (
    <div style={{ display: 'flex', flexDirection: 'column', gap: cards ? 0 : 5 }}>
      <div style={{ fontSize: cards ? 10.5 : 9.5, paddingBottom: cards ? 4 : 0, fontWeight: 700, color: 'var(--txt-dim)', textTransform: 'uppercase', letterSpacing: cards ? '.09em' : '.06em' }}>{label}</div>
      {sessions.map((s, i) => {
        const inTime = formatTime(s.checkInAt);
        const outTime = s.checkOutAt ? formatTime(s.checkOutAt) : null;
        return (
          <div key={s.key ?? i} style={cards
            ? { display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 12, fontSize: 13, padding: '9px 0', borderBottom: '1px solid var(--line)' }
            : { display: 'flex', alignItems: 'center', justifyContent: 'space-between', fontSize: 11.5 }}>
            <span style={{ display: 'flex', alignItems: 'center', gap: 5, color: 'var(--ok)', fontWeight: 600 }}>
              <ArrowDownLeft size={12} /> {inTime ? `${inTime}${punchDateSuffix(s.checkInAt, workDate)}` : dash}
              {s.note && (
                <Tooltip content={s.note}>
                  <button
                    type="button"
                    aria-label="Web clock-in note"
                    style={{ display: 'inline-flex', background: 'none', border: 'none', padding: 0, margin: 0, cursor: 'pointer', color: 'var(--txt-dim)' }}
                  >
                    <Info size={12} />
                  </button>
                </Tooltip>
              )}
              <OffNetworkTag inOffice={s.checkInInOffice} ip={s.checkInIp} />
            </span>
            {s.checkOutAt ? (
              <span style={{ display: 'flex', alignItems: 'center', gap: 5, color: 'var(--txt)', fontWeight: 600 }}>
                <ArrowUpRight size={12} /> {outTime ? `${outTime}${punchDateSuffix(s.checkOutAt, workDate)}` : outTime}
                <OffNetworkTag inOffice={s.checkOutInOffice} ip={s.checkOutIp} />
              </span>
            ) : (
              <span style={{ fontSize: 10, fontWeight: 700, color: '#E4373D', letterSpacing: '.04em' }}>MISSING</span>
            )}
          </div>
        );
      })}
    </div>
  );
}

/**
 * Complete real punch history for the day (supports multiple IN/OUT sessions across BOTH entry
 * points), MISSING shown for any session still missing its check-out. Grouped by source - normal
 * Check-In/Check-Out and Web Check-In/Check-Out each get their own labeled section, matching the
 * Keka reference's separate "Company Name" / "Web Clock In" blocks - rather than one flat list
 * that hides which entries came from where.
 */
function DayPunchIntervals({ info, punches, cards = false }: { info: DayInfo; punches: Punch[] | undefined; cards?: boolean }) {
  const record = info.record;
  // The authoritative workDate every session's date qualifier is compared against (see
  // PunchSourceGroup/punchDateSuffix) - record.workDate when a record exists (always equal to
  // info.iso, since recordByDate is itself keyed by workDate), else info.iso as a same-value
  // fallback for the (structurally unreachable once sessions is non-empty) no-record case.
  const workDate = record?.workDate ?? info.iso;
  const sessions: { key: string; checkInAt: string; checkOutAt: string | null; source: Punch['source']; note: string | null;
    checkInIp?: string | null; checkInInOffice?: boolean | null; checkOutIp?: string | null; checkOutInOffice?: boolean | null }[] =
    punches && punches.length > 0
      ? punches.map((p) => ({ key: p.id, checkInAt: p.checkInAt, checkOutAt: p.checkOutAt, source: p.source, note: p.note,
          checkInIp: p.checkInIp, checkInInOffice: p.checkInInOffice, checkOutIp: p.checkOutIp, checkOutInOffice: p.checkOutInOffice }))
      : record?.checkInAt
        ? [{ key: info.iso, checkInAt: record.checkInAt, checkOutAt: record.checkOutAt, source: record.source === 'WEB_REMOTE' ? 'WEB_REMOTE' : 'SYSTEM', note: null }]
        : [];

  // Oldest first, matching the Keka reference (earliest punch at top, latest at bottom) - the
  // API doesn't guarantee an order, so this is display-only, not a data change.
  sessions.sort((a, b) => a.checkInAt.localeCompare(b.checkInAt));

  if (sessions.length === 0) {
    return <div style={{ fontSize: 11, color: 'var(--txt-dim)' }}>No punches recorded for this day.</div>;
  }

  // Explicitly oldest-first (ascending checkInAt) so the previous/older cycle always renders
  // above the latest one - Web Check-In/Out's own ordering/logic below is untouched.
  const officeSessions = sessions.filter((s) => s.source !== 'WEB_REMOTE')
    .sort((a, b) => a.checkInAt.localeCompare(b.checkInAt));
  const webSessions = sessions.filter((s) => s.source === 'WEB_REMOTE');

  return (
    <div style={{ display: 'flex', flexDirection: 'column', gap: cards ? 14 : 10, maxWidth: cards ? undefined : 260 }}>
      <PunchSourceGroup label="Check-In / Check-Out" sessions={officeSessions} workDate={workDate} cards={cards} />
      <PunchSourceGroup label="Web Check-In / Check-Out (Work From Home)" sessions={webSessions} workDate={workDate} cards={cards} />
    </div>
  );
}

/**
 * Full day-details body - date header, then whichever of holiday/leave/regularization/punched-
 * record/weekend/nothing applies, including (for a punched record) DayShiftAndActions and
 * DayPunchIntervals. Shared by the calendar's side panel AND the View-button modal below, so
 * both present exactly the same information.
 */
function DayDetailsBody({ info, config, punches, workedMinutesToday, businessTodayIso, webSessions, onRegularize, onApplyPartialDay }: {
  info: DayInfo;
  config: AttendanceConfig | null;
  punches: Punch[] | undefined;
  // Today's live-aware worked-minutes figure and the business/Location-zone "today" ISO it
  // applies to - same two inputs computeRowMetrics already takes for the Attendance Log's
  // "Effective Hours" column, so this modal's own figure is computed identically instead of
  // reading info.record.workedMinutes directly (a second, independent source that only ever
  // reflects the last *settled* total and can disagree with Effective Hours). Both are optional:
  // this component only ever needs them for info.iso === businessTodayIso.
  workedMinutesToday: number | null;
  businessTodayIso: string | undefined;
  // This day's Web Clock-In records (if any) - needed so Check Out can reflect the LATEST of the
  // normal session's own checkOutAt and any Web Clock-Out(s) the same day, since Web Clock-Out
  // never writes the shared record's own checkOutAt (see WebClockInService's own class Javadoc).
  webSessions: WebClockInRecord[];
  onRegularize: () => void;
  onApplyPartialDay: () => void;
}) {
  const { formatTime, formatDuration } = useTimeFormat();
  const metrics = info.record ? computeRowMetrics(info, punches, workedMinutesToday, businessTodayIso, config?.shiftBreakMinutes ?? 0) : null;
  // Check In is always the day's original checkInAt (frozen across every resume regardless of
  // source, see AttendanceService.checkIn's own doc comment) - never replaced by a later
  // Check-In/Web Clock-In cycle. Check Out is the latest close from either source.
  const checkOutDisplay = info.record
    ? latestIso(info.record.checkOutAt, ...webSessions.map((r) => r.checkedOutAt))
    : null;
  return (
    <div style={{ display: 'flex', flexDirection: 'column', gap: 11 }}>
      <div style={{ fontSize: 12, fontWeight: 700, color: 'var(--txt)' }}>{formatDay(info.iso)}</div>
      {info.penaltyLeaveDeduction && (
        <div style={{ fontSize: 12, color: '#E08A83' }}>Penalized · leave deducted: {info.penaltyLeaveDeduction}</div>
      )}
      {info.holidayName && !info.record ? (
        <div style={{ fontSize: 12, color: 'var(--txt-mut)' }}>Company holiday · {info.holidayName}</div>
      ) : info.leaveTypeName ? (
        <div style={{ fontSize: 12, color: 'var(--txt-mut)' }}>On leave · {info.leaveTypeName}</div>
      ) : info.regularization ? (
        <>
          <div style={{ display: 'flex', gap: 18, flexWrap: 'wrap' }}>
            <div>
              <div style={{ fontSize: 9.5, color: 'var(--txt-dim)', textTransform: 'uppercase', letterSpacing: '.06em', marginBottom: 3 }}>Requested In</div>
              <div style={{ fontSize: 13, fontWeight: 600, color: 'var(--txt)' }}>{formatTime(info.regularization.requestedCheckIn) ?? dash}</div>
            </div>
            <div>
              <div style={{ fontSize: 9.5, color: 'var(--txt-dim)', textTransform: 'uppercase', letterSpacing: '.06em', marginBottom: 3 }}>Requested Out</div>
              <div style={{ fontSize: 13, fontWeight: 600, color: 'var(--txt)' }}>{formatTime(info.regularization.requestedCheckOut) ?? dash}</div>
            </div>
          </div>
          <div>
            <div style={{ fontSize: 9.5, color: 'var(--txt-dim)', textTransform: 'uppercase', letterSpacing: '.06em', marginBottom: 3 }}>Total Hours</div>
            <div style={{ fontSize: 13, fontWeight: 600, color: 'var(--txt)' }}>{formatDuration(info.regularization.totalMinutes) ?? dash}</div>
          </div>
          <div>
            <div style={{ fontSize: 9.5, color: 'var(--txt-dim)', textTransform: 'uppercase', letterSpacing: '.06em', marginBottom: 3 }}>Status</div>
            <RegularizationStatusPill status={info.regularization.status} />
          </div>
          <div>
            <div style={{ fontSize: 9.5, color: 'var(--txt-dim)', textTransform: 'uppercase', letterSpacing: '.06em', marginBottom: 3 }}>Approved By</div>
            <div style={{ fontSize: 13, fontWeight: 600, color: 'var(--txt)' }}>{info.regularization.reviewedByName ?? dash}</div>
          </div>
          <div>
            <div style={{ fontSize: 9.5, color: 'var(--txt-dim)', textTransform: 'uppercase', letterSpacing: '.06em', marginBottom: 3 }}>Comments</div>
            <div style={{ fontSize: 12, color: 'var(--txt-mut)' }}>{info.regularization.reviewComment ?? dash}</div>
          </div>
        </>
      ) : info.record ? (
        <>
          <div style={{ display: 'flex', gap: 18, flexWrap: 'wrap' }}>
            <div>
              <div style={{ display: 'flex', alignItems: 'center', gap: 4, fontSize: 9.5, color: 'var(--txt-dim)', textTransform: 'uppercase', letterSpacing: '.06em', marginBottom: 3 }}>
                <LogIn size={11} /> Check In
              </div>
              {/* The day's original checkInAt - locked for the entire resolved work day
                  regardless of source, never replaced by a later Check-In/Web Clock-In cycle
                  (see AttendanceService.checkIn's own doc comment). DayPunchIntervals below still
                  lists every individual session, including the latest. */}
              <div style={{ fontSize: 13, fontWeight: 600, color: 'var(--txt)' }}>{formatTime(info.record.checkInAt) ?? missingPunch}</div>
            </div>
            <div>
              <div style={{ display: 'flex', alignItems: 'center', gap: 4, fontSize: 9.5, color: 'var(--txt-dim)', textTransform: 'uppercase', letterSpacing: '.06em', marginBottom: 3 }}>
                <LogOut size={11} /> Check Out
              </div>
              {/* Latest of the normal session's own checkOutAt and any Web Clock-Out(s) this day
                  - see checkOutDisplay's own comment above. */}
              <div style={{ fontSize: 13, fontWeight: 600, color: 'var(--txt)' }}>{formatTime(checkOutDisplay) ?? missingPunch}</div>
            </div>
          </div>
          <div>
            <div style={{ display: 'flex', alignItems: 'center', gap: 4, fontSize: 9.5, color: 'var(--txt-dim)', textTransform: 'uppercase', letterSpacing: '.06em', marginBottom: 3 }}>
              <Clock size={11} /> Worked Today
            </div>
            {/* Same calculation as the Attendance Log's "Effective Hours" column (both go through
                computeRowMetrics) - previously this read info.record.workedMinutes directly, a
                static total that never reflects today's still-open session live. */}
            <div style={{ fontSize: 13, fontWeight: 600, color: 'var(--txt)' }}>{formatDuration(metrics?.effectiveMinutes ?? null) ?? dash}</div>
          </div>
          <StatusPill status={info.record.status} />
          <LateBadge minutes={info.record.lateByMinutes} checkInAt={info.record.checkInAt} shiftStartAt={info.record.shiftStartAt} graceMinutes={config?.lateGraceMinutes} workedMinutes={metrics?.effectiveMinutes ?? info.record.workedMinutes} config={config} />
          {/* Visible (not hover-only) so tapping/opening this drawer - the same action a touch
              device already uses instead of hover - surfaces the same message the desktop-only
              icon's tooltip gives on the log row. */}
          {(info.holidayName || info.isWeekend) && (
            <NonWorkingDayWorkedNote reason={info.holidayName ? 'holiday' : 'weekend'} />
          )}
          <DayShiftAndActions info={info} config={config} onRegularize={onRegularize} onApplyPartialDay={onApplyPartialDay} />
          <DayPunchIntervals info={info} punches={punches} />
        </>
      ) : info.isWeekend ? (
        <div style={{ fontSize: 12, color: 'var(--txt-dim)' }}>Weekend, no attendance expected.</div>
      ) : (
        <>
          <div style={{ fontSize: 12, color: 'var(--txt-dim)' }}>No attendance recorded for this day.</div>
          {canRegularizeMissingDay(info) && (
            <DayShiftAndActions info={info} config={config} onRegularize={onRegularize} onApplyPartialDay={onApplyPartialDay} />
          )}
        </>
      )}
    </div>
  );
}

/** One block inside the Attendance Details container: a small icon + title row over its content, separated from the
 * block above by a thin line (no box of its own). */
function DrawerBlock({ icon: Icon, title, accent = 'var(--brand)', children }: {
  icon: LucideIcon; title: string; accent?: string; children: React.ReactNode;
}) {
  return (
    <div style={{ padding: '14px 18px', borderTop: '1px solid var(--line)' }}>
      <div style={{ display: 'flex', alignItems: 'center', gap: 8, marginBottom: 10 }}>
        <Icon size={14} style={{ color: accent }} />
        <span style={{ fontSize: 11, fontWeight: 800, letterSpacing: '.09em', textTransform: 'uppercase', color: 'var(--txt)' }}>{title}</span>
      </div>
      {children}
    </div>
  );
}

function DrawerField({ label, children, wide = false }: { label: string; children: React.ReactNode; wide?: boolean }) {
  return (
    <div style={{ gridColumn: wide ? '1 / -1' : undefined }}>
      <div style={{ fontSize: 9.5, fontWeight: 700, color: 'var(--txt-dim)', textTransform: 'uppercase', letterSpacing: '.08em', marginBottom: 3 }}>{label}</div>
      <div style={{ fontSize: 13, fontWeight: 600, color: 'var(--txt)' }}>{children}</div>
    </div>
  );
}

/** One of the three headline figures in the Attendance Details container (icon, label, value), separated from its
 * neighbours by a thin vertical line. */
function DrawerStat({ icon: Icon, label, value, accent, first }: { icon: LucideIcon; label: string; value: string; accent: string; first?: boolean }) {
  return (
    <div style={{ padding: '14px 12px 14px 14px', borderLeft: first ? 'none' : '1px solid var(--line)', minWidth: 0 }}>
      <div style={{ display: 'flex', alignItems: 'center', gap: 5, marginBottom: 6, color: accent, minWidth: 0 }}>
        <Icon size={13} style={{ flexShrink: 0 }} />
        <span style={{ fontSize: 9.5, fontWeight: 800, letterSpacing: '.06em', textTransform: 'uppercase', color: 'var(--txt-dim)', whiteSpace: 'nowrap', overflow: 'hidden', textOverflow: 'ellipsis' }}>{label}</span>
      </div>
      <div style={{ fontFamily: '"Space Grotesk", sans-serif', fontSize: 'clamp(16px, 5cqw, 22px)', fontWeight: 800, color: 'var(--txt)', lineHeight: 1.1, whiteSpace: 'nowrap' }}>{value}</div>
    </div>
  );
}

/**
 * The body of the Attendance Details drawer (opened from the Attendance Log's View button): the same information
 * and the same actions as DayDetailsBody, all inside ONE container: a date header, the check-in / check-out / worked
 * figures, then the shift and punch history, separated by thin lines. Presentation only; every figure comes from
 * the same inputs.
 */
function DayDetailsDrawerBody({ info, config, punches, workedMinutesToday, businessTodayIso, webSessions, onRegularize, onApplyPartialDay }: {
  info: DayInfo; config: AttendanceConfig | null; punches: Punch[] | undefined; workedMinutesToday: number | null;
  businessTodayIso: string | undefined; webSessions: WebClockInRecord[]; onRegularize: () => void; onApplyPartialDay: () => void;
}) {
  const { formatTime, formatDuration } = useTimeFormat();
  const metrics = info.record ? computeRowMetrics(info, punches, workedMinutesToday, businessTodayIso, config?.shiftBreakMinutes ?? 0) : null;
  const checkOutDisplay = info.record ? latestIso(info.record.checkOutAt, ...webSessions.map((r) => r.checkedOutAt)) : null;
  const [y, m, d] = info.iso.split('-').map(Number);
  const dateObj = new Date(y, m - 1, d);
  const weekday = dateObj.toLocaleDateString(undefined, { weekday: 'long' });
  const dateLabel = dateObj.toLocaleDateString(undefined, { day: 'numeric', month: 'short', year: 'numeric' });

  const accent = info.holidayName && !info.record ? 'var(--info)'
    : info.leaveTypeName ? 'var(--ok)'
    : info.record?.status ? (STATUS_COLORS[info.record.status] ?? 'var(--brand)')
    : info.regularization ? 'var(--warn)'
    : 'var(--brand)';

  const actionBtn: React.CSSProperties = {
    display: 'inline-flex', alignItems: 'center', gap: 6, padding: '8px 14px', borderRadius: 10, cursor: 'pointer',
    fontSize: 12, fontWeight: 700, color: 'var(--brand)', background: 'color-mix(in srgb, var(--brand) 8%, var(--panel))',
    border: '1px solid color-mix(in srgb, var(--brand) 32%, var(--line))',
  };

  return (
    <div style={{ display: 'flex', flexDirection: 'column', gap: 14, flex: '1 1 auto' }}>
      <div style={{
        border: `1px solid color-mix(in srgb, ${accent} 24%, var(--line))`, borderRadius: 18,
        background: 'var(--panel)', overflow: 'hidden', boxShadow: `0 6px 18px -10px color-mix(in srgb, ${accent} 55%, transparent)`,
      }}>
        {/* Date header */}
        <div style={{
          display: 'flex', alignItems: 'center', gap: 14, flexWrap: 'wrap', padding: '16px 18px',
          background: `linear-gradient(135deg, var(--panel) 0%, var(--panel) 30%, color-mix(in srgb, ${accent} 14%, var(--panel)) 100%)`,
        }}>
          <span style={{ width: 44, height: 44, borderRadius: 13, display: 'grid', placeItems: 'center', flexShrink: 0, color: accent, background: `color-mix(in srgb, ${accent} 14%, var(--panel))`, border: `1px solid color-mix(in srgb, ${accent} 24%, transparent)` }}>
            <CalendarDays size={21} />
          </span>
          <div style={{ flex: '1 1 150px', minWidth: 0 }}>
            <div style={{ fontSize: 10.5, fontWeight: 800, letterSpacing: '.1em', textTransform: 'uppercase', color: 'var(--txt-dim)' }}>{weekday}</div>
            <div style={{ fontFamily: '"Space Grotesk", sans-serif', fontSize: 22, fontWeight: 800, color: 'var(--txt)', lineHeight: 1.15 }}>{dateLabel}</div>
          </div>
          {info.record && !info.regularization && !info.leaveTypeName && (
            <div style={{ display: 'flex', alignItems: 'center', gap: 8, flexWrap: 'wrap' }}>
              <StatusPill status={info.record.status} />
              <LateBadge minutes={info.record.lateByMinutes} checkInAt={info.record.checkInAt} shiftStartAt={info.record.shiftStartAt} graceMinutes={config?.lateGraceMinutes} workedMinutes={metrics?.effectiveMinutes ?? info.record.workedMinutes} config={config} />
            </div>
          )}
        </div>

        {info.penaltyLeaveDeduction && (
          <DrawerBlock icon={TriangleAlert} title="Penalized · leave deducted" accent="var(--risk)">
            <div style={{ fontSize: 15, fontWeight: 700, color: 'var(--txt)' }}>{info.penaltyLeaveDeduction}</div>
          </DrawerBlock>
        )}
        {info.holidayName && !info.record ? (
          <DrawerBlock icon={PartyPopper} title="Company holiday" accent="var(--info)">
            <div style={{ fontSize: 15, fontWeight: 700, color: 'var(--txt)' }}>{info.holidayName}</div>
          </DrawerBlock>
        ) : info.leaveTypeName ? (
          <DrawerBlock icon={Plane} title="On leave" accent="var(--ok)">
            <div style={{ fontSize: 15, fontWeight: 700, color: 'var(--txt)' }}>{info.leaveTypeName}</div>
          </DrawerBlock>
        ) : info.regularization ? (
          <DrawerBlock icon={Pencil} title="Regularization request" accent="var(--warn)">
            <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(140px, 1fr))', gap: 14 }}>
              <DrawerField label="Requested In">{formatTime(info.regularization.requestedCheckIn) ?? dash}</DrawerField>
              <DrawerField label="Requested Out">{formatTime(info.regularization.requestedCheckOut) ?? dash}</DrawerField>
              <DrawerField label="Total Hours">{formatDuration(info.regularization.totalMinutes) ?? dash}</DrawerField>
              <DrawerField label="Status"><RegularizationStatusPill status={info.regularization.status} /></DrawerField>
              <DrawerField label="Approved By">{info.regularization.reviewedByName ?? dash}</DrawerField>
              <DrawerField label="Comments" wide>{info.regularization.reviewComment ?? dash}</DrawerField>
            </div>
          </DrawerBlock>
        ) : info.record ? (
          <>
            <div style={{ display: 'grid', gridTemplateColumns: 'repeat(3, minmax(0, 1fr))', borderTop: '1px solid var(--line)', containerType: 'inline-size' }}>
              <DrawerStat first icon={LogIn} label="Check In" value={formatTime(info.record.checkInAt) ?? 'Missing'} accent="var(--ok)" />
              <DrawerStat icon={LogOut} label="Check Out" value={formatTime(checkOutDisplay) ?? 'Missing'} accent="var(--info)" />
              <DrawerStat icon={Clock} label="Worked" value={formatDuration(metrics?.effectiveMinutes ?? null) ?? '-'} accent="var(--brand)" />
            </div>

            {(info.holidayName || info.isWeekend) && (
              <div style={{ padding: '12px 18px', borderTop: '1px solid var(--line)' }}>
                <NonWorkingDayWorkedNote reason={info.holidayName ? 'holiday' : 'weekend'} />
              </div>
            )}

            <DrawerBlock icon={Sun} title="Shift" accent="var(--warn)">
              {config?.shiftName && (
                <div style={{ marginBottom: 12 }}>
                  <div style={{ fontSize: 15, fontWeight: 700, color: 'var(--txt)' }}>{config.shiftName}</div>
                  {config.shiftStart && config.shiftEnd && (
                    <div style={{ fontSize: 12.5, color: 'var(--txt-mut)', marginTop: 2 }}>
                      {formatTime(`${info.iso}T${config.shiftStart}`)} - {formatTime(`${info.iso}T${config.shiftEnd}`)}
                    </div>
                  )}
                </div>
              )}
              <div style={{ display: 'flex', gap: 10, flexWrap: 'wrap' }}>
                <button onClick={onRegularize} style={actionBtn}><Pencil size={13} /> Regularize</button>
                <button onClick={onApplyPartialDay} style={actionBtn}><Pencil size={13} /> Apply Partial Day</button>
                <Link to={requestLeaveHref(info.iso)} style={{ ...actionBtn, textDecoration: 'none' }}><CalendarPlus size={13} /> Request Leave</Link>
              </div>
            </DrawerBlock>

            <DrawerBlock icon={Clock} title="Punch history" accent="var(--ok)">
              <DayPunchIntervals info={info} punches={punches} cards />
            </DrawerBlock>
          </>
        ) : (
          <DrawerBlock icon={CalendarDays} title={info.isWeekend ? 'Weekend' : 'No record'} accent="var(--txt-dim)">
            <div style={{ fontSize: 13, color: 'var(--txt-mut)' }}>
              {info.isWeekend ? 'Weekend, no attendance expected.' : 'No attendance recorded for this day.'}
            </div>
            {canRegularizeMissingDay(info) && (
              <div style={{ display: 'flex', gap: 10, flexWrap: 'wrap', marginTop: 12 }}>
                <button onClick={onRegularize} style={actionBtn}><Pencil size={13} /> Regularize</button>
                <button onClick={onApplyPartialDay} style={actionBtn}><Pencil size={13} /> Apply Partial Day</button>
                <Link to={requestLeaveHref(info.iso)} style={{ ...actionBtn, textDecoration: 'none' }}><CalendarPlus size={13} /> Request Leave</Link>
              </div>
            )}
          </DrawerBlock>
        )}
      </div>

      {/* Decorative breathing pacer in whatever height is left under the container (hidden by CSS when there is not
          enough room). Display only. */}
      <div className="nf-breathe-wrap" aria-hidden="true">
        <div className="nf-breathe-art">
          <span className="nf-breathe-glow" />
          <span className="nf-breathe-ring nf-breathe-ring--1" />
          <span className="nf-breathe-ring nf-breathe-ring--2" />
          <span className="nf-breathe-orb">
            <span className="nf-breathe-label nf-breathe-label--in">Breathe in</span>
            <span className="nf-breathe-label nf-breathe-label--out">Breathe out</span>
          </span>
          <span className="nf-breathe-caption">Take a moment</span>
        </div>
      </div>
    </div>
  );
}

/**
 * Opened directly by the Attendance Log's View button - a self-contained modal (not dependent
 * on the calendar's side panel, which can be scrolled out of view) showing the exact same
 * DayDetailsBody: shift timing, Regularize, Apply Partial Day, and the full punch history.
 */
function DayDetailsModal({ info, config, punches, workedMinutesToday, businessTodayIso, webSessions, onClose, onRegularize, onApplyPartialDay }: {
  info: DayInfo;
  config: AttendanceConfig | null;
  punches: Punch[] | undefined;
  workedMinutesToday: number | null;
  businessTodayIso: string | undefined;
  webSessions: WebClockInRecord[];
  onClose: () => void;
  onRegularize: () => void;
  onApplyPartialDay: () => void;
}) {
  return (
    <DetailDrawer title="Attendance Details" onClose={onClose}>
      <DayDetailsDrawerBody info={info} config={config} punches={punches} workedMinutesToday={workedMinutesToday} businessTodayIso={businessTodayIso} webSessions={webSessions} onRegularize={onRegularize} onApplyPartialDay={onApplyPartialDay} />
    </DetailDrawer>
  );
}

/** Subtle full-row tint for Weekly-off and Leave days, so the day's status reads at a glance
 * without opening the row - same predicates InlineDayBadge uses for its W-OFF/LEAVE badges
 * (leave takes priority over weekend, matching InlineDayBadge's own precedence), so the row
 * shading and the badge always agree. Colors echo each badge's own hue at low opacity: purple
 * for leave (InlineDayBadge's LEAVE badge), warm beige for weekly-off - deliberately a distinct
 * hue from the W-OFF badge's neutral gray so the two full-row states stay visually distinct at
 * a glance, per the Keka reference (cream weekend rows vs. lavender leave rows). */
function attendanceRowTint(info: DayInfo): string | undefined {
  if (info.leaveTypeName) return 'rgba(139,92,246,.08)';
  if (info.isWeekend && !info.record) return 'rgba(196,164,108,.10)';
  return undefined;
}

/** Special-day badge shown next to the date - plain PRESENT/LATE status is conveyed by the
 * Arrival/Effective Hours columns instead, so it's deliberately not repeated here.
 * Holiday/W-OFF are only shown when there's no actual attendance record for the day - same
 * `!info.record` gate on both, so an employee who actually worked a holiday or weekend sees
 * their real status (PRESENT/LATE/etc., or the Worked-on-non-working-day indicator below)
 * instead of a badge implying no attendance was expected. */
export function InlineDayBadge({ info }: { info: DayInfo }) {
  if (info.holidayName && !info.record) {
    return <span style={{ ...DAY_TAG_STYLE, background: 'rgba(76,141,214,.15)', color: '#4C8DD6' }}>HLDY</span>;
  }
  if (info.leaveTypeName) {
    return <span style={{ ...DAY_TAG_STYLE, background: 'rgba(139,92,246,.18)', color: '#8B5CF6' }}>LEAVE</span>;
  }
  if (info.regularization) {
    return <span style={{ ...DAY_TAG_STYLE, background: 'rgba(47,182,124,.15)', color: '#2FB67C' }}>Regularization</span>;
  }
  if (info.attendanceRequest) {
    return info.attendanceRequest.requestType === 'WFH'
      ? <span style={{ ...DAY_TAG_STYLE, background: 'rgba(76,141,214,.15)', color: '#4C8DD6' }}>WFH</span>
      : <span style={{ ...DAY_TAG_STYLE, background: 'rgba(224,169,59,.18)', color: '#E0A93B' }}>PARTIAL DAY</span>;
  }
  // See dayCellIndicator's identical check - an actually-persisted, still-active penalty, never a
  // frontend-computed guess.
  if (info.record?.penalized) {
    return (
      <span
        title={info.penaltyLeaveDeduction ? `Leave deducted (penalty): ${info.penaltyLeaveDeduction}` : undefined}
        style={{ ...DAY_TAG_STYLE, background: 'rgba(166,52,46,.15)', color: '#E08A83' }}
      >PENALIZED</span>
    );
  }
  if (info.isWeekend && !info.record) {
    return <span style={{ ...DAY_TAG_STYLE, background: 'rgba(155,161,172,.15)', color: '#9BA1AC' }}>W-OFF</span>;
  }
  return null;
}

const NON_WORKING_DAY_WORKED_MESSAGE: Record<'holiday' | 'weekend', string> = {
  holiday: 'Good working on a holiday',
  weekend: 'Good working on a weekend',
};

/** Small positive indicator shown next to InlineDayBadge only when there's an actual attendance
 * record on an otherwise non-working day (see InlineDayBadge/AttendanceTimeline's `!info.record`
 * gates just above - this is exactly the case those gates fall through to). `title` covers desktop
 * hover; touch devices get the same message as visible text in the day-detail drawer instead of
 * relying on this icon's hover-only tooltip - see NonWorkingDayWorkedNote, rendered there whenever
 * this icon would be. Decorative/non-interactive by design (a nested <button> inside the row's own
 * LogCellButton would be invalid HTML), so it never competes with the row's own tap target. */
export function NonWorkingDayWorkedIcon({ reason }: { reason: 'holiday' | 'weekend' }) {
  return (
    <span
      title={NON_WORKING_DAY_WORKED_MESSAGE[reason]}
      aria-hidden="true"
      style={{ display: 'inline-flex', alignItems: 'center', marginLeft: 5, color: '#E0A93B', verticalAlign: 'middle' }}
    >
      <PartyPopper size={12} />
    </span>
  );
}

/** Same message as NonWorkingDayWorkedIcon's tooltip, but as always-visible text - used inside
 * DayDetailsBody (opened by tapping the row), so the message reaches touch devices too. */
export function NonWorkingDayWorkedNote({ reason }: { reason: 'holiday' | 'weekend' }) {
  return (
    <div style={{ display: 'flex', alignItems: 'center', gap: 5, fontSize: 11.5, fontWeight: 600, color: '#E0A93B' }}>
      <PartyPopper size={12} aria-hidden="true" />
      {NON_WORKING_DAY_WORKED_MESSAGE[reason]}
    </div>
  );
}

/**
 * Wraps a table cell's (or card field's) content in a real, focusable button that opens that
 * row's day-detail drawer - every Attendance Log cell shares this same target/content (the day
 * doesn't have per-field detail endpoints beyond what DayDetailsBody already shows), so each
 * cell gets its own discoverable hover/focus affordance without pretending to show different
 * data per cell. The explicit "Log" View button stays as its own separate control alongside.
 */
function LogCellButton({ onClick, ariaLabel, children, block = false }: {
  onClick: () => void; ariaLabel: string; children: React.ReactNode; block?: boolean;
}) {
  return (
    <button
      type="button"
      className="nf-clickable"
      onClick={onClick}
      aria-label={ariaLabel}
      style={{
        ...(block ? tdStyle : {}), width: '100%', background: 'none', border: 'none',
        textAlign: 'left', font: 'inherit', display: 'block', cursor: 'pointer', padding: block ? tdStyle.padding : 0,
      }}
    >
      {children}
    </button>
  );
}

/**
 * Attendance Log date column: small uppercase weekday over a bold "Sep 30", with the W-OFF / HLDY /
 * LEAVE badge (and worked-on-non-working-day icon) sharing the weekday line so the cell stays two
 * lines tall on every kind of day. The year is shown only when it isn't the current year - within
 * a month view it's constant and already in the "September 2026" heading above the table.
 */
function LogDateCell({ info }: { info: DayInfo }) {
  const [y, m, d] = info.iso.split('-').map(Number);
  const date = new Date(y, m - 1, d);
  const weekday = date.toLocaleDateString(undefined, { weekday: 'short' });
  const monthDay = date.toLocaleDateString(undefined, { month: 'short', day: 'numeric' });
  const otherYear = y !== new Date().getFullYear();
  return (
    <div style={{ display: 'flex', flexDirection: 'column', gap: 2, minWidth: 0 }}>
      <div className="nf-log-date-meta">
        <span style={{ fontSize: 10, fontWeight: 700, letterSpacing: '.08em', textTransform: 'uppercase', color: 'var(--txt-dim)' }}>{weekday}</span>
        <InlineDayBadge info={info} />
        {!!info.record?.checkInAt && (info.holidayName || info.isWeekend) && (
          <NonWorkingDayWorkedIcon reason={info.holidayName ? 'holiday' : 'weekend'} />
        )}
      </div>
      <div style={{ fontSize: 13.5, fontWeight: 700, lineHeight: 1.25, color: 'var(--txt)', whiteSpace: 'nowrap' }}>
        {monthDay}{otherYear && <span style={{ fontWeight: 500, color: 'var(--txt-dim)' }}>, {y}</span>}
      </div>
    </div>
  );
}

/**
 * Right-rail card under the Attendance Health stats (replaces the duplicate mini calendar): a
 * 24-hour shift timeline with a "now" marker, the attendance rules as stat chips, and a countdown
 * to the next holiday. Reads the already-loaded config and holiday list only.
 */
function ShiftPolicyPanel({ config, holidays }: { config: AttendanceConfig | null; holidays: HolidayRow[] }) {
  const { formatTime } = useTimeFormat();
  const todayIso = todayIsoDate();
  const next = holidays.filter((h) => h.active !== false && h.holidayDate >= todayIso).sort((a, b) => a.holidayDate.localeCompare(b.holidayDate))[0];
  const daysUntil = next ? daysBetweenIso(todayIso, next.holidayDate) : null;
  const dow = (n: string) => n.charAt(0) + n.slice(1, 3).toLowerCase();

  const startMin = config?.shiftStart ? minutesSinceMidnight(`2000-01-01T${config.shiftStart}`) : null;
  const endMin = config?.shiftEnd ? minutesSinceMidnight(`2000-01-01T${config.shiftEnd}`) : null;
  const hasShift = startMin != null && endMin != null;
  const nowD = new Date();
  const nowMin = nowD.getHours() * 60 + nowD.getMinutes();
  // Effective shift length: the server's start-to-end minus the allowed break (the span only if it isn't sent).
  const shiftHours = config?.shiftWorkMinutes != null ? config.shiftWorkMinutes / 60
    : hasShift ? (((endMin! - startMin!) + 1440) % 1440) / 60 : null;
  const pct = (m: number) => `${(m / 1440) * 100}%`;
  // A shift that crosses midnight is drawn as two segments.
  const segs: [number, number][] = hasShift ? (endMin! > startMin! ? [[startMin!, endMin!]] : [[startMin!, 1440], [0, endMin!]]) : [];

  const chips: { icon: LucideIcon; label: string; value: string }[] = config ? [
    { icon: Turtle, label: 'Grace', value: `${config.lateGraceMinutes} min` },
    { icon: Hourglass, label: 'Half day below', value: `${config.halfDayMaxHours} hrs` },
    { icon: Target, label: 'Shift length', value: shiftHours != null ? `${Number.isInteger(shiftHours) ? shiftHours : shiftHours.toFixed(1)} hrs` : '-' },
    { icon: Moon, label: 'Weekly off', value: config.weeklyOffDays.map(dow).join(', ') || '-' },
  ] : [];

  return (
    <div className="nf-section-enter" data-nf-shift-panel="true" style={{ ...panelStyle, padding: 0 }}>
      <div style={{ padding: '16px 18px 14px', background: 'linear-gradient(135deg, color-mix(in srgb, var(--brand) 11%, var(--panel)), var(--panel) 70%)', borderBottom: '1px solid var(--line)' }}>
        <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 8 }}>
          <div style={{ display: 'flex', alignItems: 'center', gap: 8, fontSize: 10.5, fontWeight: 700, color: 'var(--txt-dim)', textTransform: 'uppercase', letterSpacing: '.06em' }}>
            <ShieldCheck size={13} style={{ color: 'var(--brand)' }} /> Shift &amp; Rules
          </div>
          {config?.shiftName && <span style={{ fontSize: 10.5, fontWeight: 600, color: 'var(--brand)' }}>{config.shiftName}</span>}
        </div>
        {hasShift ? (
          <>
            <div style={{ marginTop: 10, fontFamily: '"Space Grotesk", sans-serif', fontSize: 21, fontWeight: 700, color: 'var(--txt)', letterSpacing: '-.01em' }}>
              {formatTime(shiftClockTime(config!.shiftStart!, 0))} <span style={{ color: 'var(--txt-dim)', fontWeight: 500 }}>to</span> {formatTime(shiftClockTime(config!.shiftEnd!, 0))}
            </div>
            <div style={{ position: 'relative', height: 10, marginTop: 14, borderRadius: 5, background: 'var(--raised2)' }} aria-hidden="true">
              {segs.map(([a, b], i) => (
                <span key={i} style={{ position: 'absolute', top: 0, bottom: 0, left: pct(a), width: pct(b - a), borderRadius: 5, background: 'linear-gradient(90deg, var(--brand), color-mix(in srgb, var(--brand) 60%, #fff))' }} />
              ))}
              <span style={{ position: 'absolute', top: -4, bottom: -4, left: pct(nowMin), width: 2, marginLeft: -1, borderRadius: 1, background: 'var(--txt)' }} />
            </div>
            <div style={{ display: 'flex', justifyContent: 'space-between', marginTop: 6, fontSize: 9.5, color: 'var(--txt-dim)' }} aria-hidden="true">
              <span>12 AM</span><span>6 AM</span><span>12 PM</span><span>6 PM</span><span>12 AM</span>
            </div>
          </>
        ) : (
          <div style={{ marginTop: 10, fontSize: 12, color: 'var(--txt-dim)' }}>{config ? 'No shift assigned.' : 'Shift details unavailable right now.'}</div>
        )}
      </div>

      {chips.length > 0 && (
        <div style={{ display: 'grid', gridTemplateColumns: 'repeat(2, minmax(0, 1fr))', gap: 8, padding: '14px 18px 4px' }}>
          {chips.map((c) => (
            <div key={c.label} style={{ display: 'flex', alignItems: 'center', gap: 9, padding: '9px 10px', borderRadius: 9, background: 'var(--raised)', border: '1px solid var(--line)', minWidth: 0 }}>
              <span style={{ width: 24, height: 24, borderRadius: 7, flexShrink: 0, display: 'flex', alignItems: 'center', justifyContent: 'center', color: 'var(--brand)', background: 'color-mix(in srgb, var(--brand) 12%, var(--panel))' }}>
                <c.icon size={13} />
              </span>
              <span style={{ minWidth: 0 }}>
                <span style={{ display: 'block', fontSize: 9.5, color: 'var(--txt-dim)', textTransform: 'uppercase', letterSpacing: '.05em' }}>{c.label}</span>
                <span style={{ display: 'block', fontSize: 12.5, fontWeight: 700, color: 'var(--txt)', whiteSpace: 'nowrap', overflow: 'hidden', textOverflow: 'ellipsis' }}>{c.value}</span>
              </span>
            </div>
          ))}
        </div>
      )}

      <div style={{ display: 'flex', alignItems: 'center', gap: 12, margin: '10px 18px 16px', padding: '11px 12px', borderRadius: 10, background: 'color-mix(in srgb, #4C8DD6 10%, var(--raised))', border: '1px solid color-mix(in srgb, #4C8DD6 24%, var(--line))' }}>
        <div style={{ width: 44, flexShrink: 0, textAlign: 'center', lineHeight: 1 }}>
          {next && daysUntil != null ? (
            <>
              <div style={{ fontFamily: '"Space Grotesk", sans-serif', fontSize: daysUntil <= 1 ? 13 : 24, fontWeight: 700, color: '#4C8DD6', paddingTop: daysUntil <= 1 ? 6 : 0 }}>
                {daysUntil === 0 ? 'Today' : daysUntil === 1 ? 'Tmrw' : daysUntil}
              </div>
              {daysUntil > 1 && <div style={{ fontSize: 9, color: 'var(--txt-dim)', marginTop: 3, textTransform: 'uppercase', letterSpacing: '.05em' }}>days</div>}
            </>
          ) : <PartyPopper size={22} style={{ color: '#4C8DD6' }} />}
        </div>
        <div style={{ minWidth: 0 }}>
          <div style={{ fontSize: 10, fontWeight: 700, color: 'var(--txt-dim)', textTransform: 'uppercase', letterSpacing: '.06em' }}>Next holiday</div>
          <div style={{ fontSize: 12.5, fontWeight: 700, color: 'var(--txt)', overflowWrap: 'anywhere' }}>{next ? next.holidayName : 'None upcoming'}</div>
          {next && <div style={{ fontSize: 11, color: 'var(--txt-dim)' }}>{formatLongDay(next.holidayDate)}</div>}
        </div>
      </div>
    </div>
  );
}

/** Whole days from one ISO date to another (negative if `to` is earlier). */
function daysBetweenIso(from: string, to: string): number {
  const [y1, m1, d1] = from.split('-').map(Number);
  const [y2, m2, d2] = to.split('-').map(Number);
  return Math.round((Date.UTC(y2, m2 - 1, d2) - Date.UTC(y1, m1 - 1, d1)) / 86400000);
}

function EffectiveHoursCell({ metrics }: { metrics: RowMetrics }) {
  const { formatDuration } = useTimeFormat();
  if (metrics.effectiveMinutes == null) return dash;
  const dotColor = metrics.openSession ? 'transparent' : 'var(--brand)';
  return (
    <span style={{ display: 'flex', alignItems: 'center', gap: 6, fontSize: 12, fontWeight: 600, color: 'var(--txt)' }}>
      <span style={{ width: 7, height: 7, borderRadius: '50%', background: dotColor, border: metrics.openSession ? '1.5px solid var(--brand)' : 'none', flexShrink: 0 }} />
      {formatDuration(metrics.effectiveMinutes)}{metrics.openSession ? ' +' : ''}
    </span>
  );
}

/** Same grace-aware rule as LateBadge - see its doc comment. */
function ArrivalCell({ record, graceMinutes, config }: {
  record: AttendanceRecord | undefined; graceMinutes: number | null | undefined; config?: AttendanceConfig | null;
}) {
  const { formatDuration } = useTimeFormat();
  if (!record?.checkInAt) return dash;
  const late = record.lateByMinutes ?? 0;
  const grace = graceMinutes ?? 10;
  if (late > grace) {
    const fullDay = hasMetFullEffectiveHours(record.workedMinutes, config ?? null);
    const seconds = record.shiftStartAt ? secondsBetween(record.shiftStartAt, record.checkInAt) : null;
    const text = (seconds != null ? formatLateBySeconds(seconds) : null) ?? formatDuration(late);
    return (
      <span style={{ display: 'flex', alignItems: 'center', gap: 6, color: '#E0A93B', fontSize: 11.5, fontWeight: 600 }}>
        {!fullDay && <Turtle size={16} style={{ flexShrink: 0 }} />} {text} late
      </span>
    );
  }
  return (
    <span style={{ display: 'flex', alignItems: 'center', gap: 5, color: 'var(--ok)', fontSize: 11.5, fontWeight: 600 }}>
      <CheckCircle2 size={12} /> On Time
    </span>
  );
}

// ─── Logs & Requests tab bar ────────────────────────────────────────────────────
// One flat row of 4 tabs (Keka reference: nforceone.keka.com/#/me/attendance/logs), drawn with
// the app-wide underline TabBar. Calendar/Attendance Log
// content lives here (inside MyAttendance, which already owns that state); Attendance
// Requests/Overtime Requests content is handed in as `otherTabContent` by the page since it
// lives in sibling components with their own state.
export type LogsTab = 'ATTENDANCE_LOG' | 'CALENDAR' | 'ATTENDANCE_REQUESTS' | 'OVERTIME' | 'MY_PENALTIES';

const LOGS_TABS: { value: LogsTab; label: string; icon: LucideIcon }[] = [
  { value: 'ATTENDANCE_LOG', label: 'Attendance Log', icon: FileText },
  { value: 'CALENDAR', label: 'Calendar', icon: CalendarDays },
  { value: 'ATTENDANCE_REQUESTS', label: 'Attendance Requests', icon: Pencil },
  { value: 'OVERTIME', label: 'Overtime Requests', icon: Clock },
  // PN-01 - the employee's own penalties (rule, deduction, leave/LOP split).
  { value: 'MY_PENALTIES', label: 'My Penalties', icon: Scale },
];

function LogsTabBar({ value, onChange }: { value: LogsTab; onChange: (v: LogsTab) => void }) {
  return (
    <TabBar
      tabs={LOGS_TABS.map(({ value: key, label, icon: Icon }) => ({ key, label, icon: <Icon size={14} /> }))}
      active={value}
      onChange={onChange}
      ariaLabel="Logs and requests"
      className="nf-tabs-card"
      style={{ marginBottom: 14 }}
    />
  );
}

/** Relocated from Quick Actions so it sits above/right of the Logs & Requests tab bar, matching the Keka reference. Same shared preference (useTimeFormat) - just one on/off switch instead of a 12h/24h pair. */
function TimeFormatToggle() {
  const { format, toggle } = useTimeFormat();
  const checked = format === '24h';
  return (
    <label style={{ display: 'flex', alignItems: 'center', gap: 8, cursor: 'pointer', fontSize: 12, color: 'var(--txt-mut)', userSelect: 'none' }}>
      <span
        role="switch"
        aria-checked={checked}
        onClick={toggle}
        style={{
          width: 36, height: 20, borderRadius: 10, position: 'relative', flexShrink: 0,
          background: checked ? 'var(--brand)' : 'var(--line2)', transition: 'background .15s',
        }}
      >
        <span style={{
          position: 'absolute', top: 2, left: checked ? 18 : 2, width: 16, height: 16, borderRadius: '50%',
          background: '#fff', transition: 'left .15s', boxShadow: '0 1px 2px rgba(0,0,0,.25)',
        }} />
      </span>
      24 hour format
    </label>
  );
}

// ─── UI Preview mode - mock data ───────────────────────────────────────────────
// Temporary, review-only: active ONLY when the URL is /attendance?uiPreview=true (see
// AttendancePageInner's isPreviewMode below). Never touches the
// real attendanceApi/regularizationApi/etc. calls or authentication - every effect that would
// normally hit the network is short-circuited to one of these canned values instead. Mirrors the
// same uiPreview convention already used by DashboardPage.tsx / ApprovalsPage.tsx.

/** Days between `iso` and today (browser-local calendar), positive when `iso` is in the past. */
function daysAgoFromToday(iso: string): number {
  const [y1, m1, d1] = todayIsoDate().split('-').map(Number);
  const [y2, m2, d2] = iso.split('-').map(Number);
  return Math.round((Date.UTC(y1, m1 - 1, d1) - Date.UTC(y2, m2 - 1, d2)) / 86400000);
}

const MOCK_JOINING_DATE = '2022-01-10';

const MOCK_CONFIG: AttendanceConfig = {
  shiftName: 'General Shift',
  shiftStart: '09:00:00',
  shiftEnd: '18:00:00',
  lateGraceMinutes: 10,
  halfDayMaxHours: 4,
  weeklyOffDays: ['SATURDAY', 'SUNDAY'],
};

function mockAttendanceRecord(iso: string, overrides: Partial<AttendanceRecord>): AttendanceRecord {
  return {
    id: `mock-${iso}`, employeeUserId: 'mock-me', employeeCode: 'EMP001', fullName: 'Preview User',
    workDate: iso, checkInAt: null, checkOutAt: null, sessionStartedAt: null,
    workedMinutes: null, status: null, lateByMinutes: null,
    source: 'SYSTEM', workMode: 'ONSITE', timezone: 'Asia/Kolkata',
    shiftStartAt: `${iso}T09:00:00`, shiftEndAt: `${iso}T18:00:00`, workdayStartAt: null, workdayEndAt: null, penalized: false,
    ...overrides,
  };
}

/** Today's record - still checked in (open session), so the live elapsed-timer UI is exercised. */
function mockTodayAttendance(): TodayAttendance {
  const iso = todayIsoDate();
  return {
    workDate: iso,
    serverNow: new Date().toISOString().replace('Z', ''),
    canCheckIn: false,
    canCheckOut: true,
    record: mockAttendanceRecord(iso, { checkInAt: `${iso}T09:05:00`, sessionStartedAt: `${iso}T09:05:00`, lateByMinutes: 0 }),
    breakUsedMinutes: 15,
  };
}

/** One month of realistic mock attendance - mostly present, with a late day, a half day, an
 * absent day, and a two-session (lunch-break) day so the Attendance Log's timeline/break math
 * has something real to render. Days reserved for the mock holiday/leave/WFH/regularization
 * below are left without a plain attendance record, same as a real employee's month would be. */
function buildMockMonthRecords(year: number, month: number): AttendanceRecord[] {
  const total = daysInMonth(year, month);
  const todayIso = todayIsoDate();
  const out: AttendanceRecord[] = [];
  for (let d = 1; d <= total; d++) {
    const iso = isoOf(year, month, d);
    if (iso > todayIso) continue; // never future
    const dow = new Date(year, month, d).getDay();
    if (dow === 0 || dow === 6) continue; // weekend - Weekly-off badge covers it
    const ago = daysAgoFromToday(iso);
    if (ago === 6 || ago === 7 || ago === 8 || ago === 9) continue; // reserved: holiday/leave/WFH/regularization

    if (ago === 0) {
      out.push(mockTodayAttendance().record!);
    } else if (ago >= 10 && (ago === 10 || ago === 13 || ago === 15)) {
      // Checked in, never checked out - the calendar's "Missing Check-Out" state.
      out.push(mockAttendanceRecord(iso, {
        checkInAt: `${iso}T09:06:00`, sessionStartedAt: `${iso}T09:06:00`, status: 'MISSING_CHECKOUT', lateByMinutes: 0,
      }));
    } else if (ago === 14) {
      out.push(mockAttendanceRecord(iso, {
        checkInAt: `${iso}T09:48:00`, sessionStartedAt: `${iso}T09:48:00`, checkOutAt: `${iso}T18:05:00`,
        workedMinutes: 497, status: 'LATE', lateByMinutes: 38, penalized: true,
      }));
    } else if (ago === 5) {
      // Absent - no punches at all.
      out.push(mockAttendanceRecord(iso, { status: 'ABSENT' }));
    } else if (ago === 3) {
      out.push(mockAttendanceRecord(iso, {
        checkInAt: `${iso}T09:34:00`, sessionStartedAt: `${iso}T09:34:00`, checkOutAt: `${iso}T18:02:00`,
        workedMinutes: 508, status: 'LATE', lateByMinutes: 24,
      }));
    } else if (ago === 4) {
      out.push(mockAttendanceRecord(iso, {
        checkInAt: `${iso}T09:10:00`, sessionStartedAt: `${iso}T09:10:00`, checkOutAt: `${iso}T13:25:00`,
        workedMinutes: 255, status: 'HALF_DAY', lateByMinutes: 0,
      }));
    } else {
      // A normal, fully-present day (day #2-ago also gets a lunch-break split - see mockPunchesFor).
      out.push(mockAttendanceRecord(iso, {
        checkInAt: `${iso}T09:02:00`, sessionStartedAt: `${iso}T09:02:00`, checkOutAt: `${iso}T18:08:00`,
        workedMinutes: 546, status: 'PRESENT', lateByMinutes: 0,
      }));
    }
  }
  return out;
}

/** Per-day punch sessions for the Attendance Log's timeline column - a single session mirroring
 * the day's own check-in/out, except the "2 days ago" day which gets a lunch-break split so the
 * multi-segment timeline and break-time math both have something to show. */
function mockPunchesFor(record: AttendanceRecord): Punch[] {
  if (!record.checkInAt) return [];
  if (daysAgoFromToday(record.workDate) === 2) {
    return [
      { id: `${record.id}-1`, checkInAt: `${record.workDate}T09:05:00`, checkOutAt: `${record.workDate}T13:00:00`, source: 'SYSTEM', note: null },
      { id: `${record.id}-2`, checkInAt: `${record.workDate}T13:45:00`, checkOutAt: `${record.workDate}T18:20:00`, source: 'SYSTEM', note: null },
    ];
  }
  return [{ id: `${record.id}-1`, checkInAt: record.checkInAt, checkOutAt: record.checkOutAt, source: 'SYSTEM', note: null }];
}

function mockHolidays(): HolidayRow[] {
  return [{ id: 'mock-holiday-1', holidayName: 'Company Foundation Day', holidayDate: isoDaysAgo(6), locationId: 'mock-loc', locationName: 'Head Office', active: true },
    { id: 'mock-holiday-2', holidayName: 'Diwali', holidayDate: isoDaysAgo(-5), locationId: 'mock-loc', locationName: 'Head Office', active: true }];
}

function mockLeaves(): LeaveRequestRecord[] {
  const iso = isoDaysAgo(7);
  const ahead = isoDaysAgo(-3);
  return [{
    id: 'mock-leave-2', employeeUserId: 'mock-me', employeeName: 'Preview User', employeeCode: null, leaveTypeCode: 'CASUAL', leaveTypeName: 'Casual Leave', leaveTypeClassification: 'PAID',
    startDate: ahead, endDate: ahead, halfDay: false, halfDaySession: null, totalDays: 1, status: 'APPROVED',
    employeeReason: 'Family function', decisionReason: null, decidedByName: 'Priya Sharma', decidedAt: `${iso}T10:00:00+05:30`, createdAt: `${iso}T08:00:00+05:30`,
  }, {
    id: 'mock-leave-1', employeeUserId: 'mock-me', employeeName: 'Preview User', employeeCode: null, leaveTypeCode: 'CASUAL', leaveTypeName: 'Casual Leave', leaveTypeClassification: 'PAID',
    startDate: iso, endDate: iso, halfDay: false, halfDaySession: null, totalDays: 1, status: 'APPROVED',
    employeeReason: 'Personal work', decisionReason: null, decidedByName: 'Priya Sharma', decidedAt: `${iso}T10:00:00+05:30`, createdAt: `${iso}T08:00:00+05:30`,
  }];
}

function mockAttendanceRequests(): AttendanceRequestRecord[] {
  const iso = isoDaysAgo(8);
  const ahead = isoDaysAgo(-1);
  return [{
    id: 'mock-wfh-2', employeeUserId: 'mock-me', employeeName: 'Preview User', employeeEmail: 'preview@nforceone.com', departmentName: 'Engineering',
    requestType: 'WFH', requestDate: ahead, partialDayHours: null, partialDayMode: null, wfhDayFraction: 1, reason: 'Working from home',
    status: 'APPROVED', assignedApproverId: 'mock-manager', assignedApproverName: 'Priya Sharma', notifyUserId: null, notifyUserName: null,
    reviewedByName: 'Priya Sharma', reviewedAt: `${iso}T09:00:00+05:30`, reviewComment: null, createdAt: `${iso}T08:00:00+05:30`,
  }, {
    id: 'mock-wfh-1', employeeUserId: 'mock-me', employeeName: 'Preview User', employeeEmail: 'preview@nforceone.com', departmentName: 'Engineering',
    requestType: 'WFH', requestDate: iso, partialDayHours: null, partialDayMode: null, wfhDayFraction: 1, reason: 'Working from home',
    status: 'APPROVED', assignedApproverId: 'mock-manager', assignedApproverName: 'Priya Sharma', notifyUserId: null, notifyUserName: null,
    reviewedByName: 'Priya Sharma', reviewedAt: `${iso}T09:00:00+05:30`, reviewComment: null, createdAt: `${iso}T08:00:00+05:30`,
  }];
}

function mockRegularizations(): RegularizationRecord[] {
  const iso = isoDaysAgo(9);
  return [{
    id: 'mock-reg-1', employeeUserId: 'mock-me', employeeName: 'Preview User', employeeEmail: 'preview@nforceone.com', departmentName: 'Engineering',
    attendanceDate: iso, requestedCheckIn: `${iso}T09:00:00`, requestedCheckOut: `${iso}T18:00:00`,
    reason: 'Forgot to check in', status: 'APPROVED', assignedApproverId: 'mock-manager', assignedApproverName: 'Priya Sharma',
    totalMinutes: 540, reviewedByName: 'Priya Sharma', reviewedAt: `${iso}T11:00:00+05:30`, reviewComment: 'Approved',
    approvedByName: 'Priya Sharma', approvedAt: `${iso}T11:00:00+05:30`, finalApprovedByName: 'Priya Sharma', finalApprovedAt: `${iso}T11:00:00+05:30`,
    createdAt: `${iso}T08:30:00+05:30`, approvalHistory: [],
  }];
}

export interface MyAttendanceHandle {
  exportMonth: () => void;
  /** PN-01: open one day's details (jumping the Attendance Log to that month) - used by My Penalties. */
  openDay: (iso: string) => void;
  /** PN-01: open the Regularize form for one day - used by My Penalties. */
  regularize: (iso: string) => void;
}

const MyAttendance = forwardRef<MyAttendanceHandle, {
  isSuperAdmin: boolean;
  logsTab: LogsTab;
  onLogsTabChange: (tab: LogsTab) => void;
  /** Attendance Requests / Overtime Requests content - owned by sibling components in the page, rendered in this same box when their tab is active. */
  otherTabContent: React.ReactNode;
  /** /attendance?uiPreview=true only - see the "UI Preview mode" mock-data section above. Every
   * network-backed effect below short-circuits to canned mock data instead of calling the API. */
  isPreviewMode?: boolean;
  /** Called after a Regularize request is saved from this component's own modal (My Penalties re-reads on it). */
  onRequestSaved?: () => void;
}>(function MyAttendance({ isSuperAdmin, logsTab, onLogsTabChange, otherTabContent, isPreviewMode = false, onRequestSaved }, ref) {
  const token = useAuthStore((s) => s.token)!;
  const { showToast } = useToast();
  const { formatTime, formatDuration } = useTimeFormat();

  const [today, setToday] = useState<TodayAttendance | null>(null);
  const [loading, setLoading] = useState(true);
  // The Attendance Log's View button opens this modal directly - it doesn't rely on the
  // calendar's side panel, which can be scrolled out of view for rows further down the table.
  const [viewDetailsIso, setViewDetailsIso] = useState<string | null>(null);
  // Regularize/Apply Partial Day, opened from either the side panel or the View modal (see
  // DayShiftAndActions) - reuses the existing RequestModal/AttendanceRequestModal flows
  // directly rather than routing through the Regularization/WFH&Partial-Day tabs.
  const [regularizeDate, setRegularizeDate] = useState<string | null>(null);
  const [partialDayDate, setPartialDayDate] = useState<string | null>(null);
  const [submitting, setSubmitting] = useState(false);
  // Synchronous re-entrancy guard for punch() - the `disabled` attribute (driven by `submitting`)
  // only blocks a real click once React has committed the re-render, which isn't guaranteed
  // before a second click (rapid double-click, a slow/blocked main thread) reaches punch()
  // itself. A ref mutation takes effect immediately, with no render/paint dependency.
  const punchInFlightRef = useRef(false);
  const [config, setConfig] = useState<AttendanceConfig | null>(null);

  useEffect(() => {
    if (isPreviewMode) { setConfig(MOCK_CONFIG); return; }
    attendanceApi.config(token).then(setConfig).catch(() => setConfig(null));
  }, [token, isPreviewMode]);

  // Bumped on every successful punch - PunchHistoryList's own fetch is keyed on [date, token],
  // neither of which changes on a punch, so without this it never re-fetches until something
  // else forces the whole panel to remount (e.g. a page reload).
  const [punchVersion, setPunchVersion] = useState(0);

  // Offset between the browser clock and the server's business-timezone clock, captured on
  // load, so the live elapsed counter is correct in any browser timezone.
  const serverOffsetMs = useRef(0);
  const [tick, setTick] = useState(0);

  // ── Calendar state ──
  const now = useMemo(() => new Date(), []);
  const [viewYear, setViewYear] = useState(now.getFullYear());
  const [viewMonth, setViewMonth] = useState(now.getMonth());
  const [monthRecords, setMonthRecords] = useState<AttendanceRecord[]>([]);
  const [monthLoading, setMonthLoading] = useState(true);
  const [holidays, setHolidays] = useState<HolidayRow[]>([]);
  const [leaves, setLeaves] = useState<LeaveRequestRecord[]>([]);
  const [regularizations, setRegularizations] = useState<RegularizationRecord[]>([]);
  const [attendanceRequests, setAttendanceRequests] = useState<AttendanceRequestRecord[]>([]);
  const [selectedDate, setSelectedDate] = useState<string | null>(todayIsoDate());
  // Nothing before this date is ever shown (Attendance Log rows, Calendar cells) - a day
  // before the employee joined was never expected to have attendance of any kind.
  const [joiningDate, setJoiningDate] = useState<string | null>(null);
  // Both must have loaded before a day can be called an absence: a failed leave or holiday list would
  // otherwise turn leave days and holidays into absences.
  const [leaveAndHolidaysLoaded, setLeaveAndHolidaysLoaded] = useState(false);
  const [joiningDateLoaded, setJoiningDateLoaded] = useState(false);

  // ── Attendance Log tab: date picker + pagination (replaces the old month-shortcut pills) ──
  // The underlying data is still fetched one calendar month at a time (see refreshMonth below),
  // so picking a date outside the currently-loaded month triggers goToMonth to fetch that
  // month, then this jumps straight to the page containing the picked date once its row shows
  // up in logRows.
  const LOG_PAGE_SIZE = 10;
  const [logPage, setLogPage] = useState(0);
  const [logPickedIso, setLogPickedIso] = useState(todayIsoDate());
  const [logJumpIso, setLogJumpIso] = useState<string | null>(null);

  // Holidays / leaves / regularizations / attendance requests are fetched once - the calendar
  // filters them per month.
  useEffect(() => {
    if (isPreviewMode) {
      setHolidays(mockHolidays()); setLeaves(mockLeaves()); setRegularizations(mockRegularizations()); setAttendanceRequests(mockAttendanceRequests());
      setJoiningDate(MOCK_JOINING_DATE);
      setLeaveAndHolidaysLoaded(true); setJoiningDateLoaded(true);
      return;
    }
    let complete = true;
    Promise.all([
      holidaysApi.listForMyLocation(token).catch(() => { complete = false; return []; }),
      leaveApi.listMine(token).catch(() => { complete = false; return []; }),
      regularizationApi.mine(token).catch(() => []),
      attendanceRequestApi.mine(token).catch(() => []),
    ]).then(([h, l, r, ar]) => {
      setHolidays(h); setLeaves(l); setRegularizations(r); setAttendanceRequests(ar);
      setLeaveAndHolidaysLoaded(complete);
    });
    profileApi.get(token).then((p) => { setJoiningDate(p.joiningDate); setJoiningDateLoaded(true); }).catch(() => setJoiningDate(null));
  }, [token, isPreviewMode]);

  // AttendancePage has no leave-apply UI of its own (leave is only submitted from LeavePage), so
  // `leaves` can only go stale here, never be optimistically patched on submit. Mirror LeavePage's
  // fix for the same staleness problem: react to LEAVE_APPROVED/LEAVE_REJECTED notifications as
  // the app-wide notification poll (Shell) detects them, and re-fetch just `leaves` so the
  // "Leave / Holidays" tile (and calendar) reflect the decision without a full page reload.
  const leaveRefreshInFlightRef = useRef(false);
  const leaveRefreshQueuedRef = useRef(false);
  const refreshLeaves = useCallback(async () => {
    if (leaveRefreshInFlightRef.current) { leaveRefreshQueuedRef.current = true; return; }
    leaveRefreshInFlightRef.current = true;
    try {
      const fresh = await leaveApi.listMine(token);
      setLeaves(fresh);
    } catch {
      // Keep showing whatever leaves are already loaded rather than clearing them on error.
    } finally {
      leaveRefreshInFlightRef.current = false;
      if (leaveRefreshQueuedRef.current) {
        leaveRefreshQueuedRef.current = false;
        refreshLeaves();
      }
    }
  }, [token]);

  useEffect(() => {
    return subscribeToNewNotifications((items) => {
      if (items.some((n) => n.type === 'LEAVE_APPROVED' || n.type === 'LEAVE_REJECTED')) {
        refreshLeaves();
      }
    });
  }, [refreshLeaves]);

  const refreshMonth = useCallback(() => {
    setMonthLoading(true);
    if (isPreviewMode) {
      setMonthRecords(buildMockMonthRecords(viewYear, viewMonth));
      setMonthLoading(false);
      return Promise.resolve();
    }
    const from = isoOf(viewYear, viewMonth, 1);
    const to = isoOf(viewYear, viewMonth, daysInMonth(viewYear, viewMonth));
    return attendanceApi.myHistory(from, to, token)
      .then((r) => setMonthRecords(r))
      .catch(() => setMonthRecords([]))
      .finally(() => setMonthLoading(false));
  }, [viewYear, viewMonth, token, isPreviewMode]);

  // Exposed to the page header's "Export selected month" button - same XLSX pattern
  // already used by DirectoryPage.tsx, reusing the month's already-fetched records.
  useImperativeHandle(ref, () => ({
    exportMonth: () => {
      const rows = monthRecords.map((r) => ({
        Date: r.workDate,
        'Check In': formatTime(r.checkInAt) ?? '',
        'Check Out': formatTime(r.checkOutAt) ?? '',
        Worked: formatDuration(r.workedMinutes) ?? '',
        Mode: r.source === 'WEB_REMOTE' ? 'Remote' : 'Office',
        Status: r.status ?? '',
      }));
      const ws = XLSX.utils.json_to_sheet(rows);
      const wb = XLSX.utils.book_new();
      XLSX.utils.book_append_sheet(wb, ws, 'Attendance');
      XLSX.writeFile(wb, `attendance-${viewYear}-${pad2(viewMonth + 1)}.xlsx`);
    },
    openDay: (iso: string) => {
      const [y, m] = iso.split('-').map(Number);
      goToMonth(y, m - 1);
      setViewDetailsIso(iso);
    },
    regularize: (iso: string) => setRegularizeDate(iso),
    // eslint-disable-next-line react-hooks/exhaustive-deps -- goToMonth only calls stable state setters
  }), [monthRecords, viewYear, viewMonth]);

  useEffect(() => {
    let cancelled = false;
    setMonthLoading(true);
    if (isPreviewMode) {
      setMonthRecords(buildMockMonthRecords(viewYear, viewMonth));
      setMonthLoading(false);
      return () => { cancelled = true; };
    }
    const from = isoOf(viewYear, viewMonth, 1);
    const to = isoOf(viewYear, viewMonth, daysInMonth(viewYear, viewMonth));
    attendanceApi.myHistory(from, to, token)
      .then((r) => { if (!cancelled) setMonthRecords(r); })
      .catch(() => { if (!cancelled) setMonthRecords([]); })
      .finally(() => { if (!cancelled) setMonthLoading(false); });
    return () => { cancelled = true; };
  }, [viewYear, viewMonth, token, isPreviewMode]);


  const recordByDate = useMemo(() => {
    const map = new Map<string, AttendanceRecord>();
    monthRecords.forEach((r) => map.set(r.workDate, r));
    return map;
  }, [monthRecords]);

  const holidayByDate = useMemo(() => {
    const map = new Map<string, string>();
    holidays.forEach((h) => { if (h.active) map.set(h.holidayDate, h.holidayName); });
    return map;
  }, [holidays]);

  const leaveByDate = useMemo(() => {
    const map = new Map<string, string>();
    leaves.filter((l) => l.status === 'APPROVED').forEach((l) => {
      expandDateRange(l.startDate, l.endDate).forEach((iso) => map.set(iso, l.leaveTypeName));
    });
    return map;
  }, [leaves]);

  // PENALIZED rows are leave debited by an attendance penalty - shown as the day's penalty
  // detail, never as leave taken (leaveByDate above is APPROVED-only).
  const penaltyLeaveByDate = useMemo(() => {
    const map = new Map<string, string>();
    leaves.filter((l) => l.status === 'PENALIZED').forEach((l) => {
      const text = `${l.totalDays} day(s) ${l.leaveTypeName}`;
      const prev = map.get(l.startDate);
      map.set(l.startDate, prev ? `${prev}, ${text}` : text);
    });
    return map;
  }, [leaves]);

  // Calendar marks/details only ever reflect APPROVED requests - pending/rejected requests
  // are not shown on the calendar at all.
  const regularizationByDate = useMemo(() => {
    const map = new Map<string, RegularizationRecord>();
    regularizations.filter((r) => r.status === 'APPROVED').forEach((r) => map.set(r.attendanceDate, r));
    return map;
  }, [regularizations]);

  const attendanceRequestByDate = useMemo(() => {
    const map = new Map<string, AttendanceRequestRecord>();
    attendanceRequests.filter((r) => r.status === 'APPROVED').forEach((r) => map.set(r.requestDate, r));
    return map;
  }, [attendanceRequests]);


  const monthPrefix = `${viewYear}-${pad2(viewMonth + 1)}`;
  const presentDaysCount = monthRecords.filter((r) => r.checkInAt).length;
  const workedMinutesTotal = monthRecords.reduce((sum, r) => sum + (r.workedMinutes ?? 0), 0);
  // Same aggregation pattern as presentDaysCount above - plain counts of an already-fetched
  // field (AttendanceRecord.status), not a new metric: every row already renders this status
  // via StatusPill, this just tallies it for the dashboard's KPI row.
  const lateCount = monthRecords.filter((r) => r.status === 'LATE').length;
  // Backs both the "Leave / Holidays" KPI tile's count and its detail modal's list - one
  // derivation instead of two, so they can never disagree.
  const leaveHolidayEntries = useMemo(() => {
    const entries: { iso: string; label: string; kind: 'Holiday' | 'Leave' }[] = [];
    holidayByDate.forEach((name, iso) => { if (iso.startsWith(monthPrefix)) entries.push({ iso, label: name, kind: 'Holiday' }); });
    leaveByDate.forEach((name, iso) => { if (iso.startsWith(monthPrefix)) entries.push({ iso, label: name, kind: 'Leave' }); });
    return entries.sort((a, b) => b.iso.localeCompare(a.iso));
  }, [holidayByDate, leaveByDate, monthPrefix]);
  const leaveHolidayCount = leaveHolidayEntries.length;
  const [kpiModal, setKpiModal] = useState<KpiKind | null>(null);

  // Calendar tab: picking a day also brings its details panel into view (it wraps below the
  // calendar on narrower screens, where the click would otherwise appear to do nothing).
  const dayDetailsRef = useRef<HTMLDivElement>(null);
  // Calendar tab, wide layout: the day-details panel sits beside the Shift & Rules card (which lives in the
  // page's right column), so give it that card's height and their top and bottom edges line up. When the layout
  // wraps (panels no longer side by side) nothing is forced and the panel keeps its natural height.
  useLayoutEffect(() => {
    let observed: HTMLElement | null = null;
    let observedRow: HTMLElement | null = null;
    let timer = 0;
    const sync = () => {
      // Everything is looked up fresh on every pass: the calendar section (and the Shift & Rules card) can be
      // re-created while data loads, and a reference kept from an earlier render would then point at a detached
      // element and leave the visible panel unsized.
      const day = dayDetailsRef.current;
      const shift = document.querySelector<HTMLElement>('[data-nf-shift-panel]');
      const row = day?.parentElement ?? null;
      if (shift !== observed) {
        if (observed) ro.unobserve(observed);
        observed = shift;
        if (shift) ro.observe(shift);
      }
      if (row !== observedRow) {
        if (observedRow) ro.unobserve(observedRow);
        observedRow = row;
        if (row) ro.observe(row);
      }
      if (!day) return;
      if (!shift) { day.style.minHeight = ''; return; }
      // "Side by side" is judged from the layout, not from scroll position (the Shift & Rules card is sticky):
      // the day panel must sit to the right of the calendar on the same row (not wrapped below it), and the
      // Shift & Rules card must be in the column to its right.
      const cal = day.previousElementSibling as HTMLElement | null;
      const d = day.getBoundingClientRect();
      const sr = shift.getBoundingClientRect();
      const besideCalendar = !cal || d.left >= cal.getBoundingClientRect().right - 2;
      const sideBySide = besideCalendar && d.right <= sr.left + 2;
      // As tall as the taller of the calendar it sits beside and the Shift & Rules card, so its bottom edge never
      // stops short of either.
      const calH = cal ? cal.getBoundingClientRect().height : 0;
      day.style.minHeight = sideBySide ? `${Math.round(Math.max(sr.height, calH))}px` : '';
      // When the panel has wrapped below the calendar at full width (zoomed in / narrow window), it has no spare
      // height to fill, so it lays out as two columns instead: details on the left, the breathing pacer on the right.
      if (!besideCalendar && d.width >= 560) day.setAttribute('data-nf-wrapped', d.width >= 640 ? 'wide' : 'true');
      else day.removeAttribute('data-nf-wrapped');
    };
    const queue = () => { window.clearTimeout(timer); timer = window.setTimeout(sync, 30); };
    const ro = new ResizeObserver(queue);
    const mo = new MutationObserver(queue);
    mo.observe(document.body, { childList: true, subtree: true });
    window.addEventListener('resize', queue);
    sync();
    return () => {
      window.clearTimeout(timer); ro.disconnect(); mo.disconnect(); window.removeEventListener('resize', queue);
      if (dayDetailsRef.current) { dayDetailsRef.current.style.minHeight = ''; dayDetailsRef.current.removeAttribute('data-nf-wrapped'); }
    };
  }, [logsTab]);
  const selectDayAndReveal = useCallback((iso: string) => {
    setSelectedDate(iso);
    window.setTimeout(() => {
      const reduce = window.matchMedia('(prefers-reduced-motion: reduce)').matches;
      dayDetailsRef.current?.scrollIntoView({ behavior: reduce ? 'auto' : 'smooth', block: 'start' });
    }, 60);
  }, []);

  const absencesKnown = !monthLoading && leaveAndHolidaysLoaded && joiningDateLoaded && !!config;
  const getDayInfo = useCallback((day: number): DayInfo => {
    const iso = isoOf(viewYear, viewMonth, day);
    const dow = new Date(viewYear, viewMonth, day).getDay();
    // ONEHR-108: respects the employee's assigned WeeklyOffPolicy when loaded, else Sat/Sun.
    const isWeekend = config
      ? config.weeklyOffDays.includes(DOW_NAMES[dow])
      : dow === 0 || dow === 6;
    // Compared against the business/Location-zone work date (today?.workDate) - never the
    // browser's own UTC calendar date, which can disagree with it near midnight or whenever the
    // employee's device zone differs from their assigned Location's zone. Falls back to the
    // browser date only before the first /today fetch resolves.
    const businessTodayIso = today?.workDate ?? todayIsoDate();
    const info: DayInfo = {
      iso,
      day,
      isFuture: iso > businessTodayIso,
      isBeforeJoining: !!joiningDate && iso < joiningDate,
      isToday: iso === businessTodayIso,
      isWeekend,
      holidayName: holidayByDate.get(iso),
      leaveTypeName: leaveByDate.get(iso),
      penaltyLeaveDeduction: penaltyLeaveByDate.get(iso),
      regularization: regularizationByDate.get(iso),
      attendanceRequest: attendanceRequestByDate.get(iso),
      record: recordByDate.get(iso),
    };
    return { ...info, isAbsent: absencesKnown && isAbsentDay(info) };
  }, [viewYear, viewMonth, config, joiningDate, holidayByDate, leaveByDate, penaltyLeaveByDate, regularizationByDate, attendanceRequestByDate, recordByDate, today?.workDate, absencesKnown]);

  function goToPrevMonth() {
    setSelectedDate(null);
    if (viewMonth === 0) { setViewYear((y) => y - 1); setViewMonth(11); } else { setViewMonth((m) => m - 1); }
  }
  function goToNextMonth() {
    setSelectedDate(null);
    if (viewMonth === 11) { setViewYear((y) => y + 1); setViewMonth(0); } else { setViewMonth((m) => m + 1); }
  }
  /** Month-shortcut buttons - jumps directly to a given month/year, same reset behavior as prev/next. */
  function goToMonth(year: number, month: number) {
    setSelectedDate(null);
    setViewYear(year);
    setViewMonth(month);
  }

  const approvedRegularizationDates = useMemo(
    () => new Set(regularizationByDate.keys()),
    [regularizationByDate],
  );

  // Every non-future day of the month, newest first - reuses getDayInfo exactly as
  // MonthCalendar does, so weekends/leaves/holidays appear as rows even with no punch.
  const logRows = useMemo(() => {
    const total = daysInMonth(viewYear, viewMonth);
    const rows: DayInfo[] = [];
    for (let d = 1; d <= total; d++) {
      const info = getDayInfo(d);
      if (!info.isFuture && !info.isBeforeJoining) rows.push(info);
    }
    return rows.reverse();
  }, [viewYear, viewMonth, getDayInfo]);
  // The Absent tile counts the very days the calendar marks as absent.
  const absentDays = absencesKnown ? logRows.filter((r) => r.isAbsent).map((r) => r.iso) : null;

  // Reset to page 1 whenever the month changes (new row set) - mirrors RosterTable's own
  // page-reset-on-new-rows behavior.
  useEffect(() => { setLogPage(0); }, [viewYear, viewMonth]);

  // Once the picked date's month has loaded (or was already loaded), land on the page that
  // actually contains that day instead of leaving the user on page 1.
  useEffect(() => {
    if (!logJumpIso) return;
    const idx = logRows.findIndex((r) => r.iso === logJumpIso);
    if (idx >= 0) setLogPage(Math.floor(idx / LOG_PAGE_SIZE));
    setLogJumpIso(null);
  }, [logRows, logJumpIso]);

  /** Attendance Log's date picker - jumps months only when the picked date actually falls
   * outside the one currently loaded, then pages straight to that day's row. */
  function handleLogDatePick(iso: string) {
    setLogPickedIso(iso);
    const [y, m] = iso.split('-').map(Number);
    if (y !== viewYear || m - 1 !== viewMonth) goToMonth(y, m - 1);
    setLogJumpIso(iso);
  }

  const logTotalPages = Math.ceil(logRows.length / LOG_PAGE_SIZE);
  const logPaged = logRows.slice(logPage * LOG_PAGE_SIZE, (logPage + 1) * LOG_PAGE_SIZE);

  // Real per-day punches (for the Attendance Log's multi-segment timeline + break calc, and for
  // DayPunchIntervals in the View/details side panel), fetched once per punched day and cached
  // across month switches via the existing per-date /attendance/punches/{date} endpoint.
  const [punchesByDate, setPunchesByDate] = useState<Map<string, Punch[]>>(new Map());

  // This employee's full Web Clock-In history, refreshed alongside `today` - needed so the Check
  // In/Check Out summary can combine Web Clock-In/Out with the normal session (Web Clock-Out
  // never writes the shared Attendance record's own checkOutAt, see WebClockInService's own class
  // Javadoc). Deliberately separate from punchesByDate/Punch History's own fetch - this state is
  // only ever read by the summary fields below, never by PunchHistoryList/DayPunchIntervals.
  const [webRecords, setWebRecords] = useState<WebClockInRecord[]>([]);
  const webForIso = useCallback(
    (iso: string) => webRecords.filter((r) => r.workDate === iso),
    [webRecords],
  );
  useEffect(() => {
    const datesNeeded = logRows
      .filter((info) => info.record?.checkInAt && !punchesByDate.has(info.iso))
      .map((info) => info.iso);
    if (datesNeeded.length === 0) return;
    let cancelled = false;
    if (isPreviewMode) {
      setPunchesByDate((prev) => {
        const next = new Map(prev);
        datesNeeded.forEach((iso) => {
          const record = logRows.find((r) => r.iso === iso)?.record;
          next.set(iso, record ? mockPunchesFor(record) : []);
        });
        return next;
      });
      return () => { cancelled = true; };
    }
    Promise.all(datesNeeded.map((iso) =>
      attendanceApi.punches(iso, token)
        .then((p) => [iso, p] as const)
        .catch(() => [iso, [] as Punch[]] as const),
    )).then((results) => {
      if (cancelled) return;
      setPunchesByDate((prev) => {
        const next = new Map(prev);
        results.forEach(([iso, p]) => next.set(iso, p));
        return next;
      });
    });
    return () => { cancelled = true; };
    // punchesByDate is read only to skip already-cached dates - omitted from deps deliberately,
    // since including it would make this effect re-run every time it updates its own state.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [logRows, token, isPreviewMode]);

  const selectedInfo = useMemo(() => {
    if (!selectedDate) return null;
    const [y, m, d] = selectedDate.split('-').map(Number);
    if (y !== viewYear || m - 1 !== viewMonth) return null;
    return getDayInfo(d);
  }, [selectedDate, viewYear, viewMonth, getDayInfo]);

  useEffect(() => {
    let cancelled = false;
    if (isPreviewMode) {
      const t = mockTodayAttendance();
      serverOffsetMs.current = 0;
      setToday(t);
      setLoading(false);
      return () => { cancelled = true; };
    }
    attendanceApi.today(token)
      .then((t) => {
        if (cancelled) return;
        serverOffsetMs.current = wallClockMs(t.serverNow) - Date.now();
        setToday(t);
      })
      .catch((err) => {
        if (!cancelled) showToast('error', err instanceof Error ? err.message : 'Failed to load attendance');
      })
      .finally(() => { if (!cancelled) setLoading(false); });
    webClockInApi.mine(token).then((list) => { if (!cancelled) setWebRecords(list); }).catch(() => {});
    return () => { cancelled = true; };
  }, [token, showToast, isPreviewMode]);

  // Today's punches (already fetched for Punch History via the same /attendance/punches endpoint
  // - reused here as-is, never re-fetched or recomputed differently) - the exact input
  // computeWorkedMinutesFromPunches needs to mirror the backend's own Effective Hours model.
  const todaysPunches = today ? punchesByDate.get(today.workDate) : undefined;
  // Whether ANY punch today - normal or Web Clock-In, there can be one of each open at once - is
  // still open. Drives both the live-tick interval below and whether "now" is substituted for a
  // missing checkOutAt in the calculation itself.
  const hasOpenPunchToday = todaysPunches?.some((p) => p.checkOutAt == null) ?? false;

  useEffect(() => {
    if (!hasOpenPunchToday) return;
    const id = setInterval(() => setTick((n) => n + 1), 60000);
    return () => clearInterval(id);
  }, [hasOpenPunchToday]);

  // The single source of truth for "Worked Today"/"Effective Hours" today: computed via
  // computeWorkedMinutesFromPunches (see its own Javadoc-style comment) - the SAME merge-and-sum
  // model as the backend's recomputeCombinedWorkedMinutes, not a separate raw calculation - fed
  // today's real punches plus "now" for whichever punch(es) are still open. Read by the Today's
  // Timings progress bar / break panel, the Attendance Log's "Effective Hours" column, and the
  // Calendar's "Worked Today" figure alike, so none of them can drift from one another.
  const workedMinutesToday = useMemo(() => {
    if (!today) return null;
    // Once checked out, the stored figure wins: it has the shift's break taken off.
    if (!todaysPunches || (!hasOpenPunchToday && today.record?.workedMinutes != null)) return today.record?.workedMinutes ?? null;
    void tick; // re-derive every tick so a live open interval keeps advancing
    const nowMinuteEpoch = hasOpenPunchToday ? msToMinuteEpoch(Date.now() + serverOffsetMs.current) : null;
    return computeWorkedMinutesFromPunches(todaysPunches, nowMinuteEpoch);
  }, [today, todaysPunches, hasOpenPunchToday, tick]);

  // Check In/Check Out summary for today: Check In is always the day's original checkInAt
  // (frozen across every resume regardless of source, see AttendanceService.checkIn's own doc
  // comment) - locked for the entire resolved work day, never the latest In. Check Out is the
  // LATEST of the normal session's own checkOutAt and any Web Clock-Out(s) the same work day
  // (Web Clock-Out never writes the shared record's own checkOutAt, see WebClockInService's own
  // class Javadoc) - so it keeps updating to whichever source most recently closed a session.
  const todayCheckOutDisplay = useMemo(() => {
    if (!today) return null;
    return latestIso(today.record?.checkOutAt, ...webForIso(today.workDate).map((r) => r.checkedOutAt));
  }, [today, webForIso]);

  // Re-read /today so canCheckIn/canCheckOut always come from the server, never inferred - the
  // ONE shared refresh every check-in/check-out/web-check-in entry point calls afterward, so
  // every consumer of `today` (Today's Timings, the calendar's Today's-workday panel, and the
  // Actions panel) ends up looking at the exact same state instead of each keeping its own.
  const refreshTodayAndMonth = useCallback(async () => {
    // Preview mode never calls the real API - `today` is only ever updated locally by punch()
    // below, so this just re-signals dependents (PunchHistoryList's refreshKey) without a fetch.
    if (isPreviewMode) {
      setPunchVersion((v) => v + 1);
      return today ?? mockTodayAttendance();
    }
    const [refreshed] = await Promise.all([
      attendanceApi.today(token),
      refreshMonth(),
    ]);
    serverOffsetMs.current = wallClockMs(refreshed.serverNow) - Date.now();
    setToday(refreshed);
    setPunchVersion((v) => v + 1);
    // The Attendance Details modal (View button + calendar side panel) reads
    // punchesByDate.get(iso) - that map's own effect only ever fetches a date once (see its
    // comment), so without this a fresh Check-In/Check-Out/Web Check-In here wouldn't show up
    // there until something else forced logRows to change or the page was reloaded. Not
    // awaited - this is a followup refresh, no reason to hold up the toast/UI on it.
    attendanceApi.punches(refreshed.workDate, token)
      .then((p) => setPunchesByDate((prev) => new Map(prev).set(refreshed.workDate, p)))
      .catch(() => {});
    // Same followup-refresh treatment for the Check In/Check Out summary's own Web Clock-In
    // history - see webRecords' own comment.
    webClockInApi.mine(token).then(setWebRecords).catch(() => {});
    return refreshed;
  }, [token, refreshMonth, isPreviewMode, today]);

  const [wfhPrompt, setWfhPrompt] = useState<false | { detail: string | null }>(false);

  async function punch(kind: 'in' | 'out') {
    if (punchInFlightRef.current) return;
    punchInFlightRef.current = true;
    setSubmitting(true);
    try {
      if (isPreviewMode) {
        // Simulated locally - no network call, no real attendance data touched.
        const nowIso = new Date().toISOString().replace('Z', '');
        setToday((prev) => {
          const base = prev ?? mockTodayAttendance();
          if (kind === 'in') {
            return {
              ...base, canCheckIn: false, canCheckOut: true,
              record: { ...(base.record ?? mockTodayAttendance().record!), checkInAt: base.record?.checkInAt ?? nowIso, sessionStartedAt: nowIso, checkOutAt: null, status: null, workedMinutes: null },
            };
          }
          return {
            ...base, canCheckIn: false, canCheckOut: false,
            record: base.record ? { ...base.record, checkOutAt: nowIso, status: 'PRESENT', workedMinutes: base.record.workedMinutes ?? 480 } : base.record,
          };
        });
        setMonthRecords((prev) => {
          const todayIso = todayIsoDate();
          const idx = prev.findIndex((r) => r.workDate === todayIso);
          const nowRecord = mockAttendanceRecord(todayIso, kind === 'in'
            ? { checkInAt: nowIso, sessionStartedAt: nowIso }
            : { checkInAt: prev[idx]?.checkInAt ?? nowIso, checkOutAt: nowIso, status: 'PRESENT', workedMinutes: prev[idx]?.workedMinutes ?? 480 });
          if (idx === -1) return [nowRecord, ...prev];
          const next = [...prev];
          next[idx] = { ...next[idx], ...nowRecord };
          return next;
        });
        setPunchVersion((v) => v + 1);
        showToast('success', `Checked ${kind} (preview)`);
        return;
      }
      const record = kind === 'in'
        ? await attendanceApi.checkIn(token)
        : await attendanceApi.checkOut(token);
      await refreshTodayAndMonth();

      // record.checkInAt is the day's *original* check-in (deliberately never updated on a
      // lunch-break resume, see AttendanceService.checkIn) - not what just happened on a
      // repeat check-in, so use sessionStartedAt (updates on every check-in, including a
      // resume) instead. checkOutAt is always the latest checkout, so it's fine as-is.
      // Note: this used to read refreshed.serverNow, but that comes from a second, later
      // /today call and picks up whatever latency that round trip has, making the toast read
      // later than the moment the employee actually punched in.
      const at = formatTime(kind === 'in' ? (record.sessionStartedAt ?? record.checkInAt) : record.checkOutAt);
      showToast('success', `Checked ${kind} ${at ? `at ${at}` : 'successfully'}${kind === 'in' && record.officeNetwork ? ' · Office Wi-Fi' : ''}`);
    } catch (err) {
      if (kind === 'in' && isOffOfficeNetwork(err)) { setWfhPrompt({ detail: offNetworkDetail(err) }); return; }
      showToast('error', err instanceof Error ? err.message : `Check ${kind} failed`);
    } finally {
      punchInFlightRef.current = false;
      setSubmitting(false);
    }
  }

  const primaryButtonStyle = (disabled: boolean): React.CSSProperties => ({
    display: 'flex', alignItems: 'center', gap: 7,
    background: 'var(--brand)', color: '#fff', border: 'none', borderRadius: 7,
    padding: '10px 20px', fontSize: 12.5, fontWeight: 600,
    cursor: disabled ? 'not-allowed' : 'pointer', opacity: disabled ? 0.7 : 1,
  });

  return (
    <>
    {wfhPrompt && <WebClockInRequestModal offNetwork networkDetail={wfhPrompt ? wfhPrompt.detail : null} onClose={() => setWfhPrompt(false)} onSubmitted={() => { void refreshTodayAndMonth(); }} />}
    <div
      className="nf-grid-proportional-collapse"
      style={{ display: 'grid', gridTemplateColumns: '1fr 340px', gap: '18px 16px' }}
    >
      {/* Row 1 - Today hero beside Quick Actions (top-right, level with the hero; both cells
          stretch to the row's height so their edges line up). Row 2 · KPI row + Logs & Requests
          workspace beside the sticky Attendance Health / mini-calendar rail. Below 1024px
          (.nf-grid-proportional-collapse) the four cells stack in this same DOM order, so Quick
          Actions stays right under Today instead of dropping below the whole workspace. */}
      <TodaysTimingsPanel today={today} config={config} workedMinutesToday={workedMinutesToday} />
      <QuickActionsPanel
        token={token}
        today={today}
        todayLoading={loading}
        submitting={submitting}
        onCheckIn={() => punch('in')}
        onCheckOut={() => punch('out')}
        onWebCheckInSubmitted={refreshTodayAndMonth}
      />

      {/* LEFT column (row 2) - KPI row, then the Logs & Requests workspace. */}
      <div style={{ display: 'flex', flexDirection: 'column', gap: 18, minWidth: 0 }}>
        {/* Insight row - plain counts already carried by monthRecords/holiday+leave maps for the
            selected calendar month, surfaced once here instead of only inside the Calendar tab. */}
        <div className="nf-kpi-row">
          <div className="nf-kpi-scroll nf-kpi-stats">
          <MonthStatTile
            label="Days Present" value={monthLoading ? '-' : String(presentDaysCount)} hint={calendarMonthLabel(viewYear, viewMonth)}
            icon={CheckCircle2} accent="var(--ok)" onClick={() => setKpiModal('PRESENT')}
          />
          <MonthStatTile
            label="Worked Hours" value={monthLoading ? '-' : (formatDuration(workedMinutesTotal) ?? '0m')} hint={calendarMonthLabel(viewYear, viewMonth)}
            icon={Clock} accent="var(--brand)" onClick={() => setKpiModal('WORKED_HOURS')}
          />
          <MonthStatTile
            label="Late Arrivals" value={monthLoading ? '-' : String(lateCount)} hint={calendarMonthLabel(viewYear, viewMonth)}
            icon={Turtle} accent="var(--warn)" onClick={() => setKpiModal('LATE')}
          />
          <MonthStatTile
            label="Absent Days" value={absentDays === null ? '-' : String(absentDays.length)} hint={calendarMonthLabel(viewYear, viewMonth)}
            icon={X} accent="var(--risk)" onClick={() => setKpiModal('ABSENT')}
          />
          <MonthStatTile
            label="Leave / Holidays" value={String(leaveHolidayCount)} hint={calendarMonthLabel(viewYear, viewMonth)} icon={CalendarDays} accent="var(--info)" onClick={() => setKpiModal('LEAVE_HOLIDAY')}
          />
          </div>
        </div>

      {/* Logs & Requests - Keka-style 4-tab bar (nforceone.keka.com/#/me/attendance/logs).
          Calendar/Attendance Log render inline below since they share this component's state;
          Attendance Requests/Overtime Requests are handed in as otherTabContent - they live in
          sibling components with their own state. */}
      <div>
        <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', flexWrap: 'wrap', gap: 12, marginBottom: 12 }}>
          <h2 style={{ fontFamily: 'Inter, sans-serif', fontSize: 13, fontWeight: 700, color: 'var(--txt)', margin: 0 }}>Logs & Requests</h2>
          <TimeFormatToggle />
        </div>
        <LogsTabBar value={logsTab} onChange={onLogsTabChange} />

        {logsTab === 'CALENDAR' && (
        <div style={{ marginTop: 14 }}>
        {/* Wrapping flex split rather than a fixed 2fr/1fr grid: this sits in the page's left
            column (~620px at a 1280px viewport), where 2/3 of it left the 7-column calendar too
            narrow for its day pills. The calendar keeps a legible basis and the day-detail panel
            wraps below it until there's room for both side by side. */}
        <div style={{ display: 'flex', flexWrap: 'wrap', gap: 16, alignItems: 'flex-start' }}>
          <div style={{ flex: '2 1 580px', minWidth: 0 }}>
            <MonthCalendar
              year={viewYear}
              month={viewMonth}
              dayInfo={getDayInfo}
              selectedDate={selectedDate}
              onSelect={selectDayAndReveal}
              onPrev={goToPrevMonth}
              onNext={goToNextMonth}
              onToday={() => goToMonth(now.getFullYear(), now.getMonth())}
            />
          </div>

          <div ref={dayDetailsRef} style={{
            // One tile for the whole panel: rounded, outlined, with a soft fade into the theme colour (no side bar).
            background: 'linear-gradient(135deg, var(--panel) 0%, var(--panel) 35%, color-mix(in srgb, var(--brand) 14%, var(--panel)) 100%)',
            border: '1px solid color-mix(in srgb, var(--brand) 24%, var(--line))', borderRadius: 18,
            boxShadow: '0 6px 18px -10px color-mix(in srgb, var(--brand) 55%, transparent)',
            scrollMarginTop: 16, padding: '16px 18px', flex: '1 1 240px', minWidth: 0, display: 'flex', flexDirection: 'column',
          }}>
            {!selectedInfo ? (
              <div style={{ display: 'flex', flexDirection: 'column', alignItems: 'center', textAlign: 'center', gap: 8, padding: '20px 0', color: 'var(--txt-dim)' }}>
                <CalendarDays size={22} />
                <span style={{ fontSize: 12.5 }}>Pick a day on the calendar to see its details.</span>
              </div>
            ) : selectedInfo.isToday ? (
              // Today's workday - merged from the old standalone punch card, now living
              // in the calendar's side panel with the exact same today/punch() state.
              <div className="nf-today-details" style={{ display: 'flex', flexDirection: 'column', gap: 11 }}>
                <div style={{ fontSize: 12, fontWeight: 700, color: 'var(--txt)' }}>Today's workday</div>
                {loading ? (
                  <PanelSkeleton rows={3} />
                ) : !today ? (
                  <div style={{ color: 'var(--txt-dim)', fontSize: 12 }}>Attendance unavailable right now.</div>
                ) : (
                  <>
                    <div style={{ display: 'flex', gap: 18, flexWrap: 'wrap' }}>
                      <div>
                        <div style={{ display: 'flex', alignItems: 'center', gap: 4, fontSize: 9.5, color: 'var(--txt-dim)', textTransform: 'uppercase', letterSpacing: '.06em', marginBottom: 3 }}>
                          <LogIn size={11} /> Check In
                        </div>
                        {/* The day's original checkInAt - locked for the entire resolved work
                            day regardless of source (see AttendanceService.checkIn's own doc
                            comment: never touched on a resume), so a later Check-In/Web Clock-In
                            cycle never replaces what's shown here. */}
                        <div style={{ fontSize: 13, fontWeight: 600, color: 'var(--txt)' }}>
                          {formatTime(today.record?.checkInAt ?? null) ?? dash}
                        </div>
                      </div>
                      <div>
                        <div style={{ display: 'flex', alignItems: 'center', gap: 4, fontSize: 9.5, color: 'var(--txt-dim)', textTransform: 'uppercase', letterSpacing: '.06em', marginBottom: 3 }}>
                          <LogOut size={11} /> Check Out
                        </div>
                        {/* Latest of the normal session's own checkOutAt and any Web Clock-Out(s)
                            today - see todayCheckOutDisplay's own comment. */}
                        <div style={{ fontSize: 13, fontWeight: 600, color: 'var(--txt)' }}>{formatTime(todayCheckOutDisplay) ?? dash}</div>
                      </div>
                    </div>
                    <div>
                      <div style={{ display: 'flex', alignItems: 'center', gap: 4, fontSize: 9.5, color: 'var(--txt-dim)', textTransform: 'uppercase', letterSpacing: '.06em', marginBottom: 3 }}>
                        <Clock size={11} /> Worked Today
                      </div>
                      {/* Same underlying figure as the Attendance Log's "Effective Hours" column
                          for today's row (both read workedMinutesToday) · previously this read
                          today.record?.workedMinutes directly instead, a second, independent
                          source that could disagree with Effective Hours rather than matching it. */}
                      <div style={{ fontSize: 13, fontWeight: 600, color: 'var(--txt)' }}>
                        {formatDuration(workedMinutesToday) ?? dash}
                      </div>
                    </div>
                    {today.record?.status && <StatusPill status={today.record.status} />}
                    <LateBadge minutes={today.record?.lateByMinutes} checkInAt={today.record?.checkInAt} shiftStartAt={today.record?.shiftStartAt} graceMinutes={config?.lateGraceMinutes} workedMinutes={workedMinutesToday} config={config} />
                    {/* The button is driven only by the server's canCheckIn / canCheckOut flags. */}
                    <div>
                      {today.canCheckIn && (
                        <button onClick={() => punch('in')} disabled={submitting} style={primaryButtonStyle(submitting)}>
                          <LogIn size={14} /> {submitting ? 'Checking in…' : 'Check In'}
                        </button>
                      )}
                      {today.canCheckOut && (
                        <button onClick={() => punch('out')} disabled={submitting} style={primaryButtonStyle(submitting)}>
                          <LogOut size={14} /> {submitting ? 'Checking out…' : 'Check Out'}
                        </button>
                      )}
                      {!today.canCheckIn && !today.canCheckOut && (
                        <div style={{ display: 'flex', alignItems: 'center', gap: 7, color: 'var(--ok)', fontSize: 12, fontWeight: 600 }}>
                          <CheckCircle2 size={15} /> Day complete
                        </div>
                      )}
                    </div>
                    {/* Shift + punch list share one wrapper so, in the wide wrapped layout, they can sit together in a
                        second column (see [data-nf-wrapped="wide"] in index.css). Same gap as before otherwise. */}
                    <div className="nf-day-col2" style={{ display: 'flex', flexDirection: 'column', gap: 11 }}>
                    <DayShiftAndActions
                      info={selectedInfo}
                      config={config}
                      onRegularize={() => setRegularizeDate(selectedInfo.iso)}
                      onApplyPartialDay={() => setPartialDayDate(selectedInfo.iso)}
                    />
                    {/* PunchHistoryList (not DayPunchIntervals) here specifically - it self-fetches
                        with a refreshKey, so today's list updates immediately after a punch instead
                        of showing whatever punchesByDate cached before the punch happened. */}
                    <PunchHistoryList date={selectedInfo.iso} token={token} refreshKey={punchVersion} isPreviewMode={isPreviewMode} />
                    </div>
                  </>
                )}
              </div>
            ) : (
              <DayDetailsBody
                info={selectedInfo}
                config={config}
                punches={punchesByDate.get(selectedInfo.iso)}
                workedMinutesToday={workedMinutesToday}
                businessTodayIso={today?.workDate}
                webSessions={webForIso(selectedInfo.iso)}
                onRegularize={() => setRegularizeDate(selectedInfo.iso)}
                onApplyPartialDay={() => setPartialDayDate(selectedInfo.iso)}
              />
            )}
            {/* Decorative breathing pacer in the spare height when this panel is stretched to line up with the
                calendar / Shift & Rules card beside it (hidden by CSS when there is not enough room). Display only. */}
            <div className="nf-breathe-wrap" aria-hidden="true" style={{ marginTop: 12 }}>
              <div className="nf-breathe-art">
                <span className="nf-breathe-glow" />
                <span className="nf-breathe-ring nf-breathe-ring--1" />
                <span className="nf-breathe-ring nf-breathe-ring--2" />
                <span className="nf-breathe-orb">
                  <span className="nf-breathe-label nf-breathe-label--in">Breathe in</span>
                  <span className="nf-breathe-label nf-breathe-label--out">Breathe out</span>
                </span>
                <span className="nf-breathe-caption">Take a moment</span>
              </div>
            </div>
          </div>
        </div>
        </div>
        )}

        {logsTab === 'ATTENDANCE_LOG' && (
        <div style={{ marginTop: 14 }}>
          <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', flexWrap: 'wrap', gap: 10, marginBottom: 10 }}>
            <div style={{ fontSize: 12, fontWeight: 600, color: 'var(--txt-mut)' }}>{calendarMonthLabel(viewYear, viewMonth)}</div>
            <label style={{ display: 'flex', alignItems: 'center', gap: 8, fontSize: 11.5, color: 'var(--txt-mut)' }}>
              Date
              <input
                type="date" onClick={openPicker}
                value={logPickedIso}
                min={joiningDate ?? undefined}
                max={today?.workDate ?? todayIsoDate()}
                onChange={(e) => e.target.value && handleLogDatePick(e.target.value)}
                style={{ background: 'var(--raised)', border: '1px solid var(--line2)', borderRadius: 6, padding: '6px 9px', color: 'var(--txt)', fontSize: 12 }}
              />
            </label>
          </div>
          {/* Attendance Log - full width. Quick Actions lives permanently in the top dashboard
              row instead (beside the Today hero), not duplicated down here. */}
          <div className="nf-section-enter" style={panelStyle}>
            {monthLoading ? (
              <div style={{ padding: 20 }}><PanelSkeleton rows={5} /></div>
            ) : logRows.length === 0 ? (
              <div style={{ padding: 40, textAlign: 'center' }}>
                <CalendarDays size={22} style={{ color: 'var(--txt-dim)', marginBottom: 8 }} />
                <div style={{ fontSize: 12.5, color: 'var(--txt-dim)' }}>No days to show for this month.</div>
              </div>
            ) : (
              <>
                {/* Desktop/tablet table - `table-layout: fixed` + percentage colgroup so the
                    table strictly respects the panel's own width (never grows past it) instead
                    of sizing to content and forcing a horizontal scrollbar. The Attendance
                    Visual column is the one that actually shrinks/grows; everything else is a
                    fixed share. Hidden below 900px in favor of the card list underneath -
                    a 7-column row simply can't stay legible in the ~500px a phone/narrow-tablet
                    viewport leaves once the sidebar is accounted for. */}
                <div className="nf-log-table-view">
                  <table className="nf-zebra-table" style={{ width: '100%', borderCollapse: 'collapse', tableLayout: 'fixed' }}>
                    <colgroup>
                      <col style={{ width: '16%' }} />
                      <col style={{ width: '22%' }} />
                      <col style={{ width: '16%' }} />
                      <col style={{ width: '16%' }} />
                      <col style={{ width: '16%' }} />
                      <col style={{ width: '14%' }} />
                    </colgroup>
                    <thead>
                      <tr>{['Date', 'Attendance Visual', 'In / Out', 'Hours', 'Arrival', 'Log'].map((h) => <th key={h} style={thStyle}>{h}</th>)}</tr>
                    </thead>
                    <tbody>
                      {logPaged.map((info) => {
                        const punches = punchesByDate.get(info.iso);
                        const punchesLoading = !!info.record?.checkInAt && !punches;
                        const metrics = computeRowMetrics(info, punches, workedMinutesToday, today?.workDate, config?.shiftBreakMinutes ?? 0);
                        const dayLabel = formatDay(info.iso);
                        return (
                          <tr key={info.iso} style={{ background: attendanceRowTint(info) }}>
                            <td style={{ padding: 0 }}>
                              <LogCellButton block onClick={() => setViewDetailsIso(info.iso)} ariaLabel={`View attendance details for ${dayLabel}`}>
                                <LogDateCell info={info} />
                              </LogCellButton>
                            </td>
                            {isLogNoteRow(info) ? (
                              // A holiday / leave / weekly-off day has no punches, so the four middle columns merge and the
                              // note sits in the centre of the whole container.
                              <td colSpan={4} style={{ padding: 0 }}>
                                <LogCellButton block onClick={() => setViewDetailsIso(info.iso)} ariaLabel={`View attendance details for ${dayLabel}`}>
                                  <AttendanceTimeline info={info} punches={punches} punchesLoading={punchesLoading} centered />
                                </LogCellButton>
                              </td>
                            ) : (<>
                            <td style={{ padding: 0 }}>
                              <LogCellButton block onClick={() => setViewDetailsIso(info.iso)} ariaLabel={`View punch timeline for ${dayLabel}`}>
                                <AttendanceTimeline info={info} punches={punches} punchesLoading={punchesLoading} />
                              </LogCellButton>
                            </td>
                            <td style={{ padding: 0 }}>
                              <LogCellButton block onClick={() => setViewDetailsIso(info.iso)} ariaLabel={`View check-in and check-out details for ${dayLabel}`}>
                                {info.record?.checkInAt || info.record?.checkOutAt ? (
                                  <>
                                    <div style={{ fontSize: 11.5 }}>{formatTime(info.record?.checkInAt ?? null) ?? dash}</div>
                                    <div style={{ fontSize: 11.5, color: 'var(--txt-dim)', marginTop: 2 }}>{formatTime(info.record?.checkOutAt ?? null) ?? dash}</div>
                                  </>
                                ) : dash}
                              </LogCellButton>
                            </td>
                            <td style={{ padding: 0 }}>
                              <LogCellButton block onClick={() => setViewDetailsIso(info.iso)} ariaLabel={`View hours breakdown for ${dayLabel}`}>
                                <EffectiveHoursCell metrics={metrics} />
                                {metrics.grossMinutes != null && (
                                  <div style={{ fontSize: 10.5, color: 'var(--txt-dim)', marginTop: 3 }}>
                                    {formatDuration(metrics.grossMinutes)}{metrics.openSession ? ' +' : ''} gross · {formatDuration(metrics.breakMinutes) ?? '0m'} break
                                  </div>
                                )}
                              </LogCellButton>
                            </td>
                            <td style={{ padding: 0 }}>
                              <LogCellButton block onClick={() => setViewDetailsIso(info.iso)} ariaLabel={`View arrival status for ${dayLabel}`}>
                                <ArrivalCell record={info.record} graceMinutes={config?.lateGraceMinutes} config={config} />
                              </LogCellButton>
                            </td>
                            </>)}
                            <td style={tdStyle}>
                              <button
                                type="button"
                                className="nf-row-view"
                                onClick={() => setViewDetailsIso(info.iso)}
                                title="View details"
                                aria-label={`View full attendance details for ${dayLabel}`}
                              >
                                <Eye size={13} /> View
                              </button>
                            </td>
                          </tr>
                        );
                      })}
                    </tbody>
                  </table>
                </div>

                {/* Narrow (<900px) fallback - every field the table shows, restacked into a
                    compact card per day, no reliance on the View button to see the basics.
                    Same per-field click-for-detail affordance as the table, via LogCellButton. */}
                <div className="nf-log-card-view" style={{ padding: 10 }}>
                  {logPaged.map((info) => {
                    const punches = punchesByDate.get(info.iso);
                    const punchesLoading = !!info.record?.checkInAt && !punches;
                    const metrics = computeRowMetrics(info, punches, workedMinutesToday, today?.workDate, config?.shiftBreakMinutes ?? 0);
                    const dayLabel = formatDay(info.iso);
                    const openDetail = () => setViewDetailsIso(info.iso);
                    return (
                      <div key={info.iso} className="nf-log-card">
                        <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 8 }}>
                          <LogCellButton onClick={openDetail} ariaLabel={`View attendance details for ${dayLabel}`}>
                            <div style={{ display: 'flex', alignItems: 'center', gap: 8, minWidth: 0 }}>
                              <span style={{ color: 'var(--txt)', fontWeight: 700, fontSize: 12.5 }}>{dayLabel}</span>
                              <InlineDayBadge info={info} />
                              {!!info.record?.checkInAt && (info.holidayName || info.isWeekend) && (
                                <NonWorkingDayWorkedIcon reason={info.holidayName ? 'holiday' : 'weekend'} />
                              )}
                            </div>
                          </LogCellButton>
                          <button
                            onClick={openDetail}
                            aria-label={`View full attendance details for ${dayLabel}`}
                            style={{ display: 'flex', alignItems: 'center', gap: 5, background: 'var(--raised)', border: '1px solid var(--line2)', borderRadius: 5, padding: '4px 9px', fontSize: 10.5, color: 'var(--txt)', cursor: 'pointer', fontWeight: 600, flexShrink: 0 }}
                          >
                            <Eye size={10.5} /> View
                          </button>
                        </div>
                        <LogCellButton onClick={openDetail} ariaLabel={`View punch timeline for ${dayLabel}`}>
                          <div style={{ marginTop: 8 }}>
                            <AttendanceTimeline info={info} punches={punches} punchesLoading={punchesLoading} />
                          </div>
                        </LogCellButton>
                        <div style={{ display: 'grid', gridTemplateColumns: 'repeat(2, 1fr)', gap: '2px 14px', marginTop: 10 }}>
                          <LogCellButton onClick={openDetail} ariaLabel={`View check-in and check-out for ${dayLabel}`}>
                            <div style={{ fontSize: 9.5, color: 'var(--txt-dim)', textTransform: 'uppercase', letterSpacing: '.05em' }}>Check-in / out</div>
                            <div style={{ fontSize: 12, color: 'var(--txt)', fontWeight: 600, marginTop: 2 }}>
                              {formatTime(info.record?.checkInAt ?? null) ?? dash} to {formatTime(info.record?.checkOutAt ?? null) ?? dash}
                            </div>
                          </LogCellButton>
                          <LogCellButton onClick={openDetail} ariaLabel={`View arrival status for ${dayLabel}`}>
                            <div style={{ fontSize: 9.5, color: 'var(--txt-dim)', textTransform: 'uppercase', letterSpacing: '.05em' }}>Arrival</div>
                            <div style={{ marginTop: 2 }}><ArrivalCell record={info.record} graceMinutes={config?.lateGraceMinutes} config={config} /></div>
                          </LogCellButton>
                          <LogCellButton onClick={openDetail} ariaLabel={`View effective hours for ${dayLabel}`}>
                            <div style={{ fontSize: 9.5, color: 'var(--txt-dim)', textTransform: 'uppercase', letterSpacing: '.05em' }}>Effective</div>
                            <div style={{ marginTop: 2 }}><EffectiveHoursCell metrics={metrics} /></div>
                          </LogCellButton>
                          <LogCellButton onClick={openDetail} ariaLabel={`View gross hours and break for ${dayLabel}`}>
                            <div style={{ fontSize: 9.5, color: 'var(--txt-dim)', textTransform: 'uppercase', letterSpacing: '.05em' }}>Gross · Break</div>
                            <div style={{ fontSize: 12, color: 'var(--txt)', fontWeight: 600, marginTop: 2 }}>
                              {formatDuration(metrics.grossMinutes) ?? dash}{metrics.grossMinutes != null && metrics.openSession ? ' +' : ''} · {formatDuration(metrics.breakMinutes) ?? '0m'}
                            </div>
                          </LogCellButton>
                        </div>
                      </div>
                    );
                  })}
                </div>

              {logTotalPages > 1 && (
                <div style={{ padding: '12px 14px', borderTop: '1px solid var(--line)', display: 'flex', alignItems: 'center', gap: 10, justifyContent: 'space-between', flexWrap: 'wrap' }}>
                  <span style={{ fontSize: 11.5, color: 'var(--txt-mut)' }}>
                    Showing {logPage * LOG_PAGE_SIZE + 1} to {Math.min((logPage + 1) * LOG_PAGE_SIZE, logRows.length)} of {logRows.length}
                  </span>
                  <div style={{ display: 'flex', gap: 4 }}>
                    <button
                      disabled={logPage === 0}
                      onClick={() => setLogPage((p) => p - 1)}
                      style={{ padding: '5px 10px', background: 'var(--raised)', border: '1px solid var(--line2)', borderRadius: 5, cursor: logPage === 0 ? 'not-allowed' : 'pointer', opacity: logPage === 0 ? .4 : 1, color: 'var(--txt)', display: 'flex', alignItems: 'center' }}
                    >
                      <ChevronLeft size={13} />
                    </button>
                    {Array.from({ length: Math.min(logTotalPages, 7) }, (_, i) => {
                      const p = logTotalPages <= 7 ? i : logPage <= 3 ? i : logPage >= logTotalPages - 4 ? logTotalPages - 7 + i : logPage - 3 + i;
                      return (
                        <button
                          key={p}
                          onClick={() => setLogPage(p)}
                          style={{ padding: '5px 10px', minWidth: 32, background: logPage === p ? 'var(--brand)' : 'var(--raised)', border: `1px solid ${logPage === p ? 'var(--brand)' : 'var(--line2)'}`, borderRadius: 5, cursor: 'pointer', color: logPage === p ? '#fff' : 'var(--txt)', fontSize: 11.5, fontWeight: logPage === p ? 700 : 400 }}
                        >
                          {p + 1}
                        </button>
                      );
                    })}
                    <button
                      disabled={logPage === logTotalPages - 1}
                      onClick={() => setLogPage((p) => p + 1)}
                      style={{ padding: '5px 10px', background: 'var(--raised)', border: '1px solid var(--line2)', borderRadius: 5, cursor: logPage === logTotalPages - 1 ? 'not-allowed' : 'pointer', opacity: logPage === logTotalPages - 1 ? .4 : 1, color: 'var(--txt)', display: 'flex', alignItems: 'center' }}
                    >
                      <ChevronRight size={13} />
                    </button>
                  </div>
                </div>
              )}
              </>
            )}
          </div>
        </div>
        )}

        {logsTab !== 'CALENDAR' && logsTab !== 'ATTENDANCE_LOG' && (
          <div style={{ marginTop: 14 }}>{otherTabContent}</div>
        )}
      </div>
      </div>

      {/* RIGHT column (row 2) - Attendance Health and a Shift & Rules card (the Calendar tab
          is the one calendar); Quick Actions moved up to row 1. The
          outer grid doesn't set alignItems: 'start', so this cell stretches to match the
          (usually much taller) left column's height; the inner `position: sticky` wrapper then
          pins its actual content near the top of the viewport while scrolling, instead of
          leaving a large dead gap once the uncapped Attendance Log makes the left column tall. */}
      <div style={{ minWidth: 0 }}>
      <div style={{ position: 'sticky', top: 16, display: 'flex', flexDirection: 'column', gap: 18 }}>
        <ShiftPolicyPanel config={config} holidays={holidays} />
      </div>
      </div>
    </div>

      {viewDetailsIso && (() => {
        const viewInfo = logRows.find((r) => r.iso === viewDetailsIso);
        if (!viewInfo) return null;
        return (
          <DayDetailsModal
            info={viewInfo}
            config={config}
            punches={punchesByDate.get(viewDetailsIso)}
            workedMinutesToday={workedMinutesToday}
            businessTodayIso={today?.workDate}
            webSessions={webForIso(viewDetailsIso)}
            onClose={() => setViewDetailsIso(null)}
            onRegularize={() => { setViewDetailsIso(null); setRegularizeDate(viewDetailsIso); }}
            onApplyPartialDay={() => { setViewDetailsIso(null); setPartialDayDate(viewDetailsIso); }}
          />
        );
      })()}

      {regularizeDate && (
        <RequestModal
          token={token}
          initialDate={regularizeDate}
          approvedDates={approvedRegularizationDates}
          isSuperAdmin={isSuperAdmin}
          onClose={() => setRegularizeDate(null)}
          onSaved={(r) => { setRegularizations((prev) => [r, ...prev]); setRegularizeDate(null); onRequestSaved?.(); }}
        />
      )}

      {partialDayDate && (
        <AttendanceRequestModal
          presetType="PARTIAL_DAY"
          token={token}
          initialDate={partialDayDate}
          onClose={() => setPartialDayDate(null)}
          onSaved={(r) => { setAttendanceRequests((prev) => [r, ...prev]); setPartialDayDate(null); }}
        />
      )}

      {kpiModal && (
        <KpiDetailModal
          kind={kpiModal}
          monthLabel={calendarMonthLabel(viewYear, viewMonth)}
          monthRecords={monthRecords}
          absentDays={absentDays}
          leaveHolidayEntries={leaveHolidayEntries}
          config={config}
          onClose={() => setKpiModal(null)}
        />
      )}
    </>
  );
});

// ─── Regularization (request + my requests + pending approvals) ───────────────

/** Reviewer column: current approver while pending, who decided it once resolved. */
function ReviewerCell({ r }: { r: RegularizationRecord }) {
  if (r.status === 'PENDING') {
    return (
      <>
        <div style={{ fontSize: 10, color: 'var(--txt-dim)' }}>Current Approver</div>
        {r.assignedApproverName ?? dash}
      </>
    );
  }
  if (r.status === 'PARTIALLY_APPROVED') {
    return (
      <>
        <div style={{ fontSize: 10, color: 'var(--txt-dim)' }}>Manager Approved · Awaiting HR/Super Admin</div>
        {r.approvedByName ?? dash}
      </>
    );
  }
  return (
    <>
      <div style={{ fontSize: 10, color: 'var(--txt-dim)' }}>{r.status === 'APPROVED' ? 'Approved By' : 'Rejected By'}</div>
      {r.reviewedByName ?? dash}
    </>
  );
}

function MonthGroupHeading({ monthKey }: { monthKey: string }) {
  return (
    <div style={{ fontSize: 11, fontWeight: 700, color: 'var(--txt-dim)', margin: '12px 0 6px', textTransform: 'uppercase', letterSpacing: '.06em' }}>
      {monthLabel(monthKey)}
    </div>
  );
}

// ─── Status tabs (reusable) ─────────────────────────────────────────────────────
// Generic single-select tab strip. Used by Pending Approvals for its All/Pending/Approved/
// Rejected status filter - deliberately generic (not hardcoded to status) so any future
// single-select category filter elsewhere on this page can reuse it as-is.
type StatusFilterValue = 'ALL' | 'PENDING' | 'PARTIALLY_APPROVED' | 'APPROVED' | 'REJECTED';

const STATUS_FILTER_TABS: { value: StatusFilterValue; label: string }[] = [
  { value: 'ALL', label: 'All' },
  { value: 'PENDING', label: 'Pending' },
  { value: 'PARTIALLY_APPROVED', label: 'Partially Approved' },
  { value: 'APPROVED', label: 'Approved' },
  { value: 'REJECTED', label: 'Rejected' },
];

function FilterTabs<T extends string>({ value, options, onChange, ariaLabel }: {
  value: T; options: { value: T; label: string }[]; onChange: (next: T) => void; ariaLabel?: string;
}) {
  return <ChipGroup options={options.map(o => ({ key: o.value, label: o.label }))} value={value} onChange={onChange} ariaLabel={ariaLabel} />;
}

// ─── My Requests month filter ──────────────────────────────────────────────────
// The only filter on My Requests (Employee, Manager, HR alike) - defaults to "All Months"
// so every request is visible until the user narrows it down.
const ALL_MONTHS_VALUE = 'ALL';

function MonthFilter({ month, onChange }: { month: string; onChange: (v: string) => void }) {
  return (
    <label style={{ display: 'flex', alignItems: 'center', gap: 7, fontSize: 11, color: 'var(--txt-dim)' }}>
      Month
      <select value={month} onChange={(e) => onChange(e.target.value)} style={dateInputStyle}>
        <option value={ALL_MONTHS_VALUE}>All Months</option>
        {MONTH_NAMES.map((name, i) => (
          <option key={name} value={String(i + 1).padStart(2, '0')}>{name}</option>
        ))}
      </select>
    </label>
  );
}

export interface RegularizationSectionHandle {
  openNewRequest: () => void;
}

const RegularizationSection = forwardRef<RegularizationSectionHandle, { token: string; canApprove: boolean; isSuperAdmin: boolean; canViewAuditTrail: boolean; isManager: boolean; isPreview?: boolean }>(
  function RegularizationSection({ token, canApprove, isSuperAdmin, canViewAuditTrail, isManager, isPreview = false }, ref) {
  const { showToast } = useToast();
  const { formatTime, formatDuration } = useTimeFormat();
  const [myRequests, setMyRequests] = useState<RegularizationRecord[]>([]);
  const [pending, setPending] = useState<RegularizationRecord[]>([]);
  const [loading, setLoading] = useState(true);
  const [showRequest, setShowRequest] = useState(false);
  const [editing, setEditing] = useState<RegularizationRecord | null>(null);
  const [rejecting, setRejecting] = useState<RegularizationRecord | null>(null);
  const [approving, setApproving] = useState<RegularizationRecord | null>(null);
  const [viewing, setViewing] = useState<RegularizationRecord | null>(null);
  const [selectedIds, setSelectedIds] = useState<Set<string>>(new Set());
  const [bulkConfirm, setBulkConfirm] = useState<'APPROVE' | 'REJECT' | null>(null);

  const loadAll = useCallback(() => {
    if (isPreview) {
      const d = previewRegularizations();
      setMyRequests(d.mine);
      if (canApprove) setPending(d.forApprover);
      setLoading(false);
      return Promise.resolve();
    }
    const calls: Promise<unknown>[] = [regularizationApi.mine(token).then(setMyRequests)];
    // Every status the reviewer can see (not just PENDING) - the All/Pending/Approved/Rejected
    // tabs below filter this same list client-side, so Approved/Rejected history is visible too.
    if (canApprove) calls.push(regularizationApi.forApprover(token).then(setPending));
    return Promise.all(calls)
      .catch((err) => showToast('error', err instanceof Error ? err.message : 'Failed to load regularization requests'))
      .finally(() => setLoading(false));
  }, [token, canApprove, showToast, isPreview]);

  useEffect(() => { loadAll(); }, [loadAll]);

  // My Requests: the only filter is Month, defaulting to "All Months" (every request visible
  // until narrowed). No status tabs here - those live on Pending Approvals instead.
  const [selectedMonth, setSelectedMonth] = useState(ALL_MONTHS_VALUE);
  const filteredMyRequests = useMemo(
    () => selectedMonth === ALL_MONTHS_VALUE
      ? myRequests
      : myRequests.filter((r) => r.attendanceDate.slice(5, 7) === selectedMonth),
    [myRequests, selectedMonth],
  );
  const myRequestMonths = useMemo(() => groupByMonth(filteredMyRequests), [filteredMyRequests]);

  // Pending Approvals: status tabs (All/Pending/Approved/Rejected), defaulting to Pending to
  // match the screen's pre-existing default view. Sourced from /for-approver (every status the
  // reviewer can see), not /pending (PENDING-only) - see loadAll below.
  const [approvalStatusFilter, setApprovalStatusFilter] = useState<StatusFilterValue>('PENDING');
  const filteredPending = useMemo(
    () => approvalStatusFilter === 'ALL' ? pending : pending.filter((r) => r.status === approvalStatusFilter),
    [pending, approvalStatusFilter],
  );
  // Flat, newest-first (not grouped into one table per month - see date picker/pagination
  // below instead) - same sort groupByMonth used internally, just without the month buckets.
  const sortedPending = useMemo(
    () => [...filteredPending].sort((a, b) => b.attendanceDate.localeCompare(a.attendanceDate)),
    [filteredPending],
  );
  // Selections don't carry across an unrelated filter change - avoids acting on a row the
  // user can no longer see.
  useEffect(() => { setSelectedIds(new Set()); }, [approvalStatusFilter]);
  const approvedDates = useMemo(
    () => new Set(myRequests.filter((r) => r.status === 'APPROVED').map((r) => r.attendanceDate)),
    [myRequests],
  );

  // Pending Approvals: date filter + pagination. Empty string = no date filter (every date,
  // paginated 10 at a time, newest first). Picking a date restricts the table to exactly that
  // date's records - ONEHR bug report: this used to only "jump" pagination to the nearest page
  // on or before the picked date without actually filtering, so a table visibly headed by a
  // date picker still showed a mix of surrounding dates.
  const APPROVALS_PAGE_SIZE = 10;
  const [approvalsPage, setApprovalsPage] = useState(0);
  const [approvalsPickedIso, setApprovalsPickedIso] = useState('');
  const datedFilteredPending = useMemo(
    () => filterByAttendanceDate(sortedPending, approvalsPickedIso),
    [sortedPending, approvalsPickedIso],
  );
  useEffect(() => { setApprovalsPage(0); }, [datedFilteredPending]);
  const approvalsTotalPages = Math.ceil(datedFilteredPending.length / APPROVALS_PAGE_SIZE);
  const approvalsPaged = datedFilteredPending.slice(approvalsPage * APPROVALS_PAGE_SIZE, (approvalsPage + 1) * APPROVALS_PAGE_SIZE);
  // Same rule as Leave history: the Actions column only exists when a row on this page can be acted on.
  // HR Revert: a regularization approval (attendance:REVERT) or a rejection recalled to Pending (approvals:REVERT).
  const revertIds = isPreview ? [] : approvalsPaged.map(r => r.id);
  const regApprovalRevert = useRecordRevert('attendance', 'REGULARIZATION', revertIds, () => { void loadAll(); });
  const regRejectionRecall = useRecordRevert('approvals', 'REGULARIZATION_REQUEST', revertIds, () => { void loadAll(); });
  const revertableRow = (id: string) => regApprovalRevert.has(id) || regRejectionRecall.has(id);
  const approvalsHaveActions = approvalsPaged.some(r => isActionableRequest(r, isManager) || revertableRow(r.id));

  // Exposed to the page header's "Request Regularization" button - opens the exact same
  // create-mode modal the section's own flow uses.
  useImperativeHandle(ref, () => ({
    openNewRequest: () => { setEditing(null); setShowRequest(true); },
  }), []);

  return (
    <div style={{ display: 'flex', flexDirection: 'column', gap: 24 }}>
      <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', flexWrap: 'wrap', gap: 10 }}>
        <SectionHeading title="Attendance Regularization" hint="Request corrections for missed or incorrect punches." />
        {canViewAuditTrail && (
          <Link to="/attendance/regularization/all" style={{ display: 'flex', alignItems: 'center', gap: 6, background: 'var(--raised)', color: 'var(--txt-mut)', border: '1px solid var(--line2)', borderRadius: 7, padding: '8px 14px', fontSize: 12, fontWeight: 600, textDecoration: 'none' }}>
            <ShieldCheck size={13} /> View All & Audit Trail
          </Link>
        )}
      </div>

      {/* My Regularization Requests - month filter only, grouped by month within that filter */}
      <div>
        <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', flexWrap: 'wrap', gap: 10, marginBottom: 10 }}>
          <SectionHeading title="My Requests" />
          <MonthFilter month={selectedMonth} onChange={setSelectedMonth} />
        </div>
        {loading ? (
          <div style={{ ...panelStyle, padding: 28, textAlign: 'center', color: 'var(--txt-dim)', fontSize: 12 }}>Loading…</div>
        ) : myRequests.length === 0 ? (
          <div style={{ ...panelStyle, padding: 28, textAlign: 'center', color: 'var(--txt-dim)', fontSize: 12 }}>No requests submitted yet.</div>
        ) : filteredMyRequests.length === 0 ? (
          <div style={{ ...panelStyle, padding: 28, textAlign: 'center', color: 'var(--txt-dim)', fontSize: 12 }}>
            No requests found for {MONTH_NAMES[parseInt(selectedMonth, 10) - 1]}.
          </div>
        ) : (
          myRequestMonths.map(([monthKey, rows]) => (
            <div key={monthKey}>
              <MonthGroupHeading monthKey={monthKey} />
              <div style={panelStyle}>
                <div className="nf-req-wrap" style={{ overflowX: 'auto' }}>
                  <table className="nf-req-table" style={reqTableStyle}>
                    <ReqColGroup widths={['13%', '11%', '9%', '16%', '14%', '14%', '13%', '10%']} />
                    <thead><tr>{['Date', 'Requested In / Out', 'Total Hours', 'Reason', 'Status', 'Approver / Reviewer', 'Comments', 'Action'].map(h => <th key={h} style={reqThStyle}>{h}</th>)}</tr></thead>
                    <tbody>
                      {rows.map(r => (
                        <tr key={r.id} onClick={() => setViewing(r)} style={{ cursor: 'pointer' }}>
                          <td data-label="Date" style={{ ...reqTdStyle, color: 'var(--txt)', fontWeight: 600 }}>{r.attendanceDate}</td>
                          {/* In / Out stacked in one cell - same pattern as the Attendance Log's "In / Out" column. */}
                          <td data-label="Requested In / Out" style={reqTdStyle}>
                            <div>{formatTime(r.requestedCheckIn) ?? dash}</div>
                            <div style={{ color: 'var(--txt-dim)', marginTop: 2 }}>{formatTime(r.requestedCheckOut) ?? dash}</div>
                          </td>
                          <td data-label="Total Hours" style={reqTdStyle}>{formatDuration(r.totalMinutes) ?? dash}</td>
                          <td data-label="Reason" style={reqTdStyle}><TruncatedText text={r.reason} /></td>
                          <td data-label="Status" style={reqTdStyle}><RegularizationStatusPill status={r.status} /></td>
                          <td data-label="Approver / Reviewer" style={reqTdStyle}><ReviewerCell r={r} /></td>
                          <td data-label="Comments" style={reqTdStyle}><TruncatedText text={r.reviewComment} /></td>
                          <td data-label="Action" style={reqTdStyle}>
                            {r.status === 'PENDING' && (
                              <button
                                onClick={(e) => { e.stopPropagation(); setEditing(r); }}
                                title="Edit"
                                style={{ display: 'flex', alignItems: 'center', gap: 4, background: 'var(--raised)', border: '1px solid var(--line2)', borderRadius: 5, padding: '4px 8px', fontSize: 11, color: 'var(--txt-mut)', cursor: 'pointer' }}
                              >
                                <Pencil size={11} /> Edit
                              </button>
                            )}
                          </td>
                        </tr>
                      ))}
                    </tbody>
                  </table>
                </div>
              </div>
            </div>
          ))
        )}
      </div>

      {/* Pending Approvals - Manager / HR Admin / Super Admin only. Flat, newest-first list with
          a date picker (jumps to whichever page holds the nearest request on/before that date)
          and pagination, instead of one table stacked per month. Status tabs filter across
          every status the reviewer can see (not just PENDING). */}
      {canApprove && (
        <div>
          <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', flexWrap: 'wrap', gap: 10, marginBottom: 10 }}>
            <SectionHeading title="Pending Approvals" />
            <div style={{ display: 'flex', alignItems: 'center', gap: 14, flexWrap: 'wrap' }}>
              <label style={{ display: 'flex', alignItems: 'center', gap: 8, fontSize: 11.5, color: 'var(--txt-mut)' }}>
                Date
                <input
                  type="date" onClick={openPicker}
                  value={approvalsPickedIso}
                  onChange={(e) => setApprovalsPickedIso(e.target.value)}
                  style={{ background: 'var(--raised)', border: '1px solid var(--line2)', borderRadius: 6, padding: '6px 9px', color: 'var(--txt)', fontSize: 12 }}
                />
                {approvalsPickedIso && (
                  <button
                    onClick={() => setApprovalsPickedIso('')}
                    title="Clear date filter"
                    style={{ background: 'none', border: 'none', color: 'var(--txt-dim)', cursor: 'pointer', padding: 0, fontSize: 12 }}
                  >
                    ✕
                  </button>
                )}
              </label>
              <FilterTabs value={approvalStatusFilter} options={STATUS_FILTER_TABS} onChange={setApprovalStatusFilter} ariaLabel="Status filter" />
            </div>
          </div>
          {selectedIds.size > 0 && (
            <div style={{ display: 'flex', alignItems: 'center', gap: 9, marginBottom: 10, background: 'var(--raised)', border: '1px solid var(--line2)', borderRadius: 7, padding: '7px 13px' }}>
              <span style={{ fontSize: 12, color: 'var(--txt-mut)', fontWeight: 600 }}>{selectedIds.size} selected</span>
              <button onClick={() => setBulkConfirm('APPROVE')} style={{ background: 'rgba(47,182,124,.1)', border: '1px solid rgba(47,182,124,.25)', borderRadius: 5, padding: '5px 0', width: 100, textAlign: 'center', fontSize: 11, fontWeight: 600, color: '#2FB67C', cursor: 'pointer' }}>Bulk Approve</button>
              <button onClick={() => setBulkConfirm('REJECT')} style={{ background: 'rgba(228,55,61,.1)', border: '1px solid rgba(228,55,61,.25)', borderRadius: 5, padding: '5px 0', width: 100, textAlign: 'center', fontSize: 11, fontWeight: 600, color: '#E4373D', cursor: 'pointer' }}>Bulk Reject</button>
              <button onClick={() => setSelectedIds(new Set())} style={{ background: 'none', border: 'none', color: 'var(--txt-dim)', fontSize: 11, cursor: 'pointer', marginLeft: 'auto' }}>Clear selection</button>
            </div>
          )}
          {pending.length === 0 ? (
            <div style={{ ...panelStyle, padding: 28, textAlign: 'center', color: 'var(--txt-dim)', fontSize: 12 }}>No requests to review yet.</div>
          ) : filteredPending.length === 0 ? (
            <div style={{ ...panelStyle, padding: 28, textAlign: 'center', color: 'var(--txt-dim)', fontSize: 12 }}>
              No {STATUS_FILTER_TABS.find((t) => t.value === approvalStatusFilter)?.label.toLowerCase()} requests.
            </div>
          ) : datedFilteredPending.length === 0 ? (
            <div style={{ ...panelStyle, padding: 28, textAlign: 'center', color: 'var(--txt-dim)', fontSize: 12 }}>
              No {STATUS_FILTER_TABS.find((t) => t.value === approvalStatusFilter)?.label.toLowerCase()} requests for {approvalsPickedIso}.
            </div>
          ) : (() => {
            // Select-all is scoped to the current page, same as any other paginated table's
            // header checkbox - not every filtered row across every page.
            const selectableIds = approvalsPaged.filter(r => isActionableRequest(r, isManager)).map(r => r.id);
            const allSelected = selectableIds.length > 0 && selectableIds.every(id => selectedIds.has(id));
            const someSelected = !allSelected && selectableIds.some(id => selectedIds.has(id));
            return (
            <div style={panelStyle}>
              <div className="nf-req-wrap" style={{ overflowX: 'auto' }}>
                <table className="nf-req-table" style={reqTableStyle}>
                  <ReqColGroup widths={['5%', '16%', '12%', '10%', '9%', '11%', '14%', '12%', '11%']} />
                  <thead>
                    <tr>
                      <th className="nf-req-select" style={reqThStyle}>
                        {selectableIds.length > 0 && (
                          <input
                            type="checkbox"
                            checked={allSelected}
                            ref={el => { if (el) el.indeterminate = someSelected; }}
                            onChange={() => setSelectedIds(prev => {
                              const next = new Set(prev);
                              if (allSelected) selectableIds.forEach(id => next.delete(id));
                              else selectableIds.forEach(id => next.add(id));
                              return next;
                            })}
                          />
                        )}
                      </th>
                      {['Employee', 'Date', 'Requested In / Out', 'Total Hours', 'Reason', 'Status', 'Reviewer', ...(approvalsHaveActions ? ['Actions'] : [])].map(h => <th key={h} style={reqThStyle}>{h}</th>)}
                    </tr>
                  </thead>
                  <tbody>
                    {approvalsPaged.map(r => (
                      <tr key={r.id} onClick={() => setViewing(r)} style={{ cursor: 'pointer' }}>
                        <td className="nf-req-select" data-label="" style={reqTdStyle} onClick={e => e.stopPropagation()}>
                          {isActionableRequest(r, isManager) && (
                            <input
                              type="checkbox"
                              checked={selectedIds.has(r.id)}
                              onChange={() => setSelectedIds(prev => {
                                const next = new Set(prev);
                                if (next.has(r.id)) next.delete(r.id); else next.add(r.id);
                                return next;
                              })}
                            />
                          )}
                        </td>
                        <td data-label="Employee" style={reqTdStyle}>
                          <PersonCellById userId={r.employeeUserId} name={r.employeeName} extra={r.employeeEmail} />
                        </td>
                        <td data-label="Date" style={reqTdStyle}>{r.attendanceDate}</td>
                        <td data-label="Requested In / Out" style={reqTdStyle}>
                          <div>{formatTime(r.requestedCheckIn) ?? dash}</div>
                          <div style={{ color: 'var(--txt-dim)', marginTop: 2 }}>{formatTime(r.requestedCheckOut) ?? dash}</div>
                        </td>
                        <td data-label="Total Hours" style={reqTdStyle}>{formatDuration(r.totalMinutes) ?? dash}</td>
                        <td data-label="Reason" style={reqTdStyle}><TruncatedText text={r.reason} /></td>
                        <td data-label="Status" style={reqTdStyle}><RegularizationStatusPill status={r.status} /></td>
                        <td data-label="Reviewer" style={reqTdStyle}><ReviewerCell r={r} /></td>
                        {approvalsHaveActions && <td data-label="Actions" style={reqTdStyle}>
                          {revertableRow(r.id) ? (
                            <div style={{ display: 'flex', flexWrap: 'wrap', gap: 6 }} onClick={e => e.stopPropagation()}>
                              {regApprovalRevert.has(r.id) && <button onClick={() => regApprovalRevert.open(r.id, `${r.employeeName} · ${r.attendanceDate}`)} style={{ background: 'transparent', border: '1px solid var(--line2)', borderRadius: 5, padding: '4px 0', width: 76, textAlign: 'center', fontSize: 10.5, color: 'var(--txt)', cursor: 'pointer' }}>Revert…</button>}
                              {regRejectionRecall.has(r.id) && <button onClick={() => regRejectionRecall.open(r.id, `${r.employeeName} · ${r.attendanceDate}`)} style={{ background: 'transparent', border: '1px solid var(--line2)', borderRadius: 5, padding: '4px 0', width: 76, textAlign: 'center', fontSize: 10.5, color: 'var(--txt)', cursor: 'pointer' }}>Recall…</button>}
                            </div>
                          ) : isActionableRequest(r, isManager) ? (
                            <div style={{ display: 'flex', flexWrap: 'wrap', gap: 6 }} onClick={e => e.stopPropagation()}>
                              <button onClick={() => setApproving(r)} style={{ background: 'rgba(47,182,124,.1)', border: '1px solid rgba(47,182,124,.25)', borderRadius: 5, padding: '4px 0', width: 76, textAlign: 'center', fontSize: 10.5, color: '#2FB67C', cursor: 'pointer' }}>Approve</button>
                              <button onClick={() => setRejecting(r)} style={{ background: 'rgba(228,55,61,.1)', border: '1px solid rgba(228,55,61,.25)', borderRadius: 5, padding: '4px 0', width: 76, textAlign: 'center', fontSize: 10.5, color: '#E4373D', cursor: 'pointer' }}>Reject</button>
                            </div>
                          ) : dash}
                        </td>}
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>

              {approvalsTotalPages > 1 && (
                <div style={{ padding: '12px 14px', borderTop: '1px solid var(--line)', display: 'flex', alignItems: 'center', gap: 10, justifyContent: 'space-between', flexWrap: 'wrap' }}>
                  <span style={{ fontSize: 11.5, color: 'var(--txt-mut)' }}>
                    Showing {approvalsPage * APPROVALS_PAGE_SIZE + 1} to {Math.min((approvalsPage + 1) * APPROVALS_PAGE_SIZE, sortedPending.length)} of {sortedPending.length}
                  </span>
                  <div style={{ display: 'flex', gap: 4 }}>
                    <button
                      disabled={approvalsPage === 0}
                      onClick={() => setApprovalsPage((p) => p - 1)}
                      style={{ padding: '5px 10px', background: 'var(--raised)', border: '1px solid var(--line2)', borderRadius: 5, cursor: approvalsPage === 0 ? 'not-allowed' : 'pointer', opacity: approvalsPage === 0 ? .4 : 1, color: 'var(--txt)', display: 'flex', alignItems: 'center' }}
                    >
                      <ChevronLeft size={13} />
                    </button>
                    {Array.from({ length: Math.min(approvalsTotalPages, 7) }, (_, i) => {
                      const p = approvalsTotalPages <= 7 ? i : approvalsPage <= 3 ? i : approvalsPage >= approvalsTotalPages - 4 ? approvalsTotalPages - 7 + i : approvalsPage - 3 + i;
                      return (
                        <button
                          key={p}
                          onClick={() => setApprovalsPage(p)}
                          style={{ padding: '5px 10px', minWidth: 32, background: approvalsPage === p ? 'var(--brand)' : 'var(--raised)', border: `1px solid ${approvalsPage === p ? 'var(--brand)' : 'var(--line2)'}`, borderRadius: 5, cursor: 'pointer', color: approvalsPage === p ? '#fff' : 'var(--txt)', fontSize: 11.5, fontWeight: approvalsPage === p ? 700 : 400 }}
                        >
                          {p + 1}
                        </button>
                      );
                    })}
                    <button
                      disabled={approvalsPage === approvalsTotalPages - 1}
                      onClick={() => setApprovalsPage((p) => p + 1)}
                      style={{ padding: '5px 10px', background: 'var(--raised)', border: '1px solid var(--line2)', borderRadius: 5, cursor: approvalsPage === approvalsTotalPages - 1 ? 'not-allowed' : 'pointer', opacity: approvalsPage === approvalsTotalPages - 1 ? .4 : 1, color: 'var(--txt)', display: 'flex', alignItems: 'center' }}
                    >
                      <ChevronRight size={13} />
                    </button>
                  </div>
                </div>
              )}
            </div>
            );
          })()}
        </div>
      )}
      {bulkConfirm && (
        <BulkActionModal
          action={bulkConfirm}
          ids={[...selectedIds]}
          token={token}
          onClose={() => setBulkConfirm(null)}
          onDone={() => { setSelectedIds(new Set()); loadAll(); }}
        />
      )}

      {showRequest && (
        <RequestModal token={token} approvedDates={approvedDates} isSuperAdmin={isSuperAdmin} onClose={() => setShowRequest(false)} onSaved={r => setMyRequests(prev => [r, ...prev])} />
      )}
      {editing && (
        <RequestModal
          token={token}
          editing={editing}
          approvedDates={approvedDates}
          isSuperAdmin={isSuperAdmin}
          onClose={() => setEditing(null)}
          onSaved={updated => setMyRequests(prev => prev.map(r => (r.id === updated.id ? updated : r)))}
        />
      )}
      {regApprovalRevert.modal}
      {regRejectionRecall.modal}
      {approving && (
        <ConfirmApproveModal
          request={approving}
          token={token}
          onClose={() => setApproving(null)}
          onApproved={updated => setPending(prev => prev.map(r => (r.id === updated.id ? updated : r)))}
        />
      )}
      {rejecting && (
        <RejectModal
          request={rejecting}
          token={token}
          onClose={() => setRejecting(null)}
          onRejected={updated => setPending(prev => prev.map(r => (r.id === updated.id ? updated : r)))}
        />
      )}
      {viewing && (
        <RequestDetailsModal request={viewing} onClose={() => setViewing(null)} />
      )}
    </div>
  );
});

// ─── WFH / Partial Day requests - single-stage approval (no PARTIALLY_APPROVED stage, no
// bulk actions), mirroring WebClockInService's simpler flow rather than Regularization's
// two-stage one. See AttendanceRequestService for why. ──────────────────────────
function AttendanceRequestsSection({ token, canApprove, isPreview = false }: { token: string; canApprove: boolean; isPreview?: boolean }) {
  const { showToast } = useToast();
  const { formatDuration } = useTimeFormat();
  const [myRequests, setMyRequests] = useState<AttendanceRequestRecord[]>([]);
  const [pending, setPending] = useState<AttendanceRequestRecord[]>([]);
  const [loading, setLoading] = useState(true);
  const [showRequest, setShowRequest] = useState(false);
  const [month, setMonth] = useState(ALL_MONTHS_VALUE);
  // WFH's own "View Request" drawer (Keka-style). A "group" is a groupWfhRequests() batch: one
  // decision here applies to every date in that batch, since the drawer displays the whole range
  // as one row.
  const [wfhDrawer, setWfhDrawer] = useState<{ group: AttendanceRequestRecord[]; mode: 'VIEW' | 'APPROVE' | 'REJECT' } | null>(null);
  const [wfhComment, setWfhComment] = useState('');
  const [wfhSubmitting, setWfhSubmitting] = useState(false);
  // Same "View Request" drawer pattern for a single Partial Day record - no grouping, since
  // unlike WFH a Partial Day request is never split across dates.
  const [partialDayDrawer, setPartialDayDrawer] = useState<{ request: AttendanceRequestRecord; mode: 'VIEW' | 'APPROVE' | 'REJECT' } | null>(null);
  const [partialDayComment, setPartialDayComment] = useState('');
  const [partialDaySubmitting, setPartialDaySubmitting] = useState(false);

  const loadAll = useCallback(() => {
    if (isPreview) {
      const d = previewAttendanceRequests();
      setMyRequests(d.mine);
      if (canApprove) setPending(d.pending);
      setLoading(false);
      return Promise.resolve();
    }
    const calls: Promise<unknown>[] = [attendanceRequestApi.mine(token).then(setMyRequests)];
    if (canApprove) calls.push(attendanceRequestApi.pending(token).then(setPending));
    return Promise.all(calls)
      .catch((err) => showToast('error', err instanceof Error ? err.message : 'Failed to load attendance requests'))
      .finally(() => setLoading(false));
  }, [token, canApprove, showToast, isPreview]);

  useEffect(() => { loadAll(); }, [loadAll]);

  const filteredMyRequests = useMemo(
    () => month === ALL_MONTHS_VALUE ? myRequests : myRequests.filter((r) => r.requestDate.slice(5, 7) === month),
    [myRequests, month],
  );

  function closePartialDayDrawer() { setPartialDayDrawer(null); setPartialDayComment(''); }

  async function handleActPartialDay() {
    if (!partialDayDrawer || partialDayDrawer.mode === 'VIEW') return;
    if (partialDayDrawer.mode === 'REJECT' && !partialDayComment.trim()) { showToast('error', 'A comment is required when rejecting'); return; }
    setPartialDaySubmitting(true);
    try {
      const updated = partialDayDrawer.mode === 'APPROVE'
        ? await attendanceRequestApi.approve(partialDayDrawer.request.id, token, partialDayComment.trim() || undefined)
        : await attendanceRequestApi.reject(partialDayDrawer.request.id, partialDayComment.trim(), token);
      setPending((prev) => prev.filter((r) => r.id !== updated.id));
      showToast('success', partialDayDrawer.mode === 'APPROVE' ? 'Request approved' : 'Request rejected');
      closePartialDayDrawer();
    } catch (err) {
      showToast('error', err instanceof Error ? err.message : 'Action failed');
    } finally {
      setPartialDaySubmitting(false);
    }
  }

  function closeWfhDrawer() { setWfhDrawer(null); setWfhComment(''); }

  /** Approves/rejects every date in the group sequentially - there's no single backend id for a
   * multi-day WFH batch (see groupWfhRequests), so one drawer decision fans out to one API call
   * per date it covers. */
  async function handleActWfh() {
    if (!wfhDrawer || wfhDrawer.mode === 'VIEW') return;
    if (wfhDrawer.mode === 'REJECT' && !wfhComment.trim()) { showToast('error', 'A comment is required when rejecting'); return; }
    setWfhSubmitting(true);
    try {
      const ids = wfhDrawer.group.map((r) => r.id);
      for (const id of ids) {
        if (wfhDrawer.mode === 'APPROVE') await attendanceRequestApi.approve(id, token, wfhComment.trim() || undefined);
        else await attendanceRequestApi.reject(id, wfhComment.trim(), token);
      }
      setPending((prev) => prev.filter((r) => !ids.includes(r.id)));
      showToast('success', wfhDrawer.mode === 'APPROVE' ? 'Request approved' : 'Request rejected');
      closeWfhDrawer();
    } catch (err) {
      showToast('error', err instanceof Error ? err.message : 'Action failed');
    } finally {
      setWfhSubmitting(false);
    }
  }

  function partialDayModeLabel(r: AttendanceRequestRecord) {
    return PARTIAL_DAY_MODE_OPTIONS.find((o) => o.value === r.partialDayMode)?.label ?? dash;
  }

  /**
   * One WFH submission is stored as a row per working date. Rows of a multi-day request share a request group id, so
   * a range that crosses a weekly off or a holiday still shows as ONE entry; older rows without one are grouped by
   * back-to-back dates, reason and time (see utils/wfhGroups). Display only: every date keeps its own approve or reject.
   */
  function groupWfhRequests(rows: AttendanceRequestRecord[]): AttendanceRequestRecord[][] {
    return groupWfhRequestRows(rows);
  }

  /** A group is APPROVED/REJECTED only once every date in it agrees - any date still PENDING
   * means the whole visual row still needs action, matching how Next Approver is shown below. */
  function wfhGroupStatus(group: AttendanceRequestRecord[]): string {
    return wfhGroupStatusOf(group);
  }

  function wfhGroupLastAction(group: AttendanceRequestRecord[]): AttendanceRequestRecord | null {
    const decided = group.filter((r) => r.reviewedByName && r.reviewedAt);
    if (!decided.length) return null;
    return decided.reduce((a, b) => (a.reviewedAt! > b.reviewedAt! ? a : b));
  }

  /** "25 Jun - 26 Jun • 2 Days" for a batch, "28 Aug • 1 Day" for a single date. */
  function formatWfhRange(group: AttendanceRequestRecord[]): string {
    const days = group.length;
    const span = days > 1 ? `${formatShortDay(group[0].requestDate)} to ${formatShortDay(group[days - 1].requestDate)}` : formatShortDay(group[0].requestDate);
    return `${span} • ${wfhDaysText(group)}`;
  }

  function renderWfhTable(rows: AttendanceRequestRecord[], showActions: boolean) {
    const groups = groupWfhRequests(rows);
    return (
      <div style={panelStyle}>
        {groups.length === 0 ? (
          <div style={{ padding: 28, textAlign: 'center', color: 'var(--txt-dim)', fontSize: 12 }}>Nothing to show.</div>
        ) : (
          <div className="nf-req-wrap" style={{ overflowX: 'auto' }}>
            <table className="nf-req-table" style={reqTableStyle}>
              <ReqColGroup widths={showActions
                ? ['15%', '9%', '7.5%', '9.5%', '8.5%', '10%', '10%', '10%', '20.5%']
                : ['16%', '11%', '12%', '13%', '12%', '11%', '11%', '14%']} />
              <thead>
                {/* Employee only shown for Pending Approvals (showActions) - see renderPartialDayTable. */}
                <tr>{[...(showActions ? ['Employee'] : []), 'Date', 'Request Type', 'Requested On', 'Reason', 'Status', 'Last Action By', 'Next Approver', 'Actions'].map((h) => <th key={h} style={reqThStyle}>{h}</th>)}</tr>
              </thead>
              <tbody>
                {groups.map((group) => {
                  const first = group[0];
                  const status = wfhGroupStatus(group);
                  const lastAction = wfhGroupLastAction(group);
                  // Only worth showing if there's still someone left to act, and it isn't just
                  // repeating the name already shown in Last Action By (a batch can be PENDING
                  // overall while some of its dates are already decided by that same approver).
                  const nextApprover = status === 'PENDING' && first.assignedApproverName !== lastAction?.reviewedByName
                    ? (first.assignedApproverName ?? dash)
                    : dash;
                  return (
                    <tr key={first.id}>
                      {showActions && <td data-label="Employee" style={reqTdStyle}><PersonCellById userId={first.employeeUserId} name={first.employeeName} /></td>}
                      <td data-label="Date" style={{ ...reqTdStyle, color: 'var(--txt)', fontWeight: 600 }}>
                        <div style={{ display: 'flex', alignItems: 'center', gap: 6 }}>
                          <Home size={13} style={{ color: 'var(--brand)', flexShrink: 0 }} />
                          <span>{formatWfhRange(group)}</span>
                        </div>
                      </td>
                      <td data-label="Request Type" style={reqTdStyle}>Work From Home</td>
                      <td data-label="Requested On" style={reqTdStyle}>
                        <div>{formatDay(first.createdAt.slice(0, 10))}</div>
                        <div style={{ fontSize: 10, color: 'var(--txt-dim)' }}>by {first.employeeName}</div>
                      </td>
                      <td data-label="Reason" style={reqTdStyle}><TruncatedText text={first.reason} /></td>
                      <td data-label="Status" style={reqTdStyle}><RegularizationStatusPill status={status} /></td>
                      <td data-label="Last Action By" style={reqTdStyle}>
                        {lastAction ? (
                          <>
                            {lastAction.reviewedByName}
                            <div style={{ fontSize: 10, color: 'var(--txt-dim)' }}>on {formatShortDay(lastAction.reviewedAt!.slice(0, 10))}</div>
                          </>
                        ) : dash}
                      </td>
                      <td data-label="Next Approver" style={reqTdStyle}>{nextApprover}</td>
                      <td data-label="Actions" style={reqTdStyle}>
                        <WfhActionMenu
                          group={group}
                          canApprove={showActions && canApprove}
                          onView={() => setWfhDrawer({ group, mode: 'VIEW' })}
                          onApprove={() => setWfhDrawer({ group, mode: 'APPROVE' })}
                          onReject={() => setWfhDrawer({ group, mode: 'REJECT' })}
                        />
                      </td>
                    </tr>
                  );
                })}
              </tbody>
            </table>
          </div>
        )}
      </div>
    );
  }

  function renderPartialDayTable(rows: AttendanceRequestRecord[], showActions: boolean) {
    return (
      <div style={panelStyle}>
        {rows.length === 0 ? (
          <div style={{ padding: 28, textAlign: 'center', color: 'var(--txt-dim)', fontSize: 12 }}>Nothing to show.</div>
        ) : (
          <div className="nf-req-wrap" style={{ overflowX: 'auto' }}>
            <table className="nf-req-table" style={reqTableStyle}>
              <ReqColGroup widths={showActions
                ? ['16%', '12%', '10%', '8%', '10%', '10%', '11%', '23%']
                : ['17%', '13%', '9%', '18%', '14%', '13%', '16%']} />
              <thead>
                {/* Employee only shown for Pending Approvals (showActions) - in "My Requests"
                    every row is the viewer's own, so the name would be redundant. Mirrors
                    RegularizationSection's own Employee column, shown only in its reviewer-facing
                    Pending Approvals table for the same reason. The Actions column, unlike
                    Employee, is unconditional - every row (own or pending-approval) can at least
                    be viewed, matching renderWfhTable. */}
                <tr>{[...(showActions ? ['Employee'] : []), 'Date', 'Mode', 'Hours', 'Reason', 'Approver', 'Status', 'Actions'].map((h) => <th key={h} style={reqThStyle}>{h}</th>)}</tr>
              </thead>
              <tbody>
                {rows.map((r) => (
                  <tr key={r.id}>
                    {showActions && <td data-label="Employee" style={reqTdStyle}><PersonCellById userId={r.employeeUserId} name={r.employeeName} /></td>}
                    <td data-label="Date" style={{ ...reqTdStyle, color: 'var(--txt)', fontWeight: 600 }}>{formatDay(r.requestDate)}</td>
                    <td data-label="Mode" style={reqTdStyle}>{partialDayModeLabel(r)}</td>
                    {/* partialDayHours is a decimal (e.g. 3.33 for 3h 20m) - round-trip through
                        minutes for a precise "3h 20m" instead of that raw fraction. */}
                    <td data-label="Hours" style={reqTdStyle}>{r.partialDayHours != null ? formatDuration(Math.round(r.partialDayHours * 60)) ?? dash : dash}</td>
                    <td data-label="Reason" style={reqTdStyle}><TruncatedText text={r.reason} /></td>
                    <td data-label="Approver" style={reqTdStyle}>{r.assignedApproverName ?? dash}</td>
                    <td data-label="Status" style={reqTdStyle}><RegularizationStatusPill status={r.status} /></td>
                    <td data-label="Actions" style={reqTdStyle}>
                      <PartialDayActionMenu
                        request={r}
                        canApprove={showActions && canApprove}
                        onView={() => setPartialDayDrawer({ request: r, mode: 'VIEW' })}
                        onApprove={() => setPartialDayDrawer({ request: r, mode: 'APPROVE' })}
                        onReject={() => setPartialDayDrawer({ request: r, mode: 'REJECT' })}
                      />
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}
      </div>
    );
  }

  const wfhPending = useMemo(() => pending.filter((r) => r.requestType === 'WFH'), [pending]);
  const partialDayPending = useMemo(() => pending.filter((r) => r.requestType === 'PARTIAL_DAY'), [pending]);
  const wfhMyRequests = useMemo(() => filteredMyRequests.filter((r) => r.requestType === 'WFH'), [filteredMyRequests]);
  const partialDayMyRequests = useMemo(() => filteredMyRequests.filter((r) => r.requestType === 'PARTIAL_DAY'), [filteredMyRequests]);

  return (
    <div style={{ display: 'flex', flexDirection: 'column', gap: 24 }}>
      <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'flex-end', flexWrap: 'wrap', gap: 10 }}>
        <MonthFilter month={month} onChange={setMonth} />
        <button
          onClick={() => setShowRequest(true)}
          style={{ display: 'flex', alignItems: 'center', gap: 6, background: 'var(--brand)', color: '#fff', border: 'none', borderRadius: 7, padding: '7px 13px', fontSize: 11.5, fontWeight: 600, cursor: 'pointer' }}
        >
          <CalendarPlus size={12} /> Request OT
        </button>
      </div>

      {/* Work From Home - its own dedicated table, separate from Partial Day. */}
      <div style={{ display: 'flex', flexDirection: 'column', gap: 14 }}>
        {canApprove && (
          <div>
            <SectionHeading title="Pending Approvals · Work From Home" />
            {loading ? <div style={{ ...panelStyle, padding: 28, textAlign: 'center', color: 'var(--txt-dim)', fontSize: 12 }}>Loading…</div> : renderWfhTable(wfhPending, true)}
          </div>
        )}
        <div>
          <SectionHeading title="My Work From Home Requests" />
          {loading ? <div style={{ ...panelStyle, padding: 28, textAlign: 'center', color: 'var(--txt-dim)', fontSize: 12 }}>Loading…</div> : renderWfhTable(wfhMyRequests, false)}
        </div>
      </div>

      {/* Partial Day - its own dedicated table, separate from WFH. */}
      <div style={{ display: 'flex', flexDirection: 'column', gap: 14 }}>
        {canApprove && (
          <div>
            <SectionHeading title="Pending Approvals · Partial Day" />
            {loading ? <div style={{ ...panelStyle, padding: 28, textAlign: 'center', color: 'var(--txt-dim)', fontSize: 12 }}>Loading…</div> : renderPartialDayTable(partialDayPending, true)}
          </div>
        )}
        <div>
          <SectionHeading title="My Partial Day Requests" />
          {loading ? <div style={{ ...panelStyle, padding: 28, textAlign: 'center', color: 'var(--txt-dim)', fontSize: 12 }}>Loading…</div> : renderPartialDayTable(partialDayMyRequests, false)}
        </div>
      </div>

      {showRequest && (
        <AttendanceRequestModal
          token={token}
          onClose={() => setShowRequest(false)}
          onSaved={(r) => setMyRequests((prev) => [r, ...prev])}
        />
      )}
      {wfhDrawer && (
        <WfhDetailDrawer
          group={wfhDrawer.group}
          mode={wfhDrawer.mode}
          comment={wfhComment}
          setComment={setWfhComment}
          submitting={wfhSubmitting}
          onClose={closeWfhDrawer}
          onConfirmAction={handleActWfh}
        />
      )}
      {partialDayDrawer && (
        <PartialDayDetailDrawer
          request={partialDayDrawer.request}
          mode={partialDayDrawer.mode}
          comment={partialDayComment}
          setComment={setPartialDayComment}
          submitting={partialDaySubmitting}
          onClose={closePartialDayDrawer}
          onConfirmAction={handleActPartialDay}
        />
      )}
    </div>
  );
}

/** Next Approver column: who still needs to act - blank once the request is already decided
 * (there's no "next" step left), matching the Keka reference this was modeled after, where that
 * column is empty for a resolved row. Separate from "Last Action By" (OvertimeLastActionCell)
 * below, which is the complementary half Keka splits into its own column instead of collapsing
 * both into one cell. */
function OvertimeNextApproverCell({ r }: { r: OvertimeRequestRecord }) {
  if (r.status !== 'PENDING') return <>{dash}</>;
  return <>{r.assignedApproverName ?? dash}</>;
}

/** Last Action By: who actually approved/rejected, plus the CAPACITY they acted in - HR Admin or
 * Super Admin can decide a manager-stage request too (see OvertimeRequestService's approver
 * override), so "who approved" alone doesn't say whether it was the employee's actual manager or
 * an HR/SA override step in; reviewedByRole (backend-resolved at response time) makes that
 * explicit, e.g. "Rohit Shivramwar (Manager)". Blank while still pending - nobody has acted yet. */
function OvertimeLastActionCell({ r }: { r: OvertimeRequestRecord }) {
  if (!r.reviewedByName) return <>{dash}</>;
  const roleLabel = r.reviewedByRole ? toShellRole(r.reviewedByRole) : null;
  return (
    <>
      {r.reviewedByName}
      {roleLabel && <div style={{ fontSize: 10, color: 'var(--txt-dim)', marginTop: 1 }}>{roleLabel}</div>}
    </>
  );
}

/**
 * Row actions for the request tables (Overtime, WFH, Partial Day) - replaces the old "•••" dropdown with a
 * plain, always-visible **View** button that opens the request's detail drawer. A pending row viewed by
 * an approver also gets compact Approve / Reject buttons beside it, which open the same drawer pre-armed
 * for that decision (exactly what the old menu's Approve / Reject items did), so no action is lost.
 */
function RowActions({ pending, canApprove, onView, onApprove, onReject }: {
  pending: boolean; canApprove: boolean;
  onView: () => void; onApprove: () => void; onReject: () => void;
}) {
  return (
    <div style={{ display: 'inline-flex', alignItems: 'center', gap: 6 }}>
      <button type="button" className="nf-row-view" onClick={onView} aria-label="View request" title="View request">
        <Eye size={13} /> View
      </button>
      {canApprove && pending && (
        <>
          <button type="button" className="nf-row-icon nf-row-icon--approve" onClick={onApprove} aria-label="Approve" title="Approve">
            <CheckCircle2 size={14} />
          </button>
          <button type="button" className="nf-row-icon nf-row-icon--reject" onClick={onReject} aria-label="Reject" title="Reject">
            <XCircle size={14} />
          </button>
        </>
      )}
    </div>
  );
}

function OvertimeActionMenu({ request, canApprove, onView, onApprove, onReject }: {
  request: OvertimeRequestRecord; canApprove: boolean;
  onView: () => void; onApprove: () => void; onReject: () => void;
}) {
  return <RowActions pending={request.status === 'PENDING'} canApprove={canApprove} onView={onView} onApprove={onApprove} onReject={onReject} />;
}

/** Keyed to a whole WFH batch (group) instead of a single record - Approve/Reject only offered while any
 * date in the group is still PENDING. */
function WfhActionMenu({ group, canApprove, onView, onApprove, onReject }: {
  group: AttendanceRequestRecord[]; canApprove: boolean;
  onView: () => void; onApprove: () => void; onReject: () => void;
}) {
  return <RowActions pending={group.some((r) => r.status === 'PENDING')} canApprove={canApprove} onView={onView} onApprove={onApprove} onReject={onReject} />;
}

/** Keyed to a single Partial Day record - no grouping, since a Partial Day request never spans more than one date. */
function PartialDayActionMenu({ request, canApprove, onView, onApprove, onReject }: {
  request: AttendanceRequestRecord; canApprove: boolean;
  onView: () => void; onApprove: () => void; onReject: () => void;
}) {
  return <RowActions pending={request.status === 'PENDING'} canApprove={canApprove} onView={onView} onApprove={onApprove} onReject={onReject} />;
}

/**
 * Right-side slide-out detail drawer for a WFH batch, modeled on the Keka reference: requestor
 * summary, the date-range header ("2 Days of Work From Home Request" + per-day half-day mode),
 * who it was routed to, the free-text note, and the approval/rejection event. As in
 * OvertimeDetailDrawer, there's no persisted multi-comment thread in this data model (just one
 * reviewComment per record, not a comments table) - so the comment box only appears while it's
 * wired to a real Approve/Reject action, never as a decorative field that would submit nothing.
 */
function WfhDetailDrawer({ group, mode, comment, setComment, submitting, onClose, onConfirmAction }: {
  group: AttendanceRequestRecord[];
  mode: 'VIEW' | 'APPROVE' | 'REJECT';
  comment: string;
  setComment: (v: string) => void;
  submitting: boolean;
  onClose: () => void;
  onConfirmAction: () => void;
}) {
  const first = group[0];
  const status = wfhGroupStatusOf(group);
  const approvedCount = group.filter((r) => r.status === 'APPROVED').length;
  // The manager's "reason for the days not approved" belongs to the rejected days, not to the whole request.
  const notApprovedReason = group.find((r) => r.status === 'REJECTED' && r.reviewComment)?.reviewComment ?? null;
  const decided = group.filter((r) => r.reviewedByName && r.reviewedAt);
  const lastAction = decided.length ? decided.reduce((a, b) => (a.reviewedAt! > b.reviewedAt! ? a : b)) : null;

  return (
    <RequestDrawer
      title="Work From Home Request Details" icon={Home}
      userId={first.employeeUserId} employeeName={first.employeeName} requestedOn={formatDay(first.createdAt.slice(0, 10))}
      statusNode={<RegularizationStatusPill status={status} />}
      onClose={onClose}
      footer={mode !== 'VIEW' ? (
        <RdActionForm mode={mode} comment={comment} setComment={setComment} submitting={submitting} onClose={onClose} onConfirmAction={onConfirmAction} />
      ) : undefined}
    >
      <RdSection title={`${wfhDaysText(group)} of work from home`} icon={CalendarDays}>
        <RdRows rows={group.map((r) => ({ left: formatDay(r.requestDate), right: group.length > 1 ? `${wfhDayModeLabel(r.partialDayMode)} · ${WFH_DATE_STATUS_LABEL[r.status] ?? r.status}` : wfhDayModeLabel(r.partialDayMode) }))} />
      </RdSection>

      {first.assignedApproverName && (
        <RdSection title="Notified to" icon={User}>
          <RdFacts items={[
            { label: 'Approver', value: first.assignedApproverName },
            ...(first.notifyUserName && first.notifyUserName !== first.assignedApproverName ? [{ label: 'Also notified', value: first.notifyUserName }] : []),
          ]} />
        </RdSection>
      )}

      <RdSection title="Note">
        <RdQuote>{first.reason}</RdQuote>
      </RdSection>

      {lastAction && (
        <RdDecision rejected={status === 'REJECTED'} by={lastAction.reviewedByName ?? ''} at={lastAction.reviewedAt ? formatDay(lastAction.reviewedAt.slice(0, 10)) : undefined}
          comment={status === 'PARTIALLY_APPROVED'
            ? `Approved ${approvedCount} of ${group.length} days.${notApprovedReason ? ` Reason for the days not approved: ${notApprovedReason}` : ''}`
            : lastAction.reviewComment} />
      )}
    </RequestDrawer>
  );
}

/**
 * Right-side slide-out detail drawer for a single Partial Day record - same shape as
 * WfhDetailDrawer (requestor summary, date/mode/hours, who it was routed to, the free-text note,
 * the approval/rejection event, and - only in APPROVE/REJECT mode - the comment field), just
 * without the date-range grouping WFH needs, since a Partial Day request never spans more than
 * one date.
 */
function PartialDayDetailDrawer({ request, mode, comment, setComment, submitting, onClose, onConfirmAction }: {
  request: AttendanceRequestRecord;
  mode: 'VIEW' | 'APPROVE' | 'REJECT';
  comment: string;
  setComment: (v: string) => void;
  submitting: boolean;
  onClose: () => void;
  onConfirmAction: () => void;
}) {
  const { formatDuration } = useTimeFormat();
  const modeLabel = PARTIAL_DAY_MODE_OPTIONS.find((o) => o.value === request.partialDayMode)?.label ?? dash;
  const hoursLabel = request.partialDayHours != null ? formatDuration(Math.round(request.partialDayHours * 60)) ?? dash : dash;

  return (
    <RequestDrawer
      title="Partial Day Request Details" icon={Hourglass}
      userId={request.employeeUserId} employeeName={request.employeeName} requestedOn={formatDay(request.createdAt.slice(0, 10))}
      statusNode={<RegularizationStatusPill status={request.status} />}
      onClose={onClose}
      footer={mode !== 'VIEW' ? (
        <RdActionForm mode={mode} comment={comment} setComment={setComment} submitting={submitting} onClose={onClose} onConfirmAction={onConfirmAction} />
      ) : undefined}
    >
      <RdSection title="Partial day" icon={CalendarDays}>
        <RdFacts items={[
          { label: 'Date', value: formatDay(request.requestDate) },
          { label: 'Mode', value: modeLabel },
          { label: 'Hours', value: hoursLabel },
        ]} />
      </RdSection>

      {request.assignedApproverName && (
        <RdSection title="Approver" icon={User}>
          <RdFacts items={[
            { label: 'Approver', value: request.assignedApproverName },
            ...(request.notifyUserName && request.notifyUserName !== request.assignedApproverName ? [{ label: 'Also notified', value: request.notifyUserName }] : []),
          ]} />
        </RdSection>
      )}

      <RdSection title="Note">
        <RdQuote>{request.reason}</RdQuote>
      </RdSection>

      {request.reviewedByName && (
        <RdDecision rejected={request.status === 'REJECTED'} by={request.reviewedByName} at={request.reviewedAt ? formatDay(request.reviewedAt.slice(0, 10)) : undefined} comment={request.reviewComment} />
      )}
    </RequestDrawer>
  );
}

/**
 * Right-side slide-out detail drawer (replaces the old center modal), modeled on the Keka
 * reference: employee summary, a "View breakdown by day" section, applied-vs-approved hours,
 * the approval/rejection event, and - only in APPROVE/REJECT mode - the same comment field the
 * old modal used to submit that decision. There is no persisted multi-comment thread in this
 * data model (OvertimeRequest has a single reviewComment, not a comments table), so unlike the
 * Keka reference the comment box is shown only while it's wired to a real action - never as a
 * decorative always-present field that would silently do nothing when submitted.
 * "Breakdown by day" is a single row today because a request always covers exactly one workDate
 * (there's no multi-day grouped-request concept in this schema); the section still exists so the
 * UI already matches the reference shape if that ever changes.
 */
function OvertimeDetailDrawer({ request, mode, comment, setComment, submitting, onClose, onConfirmAction }: {
  request: OvertimeRequestRecord;
  mode: 'VIEW' | 'APPROVE' | 'REJECT';
  comment: string;
  setComment: (v: string) => void;
  submitting: boolean;
  onClose: () => void;
  onConfirmAction: () => void;
}) {
  const { formatDuration } = useTimeFormat();
  const approvedMinutes = request.status === 'APPROVED' ? request.requestedMinutes : null;

  return (
    <RequestDrawer
      title="Overtime Request Details" icon={Clock}
      userId={request.employeeUserId} employeeName={request.employeeName} requestedOn={formatDay(request.createdAt.slice(0, 10))}
      statusNode={<RegularizationStatusPill status={request.status} />}
      onClose={onClose}
      footer={mode !== 'VIEW' ? (
        <RdActionForm mode={mode} comment={comment} setComment={setComment} submitting={submitting} onClose={onClose} onConfirmAction={onConfirmAction} />
      ) : undefined}
    >
      <RdSection title="Overtime" icon={Clock}>
        <RdFacts items={[
          { label: 'Applied hours', value: formatDuration(request.requestedMinutes) ?? dash },
          { label: 'Approved hours', value: approvedMinutes != null ? formatDuration(approvedMinutes) : dash },
        ]} />
      </RdSection>

      <RdSection title="Breakdown by day" icon={CalendarDays}>
        <RdRows rows={[{ left: formatDay(request.workDate), right: formatDuration(request.requestedMinutes) ?? dash }]} />
      </RdSection>

      <RdSection title="Reason">
        <RdQuote>{request.reason}</RdQuote>
      </RdSection>

      {request.reviewedByName && (
        <RdDecision rejected={request.status === 'REJECTED'} by={request.reviewedByName} at={request.reviewedAt ? formatDay(request.reviewedAt.slice(0, 10)) : undefined} comment={request.reviewComment} />
      )}
    </RequestDrawer>
  );
}

// ─── Overtime requests - same single-stage shape as AttendanceRequestsSection. ──
function OvertimeRequestsSection({ token, canApprove, isPreview = false }: { token: string; canApprove: boolean; isPreview?: boolean }) {
  const { showToast } = useToast();
  const { formatDuration } = useTimeFormat();
  const [myRequests, setMyRequests] = useState<OvertimeRequestRecord[]>([]);
  const [pending, setPending] = useState<OvertimeRequestRecord[]>([]);
  const [loading, setLoading] = useState(true);
  const [showRequest, setShowRequest] = useState(false);
  // Company OT / Comp-Off policy; until it loads (or in preview) behave as before: OT only.
  const [policy, setPolicy] = useState<{ overtimeEnabled: boolean; compOffEnabled: boolean } | null>(null);
  useEffect(() => {
    if (isPreview) return;
    compOffApi.policy(token).then(setPolicy).catch(() => { /* keep default */ });
  }, [token, isPreview]);
  const otEnabled = policy ? policy.overtimeEnabled : true;
  const [month, setMonth] = useState(ALL_MONTHS_VALUE);
  const [drawer, setDrawer] = useState<{ request: OvertimeRequestRecord; mode: 'VIEW' | 'APPROVE' | 'REJECT' } | null>(null);
  const [comment, setComment] = useState('');
  const [submitting, setSubmitting] = useState(false);

  const loadAll = useCallback(() => {
    if (isPreview) {
      const d = previewOvertimeRequests();
      setMyRequests(d.mine);
      if (canApprove) setPending(d.pending);
      setLoading(false);
      return Promise.resolve();
    }
    const calls: Promise<unknown>[] = [overtimeRequestApi.mine(token).then(setMyRequests)];
    if (canApprove) calls.push(overtimeRequestApi.pending(token).then(setPending));
    return Promise.all(calls)
      .catch((err) => showToast('error', err instanceof Error ? err.message : 'Failed to load overtime requests'))
      .finally(() => setLoading(false));
  }, [token, canApprove, showToast, isPreview]);

  useEffect(() => { loadAll(); }, [loadAll]);

  const filteredMyRequests = useMemo(
    () => month === ALL_MONTHS_VALUE ? myRequests : myRequests.filter((r) => r.workDate.slice(5, 7) === month),
    [myRequests, month],
  );

  function closeDrawer() {
    setDrawer(null);
    setComment('');
  }

  async function handleAct() {
    if (!drawer || drawer.mode === 'VIEW') return;
    if (drawer.mode === 'REJECT' && !comment.trim()) { showToast('error', 'A comment is required when rejecting'); return; }
    setSubmitting(true);
    try {
      const updated = drawer.mode === 'APPROVE'
        ? await overtimeRequestApi.approve(drawer.request.id, token, comment.trim() || undefined)
        : await overtimeRequestApi.reject(drawer.request.id, comment.trim(), token);
      setPending((prev) => prev.filter((r) => r.id !== updated.id));
      showToast('success', drawer.mode === 'APPROVE' ? 'Request approved' : 'Request rejected');
      closeDrawer();
    } catch (err) {
      showToast('error', err instanceof Error ? err.message : 'Action failed');
    } finally {
      setSubmitting(false);
    }
  }

  function renderTable(rows: OvertimeRequestRecord[], showApprovalActions: boolean) {
    return (
      <div style={panelStyle}>
        {rows.length === 0 ? (
          <div style={{ padding: 28, textAlign: 'center', color: 'var(--txt-dim)', fontSize: 12 }}>Nothing to show.</div>
        ) : (
          <div className="nf-req-wrap" style={{ overflowX: 'auto' }}>
            <table className="nf-req-table" style={reqTableStyle}>
              <ReqColGroup widths={showApprovalActions
                ? ['17%', '12%', '10%', '9.5%', '11%', '10.5%', '9.5%', '20.5%']
                : ['16%', '11%', '18%', '13%', '13%', '13%', '16%']} />
              <thead>
                {/* Employee only shown for Pending Approvals (showApprovalActions) - see the same
                    reasoning in AttendanceRequestsSection.renderTable. The "..." Actions column is
                    always present (every row can at least be viewed), unlike the old Approve/
                    Reject buttons that only appeared in the approvals table. */}
                <tr>{[...(showApprovalActions ? ['Employee'] : []), 'Date', 'Overtime Hours', 'Reason', 'Status', 'Last Action By', 'Next Approver', 'Actions'].map((h) => <th key={h} style={reqThStyle}>{h}</th>)}</tr>
              </thead>
              <tbody>
                {rows.map((r) => (
                  <tr key={r.id}>
                    {showApprovalActions && <td data-label="Employee" style={reqTdStyle}><PersonCellById userId={r.employeeUserId} name={r.employeeName} /></td>}
                    <td data-label="Date" style={{ ...reqTdStyle, color: 'var(--txt)', fontWeight: 600 }}>{formatDay(r.workDate)}</td>
                    <td data-label="Overtime Hours" style={reqTdStyle}>
                      <span style={{ display: 'inline-flex', alignItems: 'center', gap: 5 }}>
                        {formatDuration(r.requestedMinutes) ?? dash}
                        {/* Opens the same detail drawer's Applied/Approved hours breakdown -
                            matches the Keka reference's info icon next to the hours value,
                            reusing the drawer instead of a second tooltip implementation. */}
                        <button
                          onClick={() => setDrawer({ request: r, mode: 'VIEW' })}
                          aria-label="Hours detail"
                          style={{ background: 'none', border: 'none', padding: 0, cursor: 'pointer', color: 'var(--txt-dim)', display: 'flex' }}
                        >
                          <Info size={12} />
                        </button>
                      </span>
                    </td>
                    <td data-label="Reason" style={reqTdStyle}><TruncatedText text={r.reason} /></td>
                    <td data-label="Status" style={reqTdStyle}><RegularizationStatusPill status={r.status} /></td>
                    <td data-label="Last Action By" style={reqTdStyle}><OvertimeLastActionCell r={r} /></td>
                    <td data-label="Next Approver" style={reqTdStyle}><OvertimeNextApproverCell r={r} /></td>
                    <td data-label="Actions" style={reqTdStyle}>
                      <OvertimeActionMenu
                        request={r}
                        canApprove={showApprovalActions && canApprove}
                        onView={() => setDrawer({ request: r, mode: 'VIEW' })}
                        onApprove={() => setDrawer({ request: r, mode: 'APPROVE' })}
                        onReject={() => setDrawer({ request: r, mode: 'REJECT' })}
                      />
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}
      </div>
    );
  }

  return (
    <div style={{ display: 'flex', flexDirection: 'column', gap: 24 }}>
      {canApprove && (
        <div>
          <SectionHeading title="Pending Approvals · Overtime" />
          {loading ? <div style={{ ...panelStyle, padding: 28, textAlign: 'center', color: 'var(--txt-dim)', fontSize: 12 }}>Loading…</div> : renderTable(pending, true)}
        </div>
      )}
      <div>
        <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', flexWrap: 'wrap', gap: 10, marginBottom: 10 }}>
          <SectionHeading title="My Requests" />
          <div style={{ display: 'flex', alignItems: 'center', gap: 10 }}>
            <MonthFilter month={month} onChange={setMonth} />
            {otEnabled && (
              <button
                onClick={() => setShowRequest(true)}
                style={{ display: 'flex', alignItems: 'center', gap: 6, background: 'var(--brand)', color: '#fff', border: 'none', borderRadius: 7, padding: '7px 13px', fontSize: 11.5, fontWeight: 600, cursor: 'pointer' }}
              >
                <CalendarPlus size={12} /> Request OT
              </button>
            )}
          </div>
        </div>
        {loading ? <div style={{ ...panelStyle, padding: 28, textAlign: 'center', color: 'var(--txt-dim)', fontSize: 12 }}>Loading…</div> : renderTable(filteredMyRequests, false)}
      </div>
      {showRequest && (
        <OvertimeRequestModal
          token={token}
          existingRequests={myRequests}
          onClose={() => setShowRequest(false)}
          onSaved={(r) => setMyRequests((prev) => [r, ...prev])}
        />
      )}
      {drawer && (
        <OvertimeDetailDrawer
          request={drawer.request}
          mode={drawer.mode}
          comment={comment}
          setComment={setComment}
          submitting={submitting}
          onClose={closeDrawer}
          onConfirmAction={handleAct}
        />
      )}
    </div>
  );
}

type OvertimeHoursMode = 'FIXED' | 'CUSTOM';

/**
 * Plain "H:mm" or "HH:mm" duration, no AM/PM - e.g. "2:15" -> 135 minutes. This is the only
 * "valid hours" check this form applies (well-formed, positive, <= 24h); per policy an employee
 * may request OT regardless of what attendance logs show as already "earned," so this never
 * checks that figure.
 */
function parseDurationHM(text: string): number | null {
  const m = text.trim().match(/^([0-9]{1,3}):([0-5][0-9])$/);
  if (!m) return null;
  const minutes = parseInt(m[1], 10) * 60 + parseInt(m[2], 10);
  return minutes > 0 && minutes <= 24 * 60 ? minutes : null;
}

function formatDurationHM(minutes: number): string {
  const h = Math.floor(minutes / 60);
  const m = minutes % 60;
  return `${String(h).padStart(2, '0')}:${String(m).padStart(2, '0')}`;
}

// ─── Overtime submit modal - Keka-style multi-day range. Overtime detected from attendance logs
// per day is only a starting suggestion (Fixed hours: one value applied to every day; Custom
// hours: an editable hh:mm per day) - never a gate. Submission is blocked only on malformed
// entered hours, never on the detected/existing balance being zero.
function OvertimeRequestModal({ onClose, onSaved, token, existingRequests }: {
  onClose: () => void;
  onSaved: (r: OvertimeRequestRecord) => void;
  token: string;
  existingRequests: OvertimeRequestRecord[];
}) {
  const { showToast } = useToast();
  const { formatDuration, formatTime } = useTimeFormat();
  const [fromDate, setFromDate] = useState(todayIsoDate());
  const [toDate, setToDate] = useState(todayIsoDate());
  const [mode, setMode] = useState<OvertimeHoursMode>('FIXED');
  const [fixedHoursText, setFixedHoursText] = useState('');
  const [perDayHoursText, setPerDayHoursText] = useState<Record<string, string>>({});
  const [reason, setReason] = useState('');
  const [notifyEntry, setNotifyEntry] = useState<DirectoryEntry | null>(null);
  const [submitting, setSubmitting] = useState(false);
  const [error, setError] = useState<string | null>(null);

  // Past dates are allowed (an employee claiming overtime worked yesterday shouldn't need same-day
  // submission), but only back to when they actually joined - mirrors RegularizationRequestModal's
  // joiningDate fetch and OvertimeRequestService.assertNotBeforeJoiningDate, the actual boundary.
  const [joiningDate, setJoiningDate] = useState<string | null>(null);
  useEffect(() => {
    profileApi.get(token).then((p) => setJoiningDate(p.joiningDate)).catch(() => setJoiningDate(null));
  }, [token]);

  const [config, setConfig] = useState<AttendanceConfig | null>(null);
  useEffect(() => {
    attendanceApi.config(token).then(setConfig).catch(() => setConfig(null));
  }, [token]);

  const dateList = useMemo(
    () => (toDate >= fromDate ? expandDateRange(fromDate, toDate) : []),
    [fromDate, toDate],
  );

  // Dates already covered by a PENDING or APPROVED request of this employee's own - queried
  // client-side from the list OvertimeRequestsSection already loaded (no extra fetch needed).
  // Only a REJECTED request never blocks a new one for the same date.
  const pendingDatesByWorkDate = useMemo(() => {
    const map = new Map<string, OvertimeRequestRecord>();
    existingRequests.forEach((r) => { if (r.status === 'PENDING' || r.status === 'APPROVED') map.set(r.workDate, r); });
    return map;
  }, [existingRequests]);
  const conflictingDates = useMemo(
    () => dateList.filter((d) => pendingDatesByWorkDate.has(d)),
    [dateList, pendingDatesByWorkDate],
  );
  const hasPendingConflict = conflictingDates.length > 0;

  // A day opens for overtime once its shift has ended (OvertimeWindowService decides). Checked again
  // every minute while a day is waiting, so the form opens up by itself when the shift ends.
  const [otWindow, setOtWindow] = useState<OvertimeWindow | null>(null);
  const isWaiting = (otWindow?.waiting.length ?? 0) > 0;
  useEffect(() => {
    let cancelled = false;
    const load = () => overtimeRequestApi.window(token)
      .then((w) => { if (!cancelled) setOtWindow(w); })
      .catch(() => { /* the server still refuses a day that isn't open */ });
    if (!isWaiting) load();
    const timer = isWaiting ? window.setInterval(load, 60_000) : undefined;
    return () => { cancelled = true; window.clearInterval(timer); };
  }, [token, isWaiting]);
  const notOpenReason = overtimeNotOpenReason(dateList, otWindow, formatTime, formatDay);
  const blocked = hasPendingConflict || notOpenReason != null;

  // Fetched purely to seed a starting suggestion and for the "fetched from attendance logs"
  // readout - never used to block submission (a day with no attendance record is fine; it just
  // suggests 0 and the employee can still enter hours).
  const [recordsByDate, setRecordsByDate] = useState<Record<string, AttendanceRecord | null>>({});
  const [loadingDays, setLoadingDays] = useState(false);
  useEffect(() => {
    if (dateList.length === 0) { setRecordsByDate({}); return; }
    let cancelled = false;
    setLoadingDays(true);
    Promise.all(dateList.map((d) =>
      attendanceApi.punchForDate(d, token).then((r) => [d, r] as const).catch(() => [d, null] as const),
    ))
      .then((results) => { if (!cancelled) setRecordsByDate(Object.fromEntries(results)); })
      .finally(() => { if (!cancelled) setLoadingDays(false); });
    return () => { cancelled = true; };
  }, [dateList, token]);

  const fullDayTargetMinutes = fullDayTargetMinutesFor(config);
  const detectedMinutesFor = useCallback((date: string) => {
    const worked = recordsByDate[date]?.workedMinutes;
    return fullDayTargetMinutes != null && worked != null ? Math.max(0, worked - fullDayTargetMinutes) : 0;
  }, [recordsByDate, fullDayTargetMinutes]);

  const totalDetectedMinutes = useMemo(
    () => dateList.reduce((sum, d) => sum + detectedMinutesFor(d), 0),
    [dateList, detectedMinutesFor],
  );

  // Custom-mode fields default to that day's detected overtime the first time it's seen, but
  // never overwrite a value already typed for that date (including one the employee cleared).
  useEffect(() => {
    setPerDayHoursText((prev) => {
      const next = { ...prev };
      let changed = false;
      for (const d of dateList) {
        if (next[d] === undefined) {
          const detected = detectedMinutesFor(d);
          next[d] = detected > 0 ? formatDurationHM(detected) : '';
          changed = true;
        }
      }
      return changed ? next : prev;
    });
  }, [dateList, detectedMinutesFor]);

  function entryFor(date: string): string {
    return mode === 'FIXED' ? fixedHoursText : (perDayHoursText[date] ?? '');
  }

  async function handleSubmit() {
    if (toDate < fromDate) { setError('To date must be on or after From date'); return; }
    // Past dates are allowed, back to the joining date.
    if (joiningDate && fromDate < joiningDate) {
      setError('Overtime requests cannot be made prior to your joining date.');
      return;
    }
    if (hasPendingConflict) {
      setError('Previous Overtime request is in pending / approved for the selected dates.');
      return;
    }
    if (notOpenReason) { setError(notOpenReason); return; }
    if (!reason.trim()) { setError('Reason is required'); return; }

    const entries: { date: string; minutes: number }[] = [];
    for (const d of dateList) {
      const text = entryFor(d);
      if (!text.trim()) continue;
      const minutes = parseDurationHM(text);
      if (minutes == null) { setError(`Enter a valid hh:mm value for ${formatDay(d)}`); return; }
      entries.push({ date: d, minutes });
    }
    if (entries.length === 0) { setError('Enter overtime hours for at least one day'); return; }

    setSubmitting(true);
    setError(null);
    try {
      const created = await Promise.all(entries.map(({ date, minutes }) => {
        // requestedStart/requestedEnd still back the stored request (the schema requires both
        // and checks requestedEnd > requestedStart) - a plain midnight-anchored span sized to
        // the entered minutes, since these are now claimed hours, not real clock times.
        const requestedStart = `${date}T00:00:00`;
        const endDate = new Date(requestedStart);
        endDate.setMinutes(endDate.getMinutes() + minutes);
        const requestedEnd = `${isoOf(endDate.getFullYear(), endDate.getMonth(), endDate.getDate())}T`
          + `${pad2(endDate.getHours())}:${pad2(endDate.getMinutes())}:00`;
        return overtimeRequestApi.submit({
          workDate: date, requestedStart, requestedEnd, reason: reason.trim(),
          // No manual approver selection - the backend always routes to the employee's current
          // reporting manager (EmployeeManagerHistory) when managerUserId is omitted.
          notifyUserId: notifyEntry?.userId || undefined,
        }, token);
      }));
      created.forEach(onSaved);
      showToast('success', created.length > 1
        ? `${created.length} overtime requests submitted for approval`
        : 'Overtime request submitted for approval');
      onClose();
    } catch (err) {
      const msg = err instanceof Error ? err.message : 'Failed to submit overtime request';
      setError(msg);
      showToast('error', msg);
    } finally {
      setSubmitting(false);
    }
  }

  return createPortal(
    <div style={overlayStyle}>
      <div className="nf-modal" style={{ ...modalStyle, maxWidth: 460 }}>
        <ModalHeader title="Request Overtime (OT)" onClose={onClose} />
        <div style={{ padding: 20, display: 'flex', flexDirection: 'column', gap: 12 }}>
          {error && <OhNoError message={error} onDismiss={() => setError(null)} />}
          <div style={{ display: 'flex', gap: 12, alignItems: 'flex-end' }}>
            <div style={{ flex: 1 }}>
              <Field label="From">
                <input type="date" onClick={openPicker} value={fromDate} max={otWindow?.today} onChange={(e) => setFromDate(e.target.value)} style={inputStyle} />
              </Field>
            </div>
            <div style={{ fontSize: 11, color: 'var(--txt-dim)', paddingBottom: 10, whiteSpace: 'nowrap' }}>
              {dateList.length > 0 ? `${dateList.length} day${dateList.length > 1 ? 's' : ''}` : '-'}
            </div>
            <div style={{ flex: 1 }}>
              <Field label="To">
                <input type="date" onClick={openPicker} value={toDate} min={fromDate} max={otWindow?.today} onChange={(e) => setToDate(e.target.value)} style={inputStyle} />
              </Field>
            </div>
          </div>
          <div style={{ fontSize: 12, color: 'var(--txt-mut)' }}>
            {loadingDays ? 'Checking attendance…' : (
              <>You have <strong style={{ color: 'var(--txt)' }}>{formatDuration(totalDetectedMinutes) ?? '0m'}</strong> of overtime for selected day{dateList.length > 1 ? 's' : ''} (fetched from attendance logs)</>
            )}
          </div>
          {hasPendingConflict && (
            <div style={{ background: 'rgba(228,55,61,.1)', border: '1px solid rgba(228,55,61,.3)', borderRadius: 7, padding: '8px 10px', fontSize: 11.5, color: 'var(--risk)', fontWeight: 600 }}>
              Previous Overtime request is in pending / approved for the selected dates.
              {conflictingDates.length > 0 && ` (${conflictingDates.map((d) => formatDay(d)).join(', ')})`}
            </div>
          )}
          {notOpenReason && (
            <div role="status" style={{ background: 'rgba(228,55,61,.1)', border: '1px solid rgba(228,55,61,.3)', borderRadius: 7, padding: '8px 10px', fontSize: 11.5, color: 'var(--risk)', fontWeight: 600 }}>
              {notOpenReason}
            </div>
          )}
          <FilterTabs
            value={mode}
            onChange={setMode}
            options={[{ value: 'FIXED', label: 'Fixed hours' }, { value: 'CUSTOM', label: 'Custom hours' }]}
          />
          {mode === 'FIXED' ? (
            <Field label="Overtime hours">
              <input value={fixedHoursText} onChange={(e) => setFixedHoursText(formatHhmmInput(e.target.value))} placeholder="hh:mm" inputMode="numeric" maxLength={5} style={inputStyle} />
            </Field>
          ) : (
            <div style={{ display: 'flex', flexDirection: 'column', gap: 8, maxHeight: 220, overflowY: 'auto' }}>
              {dateList.length === 0 ? (
                <div style={{ fontSize: 12, color: 'var(--txt-dim)' }}>Pick a valid date range above.</div>
              ) : dateList.map((d) => {
                const conflict = pendingDatesByWorkDate.get(d);
                return (
                  <div key={d} style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 10 }}>
                    <span style={{ fontSize: 12, color: conflict ? 'var(--risk)' : 'var(--txt-mut)' }}>
                      {formatDay(d)}{conflict && ` · ${conflict.status === 'APPROVED' ? 'Approved' : 'Pending'}`}
                    </span>
                    <input
                      value={perDayHoursText[d] ?? ''}
                      onChange={(e) => setPerDayHoursText((prev) => ({ ...prev, [d]: formatHhmmInput(e.target.value) }))}
                      placeholder="hh:mm"
                      disabled={!!conflict}
                      style={{ ...inputStyle, width: 110, opacity: conflict ? 0.5 : 1 }}
                    />
                  </div>
                );
              })}
            </div>
          )}
          <div style={{ background: 'rgba(224,169,59,.12)', border: '1px solid rgba(224,169,59,.35)', borderRadius: 7, padding: '8px 10px', fontSize: 11.5, color: 'var(--txt-mut)' }}>
            Overtime compensation requires an approved request with valid hours.
          </div>
          <Field label="Reason (required)">
            <textarea
              style={{ ...inputStyle, minHeight: 70, resize: 'vertical', fontFamily: 'inherit' }}
              value={reason}
              onChange={(e) => setReason(e.target.value)}
              placeholder="Why is overtime needed?"
            />
          </Field>
          <NotifyEmployeeField token={token} value={notifyEntry} onChange={setNotifyEntry} />
          <div className="nf-modal-actions" style={{ display: 'flex', gap: 10, justifyContent: 'flex-end' }}>
            <button onClick={onClose} style={{ background: 'var(--raised2)', color: 'var(--txt-mut)', border: '1px solid var(--line2)', borderRadius: 7, padding: '9px 16px', fontSize: 12.5, cursor: 'pointer' }}>Cancel</button>
            <button
              onClick={handleSubmit}
              disabled={submitting || blocked}
              style={{
                background: 'var(--brand)', color: '#fff', border: 'none', borderRadius: 7, padding: '9px 18px', fontSize: 12.5, fontWeight: 600,
                cursor: (submitting || blocked) ? 'not-allowed' : 'pointer',
                opacity: (submitting || blocked) ? 0.6 : 1,
              }}
            >
              {submitting ? 'Submitting…' : 'Submit for Approval'}
            </button>
          </div>
        </div>
      </div>
    </div>,
    document.body,
  );
}

// ─── Roster view (Manager team / HR org-wide) ─────────────────────────────────

function DayRoster({ scope, isPreview = false }: { scope: 'team' | 'all'; isPreview?: boolean }) {
  const token = useAuthStore((s) => s.token)!;
  const { showToast } = useToast();

  const [date, setDate] = useState(todayIsoDate());
  const [rows, setRows] = useState<AttendanceRecord[]>([]);
  const [loading, setLoading] = useState(true);
  const [emails, setEmails] = useState<Record<string, string>>({});
  // Search + status filter: purely client-side over the rows already loaded for the selected date, so the
  // same people, scope and numbers are shown, just narrowed. Nothing is requested again when they change.
  const [search, setSearch] = useState('');
  const [statusFilter, setStatusFilter] = useState<'ALL' | 'NONE' | AttendanceStatus>('ALL');
  const statusCounts = useMemo(() => {
    const c = new Map<string, number>();
    for (const r of rows) c.set(r.status ?? 'NONE', (c.get(r.status ?? 'NONE') ?? 0) + 1);
    return c;
  }, [rows]);
  const visibleRows = useMemo(() => {
    const q = search.trim().toLowerCase();
    return rows.filter((r) => {
      if (statusFilter !== 'ALL' && (r.status ?? 'NONE') !== statusFilter) return false;
      if (!q) return true;
      return r.fullName.toLowerCase().includes(q)
        || (r.employeeCode ?? '').toLowerCase().includes(q)
        || (emails[r.employeeUserId] ?? '').toLowerCase().includes(q);
    });
  }, [rows, search, statusFilter, emails]);

  // E-mails for the Email column come from the People Directory (visible to every signed-in user); if it can't
  // be read the column simply shows dashes and nothing else on the roster is affected.
  useEffect(() => {
    if (isPreview) { setEmails(previewRosterEmails()); return; }
    let cancelled = false;
    directoryApi.list(token)
      .then((list) => { if (!cancelled) setEmails(Object.fromEntries(list.map((e) => [e.userId, e.email]))); })
      .catch(() => { /* optional column */ });
    return () => { cancelled = true; };
  }, [token, isPreview]);

  useEffect(() => {
    if (isPreview) { setRows(previewRoster(scope, date)); setLoading(false); return; }
    let cancelled = false;
    setLoading(true);
    const fetcher = scope === 'team' ? attendanceApi.team : attendanceApi.day;
    fetcher(date, token)
      .then((r) => { if (!cancelled) setRows(r); })
      .catch((err) => {
        if (cancelled) return;
        setRows([]);
        showToast('error', err instanceof Error ? err.message : 'Failed to load attendance');
      })
      .finally(() => { if (!cancelled) setLoading(false); });
    return () => { cancelled = true; };
  }, [scope, date, token, showToast, isPreview]);

  return (
    <div>
      {/* Themed header card (same look as the page header above): icon, title, subtitle, and the date picker on the right. */}
      <div className="nf-page-hdr" style={{ display: 'flex', flexDirection: 'column', alignItems: 'stretch', gap: 14, marginBottom: 14 }}>
        <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 16, flexWrap: 'wrap' }}>
        <PageTitleBlock icon={scope === 'team' ? UsersRound : Building2}>
          <h2 style={{ fontFamily: '"Space Grotesk", sans-serif', fontSize: 18, fontWeight: 700, color: 'var(--txt)', margin: 0, letterSpacing: '-.01em' }}>
            {scope === 'team' ? 'Team attendance' : 'Organization attendance'}
          </h2>
          <p style={{ fontSize: 13, color: 'var(--txt-mut)', margin: '4px 0 0' }}>
            {scope === 'team'
              ? 'Your current direct reports for the selected day.'
              : 'All active employees for the selected day.'}
          </p>
        </PageTitleBlock>
        <label style={{ display: 'flex', alignItems: 'center', gap: 8, fontSize: 12, color: 'var(--txt-mut)' }}>
          Date
          <input type="date" onClick={openPicker} value={date} onChange={(e) => setDate(e.target.value)} style={dateInputStyle} />
        </label>
        </div>
        <div style={{ display: 'flex', gap: 10, flexWrap: 'wrap', alignItems: 'center', marginBottom: 0 }}>
          <div style={{ position: 'relative', flex: '1 1 260px', minWidth: 200, maxWidth: 420 }}>
            <Search size={14} aria-hidden="true" style={{ position: 'absolute', left: 11, top: '50%', transform: 'translateY(-50%)', color: 'var(--txt-dim)', pointerEvents: 'none' }} />
            <input
              type="search" value={search} onChange={(e) => setSearch(e.target.value)}
              placeholder="Search by name, email or employee ID…" aria-label="Search employees"
              style={{ width: '100%', boxSizing: 'border-box', background: 'var(--raised)', border: '1px solid var(--line2)', borderRadius: 8, padding: '8px 12px 8px 32px', color: 'var(--txt)', fontSize: 12.5, outline: 'none' }}
            />
          </div>
          <select
            value={statusFilter} onChange={(e) => setStatusFilter(e.target.value as typeof statusFilter)} aria-label="Filter by status"
            style={{ background: 'var(--raised)', border: '1px solid var(--line2)', borderRadius: 8, padding: '8px 12px', color: 'var(--txt)', fontSize: 12.5, cursor: 'pointer', outline: 'none' }}
          >
            <option value="ALL">Status</option>
            {(['PRESENT', 'LATE', 'HALF_DAY', 'ABSENT', 'MISSING_CHECKOUT', 'ON_LEAVE'] as AttendanceStatus[]).map((st) => (
              <option key={st} value={st}>{STATUS_LABELS[st] ?? st} ({statusCounts.get(st) ?? 0})</option>
            ))}
            {(statusCounts.get('NONE') ?? 0) > 0 && <option value="NONE">Not marked ({statusCounts.get('NONE')})</option>}
          </select>
          {statusFilter !== 'ALL' && (
            <button type="button" className="nf-row-view" onClick={() => setStatusFilter('ALL')} aria-label="Clear status filter" title="Clear status filter">
              <X size={13} /> Clear
            </button>
          )}
        </div>
      </div>
      <RosterTable
        rows={visibleRows}
        loading={loading}
        emptyMessage={rows.length > 0
          ? 'No employees match your search or status filter.'
          : scope === 'team'
            ? 'No direct reports are assigned to you yet.'
            : 'No employee records for this date.'}
        emails={emails}
      />
    </div>
  );
}

// ─── Page ─────────────────────────────────────────────────────────────────────

// Sub-tab inside the "Attendance Requests" main tab - Regularization and WFH & Partial Day
// used to be two of three siblings in a flat FilterTabs; they now nest one level deeper so the
// outer bar can match Keka's exact 4-tab list (Overtime Requests moved out to its own main tab).
type AttendanceRequestsSubTab = 'REGULARIZATION' | 'WFH_PARTIAL_DAY';

export interface AttendanceAccess {
  canApproveRegularization: boolean;
  canApproveAttendanceRequests: boolean;
  canApproveOvertime: boolean;
  /** May act on legacy PARTIALLY_APPROVED regularizations - HR/Super Admin only server-side. */
  regularizationFinalStage: boolean;
  /** No lookback window / monthly limit on one's own regularization requests (V234 regularization:CONFIGURE:ALL - Super Admin by default). */
  regularizationUnlimited: boolean;
  /** "View All & Audit Trail" - GET /attendance/regularization/all (V234 regularization:EXPORT:ALL - Super Admin by default). */
  regularizationAuditTrail: boolean;
  roster: 'team' | 'all' | null;
}

/** Each approval queue / roster is gated on the permission its own endpoint requires
 *  (AttendanceController, AttendanceRequestController, OvertimeRequestController) - every one
 *  seeded to exactly the role set this page used to check (V225): the *:APPROVE:TEAM trio to
 *  Manager/HR Admin/Super Admin, regularization:APPROVE:ALL and attendance:VIEW:ALL to HR Admin/
 *  Super Admin, attendance:VIEW:TEAM to Manager (+ HR/SA, who take the 'all' branch first). */
export function attendanceAccess(permissions: MyPermissionsResponse | null | undefined): AttendanceAccess {
  return {
    canApproveRegularization: hasPermission(permissions, 'regularization', 'APPROVE', 'TEAM'),
    canApproveAttendanceRequests: hasPermission(permissions, 'attendance_requests', 'APPROVE', 'TEAM'),
    canApproveOvertime: hasPermission(permissions, 'overtime', 'APPROVE', 'TEAM'),
    regularizationFinalStage: hasPermission(permissions, 'regularization', 'APPROVE', 'ALL'),
    regularizationUnlimited: hasPermission(permissions, 'regularization', 'CONFIGURE', 'ALL'),
    regularizationAuditTrail: hasPermission(permissions, 'regularization', 'EXPORT', 'ALL'),
    roster: hasPermission(permissions, 'attendance', 'VIEW', 'ALL') ? 'all'
      : hasPermission(permissions, 'attendance', 'VIEW', 'TEAM') ? 'team' : null,
  };
}

function AttendancePageInner({ forcePreview = false, previewRole = 'Employee' }: { forcePreview?: boolean; previewRole?: Role }) {
  // The router has no role guard, so - like Shell - the page resolves the role itself.
  const token = useAuthStore((s) => s.token)!;
  const authRole = toShellRole(useAuthStore((s) => s.user?.role));
  const permissions = useAuthStore((s) => s.permissions);
  // Preview route only: the role is chosen by the preview frame, since there is no signed-in user
  // (and so no permissions) - its access mirrors what that role's seeded permissions grant.
  const role: Role = forcePreview ? previewRole : authRole;
  const isOrgRole = role === 'HR Admin' || role === 'Super Admin';
  const access: AttendanceAccess = forcePreview
    ? {
        canApproveRegularization: role !== 'Employee',
        canApproveAttendanceRequests: role !== 'Employee',
        canApproveOvertime: role !== 'Employee',
        regularizationFinalStage: isOrgRole,
        regularizationUnlimited: role === 'Super Admin',
        regularizationAuditTrail: role === 'Super Admin',
        roster: isOrgRole ? 'all' : role === 'Manager' ? 'team' : null,
      }
    : attendanceAccess(permissions);

  const subtitle = role === 'Manager'
    ? 'Review daily attendance for the selected month, and your team’s attendance for any day.'
    : role === 'HR Admin' || role === 'Super Admin'
      ? 'Review daily attendance for the selected month, and attendance across the organization.'
      : 'Review daily attendance for the selected month.';

  // Matches this page's own sidebar nav label per role (nav.config.ts) - the page heading
  // previously always read "My Attendance" even for HR Admin/Super Admin, whose nav item reads
  // "Attendance Administration", which read as a wrong-page moment for the org-wide admin
  // audience most likely to expect that framing first (hr-ux-audit finding UI-006).
  const title = role === 'Manager'
    ? 'Team Attendance'
    : role === 'HR Admin' || role === 'Super Admin'
      ? 'Attendance Administration'
      : 'My Attendance';

  const myAttendanceRef = useRef<MyAttendanceHandle>(null);
  const regularizationRef = useRef<RegularizationSectionHandle>(null);
  // "View full record" (AttendanceHeroBanner, Home dashboard) links here with ?tab=calendar so
  // it lands on the Calendar tab instead of the default Attendance Log - read once on mount,
  // same as any other deep-link query param.
  const [searchParams] = useSearchParams();
  const [logsTab, setLogsTab] = useState<LogsTab>(() =>
    searchParams.get('tab') === 'calendar' ? 'CALENDAR'
      : searchParams.get('tab') === 'penalties' ? 'MY_PENALTIES' : 'ATTENDANCE_LOG');
  // Bumped when a Regularize request is saved so My Penalties re-reads (the incident leaves its list).
  const [penaltiesRefresh, setPenaltiesRefresh] = useState(0);
  const [requestsSubTab, setRequestsSubTab] = useState<AttendanceRequestsSubTab>('REGULARIZATION');
  const pendingOpenRequest = useRef(false);
  // /attendance?uiPreview=true - temporary, review-only mock-data mode (see isPreviewMode
  // below, which short-circuits the network calls). Mirrors
  // the same convention already used by DashboardPage.tsx / ApprovalsPage.tsx.
  const isPreviewMode = forcePreview || searchParams.get('uiPreview') === 'true';

  // The header's "Request Regularization" button may be clicked while a different tab is
  // active (RegularizationSection unmounted, ref not yet attached) - switch tabs first, then
  // open the modal once the ref attaches (refs commit before this effect runs).
  useEffect(() => {
    if (logsTab === 'ATTENDANCE_REQUESTS' && requestsSubTab === 'REGULARIZATION' && pendingOpenRequest.current) {
      pendingOpenRequest.current = false;
      regularizationRef.current?.openNewRequest();
    }
  }, [logsTab, requestsSubTab]);

  return (
    <div>
      <div className="nf-attendance-header nf-page-hdr" style={{ display: 'flex', alignItems: 'flex-start', justifyContent: 'space-between', gap: 16, flexWrap: 'wrap', paddingBottom: 20, marginBottom: 22, borderBottom: '1px solid var(--line)' }}>
        {/* flex-basis is an explicit 300px, not left as content-driven "auto": the subtitle text
            length differs by role (Employee's is one short sentence, Manager/HR Admin/Super
            Admin's are longer), and an auto-width flex item claims only as much row space as its
            own text needs - so Employee's shorter subtitle left more room for the header's action
            buttons than the other roles' longer ones did, making the header wrap to a second row
            (buttons below the title) at a different viewport width per role. A fixed basis makes
            every role claim the identical footprint regardless of its own subtitle's length, so
            the header wraps at the same breakpoint for all four roles.
            Grow is 0, not 1: a growing title would expand to fill any spare header width (up to
            the maxWidth cap) *at the actions column's expense*, since actions itself has no grow
            of its own and only gets whatever width is left over - that starved the two buttons of
            the room their own internal flex-basis needed even on an ordinary 1440px desktop
            width, wrapping them onto separate lines where they used to sit side by side. Without
            grow, title only ever claims its basis (or less, via shrink, on very narrow screens),
            leaving all spare width for the buttons, matching the original layout's intent. */}
        <PageTitleBlock icon={Clock} style={{ flex: '0 1 520px', maxWidth: 640 }}>
            <h1 style={{
              fontFamily: '"Space Grotesk", sans-serif', fontSize: 21, fontWeight: 700,
              color: 'var(--txt)', margin: 0, letterSpacing: '-.01em',
            }}>{title}</h1>
            <p style={{ fontSize: 13, lineHeight: 1.5, color: 'var(--txt-mut)', marginTop: 4, minHeight: 'calc(13px * 1.5 * 2)' }}>{subtitle}</p>
            {isPreviewMode && (
              <div style={{
                display: 'inline-flex', alignItems: 'center', gap: 7, marginTop: 8,
                padding: '5px 10px', borderRadius: 6,
                background: 'rgba(99,102,241,.10)', border: '1px solid rgba(99,102,241,.25)',
                fontSize: 11.5, fontWeight: 600, color: '#8183f4',
              }}>
                🔍 UI PREVIEW · Mock Data (Not Real)
              </div>
            )}
        </PageTitleBlock>
        {/* width is computed explicitly (2x the button clamp formula from index.css, + the 10px
            gap) rather than left as "auto": a flex container's own auto/shrink-to-fit width, when
            its children are flex-grow items, does not reliably compute to those children's full
            unshrunk (flex-basis) size in every browser - measured here at ~375px vs. the ~410px
            the two buttons actually want at their basis - so leaving it implicit silently starved
            both buttons and either wrapped their labels or stacked them despite the header having
            hundreds of spare pixels right next to them (justify-content: space-between spends
            that slack as the GAP between title and actions, never by growing actions itself, so
            there was never any implicit fallback that would have caught this). */}
        <div className="nf-attendance-actions" style={{ display: 'flex', gap: 10, flexWrap: 'nowrap', width: 'calc(2 * clamp(90px, 76.5px + 8.59vw, 200px) + 10px)' }}>
          <button
            className="nf-attendance-action-btn"
            onClick={() => myAttendanceRef.current?.exportMonth()}
            style={{ display: 'flex', alignItems: 'center', gap: 7, background: 'var(--raised)', color: 'var(--txt-mut)', border: '1px solid var(--line2)', borderRadius: 8, padding: '9px 16px', fontSize: 12.5, fontWeight: 600, cursor: 'pointer' }}
          >
            <Download className="nf-attendance-action-icon" size={14} />
            <span className="nf-attendance-action-label">Export selected month</span>
          </button>
          <button
            className="nf-attendance-action-btn"
            onClick={() => {
              if (logsTab === 'ATTENDANCE_REQUESTS' && requestsSubTab === 'REGULARIZATION') {
                regularizationRef.current?.openNewRequest();
              } else {
                pendingOpenRequest.current = true;
                setLogsTab('ATTENDANCE_REQUESTS');
                setRequestsSubTab('REGULARIZATION');
              }
            }}
            style={{ display: 'flex', alignItems: 'center', gap: 7, background: 'var(--brand)', color: '#fff', border: 'none', borderRadius: 8, padding: '9px 16px', fontSize: 13, fontWeight: 600, cursor: 'pointer', boxShadow: '0 2px 8px color-mix(in srgb, var(--brand) 35%, transparent)' }}
          >
            <CalendarPlus className="nf-attendance-action-icon" size={14} />
            <span className="nf-attendance-action-label">Request Regularization</span>
          </button>
        </div>
      </div>

      <div style={{ display: 'flex', flexDirection: 'column', gap: 30 }}>
        <MyAttendance
          ref={myAttendanceRef}
          isSuperAdmin={access.regularizationUnlimited}
          logsTab={logsTab}
          onLogsTabChange={setLogsTab}
          isPreviewMode={isPreviewMode}
          onRequestSaved={() => setPenaltiesRefresh((n) => n + 1)}
          otherTabContent={
            logsTab === 'MY_PENALTIES' ? (
              <MyPenaltiesSection
                token={token}
                isPreview={isPreviewMode}
                refreshKey={penaltiesRefresh}
                onOpenDay={(iso) => myAttendanceRef.current?.openDay(iso)}
                onRegularize={(iso) => myAttendanceRef.current?.regularize(iso)}
              />
            ) : logsTab === 'ATTENDANCE_REQUESTS' ? (
              <div>
                <div style={{ marginBottom: 16 }}>
                  <TabBar
                    size="sm"
                    ariaLabel="Attendance requests"
                    active={requestsSubTab}
                    onChange={setRequestsSubTab}
                    tabs={[
                      { key: 'REGULARIZATION', label: 'Regularization' },
                      { key: 'WFH_PARTIAL_DAY', label: 'WFH & Partial Day' },
                    ]}
                  />
                </div>
                {requestsSubTab === 'REGULARIZATION' && (
                  <RegularizationSection ref={regularizationRef} token={token} canApprove={access.canApproveRegularization} isSuperAdmin={access.regularizationUnlimited} canViewAuditTrail={access.regularizationAuditTrail} isManager={!access.regularizationFinalStage} isPreview={forcePreview} />
                )}
                {requestsSubTab === 'WFH_PARTIAL_DAY' && (
                  <AttendanceRequestsSection token={token} canApprove={access.canApproveAttendanceRequests} isPreview={forcePreview} />
                )}
              </div>
            ) : logsTab === 'OVERTIME' ? (
              <OvertimeRequestsSection token={token} canApprove={access.canApproveOvertime} isPreview={forcePreview} />
            ) : null
          }
        />

        {access.roster && <DayRoster scope={access.roster} isPreview={forcePreview} />}
      </div>
    </div>
  );
}

/** `forcePreview` is for the unauthenticated /attendance-ui-preview route only - mock data, no API calls. */
export default function AttendancePage({ forcePreview = false, previewRole = 'Employee' }: { forcePreview?: boolean; previewRole?: Role } = {}) {
  return (
    <TimeFormatProvider>
      <AttendancePageInner forcePreview={forcePreview} previewRole={previewRole} />
    </TimeFormatProvider>
  );
}
