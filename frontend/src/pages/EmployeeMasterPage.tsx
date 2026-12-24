import { useCallback, useEffect, useRef, useState } from 'react';
import { PersonCell, PersonAvatar } from '../components/PersonCell';
import { createPortal } from 'react-dom';
import './employeeEdit.css';
import PageTitleBlock from '../components/PageTitleBlock';
import { X, ChevronDown, ChevronUp, Search, Users, AlertCircle, Contact, UserCog, User, Building2, Briefcase, MapPin, Lock, Info } from 'lucide-react';
import { KebabMenu, type KebabItem } from '../components/KebabMenu';
import { RecentChangesButton, useRecordRevert } from '../components/revert/RevertActions';
import { useAuthStore } from '../store/authStore';
import { useCan } from '../lib/access';
import { employeesApi, type EmployeeRecord, type UpdateEmployeePayload } from '../api/employees';
import { orgApi } from '../api/org';
import { getDepartmentOptions, getDesignationOptions } from './user-management/orgOptionsHelpers';
import { organisationError } from './user-management/editLogic';
import { inactiveDimStyle, InactiveEditBanner, InactiveFieldsConfirm } from '../components/EmployeeStatus';

const EMPLOYMENT_TYPES = ['FULL_TIME', 'PART_TIME', 'CONTRACT', 'INTERN'];
const WORK_MODES = ['ONSITE', 'HYBRID', 'REMOTE'];

const inputStyle: React.CSSProperties = { width: '100%', background: 'var(--shell)', border: '1px solid var(--line2)', borderRadius: 6, padding: '9px 11px', color: 'var(--txt)', fontSize: 13, boxSizing: 'border-box', outline: 'none' };

// Page-local, purely presentational restyle of the Active/Inactive pill — same `active` input
// and same Active/Inactive wording as the shared EmployeeStatus.StatusBadge.
function StatusBadge({ active }: { active: boolean }) {
  return (
    <span style={{ fontSize: 11, fontWeight: 600, color: active ? 'var(--ok)' : 'var(--txt-dim)', background: active ? 'rgba(47,182,124,.15)' : 'rgba(107,114,128,.15)', borderRadius: 20, padding: '2px 8px', whiteSpace: 'nowrap' }}>
      {active ? 'Active' : 'Inactive'}
    </span>
  );
}

// Client-side display ordering only — sorts the already-filtered list in memory; never changes
// what's fetched, filtered, or submitted.
type SortKey = 'fullName' | 'departmentName' | 'designationName' | 'locationName' | 'active';

function SortIcon({ active, dir }: { active: boolean; dir: 'asc' | 'desc' }) {
  if (!active) return <ChevronDown size={11} style={{ opacity: 0.3 }} />;
  return dir === 'asc' ? <ChevronUp size={11} style={{ color: 'var(--brand)' }} /> : <ChevronDown size={11} style={{ color: 'var(--brand)' }} />;
}

// ─── Creatable Location Select ────────────────────────────────────────────────
interface Location { id: string; name: string; active?: boolean; }

