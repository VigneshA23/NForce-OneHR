import { useCallback, useEffect, useMemo, useState } from 'react';
import { useNavigate } from 'react-router-dom';
import { AlertTriangle, CalendarClock, CheckCircle2, Hourglass, Search, Settings2, UserX } from 'lucide-react';
import DashTile from '../../components/DashTile';
import { TabBar } from '../../components/TabBar';
import { PersonCell } from '../../components/PersonCell';
import { useToast } from '../../context/ToastContext';
import {
  probationApi, type ProbationFilter, type ProbationRow, type ProbationSettings, type ProbationStats,
} from '../../api/probation';
import { StatusPill } from '../profile/ProbationCard';

const fmt = (iso: string | null) =>
  iso ? new Date(`${iso}T00:00:00`).toLocaleDateString('en-GB', { day: 'numeric', month: 'short', year: 'numeric' }) : '—';

const TYPES: { key: 'fullTimeMonths' | 'partTimeMonths' | 'contractMonths' | 'internMonths'; label: string }[] = [
  { key: 'fullTimeMonths', label: 'Full time' },
  { key: 'partTimeMonths', label: 'Part time' },
  { key: 'contractMonths', label: 'Contract' },
  { key: 'internMonths', label: 'Intern' },
];

const btn = (primary = false): React.CSSProperties => ({
  background: primary ? 'var(--brand)' : 'var(--raised2)', color: primary ? '#fff' : 'var(--txt)',
  border: primary ? 'none' : '1px solid var(--line2)', borderRadius: 8, padding: '7px 14px', fontSize: 12.5,
  fontWeight: 600, cursor: 'pointer', display: 'inline-flex', alignItems: 'center', gap: 6,
});

const num: React.CSSProperties = {
  width: 90, background: 'var(--shell)', border: '1px solid var(--line2)', borderRadius: 8, padding: '7px 10px',
  color: 'var(--txt)', fontSize: 13,
};

