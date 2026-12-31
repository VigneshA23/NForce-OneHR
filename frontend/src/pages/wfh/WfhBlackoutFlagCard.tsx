import { useEffect, useState } from 'react';
import { CalendarOff } from 'lucide-react';
import { wfhBlackoutApi, type WfhBlackoutFlag } from '../../api/wfhBlackout';
import './wfhRoster.css';

/**
 * WFH-06, Approval Center: approved Work From Home days that now fall on a blackout date. A manager sees their
 * team's, HR sees everyone's. They are only flagged here and in a notification, never cancelled automatically.
 */
const DAY = { weekday: 'short', day: 'numeric', month: 'short', year: 'numeric' } as const;
const fmt = (s: string) => { const [y, m, d] = s.split('-').map(Number); return new Date(y, m - 1, d).toLocaleDateString('en-IN', DAY); };
const MODE: Record<string, string> = { FIRST_HALF: 'first half', SECOND_HALF: 'second half' };

export default function WfhBlackoutFlagCard({ token }: { token: string }) {
  const [items, setItems] = useState<WfhBlackoutFlag[] | null>(null);
  useEffect(() => {
    let live = true;
    wfhBlackoutApi.flagged(token).then(r => live && setItems(r)).catch(() => live && setItems([]));
    return () => { live = false; };
  }, [token]);

  if (!items || items.length === 0) return null;
  return (
    <section className="bf-wrap" data-testid="wfh-blackout-flags" aria-label="Approved Work From Home on blackout dates">
      <h2 className="bf-title"><CalendarOff size={14} aria-hidden style={{ verticalAlign: '-2px', marginRight: 6 }} />Approved Work From Home on blackout dates</h2>
      <p className="bf-sub">These were approved before HR blocked the date. Nothing was cancelled. Please check with the employee, who can withdraw it, or ask HR to cancel it.</p>
      <div className="bf-list">
        {items.map(f => (
          <div key={f.requestId} className="bf-card" data-testid="wfh-blackout-flag">
            <div className="bf-name">{f.employeeName}</div>
            <div className="bf-line">{fmt(f.date)}{f.mode && MODE[f.mode] ? `, ${MODE[f.mode]}` : ''}</div>
            <div className="bf-meta">Blocked for {f.scopeName}: {f.reason}</div>
          </div>
        ))}
      </div>
    </section>
  );
}