// Picks from existing, already-created Locations only — a new Location needs a Timezone
// (required, and constrained to a fixed supported set — see OrgService.SUPPORTED_TIMEZONES on
// the backend), which doesn't fit this inline assignment picker, so location CREATION happens
// exclusively via Organization Masters, Locations (see OrgSetupPage). `token` is accepted for
// signature compatibility with call sites, even though this component no longer calls the API.
function CreatableLocationSelect({
  locations, value, onChange, disabled,
}: {
  locations: Location[];
  value: string | undefined;
  onChange: (id: string | undefined) => void;
  token: string;
  disabled?: boolean;
}) {
  const [query, setQuery] = useState('');
  const [open, setOpen] = useState(false);
  const ref = useRef<HTMLDivElement>(null);

  const currentName = value ? (locations.find(l => l.id === value)?.name ?? '') : '';

  useEffect(() => {
    if (!open) setQuery(currentName);
  }, [open, currentName]);

  useEffect(() => {
    function onClickOutside(e: MouseEvent) {
      if (ref.current && !ref.current.contains(e.target as Node)) setOpen(false);
    }
    document.addEventListener('mousedown', onClickOutside);
    return () => document.removeEventListener('mousedown', onClickOutside);
  }, []);

  const filtered = query.trim()
    ? locations.filter(l => l.name.toLowerCase().includes(query.toLowerCase()))
    : locations;

  return (
    <div ref={ref} style={{ position: 'relative' }}>
      <div style={{ position: 'relative' }}>
        <input
          style={{ ...inputStyle, paddingRight: 32, opacity: disabled ? 0.6 : 1, cursor: disabled ? 'not-allowed' : 'text' }}
          placeholder="Select a location…"
          disabled={disabled}
          value={open ? query : currentName}
          onFocus={() => { setOpen(true); setQuery(currentName); }}
          onChange={e => { setQuery(e.target.value); setOpen(true); if (!e.target.value) onChange(undefined); }}
        />
        <ChevronDown size={14} style={{ position: 'absolute', right: 10, top: '50%', transform: 'translateY(-50%)', color: 'var(--txt-dim)', pointerEvents: 'none' }} />
      </div>
      {!disabled && open && (
        <div style={{ position: 'absolute', top: '100%', left: 0, right: 0, marginTop: 4, background: 'var(--panel)', border: '1px solid var(--line)', borderRadius: 7, boxShadow: '0 8px 24px rgba(0,0,0,.3)', zIndex: 100, maxHeight: 240, overflowY: 'auto' }}>
          {filtered.length === 0 && (
            <div style={{ padding: '10px 14px', fontSize: 13, color: 'var(--txt-dim)' }}>
              No locations found. Add one under Organization Masters → Locations.
            </div>
          )}
          {filtered.map(l => (
            <div key={l.id}
              onMouseDown={() => { onChange(l.id); setOpen(false); }}
              style={{ padding: '9px 14px', fontSize: 13, color: value === l.id ? 'var(--brand-bright)' : 'var(--txt)', background: value === l.id ? 'rgba(176,17,22,.12)' : 'transparent', cursor: 'pointer' }}
              onMouseEnter={e => (e.currentTarget.style.background = 'var(--raised)')}
              onMouseLeave={e => (e.currentTarget.style.background = value === l.id ? 'rgba(176,17,22,.12)' : 'transparent')}
            >
              {l.name}
            </div>
          ))}
          <div
            onMouseDown={() => { onChange(undefined); setQuery(''); setOpen(false); }}
            style={{ padding: '9px 14px', fontSize: 12, color: 'var(--txt-dim)', borderTop: '1px solid var(--line)', cursor: 'pointer' }}
          >
            Clear
          </div>
        </div>
      )}
    </div>
  );
}

