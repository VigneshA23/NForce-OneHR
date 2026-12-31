import { useCallback, useEffect, useMemo, useState, useRef } from 'react';
import { Download, Filter, UsersRound, UserCheck } from 'lucide-react';
import { usePaged } from '../../components/usePaged';
import { TablePagination } from '../../components/TablePagination';
import * as XLSX from 'xlsx';
import { autoSizeColumns } from '../../lib/xlsxColumns';
import { benchApi, BENCH_REASON_LABELS, CLOSE_REASON_LABELS, type AgingConfig, type AllocationOption, type BenchCloseReason, type BenchListRow } from '../../api/bench';
import { skillsApi, type Skill } from '../../api/skills';
import { skillMasterApi, type SkillMasterOption } from '../../api/talentMasterData';
import { useCan } from '../../lib/access';
import { toExportRows } from './benchExport';
import { card, CardTitle, Empty, ErrorBox, ghostBtn, inputStyle, labelStyle, PersonCell, Pill, primaryBtn, td, th, todayLocal } from './ui';

function EndBenchPanel({ token, row, onDone, onCancel }: { token: string; row: BenchListRow; onDone: () => void; onCancel: () => void }) {
  const [allocations, setAllocations] = useState<AllocationOption[]>([]);
  const [allocationId, setAllocationId] = useState('');
  const [closeReason, setCloseReason] = useState<BenchCloseReason | ''>('');
  const [note, setNote] = useState('');
  const [error, setError] = useState('');
  const [saving, setSaving] = useState(false);

  // The panel sits above a long table, so clicking "End bench" further down would otherwise seem to do nothing.
  const panel = useRef<HTMLDivElement>(null);
  useEffect(() => { panel.current?.scrollIntoView({ behavior: 'smooth', block: 'center' }); }, [row.id]);

  useEffect(() => {
    benchApi.allocationOptions(token, row.id).then(setAllocations).catch(() => setAllocations([]));
  }, [token, row.id]);

  async function submit() {
    setError('');
    if (!allocationId && !closeReason) { setError('Link an allocation, or choose a reason for closing without one'); return; }
    if (!allocationId && closeReason === 'OTHER' && !note.trim()) { setError('Add a note explaining why bench is ending (required when the reason is Other)'); return; }
    setSaving(true);
    try {
      await benchApi.end(token, row.id, allocationId
        ? { allocationId, closeNote: note || undefined }
        : { closeReason: closeReason as BenchCloseReason, closeNote: note || undefined });
      onDone();
    } catch (e) {
      setError(e instanceof Error ? e.message : 'Failed to end bench');
    } finally {
      setSaving(false);
    }
  }

  return (
    <div ref={panel} style={{ ...card, marginBottom: 12, borderColor: 'var(--brand)' }}>
      <CardTitle icon={<UserCheck size={16} />}>End bench: {row.employeeName}</CardTitle>
      <div style={{ display: 'grid', gridTemplateColumns: '1fr 1fr 1fr', gap: 12 }}>
        <div>
          <label style={labelStyle}>Link an allocation</label>
          <select value={allocationId} onChange={e => { setAllocationId(e.target.value); if (e.target.value) setCloseReason(''); }} style={inputStyle}>
            <option value="">None</option>
            {allocations.map(a => (
              <option key={a.id} value={a.id}>{a.projectName} · {a.capacityPercent}% · {a.startDate} → {a.endDate ?? 'Ongoing'}</option>
            ))}
          </select>
        </div>
        <div>
          <label style={labelStyle}>…or close without an allocation</label>
          <select value={closeReason} disabled={!!allocationId} onChange={e => setCloseReason(e.target.value as BenchCloseReason)} style={inputStyle}>
            <option value="">Select a reason</option>
            {(Object.keys(CLOSE_REASON_LABELS) as BenchCloseReason[]).map(r => <option key={r} value={r}>{CLOSE_REASON_LABELS[r]}</option>)}
          </select>
        </div>
        <div>
          <label style={labelStyle}>{!allocationId && closeReason === 'OTHER' ? 'Note (required)' : 'Note (optional)'}</label>
          <input value={note} onChange={e => setNote(e.target.value)} maxLength={500} style={inputStyle} />
        </div>
      </div>
      <div style={{ marginTop: 12 }}><ErrorBox message={error} /></div>
      <div style={{ display: 'flex', gap: 8 }}>
        <button type="button" onClick={submit} disabled={saving} style={primaryBtn(saving)}>{saving ? 'Ending…' : 'End bench'}</button>
        <button type="button" onClick={onCancel} style={ghostBtn}>Cancel</button>
      </div>
    </div>
  );
}