/** Probation policy: default length, per-type overrides, reminders, extension cap, auto-confirm. */
function SettingsPanel({ token, canEdit, onClose }: { token: string; canEdit: boolean; onClose: () => void }) {
  const { showToast } = useToast();
  const [s, setS] = useState<ProbationSettings | null>(null);
  const [saving, setSaving] = useState(false);
  useEffect(() => { probationApi.settings(token).then(setS).catch(e => showToast('error', e.message)); }, [token, showToast]);
  if (!s) return <div className="nf-ob-card" style={{ padding: 20, marginBottom: 16 }}>Loading probation policy…</div>;
  const set = (patch: Partial<ProbationSettings>) => setS({ ...s, ...patch });
  const intOrNull = (v: string) => (v === '' ? null : Math.max(0, Math.min(24, parseInt(v, 10) || 0)));

  async function save() {
    setSaving(true);
    try {
      setS(await probationApi.updateSettings(s!, token));
      showToast('success', 'Probation policy saved');
      onClose();
    } catch (e) {
      showToast('error', e instanceof Error ? e.message : 'Save failed');
    } finally { setSaving(false); }
  }

  const row: React.CSSProperties = { display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 16, padding: '10px 0', borderBottom: '1px solid var(--line)', fontSize: 13, color: 'var(--txt)' };
  return (
    <div className="nf-ob-card" style={{ padding: '18px 22px', marginBottom: 16 }}>
      <div style={{ fontSize: 15, fontWeight: 700, color: 'var(--txt)', marginBottom: 4 }}>Probation policy</div>
      <div style={{ fontSize: 12.5, color: 'var(--txt-mut)', marginBottom: 8 }}>
        Applies to new joiners: the probation end date defaults to the joining date plus this length. Existing employees are not changed.
      </div>
      <fieldset disabled={!canEdit} style={{ border: 'none', padding: 0, margin: 0 }}>
        <label style={row}>New joiners start on probation
          <input type="checkbox" checked={s.enabled} onChange={e => set({ enabled: e.target.checked })} />
        </label>
        <label style={row}>Default probation length (months)
          <input type="number" min={0} max={24} style={num} value={s.defaultMonths} onChange={e => set({ defaultMonths: intOrNull(e.target.value) ?? 0 })} />
        </label>
        {TYPES.map(t => (
          <label key={t.key} style={row}>
            <span>{t.label} <span style={{ color: 'var(--txt-mut)' }}>— months, blank = default, 0 = no probation</span></span>
            <input type="number" min={0} max={24} style={num} value={s[t.key] ?? ''} placeholder={String(s.defaultMonths)}
              onChange={e => set({ [t.key]: intOrNull(e.target.value) } as Partial<ProbationSettings>)} />
          </label>
        ))}
        <label style={row}>Remind manager and HR this many days before the end date
          <input type="number" min={0} max={90} style={num} value={s.reminderDaysBefore} onChange={e => set({ reminderDaysBefore: Math.max(0, Math.min(90, parseInt(e.target.value, 10) || 0)) })} />
        </label>
        <label style={row}>Maximum number of extensions
          <input type="number" min={0} max={10} style={num} value={s.maxExtensions} onChange={e => set({ maxExtensions: Math.max(0, Math.min(10, parseInt(e.target.value, 10) || 0)) })} />
        </label>
        <label style={{ ...row, borderBottom: 'none' }}>
          <span>Confirm automatically when probation ends with no decision <span style={{ color: 'var(--txt-mut)' }}>(otherwise manager and HR get a “confirmation pending” notice)</span></span>
          <input type="checkbox" checked={s.autoConfirm} onChange={e => set({ autoConfirm: e.target.checked })} />
        </label>
      </fieldset>
      <div style={{ display: 'flex', gap: 8, marginTop: 12 }}>
        {canEdit && <button type="button" style={btn(true)} disabled={saving} onClick={save}>{saving ? 'Saving…' : 'Save policy'}</button>}
        <button type="button" style={btn()} onClick={onClose}>Close</button>
      </div>
    </div>
  );
}

