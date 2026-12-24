import { useEffect, useMemo, useState } from 'react';
import { projectAllocationsApi, type EmployeeCapacity } from '../../api/projectAllocations';
import { card, inputStyle, labelStyle, th, td, CardTitle, Empty, ErrorBox, ghostBtn, primaryBtn } from '../bench/ui';

type Alloc = EmployeeCapacity['allocations'][number];

/** US-B07: edit % / planned end, or end early. Ending early records actualEndDate; the planned end stays as is. */
function EditAllocation({ token, alloc, onDone }: { token: string; alloc: Alloc; onDone: (changed: boolean) => void }) {
  const [percent, setPercent] = useState(String(alloc.capacityPercent));
  const [endDate, setEndDate] = useState(alloc.endDate);
  const [actual, setActual] = useState(alloc.actualEndDate ?? '');
  const [warning, setWarning] = useState('');
  const [error, setError] = useState('');
  const [busy, setBusy] = useState(false);
  const ended = !!alloc.actualEndDate;

  const pct = Number(percent);
  const percentOk = Number.isInteger(pct) && pct >= 1 && pct <= 100;
  const actualOk = !actual || (actual >= alloc.startDate && actual <= endDate);
  const endOk = endDate >= alloc.startDate;
  const valid = percentOk && endOk && actualOk;

  async function save(confirm: boolean) {
    setBusy(true); setError('');
    try {
      const body: Record<string, unknown> = { confirm };
      if (pct !== alloc.capacityPercent) body.capacityPercent = pct;
      if (!ended && endDate !== alloc.endDate) body.endDate = endDate;
      if (actual && actual !== alloc.actualEndDate) body.actualEndDate = actual;
      const res = await projectAllocationsApi.update(token, alloc.allocationId, body);
      if (!res.saved) { setWarning(res.warning ?? 'This would put the employee over 100%.'); return; }
      onDone(true);
    } catch (e) {
      setError(e instanceof Error ? e.message : 'Could not update the allocation');
    } finally { setBusy(false); }
  }

  const field = { ...inputStyle, width: 150 };
  return (
    <div style={{ marginTop: 6, padding: 12, border: '1px solid var(--line)', borderRadius: 12, background: 'var(--raised)' }}>
      <div style={{ display: 'flex', gap: 12, flexWrap: 'wrap', alignItems: 'flex-end' }}>
        <div>
          <label style={labelStyle}>Capacity %</label>
          <input type="number" min={1} max={100} value={percent} onChange={e => { setPercent(e.target.value); setWarning(''); }} style={{ ...field, width: 100 }} />
        </div>
        <div>
          <label style={labelStyle}>Planned end date</label>
          <input type="date" value={endDate} min={alloc.startDate} disabled={ended}
            onChange={e => { setEndDate(e.target.value); setWarning(''); }} style={field} />
        </div>
        <div>
          <label style={labelStyle}>End early on (actual end)</label>
          <input type="date" value={actual} min={alloc.startDate} max={endDate}
            onChange={e => { setActual(e.target.value); setWarning(''); }} style={field} />
        </div>
      </div>
      {!percentOk && <div style={{ color: 'var(--risk)', fontSize: 12, marginTop: 6 }}>Capacity must be a whole number from 1 to 100.</div>}
      {!endOk && <div style={{ color: 'var(--risk)', fontSize: 12, marginTop: 6 }}>Planned end cannot be before the start ({alloc.startDate}).</div>}
      {!actualOk && <div style={{ color: 'var(--risk)', fontSize: 12, marginTop: 6 }}>Actual end must fall between {alloc.startDate} and the planned end.</div>}
      <ErrorBox message={error} />
      {warning && <div style={{ color: 'var(--warn, #b45309)', fontSize: 12.5, marginTop: 8 }}>{warning}. Save anyway?</div>}
      <div style={{ display: 'flex', gap: 8, marginTop: 10 }}>
        <button type="button" style={primaryBtn(busy || !valid)} disabled={busy || !valid} onClick={() => save(!!warning)}>
          {warning ? 'Save anyway' : 'Save'}
        </button>
        <button type="button" style={ghostBtn} onClick={() => onDone(false)}>Cancel</button>
      </div>
    </div>
  );
}

/**
 * US-B13: team capacity view with optional department/project filters (ANDed server-side).
 * Visibility is enforced by the backend (direct-report hierarchy, same as Leave approvals) — the
 * dropdown options come from the caller's own unfiltered view, so they never list anything outside it.
 */