function BenchTable({ rows, selectedSkillCount, onEnd }: { rows: BenchListRow[]; selectedSkillCount: number; onEnd?: (row: BenchListRow) => void }) {
  return (
    <table className="nf-bn-table" style={{ width: '100%', borderCollapse: 'collapse' }}>
      <thead>
        <tr>
          <th style={th}>Employee</th><th style={th}>Reason</th><th style={th}>Days</th><th style={th}>Bucket</th>
          {selectedSkillCount > 0 && <th style={th}>Match</th>}<th style={th}>Skills</th><th style={th} />
        </tr>
      </thead>
      <tbody>
        {rows.map(r => (
          <tr key={r.id}>
            <td style={td}><PersonCell userId={r.employeeId} name={r.employeeName} /></td>
            <td style={td}>{BENCH_REASON_LABELS[r.reasonCode]}</td>
            <td style={td}><Pill tone="warn">{r.daysOnBench} days</Pill></td>
            <td style={td}>{r.agingBucket ? <Pill tone="info">{r.agingBucket}</Pill> : '-'}</td>
            {selectedSkillCount > 0 && <td style={td}><Pill tone="ok">{r.matchScore}/{selectedSkillCount}</Pill></td>}
            <td style={td}>{r.skills.length ? <div style={{ display: 'flex', gap: 5, flexWrap: 'wrap' }}>{r.skills.map(sk => <span key={sk} className="nf-bn-chip is-static">{sk}</span>)}</div> : <span style={{ color: 'var(--txt-dim)' }}>-</span>}</td>
            <td style={{ ...td, textAlign: 'right' }}>{onEnd && <button type="button" style={ghostBtn} onClick={() => onEnd(r)}>End bench</button>}</td>
          </tr>
        ))}
      </tbody>
    </table>
  );
}