// ─── Edit Modal ───────────────────────────────────────────────────────────────
export function EditModal({ emp, onClose, onUpdated, token }: { emp: EmployeeRecord; onClose: () => void; onUpdated: (e: EmployeeRecord) => void; token: string }) {
  const [form, setForm] = useState<UpdateEmployeePayload>({
    fullName: emp.fullName,
    businessUnitId: emp.businessUnitId ?? undefined,
    departmentId: emp.departmentId ?? undefined,
    designationId: emp.designationId ?? undefined,
    locationId: emp.locationId ?? undefined,
    employmentType: emp.employmentType,
    workMode: emp.workMode ?? 'ONSITE',
  });
  const [opts, setOpts] = useState<{ businessUnits: any[]; departments: any[]; designations: any[]; locations: any[] }>({ businessUnits: [], departments: [], designations: [], locations: [] });
  const [submitting, setSubmitting] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const isInactive = !emp.active;
  const [confirmInactiveEdit, setConfirmInactiveEdit] = useState(false);
  const employmentFieldsLocked = isInactive && !confirmInactiveEdit;

  useEffect(() => {
    Promise.all([orgApi.listBusinessUnits(token), orgApi.listDepartments(token), orgApi.listDesignations(token), orgApi.listLocations(token)])
      .then(([bu, d, des, l]) => setOpts({ businessUnits: bu, departments: d, designations: des, locations: l }));
  }, [token]);

  async function handleSubmit(e: React.FormEvent) {
    e.preventDefault();
    // While these fields are locked (inactive employee, box not ticked) they can't be corrected here, so they aren't checked.
    const problem = employmentFieldsLocked ? null : organisationError(emp, form);
    if (problem) { setError(problem); return; }
    setSubmitting(true); setError(null);
    try {
      const updated = await employeesApi.update(emp.userId, { ...form, confirmInactiveEdit, clearBusinessUnit: !!emp.businessUnitId && !form.businessUnitId }, token);
      onUpdated(updated);
      onClose();
    } catch (err) {
      setError(err instanceof Error ? err.message : 'Update failed');
    } finally { setSubmitting(false); }
  }

  return createPortal(
    <div className="nf-ee-overlay" role="presentation">
      <div className="nf-ee-modal" role="dialog" aria-modal="true" aria-label={`Edit ${emp.fullName}`}>
        <div className="nf-ee-head">
          <span className="nf-ee-head-ico"><UserCog size={20} /></span>
          <div className="nf-ee-head-txt">
            <div className="nf-ee-title">Edit Employee</div>
            <div className="nf-ee-sub">Update organisation and employment details.</div>
          </div>
          <button type="button" className="nf-ee-x" onClick={onClose} aria-label="Close"><X size={16} /></button>
        </div>

        <form onSubmit={handleSubmit} className="nf-ee-form">
          <div className="nf-ee-body">
            <div className="nf-ee-who">
              <PersonAvatar userId={emp.userId} name={emp.fullName} size={44} />
              <div className="nf-ee-who-txt">
                <div className="nf-ee-who-name">{emp.fullName}</div>
                <div className="nf-ee-who-meta">{emp.employeeCode} · {emp.email}</div>
              </div>
              <span className={`nf-ee-pill ${emp.active ? 'ok' : 'off'}`}>{emp.active ? 'Active' : 'Inactive'}</span>
            </div>

            {error && <div className="nf-ee-error" role="alert"><AlertCircle size={15} /><span>{error}</span></div>}
            {isInactive && <InactiveEditBanner />}

            <section className="nf-ee-sec">
              <div className="nf-ee-sec-h"><span className="nf-ee-sec-ico"><User size={14} /></span>Personal</div>
              <div className="nf-ee-grid">
                <div className="nf-ee-f full">
                  <label className="nf-ee-l">Full name</label>
                  <input className="nf-ee-in" value={form.fullName ?? ''} onChange={e => setForm(f => ({ ...f, fullName: e.target.value }))} />
                </div>
              </div>
            </section>

            <section className="nf-ee-sec">
              <div className="nf-ee-sec-h"><span className="nf-ee-sec-ico"><Building2 size={14} /></span>Organisation</div>
              <div className="nf-ee-grid">
                <div className="nf-ee-f">
                  <label className="nf-ee-l">Business unit</label>
                  <select className="nf-ee-in" value={form.businessUnitId ?? ''} onChange={e => setForm(f => ({ ...f, businessUnitId: e.target.value || undefined }))}>
                    <option value="">None</option>
                    {opts.businessUnits.map((b: any) => <option key={b.id} value={b.id}>{b.name}</option>)}
                  </select>
                </div>
                <div className="nf-ee-f">
                  <label className="nf-ee-l">Department</label>
                  <select className="nf-ee-in" disabled={employmentFieldsLocked} value={form.departmentId ?? ''} onChange={e => setForm(f => ({ ...f, departmentId: e.target.value || undefined, designationId: undefined }))}>
                    {!emp.departmentId && <option value="">None</option>}
                    {getDepartmentOptions(opts.departments, form.departmentId).map((d: any) => <option key={d.id} value={d.id}>{d.name}</option>)}
                  </select>
                </div>
                <div className="nf-ee-f full">
                  <label className="nf-ee-l">Designation</label>
                  <select className="nf-ee-in" disabled={employmentFieldsLocked || !form.departmentId} value={form.designationId ?? ''} onChange={e => setForm(f => ({ ...f, designationId: e.target.value || undefined }))}>
                    {!(emp.designationId && form.designationId) && (
                      <option value="">{!form.departmentId ? 'Select a Department first' : emp.designationId ? 'Select a Designation' : 'None'}</option>
                    )}
                    {getDesignationOptions(opts.designations, form.designationId, form.departmentId).map((d: any) => <option key={d.id} value={d.id}>{d.title}</option>)}
                  </select>
                </div>
              </div>
            </section>

            <section className="nf-ee-sec">
              <div className="nf-ee-sec-h"><span className="nf-ee-sec-ico"><Briefcase size={14} /></span>Employment</div>
              <div className="nf-ee-grid">
                <div className="nf-ee-f">
                  <label className="nf-ee-l">Employment type</label>
                  <select className="nf-ee-in" disabled={employmentFieldsLocked} value={form.employmentType ?? 'FULL_TIME'} onChange={e => setForm(f => ({ ...f, employmentType: e.target.value }))}>
                    {EMPLOYMENT_TYPES.map(t => <option key={t} value={t}>{t.replace('_', ' ')}</option>)}
                  </select>
                </div>
                <div className="nf-ee-f">
                  <label className="nf-ee-l">Work mode</label>
                  <select className="nf-ee-in" value={form.workMode ?? 'ONSITE'} onChange={e => setForm(f => ({ ...f, workMode: e.target.value }))}>
                    {WORK_MODES.map(m => <option key={m} value={m}>{m.charAt(0) + m.slice(1).toLowerCase()}</option>)}
                  </select>
                </div>
              </div>
            </section>

            <section className="nf-ee-sec">
              <div className="nf-ee-sec-h"><span className="nf-ee-sec-ico"><MapPin size={14} /></span>Location<span className="nf-ee-lock"><Lock size={11} /> Locked</span></div>
              <div className="nf-ee-f">
                <CreatableLocationSelect
                  locations={opts.locations}
                  value={form.locationId}
                  onChange={id => setForm(f => ({ ...f, locationId: id }))}
                  token={token}
                  disabled
                />
                <div className="nf-ee-hint">
                  Location changes are currently unavailable when updating an employee. Contact an administrator.
                </div>
              </div>
            </section>

            <div className="nf-ee-note">
              <Info size={14} />
              <span>Manager and Role are managed by Super Admin only. Attendance timezone is derived automatically from Location. See the Locations tab under Organization Masters.</span>
            </div>

            {isInactive && (
              <InactiveFieldsConfirm checked={confirmInactiveEdit} onChange={setConfirmInactiveEdit} fields="Department, Designation, or Employment Type" />
            )}
          </div>

          <div className="nf-ee-foot">
            <button type="button" className="nf-ee-cancel" onClick={onClose}>Cancel</button>
            <button type="submit" className="nf-ee-save" disabled={submitting}>{submitting ? 'Saving…' : 'Save Changes'}</button>
          </div>
        </form>
      </div>
    </div>,
    document.body,
  );
}


