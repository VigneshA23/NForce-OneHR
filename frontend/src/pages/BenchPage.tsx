import { useState } from 'react';
import PageTitleBlock from '../components/PageTitleBlock';
import { UsersRound, CheckCircle2 } from 'lucide-react';
import './bench/bench.css';
import { useAuthStore } from '../store/authStore';
import { hasPermission } from '../lib/permissions';
import { navLabel } from '../lib/access';
import { benchTabs, type BenchTab } from '../lib/benchAccess';
import { TabBar, type TabDef } from '../components/TabBar';
import OverviewSection from './bench/OverviewSection';
import BenchListSection from './bench/BenchListSection';
import MarkBenchSection from './bench/MarkBenchSection';
import SettingsSection from './bench/SettingsSection';
import TeamBenchSection from './bench/TeamBenchSection';
import BenchHistorySection from './bench/BenchHistorySection';

const HR_TABS: TabDef<BenchTab>[] = [
  { key: 'overview', label: 'Overview' },
  { key: 'list', label: 'Bench list' },
  { key: 'mark', label: 'Mark on bench' },
  { key: 'history', label: 'History' },
  { key: 'team', label: 'My team' },
  { key: 'settings', label: 'Settings' },
];

/**
 * Bench Management. HR/Super Admin get the full workspace (dashboard, filterable list with export,
 * mark/end, settings), each tab only with the right its data needs; a Manager only ever gets the read-only list of their own benched reports.
 */
export default function BenchPage() {
  const token = useAuthStore(s => s.token) ?? '';
  // bench:EDIT:ALL (V241) — mark/end/settings; seeded to HR Admin/Super Admin, the old gate.
  const permissions = useAuthStore(s => s.permissions);
  const canManage = hasPermission(permissions, 'bench', 'EDIT', 'ALL');
  const allowed = benchTabs(permissions);
  const [chosen, setTab] = useState<BenchTab>('overview');
  const tab = allowed.includes(chosen) ? chosen : allowed[0];
  const [flash, setFlash] = useState('');

  return (
    <div className="nf-bn">
      <PageTitleBlock card icon={UsersRound} style={{ marginBottom: 14 }}>
        <h1 style={{ fontSize: 20, fontWeight: 700, color: 'var(--txt)', margin: 0, fontFamily: 'Inter, sans-serif' }}>{navLabel('bench', 'Team Bench', permissions)}</h1>
        <p style={{ margin: '4px 0 0', color: 'var(--txt-mut)', fontSize: 13 }}>
          {canManage
            ? 'See who is benched and for how long, find people by skill, and move them back to active work.'
            : 'See which of your direct reports are currently on bench.'}
        </p>
      </PageTitleBlock>

      {canManage ? (
        <>
          <TabBar tabs={HR_TABS.filter(t => allowed.includes(t.key))} active={tab} onChange={t => { setTab(t); setFlash(''); }} ariaLabel="Bench sections" className="nf-pilltabs" style={{ marginBottom: 16 }} />
          {flash && (
            <div role="status" className="nf-bn-flash"><CheckCircle2 size={16} />{flash}</div>
          )}
          {tab === 'overview' && <OverviewSection token={token} />}
          {tab === 'list' && <BenchListSection token={token} />}
          {tab === 'mark' && <MarkBenchSection token={token} onMarked={name => { setFlash(`${name} is now on bench.`); if (allowed.includes('list')) setTab('list'); }} />}
          {tab === 'history' && <BenchHistorySection token={token} />}
          {tab === 'team' && <TeamBenchSection token={token} />}
          {tab === 'settings' && <SettingsSection token={token} />}
        </>
      ) : (
        <TeamBenchSection token={token} />
      )}
    </div>
  );
}
