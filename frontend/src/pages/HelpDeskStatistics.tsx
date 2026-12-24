import { useEffect, useState } from 'react';
import { Clock, Star, ThumbsUp } from 'lucide-react';
import DashTile from '../components/DashTile';
import { hrHelpdeskApi, type HelpdeskAnalytics, type HelpdeskContentStat } from '../api/helpdesk';
import { resolutionTimeLabel } from '../lib/helpdeskStats';

/** Help Desk statistics (helpdesk:VIEW:ALL, enforced by the server): read-only figures across every ticket. */
export default function HelpDeskStatistics({ token }: { token: string }) {
  const [stats, setStats] = useState<HelpdeskAnalytics | null>(null);
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    let cancelled = false;
    hrHelpdeskApi.analytics(token)
      .then(s => { if (!cancelled) setStats(s); })
      .catch(e => { if (!cancelled) setError(e instanceof Error ? e.message : 'Could not load the statistics'); });
    return () => { cancelled = true; };
  }, [token]);

  if (error) return <div className="nf-rq-panel nf-rq-loading">{error}</div>;
  if (!stats) return <div className="nf-rq-panel nf-rq-loading">Loading…</div>;

  const { averageRating, ratingCount, percentSatisfied } = stats.satisfaction;
  return (
    <>
      <div className="nf-rq-kpis">
        <DashTile icon={<Clock size={20} />} accent="var(--info)" label="Average time to resolve" value={resolutionTimeLabel(stats.averageResolutionHours)} />
        <DashTile icon={<Star size={20} />} accent="var(--warn)" label="Average rating" value={averageRating == null ? '-' : `${averageRating.toFixed(1)} / 5`} />
        <DashTile icon={<ThumbsUp size={20} />} accent="var(--ok)" label="Rated 4 or 5" value={ratingCount ? `${Math.round(percentSatisfied)}%` : '-'} />
      </div>
      <p className="nf-rq-note">
        {ratingCount ? `Based on ${ratingCount} rating${ratingCount === 1 ? '' : 's'} from employees.` : 'No ticket has been rated yet.'}
      </p>

      <StatTable title="Tickets by topic" head={['Topic', 'Tickets']} empty="No tickets yet."
        rows={stats.categoryBreakdown.map(c => [c.categoryName, c.ticketCount])} />
      <StatTable title="Workload by assignee" head={['Assignee', 'Active tickets', 'Average time to resolve']} empty="No tickets are assigned yet."
        rows={stats.agentWorkload.map(a => [a.agentName, a.activeTicketCount, resolutionTimeLabel(a.averageResolutionHours)])} />
      <StatTable title="Most viewed help articles" head={['Article', 'Views']} empty="No published help articles." rows={contentRows(stats.topContent)} />
      <StatTable title="Help articles nobody has opened" head={['Article', 'Views']} empty="Every published article has been opened."
        rows={contentRows(stats.zeroViewContent)} />
    </>
  );
}

const contentRows = (items: HelpdeskContentStat[]) => items.map(c => [c.title, c.viewCount]);

function StatTable({ title, head, rows, empty }: { title: string; head: string[]; rows: (string | number)[][]; empty: string }) {
  return (
    <div className="nf-rq-card">
      <div className="nf-rq-panel-head"><h3 className="nf-rq-panel-title">{title}</h3></div>
      <div className="nf-rq-table-wrap">
        <table className="nf-rq-table">
          <thead><tr>{head.map(h => <th key={h}>{h}</th>)}</tr></thead>
          <tbody>
            {rows.length === 0
              ? <tr><td colSpan={head.length} className="nf-rq-dim">{empty}</td></tr>
              : rows.map((r, i) => <tr key={i} style={{ cursor: 'default' }}>{r.map((v, j) => <td key={head[j]} data-label={head[j]}>{v}</td>)}</tr>)}
          </tbody>
        </table>
      </div>
    </div>
  );
}