// ─── Main Page ────────────────────────────────────────────────────────────────
export default function EmployeeMasterPage() {
  const token = useAuthStore(s => s.token)!;
  const can = useCan();
  const [employees, setEmployees] = useState<EmployeeRecord[]>([]);
  const [loading, setLoading] = useState(true);
  // Set when the real employeesApi.list call fails — drives the error panel + Retry below.
  // There is deliberately NO fallback data: on failure the table shows the error, never
  // substitute/placeholder employees.
  const [loadError, setLoadError] = useState<string | null>(null);
  const [editing, setEditing] = useState<EmployeeRecord | null>(null);

  // Filters
  const [search, setSearch] = useState('');
  const [deptFilter, setDeptFilter] = useState('');
  const [modeFilter, setModeFilter] = useState('');
  const [statusFilter, setStatusFilter] = useState<'ALL' | 'ACTIVE' | 'INACTIVE'>('ALL');
  const [page, setPage] = useState(1);
  const PAGE_SIZE = 15;

  // Sorting (display order only)
  const [sortKey, setSortKey] = useState<SortKey>('fullName');
  const [sortDir, setSortDir] = useState<'asc' | 'desc'>('asc');

  function toggleSort(key: SortKey) {
    if (sortKey === key) setSortDir(d => (d === 'asc' ? 'desc' : 'asc'));
    else { setSortKey(key); setSortDir('asc'); }
  }

  // Same employeesApi.list(token) call as before — wrapped so the Retry button can re-run the
  // exact same real request after a failure.
  const loadEmployees = useCallback(() => {
    setLoading(true);
    setLoadError(null);
    employeesApi.list(token)
      .then(setEmployees)
      .catch(err => setLoadError(err instanceof Error ? err.message : 'Failed to load employees'))
      .finally(() => setLoading(false));
  }, [token]);

  useEffect(() => { loadEmployees(); }, [loadEmployees]);

  const departments = Array.from(new Set(employees.map(e => e.departmentName).filter(Boolean))) as string[];

  const filtered = employees.filter(e => {
    const q = search.toLowerCase();
    if (q && !e.fullName.toLowerCase().includes(q) && !e.email.toLowerCase().includes(q) && !(e.employeeCode ?? '').toLowerCase().includes(q)) return false;
    if (deptFilter && e.departmentName !== deptFilter) return false;
    if (modeFilter && (e.workMode ?? 'ONSITE') !== modeFilter) return false;
    if (statusFilter === 'ACTIVE' && !e.active) return false;
    if (statusFilter === 'INACTIVE' && e.active) return false;
    return true;
  });

  const sorted = [...filtered].sort((a, b) => {
    let av: string | number = '';
    let bv: string | number = '';
    switch (sortKey) {
      case 'fullName': av = a.fullName; bv = b.fullName; break;
      case 'departmentName': av = a.departmentName ?? ''; bv = b.departmentName ?? ''; break;
      case 'designationName': av = a.designationName ?? ''; bv = b.designationName ?? ''; break;
      case 'locationName': av = a.locationName ?? ''; bv = b.locationName ?? ''; break;
      case 'active': av = a.active ? 1 : 0; bv = b.active ? 1 : 0; break;
    }
    const cmp = typeof av === 'number' ? av - (bv as number) : String(av).localeCompare(String(bv));
    return sortDir === 'asc' ? cmp : -cmp;
  });

  const totalPages = Math.max(1, Math.ceil(sorted.length / PAGE_SIZE));
  const paginated = sorted.slice((page - 1) * PAGE_SIZE, page * PAGE_SIZE);
  // HR Revert (employees:REVERT:ALL): rows with a recorded edit / deactivation to revert or redo; deleted employees
  // are reached through "Recent changes".
  const employeeRevert = useRecordRevert('employees', 'EMPLOYEE', paginated.map(e => e.userId), loadEmployees);

  useEffect(() => { setPage(1); }, [search, deptFilter, modeFilter, statusFilter]);

  const thStyle: React.CSSProperties = { padding: '10px 14px', textAlign: 'left', fontSize: 11, fontWeight: 800, color: 'var(--brand)', textTransform: 'uppercase', letterSpacing: '.09em', borderBottom: '1px solid color-mix(in srgb, var(--brand) 22%, var(--line))', whiteSpace: 'nowrap', background: 'color-mix(in srgb, var(--brand) 7%, var(--raised))' };
  const sortableThStyle: React.CSSProperties = { ...thStyle, cursor: 'pointer', userSelect: 'none' };
  const tdStyle: React.CSSProperties = { padding: '12px 14px', fontSize: 13, color: 'var(--txt-mut)', borderBottom: '1px solid var(--line)', verticalAlign: 'middle' };
  const filterSelect: React.CSSProperties = { background: 'var(--raised)', border: '1px solid var(--line2)', borderRadius: 6, padding: '7px 10px', color: 'var(--txt-mut)', fontSize: 12, cursor: 'pointer', outline: 'none' };

  return (
    <div>
      <div className="nf-page-hdr" style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', marginBottom: 18 }}>
        <PageTitleBlock icon={Contact}>
          <h1 style={{ fontFamily: '"Space Grotesk", sans-serif', fontSize: 20, fontWeight: 700, color: 'var(--txt)', margin: 0 }}>Employee Master</h1>
          <p style={{ fontSize: 13, color: 'var(--txt-mut)', marginTop: 4 }}>
            {loading
              ? 'Loading employees…'
              : loadError
                ? "Couldn't load employees"
                : `${employees.length} employee${employees.length !== 1 ? 's' : ''}`} · New hires, role and access are added from Super Admin, User Management.
          </p>
        </PageTitleBlock>
        <RecentChangesButton module="employees" title="Recent Employee Master changes" onChanged={loadEmployees} />
      </div>

      {/* Search + Filters */}
      <div style={{ display: 'flex', gap: 8, marginBottom: 14, flexWrap: 'wrap', alignItems: 'center' }}>
        <div style={{ position: 'relative', flex: '1 1 240px', minWidth: 200 }}>
          <Search size={14} style={{ position: 'absolute', left: 11, top: '50%', transform: 'translateY(-50%)', color: 'var(--txt-dim)', pointerEvents: 'none' }} />
          <input
            placeholder="Search name, email, or employee ID…"
            value={search}
            onChange={e => setSearch(e.target.value)}
            style={{ width: '100%', background: 'var(--raised)', border: '1px solid var(--line2)', borderRadius: 6, padding: '7px 12px 7px 32px', color: 'var(--txt)', fontSize: 13, outline: 'none', boxSizing: 'border-box' }}
          />
        </div>
        <select value={statusFilter} onChange={e => setStatusFilter(e.target.value as any)} style={filterSelect}>
          <option value="ALL">All Status</option>
          <option value="ACTIVE">Active</option>
          <option value="INACTIVE">Inactive</option>
        </select>
        <select value={deptFilter} onChange={e => setDeptFilter(e.target.value)} style={filterSelect}>
          <option value="">All Departments</option>
          {departments.map(d => <option key={d} value={d}>{d}</option>)}
        </select>
        <select value={modeFilter} onChange={e => setModeFilter(e.target.value)} style={filterSelect}>
          <option value="">All Work Modes</option>
          <option value="ONSITE">Onsite</option>
          <option value="HYBRID">Hybrid</option>
          <option value="REMOTE">Remote</option>
        </select>
        {(search || deptFilter || modeFilter || statusFilter !== 'ALL') && (
          <button onClick={() => { setSearch(''); setDeptFilter(''); setModeFilter(''); setStatusFilter('ALL'); }}
            style={{ background: 'none', border: '1px solid var(--line2)', borderRadius: 6, padding: '6px 10px', fontSize: 12, color: 'var(--txt-mut)', cursor: 'pointer' }}>
            Clear
          </button>
        )}
      </div>

      <div style={{ background: 'var(--panel)', border: '1px solid var(--line)', borderRadius: 10, overflow: 'hidden' }}>
        {loadError && !loading ? (
          <div role="alert" style={{ padding: 48, textAlign: 'center' }}>
            <AlertCircle size={28} style={{ color: 'var(--risk)', marginBottom: 10 }} />
            <div style={{ fontSize: 15, color: 'var(--txt-mut)', marginBottom: 8 }}>Couldn't load employees</div>
            <div style={{ fontSize: 13, color: 'var(--txt-dim)', marginBottom: 16 }}>{loadError}</div>
            <button onClick={loadEmployees} style={{ background: 'var(--raised)', border: '1px solid var(--line2)', borderRadius: 6, padding: '7px 16px', fontSize: 13, color: 'var(--txt-mut)', cursor: 'pointer' }}>
              Retry
            </button>
          </div>
        ) : !loading && filtered.length === 0 ? (
          <div style={{ padding: 48, textAlign: 'center' }}>
            <Users size={28} style={{ color: 'var(--txt-dim)', marginBottom: 10 }} />
            <div style={{ fontSize: 15, color: 'var(--txt-mut)', marginBottom: 8 }}>{employees.length === 0 ? 'No employees yet' : 'No results'}</div>
            <div style={{ fontSize: 13, color: 'var(--txt-dim)' }}>
              {employees.length === 0 ? 'New hires are added from Super Admin, User Management.' : 'Try adjusting search or filters.'}
            </div>
          </div>
        ) : (
          <>
            <div style={{ overflowX: 'auto' }}>
              <table style={{ width: '100%', borderCollapse: 'collapse' }}>
                <thead>
                  <tr>
                    <th style={sortableThStyle} onClick={() => toggleSort('fullName')}>
                      <span style={{ display: 'inline-flex', alignItems: 'center', gap: 4 }}>Employee <SortIcon active={sortKey === 'fullName'} dir={sortDir} /></span>
                    </th>
                    <th style={sortableThStyle} onClick={() => toggleSort('departmentName')}>
                      <span style={{ display: 'inline-flex', alignItems: 'center', gap: 4 }}>Dept <SortIcon active={sortKey === 'departmentName'} dir={sortDir} /></span>
                    </th>
                    <th style={sortableThStyle} onClick={() => toggleSort('designationName')}>
                      <span style={{ display: 'inline-flex', alignItems: 'center', gap: 4 }}>Designation <SortIcon active={sortKey === 'designationName'} dir={sortDir} /></span>
                    </th>
                    <th style={thStyle}>Manager</th>
                    <th style={sortableThStyle} onClick={() => toggleSort('locationName')}>
                      <span style={{ display: 'inline-flex', alignItems: 'center', gap: 4 }}>Location <SortIcon active={sortKey === 'locationName'} dir={sortDir} /></span>
                    </th>
                    <th style={thStyle}>Mode</th>
                    <th style={sortableThStyle} onClick={() => toggleSort('active')}>
                      <span style={{ display: 'inline-flex', alignItems: 'center', gap: 4 }}>Status <SortIcon active={sortKey === 'active'} dir={sortDir} /></span>
                    </th>
                    <th style={thStyle}></th>
                  </tr>
                </thead>
                <tbody>
                  {loading ? (
                    Array.from({ length: 8 }, (_, i) => (
                      <tr key={i}>
                        {[180, 110, 120, 110, 100, 70, 60, 30].map((w, ci) => (
                          <td key={ci} style={{ ...tdStyle, padding: '14px' }}>
                            <div style={{ height: 12, width: w, borderRadius: 4, background: 'var(--raised2)', animation: 'glow-pulse 1.6s ease-in-out infinite' }} />
                          </td>
                        ))}
                      </tr>
                    ))
                  ) : paginated.map(emp => (
                    <tr key={emp.userId}
                      style={inactiveDimStyle(emp.active)}
                      onMouseEnter={e => (e.currentTarget as HTMLTableRowElement).style.background = 'color-mix(in srgb, var(--brand) 5%, var(--panel))'}
                      onMouseLeave={e => (e.currentTarget as HTMLTableRowElement).style.background = 'transparent'}>
                      <td style={tdStyle}>
                        <PersonCell userId={emp.userId} name={emp.fullName} code={emp.employeeCode} extra={emp.email} />
                      </td>
                      <td style={tdStyle}>{emp.departmentName ?? <span style={{ color: 'var(--txt-dim)' }}>-</span>}</td>
                      <td style={tdStyle}>{emp.designationName ?? <span style={{ color: 'var(--txt-dim)' }}>-</span>}</td>
                      <td style={tdStyle}>{emp.currentManager ? emp.currentManager.fullName : <span style={{ color: 'var(--txt-dim)' }}>-</span>}</td>
                      <td style={tdStyle}>{emp.locationName ?? <span style={{ color: 'var(--txt-dim)' }}>-</span>}</td>
                      <td style={tdStyle}>
                        <span style={{ fontSize: 11, fontWeight: 600, color: emp.workMode === 'REMOTE' ? '#4C8DD6' : emp.workMode === 'HYBRID' ? '#E0A93B' : '#9BA1AC', background: 'var(--raised)', border: '1px solid var(--line)', borderRadius: 4, padding: '2px 7px' }}>
                          {emp.workMode ?? 'ONSITE'}
                        </span>
                      </td>
                      <td style={tdStyle}><StatusBadge active={emp.active} /></td>
                      <td style={{ ...tdStyle, padding: '8px 12px', width: 44 }}>
                        <KebabMenu items={[
                          ...(can('employees', 'EDIT') ? [{ label: 'Edit', onClick: () => setEditing(emp) }] : []),
                          ...[employeeRevert.item(emp.userId, `Changes to ${emp.fullName}`)].filter((i): i is KebabItem => i !== null),
                        ]} />
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>

            {!loading && totalPages > 1 && (
              <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', padding: '10px 16px', borderTop: '1px solid var(--line)', flexWrap: 'wrap', gap: 8 }}>
                <span style={{ fontSize: 12, color: 'var(--txt-dim)' }}>
                  {filtered.length} result{filtered.length !== 1 ? 's' : ''} · page {page} of {totalPages}
                </span>
                <div style={{ display: 'flex', gap: 6, flexWrap: 'wrap' }}>
                  <button onClick={() => setPage(p => Math.max(1, p - 1))} disabled={page === 1}
                    style={{ background: 'var(--raised)', border: '1px solid var(--line2)', borderRadius: 5, padding: '5px 12px', fontSize: 12, color: page === 1 ? 'var(--txt-dim)' : 'var(--txt-mut)', cursor: page === 1 ? 'not-allowed' : 'pointer' }}>
                    Prev
                  </button>
                  {Array.from({ length: Math.min(5, totalPages) }, (_, i) => {
                    const start = Math.max(1, Math.min(page - 2, totalPages - 4));
                    const p = start + i;
                    return p <= totalPages ? (
                      <button key={p} onClick={() => setPage(p)}
                        style={{ background: p === page ? 'var(--brand)' : 'var(--raised)', border: '1px solid var(--line2)', borderRadius: 5, padding: '5px 10px', fontSize: 12, color: p === page ? '#fff' : 'var(--txt-mut)', cursor: 'pointer', minWidth: 32 }}>
                        {p}
                      </button>
                    ) : null;
                  })}
                  <button onClick={() => setPage(p => Math.min(totalPages, p + 1))} disabled={page === totalPages}
                    style={{ background: 'var(--raised)', border: '1px solid var(--line2)', borderRadius: 5, padding: '5px 12px', fontSize: 12, color: page === totalPages ? 'var(--txt-dim)' : 'var(--txt-mut)', cursor: page === totalPages ? 'not-allowed' : 'pointer' }}>
                    Next
                  </button>
                </div>
              </div>
            )}
          </>
        )}
      </div>

      {editing && <EditModal emp={editing} token={token} onClose={() => setEditing(null)} onUpdated={updated => setEmployees(prev => prev.map(e => e.userId === updated.userId ? updated : e))} />}
    </div>
  );
}