/** US-A04 aging filter + US-A08 skill search + US-A09 export of exactly what is on screen + US-A06 end. */
export default function BenchListSection({ token }: { token: string }) {
  const can = useCan();
  const [config, setConfig] = useState<AgingConfig | null>(null);
  const [taxonomy, setTaxonomy] = useState<Skill[]>([]);
  const [masterSkills, setMasterSkills] = useState<SkillMasterOption[]>([]);
  const [bucket, setBucket] = useState('');
  // ONEHR-1121: selected skills are names, so any skill an employee picked on My Skills is searchable.
  const [selectedSkills, setSelectedSkills] = useState<string[]>([]);
  const [skillQuery, setSkillQuery] = useState('');
  const [mode, setMode] = useState<'AND' | 'OR'>('OR');
  const [allRows, setRows] = useState<BenchListRow[] | null>(null);
  // Counted exactly like the Overview: active employees only. The rest are listed apart so HR can end them.
  const rows = useMemo(() => allRows?.filter(r => r.employeeActive) ?? null, [allRows]);
  const inactiveRows = useMemo(() => allRows?.filter(r => !r.employeeActive) ?? [], [allRows]);
  const benchPaged = usePaged(rows ?? []);
  const [error, setError] = useState('');
  const [ending, setEnding] = useState<BenchListRow | null>(null);

  useEffect(() => {
    benchApi.agingConfig(token).then(setConfig).catch(() => setConfig(null));
    skillsApi.taxonomy(token).then(setTaxonomy).catch(() => setTaxonomy([]));
    skillMasterApi.listActive(token).then(setMasterSkills).catch(() => setMasterSkills([]));
  }, [token]);

  const load = useCallback(() => {
    benchApi.list(token, { bucket: bucket || undefined, skills: selectedSkills, mode })
      .then(r => { setRows(r); setError(''); })
      .catch(e => setError(e instanceof Error ? e.message : 'Failed to load the bench list'));
  }, [token, bucket, selectedSkills, mode]);

  useEffect(load, [load]);

  // Every searchable skill name: the Skills master list employees pick from on My Skills, plus the
  // rating taxonomy — one chip per name, case-insensitive.
  const allSkills = useMemo(() => {
    const byKey = new Map<string, string>();
    [...masterSkills.map(s => s.name), ...taxonomy.map(s => s.skill)].forEach(name => {
      const key = name?.trim().toLowerCase();
      if (key && !byKey.has(key)) byKey.set(key, name.trim());
    });
    return [...byKey.values()].sort((a, b) => a.localeCompare(b, undefined, { sensitivity: 'base' }));
  }, [masterSkills, taxonomy]);

  const q = skillQuery.trim().toLowerCase();
  const isSelected = (name: string) => selectedSkills.some(s => s.toLowerCase() === name.toLowerCase());
  const visibleSkills = [
    ...selectedSkills.filter(s => !allSkills.some(a => a.toLowerCase() === s.toLowerCase())),
    ...allSkills.filter(s => isSelected(s) || s.toLowerCase().includes(q)),
  ];
  // A skill typed that is in neither list (e.g. an older free-text profile skill) can still be searched.
  const canSearchTyped = q.length > 0 && !allSkills.some(s => s.toLowerCase() === q) && !isSelected(q);

  function toggleSkill(name: string) {
    setSelectedSkills(prev => (prev.some(s => s.toLowerCase() === name.toLowerCase())
      ? prev.filter(s => s.toLowerCase() !== name.toLowerCase())
      : [...prev, name]));
  }

  function exportXlsx() {
    const sheet = toExportRows(rows ?? [], selectedSkills.length);
    const wb = XLSX.utils.book_new();
    const ws = XLSX.utils.json_to_sheet(sheet);
    if (sheet.length > 0) autoSizeColumns(ws, sheet, Object.keys(sheet[0])); // ONEHR-731: no truncated columns
    XLSX.utils.book_append_sheet(wb, ws, 'Bench');
    XLSX.writeFile(wb, `bench-list-${todayLocal()}.xlsx`);
  }

  return (
    <div>
      <div style={{ ...card, marginBottom: 12 }}>
        <CardTitle icon={<Filter size={16} />}>Filters</CardTitle>
        <div style={{ display: 'flex', gap: 16, alignItems: 'flex-end', flexWrap: 'wrap' }}>
          <div style={{ width: 200 }}>
            <label style={labelStyle}>Aging bucket</label>
            <select value={bucket} onChange={e => setBucket(e.target.value)} style={inputStyle}>
              <option value="">All buckets</option>
              {(config?.buckets ?? []).map(b => <option key={b.label} value={b.label}>{b.label}</option>)}
            </select>
          </div>
          <div style={{ flex: 1, minWidth: 260 }}>
            <label style={labelStyle}>Skills ({selectedSkills.length} selected)</label>
            <input value={skillQuery} onChange={e => setSkillQuery(e.target.value)} placeholder="Search skills…" aria-label="Search skills" style={{ ...inputStyle, marginBottom: 8 }} />
            <div style={{ display: 'flex', gap: 6, flexWrap: 'wrap', maxHeight: 140, overflowY: 'auto' }}>
              {allSkills.length === 0 && !canSearchTyped && <span style={{ fontSize: 12, color: 'var(--txt-dim)' }}>No skills set up yet. Add some in Settings.</span>}
              {visibleSkills.map(s => (
                <button key={s.toLowerCase()} type="button" onClick={() => toggleSkill(s)} aria-pressed={isSelected(s)}
                  className={isSelected(s) ? 'nf-bn-chip is-on' : 'nf-bn-chip'}>
                  {s}
                </button>
              ))}
              {canSearchTyped && (
                <button type="button" onClick={() => { toggleSkill(skillQuery.trim()); setSkillQuery(''); }} className="nf-bn-chip">
                  Search for "{skillQuery.trim()}"
                </button>
              )}
            </div>
          </div>
          <div style={{ width: 170 }}>
            <label style={labelStyle}>Match</label>
            <select value={mode} onChange={e => setMode(e.target.value as 'AND' | 'OR')} style={inputStyle}>
              <option value="OR">Any selected skill (OR)</option>
              <option value="AND">All selected skills (AND)</option>
            </select>
          </div>
          <button type="button" onClick={exportXlsx} disabled={!rows?.length} style={{ ...primaryBtn(!rows?.length), display: 'inline-flex', alignItems: 'center', gap: 7 }}><Download size={15} />Export Excel</button>
        </div>
      </div>

      {ending && <EndBenchPanel token={token} row={ending} onCancel={() => setEnding(null)} onDone={() => { setEnding(null); load(); }} />}

      <div style={card}>
        <CardTitle icon={<UsersRound size={16} />}>Employees on bench {rows ? `(${rows.length})` : ''}</CardTitle>
        <ErrorBox message={error} />
        {!rows ? <Empty>Loading…</Empty> : rows.length === 0 ? <Empty>No benched employees match these filters</Empty> : (
          <>
          <BenchTable rows={benchPaged.pageRows} selectedSkillCount={selectedSkills.length} onEnd={can('bench', 'EDIT') ? setEnding : undefined} />
          <TablePagination {...benchPaged.pagerProps} noun="employees" />
          </>
        )}
      </div>

      {inactiveRows.length > 0 && (
        <div style={{ ...card, marginTop: 12 }}>
          <CardTitle icon={<UserCheck size={16} />}>Bench records to close ({inactiveRows.length})</CardTitle>
          <div style={{ fontSize: 12, color: 'var(--txt-mut)', marginBottom: 10 }}>
            These people are no longer active, but their bench record is still open. They are not counted as on bench.
          </div>
          <BenchTable rows={inactiveRows} selectedSkillCount={selectedSkills.length} onEnd={can('bench', 'EDIT') ? setEnding : undefined} />
        </div>
      )}
    </div>
  );
}
