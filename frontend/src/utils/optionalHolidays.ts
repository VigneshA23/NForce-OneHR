import type { OptionalHolidayChoice, OptionalHolidayOptions, OptionalHolidayStatus, OptionalHolidayYear } from '../api/holidays';

/** LV-14: the built-in leave type optional holidays are taken with. */
export const OPTIONAL_HOLIDAY_CODE = 'OPTIONAL_HOLIDAY';

export function isOptionalHolidayType(code: string | null | undefined): boolean {
  return code === OPTIONAL_HOLIDAY_CODE;
}

const STATUS_TEXT: Record<OptionalHolidayStatus, string> = {
  AVAILABLE: 'Available',
  PENDING: 'Requested',
  TAKEN: 'Taken',
  PAST: 'Past',
  WEEKLY_OFF: 'On your weekly off',
  ALLOWANCE_USED: 'Allowance used',
};

export function optionalStatusText(status: OptionalHolidayStatus): string {
  return STATUS_TEXT[status] ?? status;
}

export function optionalStatusTone(status: OptionalHolidayStatus): 'ok' | 'warn' | 'info' | 'muted' {
  if (status === 'TAKEN') return 'ok';
  if (status === 'PENDING') return 'warn';
  if (status === 'AVAILABLE') return 'info';
  return 'muted';
}

function fmtDate(iso: string): string {
  return new Date(iso + 'T00:00:00').toLocaleDateString(undefined, { weekday: 'short', day: 'numeric', month: 'short', year: 'numeric' });
}

/** "Diwali · Mon, 8 Nov 2027", with why it can't be chosen when it can't. */
export function choiceLabel(c: OptionalHolidayChoice): string {
  const base = `${c.name} · ${fmtDate(c.date)}`;
  return c.status === 'AVAILABLE' ? base : `${base} (${optionalStatusText(c.status).toLowerCase()})`;
}

/** "2026: 1 of 2 used, 1 requested" — requests waiting for approval count against the allowance too. */
export function yearUseLine(y: OptionalHolidayYear): string {
  const used = `${y.taken} of ${y.allowed} used`;
  return `${y.label ?? y.year}: ${used}${y.pending > 0 ? `, ${y.pending} requested` : ''}`;
}

/** The years that have optional holidays to show, or the current year when none do. */
export function relevantYears(o: OptionalHolidayOptions): OptionalHolidayYear[] {
  const withHolidays = new Set(o.holidays.map(h => h.leaveYear ?? Number(h.date.slice(0, 4))));
  const shown = o.years.filter(y => withHolidays.has(y.year) || y.taken + y.pending > 0);
  return shown.length > 0 ? shown : o.years.slice(0, 1);
}

export function allowanceLine(o: OptionalHolidayOptions): string {
  const each = `Up to ${o.perYear} optional ${o.perYear === 1 ? 'holiday' : 'holidays'} a year`;
  return `${each} · ${relevantYears(o).map(yearUseLine).join(' · ')}`;
}

export function approvalNote(o: OptionalHolidayOptions): string {
  return o.needsApproval
    ? 'Your manager approves optional holidays.'
    : `No approval needed at ${o.locationName ?? 'your location'}: approved as soon as you submit.`;
}

export function firstAvailable(o: OptionalHolidayOptions | null | undefined): OptionalHolidayChoice | null {
  return o?.holidays.find(h => h.status === 'AVAILABLE') ?? null;
}

/** "Optional Holiday · Diwali" for a request row; the plain type name otherwise. */
export function leaveTypeLabel(typeName: string, holidayName?: string | null): string {
  return holidayName ? `${typeName} · ${holidayName}` : typeName;
}
