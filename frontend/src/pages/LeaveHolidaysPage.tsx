import { useEffect, useState } from 'react';
import { useLocation, useSearchParams } from 'react-router-dom';
import LeavePage from './LeavePage';
import HolidaysPage from './HolidaysPage';
import { TabBar } from '../components/TabBar';

// Single top-level "Leave & Holidays" module (one NavItem, one route — see nav.config.ts and
// App.tsx) presenting its two existing sub-modules, Leave and Holidays, *sequentially*: exactly
// one renders at a time, in this same content area, switched via the tab bar below — never both
// side by side. Both sub-components are reused completely unmodified (same state, API calls,
// filtering, styling, and behavior as before); this file only adds the tab switcher on top.
type LeaveHolidaysTab = 'leave' | 'holidays';

const TABS: { key: LeaveHolidaysTab; label: string }[] = [
  { key: 'leave', label: 'Leave' },
  { key: 'holidays', label: 'Holidays' },
];

export default function LeaveHolidaysPage() {
  // LV-14: "Take" on an optional holiday (Holidays tab) opens the leave request form on it.
  const [optionalHolidayId, setOptionalHolidayId] = useState<string | null>(null);
  // ?applyFor=YYYY-MM-DD (Attendance's day details, "Request Leave"): open the request form with that date filled in.
  const [searchParams, setSearchParams] = useSearchParams();
  // Notifications link to a tab: ?tab=holidays (a holiday changed), ?section=comp-off (My Comp-Off, on the Leave tab).
  const linkedTab: LeaveHolidaysTab = searchParams.get('tab') === 'holidays' ? 'holidays' : 'leave';
  const [tab, setTab] = useState<LeaveHolidaysTab>(linkedTab);
  // On every navigation here (also to the link already open), not when the user only switches tabs.
  const { key: visit } = useLocation();
  useEffect(() => { setTab(linkedTab); }, [visit, linkedTab]);
  const applyFor = searchParams.get('applyFor');
  const applyForDate = applyFor && /^\d{4}-\d{2}-\d{2}$/.test(applyFor) ? applyFor : null;
  const clearApplyFor = () => {
    if (!applyFor) return; // nothing to clear: no navigation, so the open tab stays
    setSearchParams(prev => {
      const next = new URLSearchParams(prev);
      next.delete('applyFor');
      return next;
    }, { replace: true });
  };

  return (
    <div>
      <TabBar tabs={TABS} active={tab} onChange={setTab} ariaLabel="Leave and holidays" style={{ marginBottom: 16 }} />
      {tab === 'leave'
        ? <LeavePage optionalHolidayId={optionalHolidayId} onOptionalHolidayHandled={() => setOptionalHolidayId(null)}
            applyForDate={applyForDate} onApplyForHandled={clearApplyFor} />
        : <HolidaysPage onTakeOptional={id => { setOptionalHolidayId(id); setTab('leave'); }} />}
    </div>
  );
}