/** HR view of probation across the organisation (Onboarding → Probation). */
export function ProbationView({ token, canEdit }: { token: string; canEdit: boolean }) {
  const { showToast } = useToast();
  const navigate = useNavigate();
  const [filter, setFilter] = useState<ProbationFilter>('ACTIVE');
  const [rows, setRows] = useState<ProbationRow[]>([]);
  const [stats, setStats] = useState<ProbationStats | null>(null);
  const [loading, setLoading] = useState(true);
  const [search, setSearch] = useState('');
  const [showSettings, setShowSettings] = useState(false);

  const load = useCallback(() => {
    setLoading(true);
    probationApi.list(filter, token)
      .then(r => { setRows(r.rows); setStats(r.stats); })
      .catch(e => showToast('error', e instanceof Error ? e.message : 'Failed to load probation'))
      .finally(() => setLoading(false));
  }, [filter, token, showToast]);
  useEffect(() => { load(); }, [load]);

  const shown = useMemo(() => {
    const q = search.trim().toLowerCase();
    return q ? rows.filter(r => r.fullName.toLowerCase().includes(q) || (r.employeeCode ?? '').toLowerCase().includes(q)) : rows;
  }, [rows, search]);

  return (
    <div>
      <div className="nf-kpi-2x2-mobile nf-ob-kpis">
        <DashTile icon={<Hourglass size={15} />} label="On probation" value={String(stats?.onProbation ?? 0)} sub="Including extended" accent="var(--info)" />
        <DashTile icon={<CalendarClock size={15} />} label="Ending in 30 days" value={String(stats?.endingSoon ?? 0)} sub="Decision due soon" accent="var(--warn)" />
        <DashTile icon={<AlertTriangle size={15} />} label="Confirmation pending" value={String(stats?.overdue ?? 0)} sub="Probation ended, no decision" accent={(stats?.overdue ?? 0) > 0 ? 'var(--risk)' : 'var(--brand)'} />
        <DashTile icon={<CheckCircle2 size={15} />} label="Confirmed (30 days)" value={String(stats?.confirmedLast30Days ?? 0)} sub="Recently confirmed" accent="var(--ok)" />
        <DashTile icon={<UserX size={15} />} label="No probation on file" value={String(stats?.notSet ?? 0)} sub="Neither dates set" accent="var(--brand)" />
      </div>

      {showSettings && <SettingsPanel token={token} canEdit={canEdit} onClose={() => { setShowSettings(false); load(); }} />}

      <TabBar
        ariaLabel="Probation status"
        className="nf-pilltabs"
        style={{ marginBottom: 16 }}
        active={filter}
        onChange={(k: ProbationFilter) => { setFilter(k); setSearch(''); }}
        tabs={[
          { key: 'ACTIVE', label: 'On probation', count: (stats?.onProbation ?? 0) + (stats?.overdue ?? 0) },
          { key: 'ENDING_SOON', label: 'Ending in 30 days', count: stats?.endingSoon },
          { key: 'OVERDUE', label: 'Confirmation pending', count: stats?.overdue },
          { key: 'CONFIRMED', label: 'Confirmed' },
          { key: 'NOT_SET', label: 'No probation on file', count: stats?.notSet },
        ]}
      />

      <div className="nf-ob-toolbar">
        <div className="nf-ob-search">
          <Search size={14} />
          <input value={search} onChange={e => setSearch(e.target.value)} placeholder="Search by employee name or code…" />
        </div>
        <span className="nf-ob-found">{loading ? 'Loading…' : `${shown.length} record(s) found`}</span>
        <button type="button" style={{ ...btn(), marginLeft: 'auto' }} onClick={() => setShowSettings(v => !v)}>
          <Settings2 size={14} /> Probation policy
        </button>
      </div>

      <div className="nf-ob-card">
        <div style={{ overflowX: 'auto' }}>
          <table className="nf-ob-table" style={{ minWidth: 760 }}>
            <thead>
              <tr>
                <th>Employee</th>
                <th>Department</th>
                <th>Manager</th>
                <th>Joined</th>
                <th>Probation ends</th>
                <th>Status</th>
                <th>{filter === 'CONFIRMED' ? 'Confirmed on' : 'Days left'}</th>
                <th />
              </tr>
            </thead>
            <tbody>
              {!loading && shown.length === 0 && (
                <tr><td colSpan={8} style={{ textAlign: 'center', padding: 28, color: 'var(--txt-mut)' }}>
                  {filter === 'NOT_SET' ? 'Every active employee has probation dates on file.' : 'No employees here.'}
                </td></tr>
              )}
              {shown.map(r => (
                <tr key={r.userId}>
                  <td><PersonCell userId={r.userId} name={r.fullName} code={r.employeeCode} /></td>
                  <td>{r.departmentName ?? '—'}</td>
                  <td>{r.managerName ?? '—'}</td>
                  <td>{fmt(r.joiningDate)}</td>
                  <td>{fmt(r.probationEndDate)}{r.extensionCount > 0 && <span style={{ color: 'var(--txt-mut)', fontSize: 11.5 }}> · extended ×{r.extensionCount}</span>}</td>
                  <td><StatusPill status={r.status} /></td>
                  <td>
                    {filter === 'CONFIRMED' ? fmt(r.confirmationDate)
                      : r.daysRemaining == null ? '—'
                      : r.daysRemaining < 0 ? <span style={{ color: 'var(--risk)', fontWeight: 600 }}>{-r.daysRemaining} overdue</span>
                      : r.daysRemaining}
                  </td>
                  <td>
                    <button type="button" style={btn()} onClick={() => navigate(`/profile/${r.userId}?tab=job`)}>
                      {canEdit && r.status !== 'CONFIRMED' ? 'Review' : 'View'}
                    </button>
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      </div>
    </div>
  );
}
