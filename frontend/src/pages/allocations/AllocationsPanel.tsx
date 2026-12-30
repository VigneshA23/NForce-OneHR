import { useCallback, useEffect, useMemo, useState } from 'react';
import { AlertTriangle, CalendarDays, CalendarX, ListChecks, Pencil, Search, Trash2, X } from 'lucide-react';
import { usePaged } from '../../components/usePaged';
import { TablePagination } from '../../components/TablePagination';
import { projectAllocationsApi, type AllocationChange, type EmployeeCapacity } from '../../api/projectAllocations';
import { ALLOCATION_STATE_LABEL, effectiveEnd, openAllocationRows, type AllocationRow } from '../../lib/allocations';

type Mode = 'edit' | 'release' | 'remove';

const TITLES: Record<Mode, { title: string; hint: string }> = {
  edit: { title: 'Edit allocation', hint: 'Change the capacity or the planned end date' },
  release: { title: 'Release early', hint: 'Set the last day on this project' },
  remove: { title: 'Remove allocation', hint: 'For an allocation made by mistake' },
};

const localToday = () => new Date().toLocaleDateString('en-CA'); // YYYY-MM-DD, local

/** US-B03: current and upcoming allocations; those the server allows can be edited, released early or removed. */
export default function AllocationsPanel({ token }: { token: string }) {
  const [people, setPeople] = useState<EmployeeCapacity[] | null>(null);
  const [loadError, setLoadError] = useState('');
  const [search, setSearch] = useState('');
  const [open, setOpen] = useState<{ mode: Mode; row: AllocationRow } | null>(null);
  const [capacity, setCapacity] = useState('');
  const [date, setDate] = useState('');
  const [error, setError] = useState('');
  const [warning, setWarning] = useState('');
  const [saving, setSaving] = useState(false);

  const load = useCallback(() => {
    projectAllocationsApi.capacity(token)
      .then(p => { setPeople(p); setLoadError(''); })
      .catch(e => setLoadError(e instanceof Error ? e.message : 'Failed to load allocations'));
  }, [token]);
  useEffect(load, [load]);

  const rows = useMemo(() => {
    const q = search.trim().toLowerCase();
    return openAllocationRows(people ?? [], localToday())
      .filter(r => !q || r.employeeName.toLowerCase().includes(q) || (r.projectName ?? '').toLowerCase().includes(q));
  }, [people, search]);
  const paged = usePaged(rows);

  function start(mode: Mode, row: AllocationRow) {
    setOpen({ mode, row });
    setCapacity(String(row.capacityPercent));
    setDate((mode === 'release' ? row.actualEndDate : row.endDate) ?? '');
    setError(''); setWarning('');
  }

  async function save(confirm: boolean) {
    if (!open) return;
    const { mode, row } = open;
    setError('');
    let change: AllocationChange = {};
    if (mode === 'edit') {
      if (!/^\d+$/.test(capacity) || +capacity < 1 || +capacity > 100) { setError('Capacity % must be a whole number from 1 to 100'); return; }
      if (!date && row.endDate) { setError('Choose an end date'); return; } // an ongoing one may stay blank
      change = { capacityPercent: Number(capacity), endDate: !date || date === row.endDate ? undefined : date, confirm };
    } else if (mode === 'release') {
      if (!date) { setError('Choose the last day on this project'); return; }
      change = { actualEndDate: date };
    }
    setSaving(true);
    try {
      if (mode === 'remove') {
        await projectAllocationsApi.remove(token, row.id);
      } else {
        const res = await projectAllocationsApi.update(token, row.id, change);
        if (!res.id) { setWarning(res.warning ?? 'This would take the employee over 100%.'); return; }
      }
      setOpen(null);
      load();
    } catch (e) {
      setError(e instanceof Error ? e.message : 'Failed to save the allocation');
    } finally {
      setSaving(false);
    }
  }

  return (
    <div className={open ? 'nf-pa-grid is-projects is-open' : 'nf-pa-grid is-projects'}>
      <div className="nf-pa-card" style={{ minWidth: 0 }}>
        <div className="nf-pa-head">
          <span className="nf-pa-ico"><ListChecks size={16} /></span>
          <div className="nf-pa-titles">
            <span>Current and upcoming allocations</span>
            <small>Allocations that have ended are not listed.</small>
          </div>
        </div>
        <div className="nf-pa-body">
          <div className="nf-pa-search">
            <Search size={14} />
            <input placeholder="Search employee or project" value={search} onChange={e => setSearch(e.target.value)} />
          </div>
          {loadError && <div role="alert" className="nf-pa-alert"><AlertTriangle size={14} />{loadError}</div>}
        </div>
        <div style={{ overflowX: 'auto' }}>
          <table className="nf-pa-table">
            <thead><tr><th>Employee</th><th>Project</th><th>Capacity</th><th>Dates</th><th>Status</th><th /></tr></thead>
            <tbody>
              {paged.pageRows.map(r => (
                <tr key={r.id}>
                  <td className="is-strong">{r.employeeName}</td>
                  <td>{r.projectName ?? 'Unnamed project'}</td>
                  <td>{r.capacityPercent}%</td>
                  <td>
                    <span className="nf-pa-dates"><CalendarDays size={12} />{r.startDate} to {effectiveEnd(r) ?? 'Ongoing'}</span>
                    {r.actualEndDate && <small style={{ display: 'block', marginTop: 3, color: 'var(--txt-dim)' }}>Released early (planned {r.endDate ?? 'ongoing'})</small>}
                  </td>
                  <td><span className={`nf-pa-pill ${r.state === 'CURRENT' ? 'is-ok' : 'is-off'}`}><i />{ALLOCATION_STATE_LABEL[r.state]}</span></td>
                  <td style={{ textAlign: 'right', whiteSpace: 'nowrap' }}>
                    {r.editable && (
                      <span style={{ display: 'inline-flex', gap: 6 }}>
                        <button type="button" className="nf-pa-edit" title="Edit" aria-label={`Edit ${r.employeeName} on ${r.projectName}`} onClick={() => start('edit', r)}><Pencil size={14} /></button>
                        <button type="button" className="nf-pa-edit" title="Release early" aria-label={`Release ${r.employeeName} from ${r.projectName}`} onClick={() => start('release', r)}><CalendarX size={14} /></button>
                        <button type="button" className="nf-pa-edit" title="Remove" aria-label={`Remove ${r.employeeName} from ${r.projectName}`} onClick={() => start('remove', r)}><Trash2 size={14} /></button>
                      </span>
                    )}
                  </td>
                </tr>
              ))}
              {rows.length === 0 && !loadError && (
                <tr><td colSpan={6} className="nf-pa-cellmsg">{!people ? 'Loading…' : search.trim() ? 'No allocations match' : 'No current or upcoming allocations'}</td></tr>
              )}
            </tbody>
          </table>
        </div>
        <TablePagination {...paged.pagerProps} noun="allocations" />
      </div>

      {open && (
        <div className="nf-pa-card">
          <div className="nf-pa-head">
            <span className="nf-pa-ico">{open.mode === 'edit' ? <Pencil size={15} /> : open.mode === 'release' ? <CalendarX size={15} /> : <Trash2 size={15} />}</span>
            <div className="nf-pa-titles">
              <span>{TITLES[open.mode].title}</span>
              <small>{TITLES[open.mode].hint}</small>
            </div>
            <button type="button" className="nf-pa-x" aria-label="Close form" onClick={() => setOpen(null)} disabled={saving}><X size={15} /></button>
          </div>
          <div className="nf-pa-body nf-pa-form">
            <div style={{ fontSize: 13, color: 'var(--txt)' }}>
              <b>{open.row.employeeName}</b> on <b>{open.row.projectName ?? 'Unnamed project'}</b>, from {open.row.startDate}
            </div>
            {open.mode === 'edit' && (
              <div className="nf-pa-field">
                <label htmlFor="alloc-cap">Capacity %</label>
                <input id="alloc-cap" type="number" min={1} max={100} value={capacity} className="nf-pa-input"
                  onChange={e => { setCapacity(e.target.value); setWarning(''); }} />
              </div>
            )}
            {open.mode !== 'remove' && (
              <div className="nf-pa-field">
                <label htmlFor="alloc-date">{open.mode === 'edit' ? 'Planned end date' : 'Last day on the project'}</label>
                <input id="alloc-date" type="date" min={open.row.startDate} max={open.mode === 'release' ? open.row.endDate ?? undefined : undefined}
                  value={date} className="nf-pa-input" onChange={e => { setDate(e.target.value); setWarning(''); }} />
              </div>
            )}
            {open.mode === 'remove' && (
              <div role="alert" className="nf-pa-alert">
                <AlertTriangle size={14} />
                <span>This deletes the allocation and cannot be undone. If the work has started, use Release early instead so the history is kept.</span>
              </div>
            )}
            {warning && <div role="alert" className="nf-pa-alert is-warn"><AlertTriangle size={14} /><span>{warning}. Nothing has been saved yet.</span></div>}
            {error && <div role="alert" className="nf-pa-alert"><AlertTriangle size={14} />{error}</div>}
            <div className="nf-pa-btnrow">
              <button type="button" className="nf-pa-ghost" onClick={() => setOpen(null)} disabled={saving}>Cancel</button>
              <button type="button" className="nf-pa-primary" onClick={() => save(!!warning)} disabled={saving}>
                {saving ? 'Saving…' : open.mode === 'remove' ? 'Remove allocation' : warning ? 'Save anyway' : open.mode === 'release' ? 'Release' : 'Save'}
              </button>
            </div>
          </div>
        </div>
      )}
    </div>
  );
}
