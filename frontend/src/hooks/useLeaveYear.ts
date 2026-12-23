import { useEffect, useState } from 'react';
import { leaveApi, type LeaveYearView } from '../api/leave';
import { setLeaveYearRules } from '../utils/leaveDays';

/** One request per page load, shared by every component that asks. */
let cached: Promise<LeaveYearView> | null = null;
let cachedToken: string | null = null;

/**
 * YE-06: the organisation's leave year from `GET /api/leave/leave-year`. Sets the leave-year rules (start month
 * and any leave-year changes) the leaveDays helpers (daysByYear, leaveYearLabel, ...) use, and returns the
 * server's view: null until it arrives (or if it fails — the helpers then keep the January default, as before YE-06).
 */
export function useLeaveYear(token: string | null | undefined): LeaveYearView | null {
  const [view, setView] = useState<LeaveYearView | null>(null);
  useEffect(() => {
    if (!token) return;
    if (!cached || cachedToken !== token) {
      cachedToken = token;
      cached = leaveApi.leaveYear(token).then(v => {
        setLeaveYearRules(v.baseMonth ?? v.startMonth, v.changes ?? []);
        return v;
      });
      cached.catch(() => { cached = null; });
    }
    let live = true;
    cached.then(v => { if (live) setView(v); }).catch(() => { /* keep the default */ });
    return () => { live = false; };
  }, [token]);
  return view;
}

/** Tests only. */
export function resetLeaveYearCache(): void {
  cached = null;
  cachedToken = null;
}
