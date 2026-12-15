import { useState } from 'react';
import { History, Undo2 } from 'lucide-react';
import { AuditLogView } from '../components/audit/AuditLogView';
import { ReversalsView } from '../components/audit/ReversalsView';
import { useAuthStore } from '../store/authStore';
import { canViewReversals } from '../lib/revert';

/** Audit History; holders of any REVERT permission also get the Reversals history (the server enforces it again). */
export default function AuditHistoryPage() {
  const permissions = useAuthStore(s => s.permissions);
  const [view, setView] = useState<'activity' | 'reversals'>('activity');
  const log = (
    <AuditLogView config={{
      title: 'Audit History',
      subtitle: 'HR-operational actions across the organization',
      showAccessCategory: false,
      exportFilenamePrefix: 'audit-history',
    }} />
  );
  if (!canViewReversals(permissions)) return log;
  const views = [
    { key: 'activity' as const, label: 'Audit history', icon: History, color: 'var(--brand)' },
    { key: 'reversals' as const, label: 'Reversals', icon: Undo2, color: 'var(--warn)' },
  ];
  return (
    <div style={{ display: 'flex', flexDirection: 'column', gap: 16 }}>
      <div role="tablist" aria-label="Audit views" className="nf-audit-pills">
        {views.map(v => (
          <button key={v.key} type="button" role="tab" aria-selected={view === v.key}
            className={`nf-audit-pill${view === v.key ? ' is-active' : ''}`} style={{ ['--pc' as string]: v.color }}
            onClick={() => setView(v.key)}>
            <v.icon size={15} />
            <span>{v.label}</span>
          </button>
        ))}
      </div>
      {view === 'reversals' ? <ReversalsView /> : log}
    </div>
  );
}
