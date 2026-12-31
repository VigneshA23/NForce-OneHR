import { API_ORIGIN } from './config';
const BASE = `${API_ORIGIN}/api/holidays`;

async function handle<T>(res: Response): Promise<T> {
  const body = await res.json().catch(() => ({}));
  if (!res.ok) throw new Error((body as { message?: string }).message ?? `HTTP ${res.status}`);
  return body as T;
}

function authHeaders(token: string) {
  return { 'Content-Type': 'application/json', Authorization: `Bearer ${token}` };
}

export interface HolidayRow {
  id: string;
  holidayName: string;
  holidayDate: string;
  locationId: string;
  locationName: string;
  active: boolean;
  /** LV-14: an optional holiday — a day off only for employees who take it (up to their location's allowance). */
  optional?: boolean;
}

/** LV-14: AVAILABLE, PENDING, TAKEN, PAST, WEEKLY_OFF or ALLOWANCE_USED. */
export type OptionalHolidayStatus = 'AVAILABLE' | 'PENDING' | 'TAKEN' | 'PAST' | 'WEEKLY_OFF' | 'ALLOWANCE_USED';

export interface OptionalHolidayChoice {
  holidayId: string; name: string; date: string; status: OptionalHolidayStatus; requestId: string | null;
  /** YE-06: the leave year whose allowance the holiday uses. */
  leaveYear?: number | null;
}

/** `taken` = approved, `pending` = waiting for approval; both count against `allowed`. */
export interface OptionalHolidayYear {
  year: number; allowed: number; taken: number; pending: number; left: number;
  /** "2026" or "FY 2026-27" (YE-06). */
  label?: string;
}

/** One employee's optional holidays this year and next (perYear 0 = their location allows none). */
export interface OptionalHolidayOptions {
  locationId: string | null; locationName: string | null; perYear: number; needsApproval: boolean;
  years: OptionalHolidayYear[]; holidays: OptionalHolidayChoice[];
}

/** LV-14: a location's allowance, for HR. */
export interface OptionalHolidaySettings {
  locationId: string; locationName: string; perYear: number; needsApproval: boolean; upcomingOptionalHolidays: number;
}

export type HolidayPayload = { holidayName: string; holidayDate: string; locationId: string; optional?: boolean };

export const holidaysApi = {
  listForMyLocation: (token: string) =>
    fetch(`${BASE}/my-location`, { headers: authHeaders(token) }).then(r => handle<HolidayRow[]>(r)),

  listByLocation: (token: string, locationId: string) =>
    fetch(`${BASE}?locationId=${locationId}`, { headers: authHeaders(token) }).then(r => handle<HolidayRow[]>(r)),

  listAll: (token: string) =>
    fetch(BASE, { headers: authHeaders(token) }).then(r => handle<HolidayRow[]>(r)),

  createHoliday: (token: string, payload: HolidayPayload) =>
    fetch(BASE, {
      method: 'POST',
      headers: authHeaders(token),
      body: JSON.stringify(payload),
    }).then(r => handle<HolidayRow>(r)),

  updateHoliday: (token: string, id: string, payload: HolidayPayload) =>
    fetch(`${BASE}/${id}`, {
      method: 'PATCH',
      headers: authHeaders(token),
      body: JSON.stringify(payload),
    }).then(r => handle<HolidayRow>(r)),

  /** LV-14: the caller's optional holidays and how much of their allowance is used. */
  myOptional: (token: string) =>
    fetch(`${BASE}/optional/mine`, { headers: authHeaders(token) }).then(r => handle<OptionalHolidayOptions>(r)),

  optionalSettings: (token: string) =>
    fetch(`${BASE}/optional/settings`, { headers: authHeaders(token) }).then(r => handle<OptionalHolidaySettings[]>(r)),

  updateOptionalSettings: (token: string, locationId: string, payload: { perYear: number; needsApproval: boolean }) =>
    fetch(`${BASE}/optional/settings/${locationId}`, {
      method: 'PUT',
      headers: authHeaders(token),
      body: JSON.stringify(payload),
    }).then(r => handle<OptionalHolidaySettings>(r)),

  deleteHoliday: (token: string, id: string) =>
    fetch(`${BASE}/${id}`, {
      method: 'DELETE',
      headers: authHeaders(token),
    }).then(r => handle<void>(r)),
};