export default function TeamCapacityTab({ token }: { token: string }) {
  const [all, setAll] = useState<EmployeeCapacity[]>([]);
  const [rows, setRows] = useState<EmployeeCapacity[]>([]);
  const [departmentId, setDepartmentId] = useState('');
  const [projectId, setProjectId] = useState('');
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState('');
  const [editing, setEditing] = useState<string | null>(null);
  const [reload, setReload] = useState(0);

  useEffect(() => {
    projectAllocationsApi.capacity(token).then(setAll).catch(() => setAll([]));
  }, [token, reload]);

  useEffect(() => {
    setLoading(true);
    setError('');
    projectAllocationsApi.capacity(token, { departmentId, projectId })
      .then(setRows)
      .catch(e => { setRows([]); setError(e instanceof Error ? e.message : 'Failed to load capacity'); })
      .finally(() => setLoading(false));
  }, [token, departmentId, projectId, reload]);

  const { departments, projects } = useMemo(() => {
    const d = new Map<string, string>(), p = new Map<string, string>();
    all.forEach(r => {
      if (r.departmentId) d.set(r.departmentId, r.departmentName ?? 'Unnamed department');
      r.allocations.forEach(a => p.set(a.projectId, a.projectName ?? 'Unnamed project'));
    });
    const sorted = (m: Map<string, string>) => [...m].map(([id, name]) => ({ id, name })).sort((a, b) => a.name.localeCompare(b.name));
    return { departments: sorted(d), projects: sorted(p) };
  }, [all]);

  const select = { ...inputStyle, width: 220 };

  return (
    <div style={card}>
      <CardTitle>Team Capacity</CardTitle>
      <div style={{ display: 'flex', gap: 12, flexWrap: 'wrap', alignItems: 'flex-end', marginBottom: 14 }}>
        <div>
          <label style={labelStyle} htmlFor="cap-dept">Department</label>
          <select id="cap-dept" value={departmentId} onChange={e => setDepartmentId(e.target.value)} style={select}>
            <option value="">All departments</option>
            {departments.map(d => <option key={d.id} value={d.id}>{d.name}</option>)}
          </select>
        </div>
        <div>
          <label style={labelStyle} htmlFor="cap-proj">Project</label>
          <select id="cap-proj" value={projectId} onChange={e => setProjectId(e.target.value)} style={select}>
            <option value="">All projects</option>
            {projects.map(p => <option key={p.id} value={p.id}>{p.name}</option>)}
          </select>
        </div>
      </div>

      <ErrorBox message={error} />
      {loading ? <Empty>Loading…</Empty> : rows.length === 0 ? <Empty>No team members match these filters.</Empty> : (
        <div style={{ overflowX: 'auto' }}>
          <table style={{ width: '100%', borderCollapse: 'collapse' }}>
            <thead>
              <tr><th style={th}>Employee</th><th style={th}>Department</th><th style={th}>Projects</th><th style={th}>Total capacity</th></tr>
            </thead>
            <tbody>
              {rows.map(r => (
                <tr key={r.employeeId}>
                  <td style={td}>{r.employeeName}</td>
                  <td style={{ ...td, color: 'var(--txt-mut)' }}>{r.departmentName ?? '–'}</td>
                  <td style={{ ...td, color: 'var(--txt-mut)' }}>
                    {r.allocations.length === 0 ? '–' : r.allocations.map(a => (
                      <div key={a.allocationId} style={{ marginBottom: 4 }}>
                        {a.projectName ?? 'Unnamed project'} · {a.capacityPercent}% ({a.startDate} → {a.actualEndDate ?? a.endDate})
                        {a.actualEndDate && <span style={{ marginLeft: 6, fontSize: 11 }}>ended early · planned {a.endDate}</span>}
                        {editing !== a.allocationId && (
                          <button type="button" style={{ ...ghostBtn, marginLeft: 8, padding: '2px 10px', fontSize: 11.5 }}
                            onClick={() => setEditing(a.allocationId)}>Edit / end</button>
                        )}
                        {editing === a.allocationId && (
                          <EditAllocation token={token} alloc={a}
                            onDone={changed => { setEditing(null); if (changed) setReload(n => n + 1); }} />
                        )}
                      </div>
                    ))}
                  </td>
                  <td style={{ ...td, fontWeight: 700, color: r.totalCapacityPercent > 100 ? 'var(--risk)' : 'var(--txt)' }}>
                    {r.totalCapacityPercent}%
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
    </div>
  );
}
