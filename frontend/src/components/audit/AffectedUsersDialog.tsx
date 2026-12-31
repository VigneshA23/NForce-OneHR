import { useEffect, useMemo, useState } from 'react';
import { useNavigate } from 'react-router-dom';
import { Search, Users, X } from 'lucide-react';
import type { AffectedUser } from '../../api/audit';
import { EmployeeAvatar } from '../EmployeeAvatar';

/** "1 employee", "12 employees". */
export function employeesLabel(count: number): string {
  return count === 1 ? '1 employee' : `${count} employees`;
}

/** Names and employee numbers that contain the search text (case ignored). */
export function filterAffected(users: AffectedUser[], query: string): AffectedUser[] {
  const q = query.trim().toLowerCase();
  if (!q) return users;
  return users.filter(u => (u.fullName ?? '').toLowerCase().includes(q) || (u.employeeCode ?? '').toLowerCase().includes(q));
}

/**
 * The count shown for an audit event that affected a set of employees (a leave plan or penalization policy change).
 * Clicking it opens the list; it does not also open the row's detail modal.
 */
export function AffectedCount({ users, onOpen }: { users: AffectedUser[]; onOpen(): void }) {
  if (users.length === 0) return <span style={{ color: 'var(--txt-dim)' }}>No employees</span>;
  return (
    <button type="button" className="nf-audit-count" data-testid="audit-affected-count"
      aria-label={`${employeesLabel(users.length)} affected. Show the list.`}
      onClick={e => { e.stopPropagation(); onOpen(); }}
      onKeyDown={e => e.stopPropagation()}>
      <Users size={13} />
      {employeesLabel(users.length)}
    </button>
  );
}

/**
 * Every employee an audit event affected, with their employee number; searchable. A name opens the employee's
 * Company Directory profile. Sits above the event's detail modal when opened from there.
 */
export function AffectedUsersDialog({ users, title, subtitle, color, onClose, onNavigate }: {
  users: AffectedUser[];
  title: string;
  subtitle: string;
  color: string;
  onClose(): void;
  /** Called before going to a profile (e.g. to close the detail modal underneath). */
  onNavigate?(): void;
}) {
  const navigate = useNavigate();
  const [query, setQuery] = useState('');
  const shown = useMemo(() => filterAffected(users, query), [users, query]);
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => { if (e.key === 'Escape') onClose(); };
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, [onClose]);

  return (
    <div className="nf-audit-aff-overlay" onClick={e => { e.stopPropagation(); if (e.target === e.currentTarget) onClose(); }}>
      <div className="nf-audit-modal nf-audit-aff" role="dialog" aria-modal="true" aria-label={`Affected employees (${users.length})`}
        style={{ ['--pc' as string]: color }} data-testid="audit-affected-dialog">
        <div className="nf-audit-modal-hd">
          <span className="nf-audit-modal-ico"><Users size={22} /></span>
          <div style={{ minWidth: 0, flex: 1 }}>
            <div className="nf-audit-modal-kicker">Affected employees</div>
            <div className="nf-audit-modal-title" style={{ marginBottom: 2 }}>{employeesLabel(users.length)}</div>
            <div style={{ fontSize: 12.5, color: 'var(--txt-mut)' }}>{title} · {subtitle}</div>
          </div>
          <button onClick={onClose} aria-label="Close" className="nf-audit-modal-x"><X size={17} /></button>
        </div>

        <div className="nf-audit-modal-body">
          {users.length > 6 && (
            <label className="nf-audit-aff-search">
              <Search size={14} />
              {/* not "Search…": index.css restyles every input whose placeholder starts with it */}
              <input autoFocus value={query} onChange={e => setQuery(e.target.value)}
                placeholder="Find by name or employee number" aria-label="Search affected employees" />
            </label>
          )}
          <div className="nf-audit-aff-list" data-testid="audit-affected-list">
            {shown.map(u => (
              <button key={u.userId} type="button" className="nf-audit-aff-row"
                onClick={() => { onClose(); onNavigate?.(); navigate(`/directory?userId=${u.userId}`); }}>
                <EmployeeAvatar userId={u.userId} name={u.fullName ?? '?'} size={30} fontSize={11} />
                <span className="nf-audit-aff-name">{u.fullName ?? 'Former employee'}</span>
                <span className="nf-audit-aff-code">{u.employeeCode ?? '—'}</span>
              </button>
            ))}
            {shown.length === 0 && <div className="nf-audit-aff-empty">No employee matches "{query.trim()}".</div>}
          </div>
          <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', gap: 12 }}>
            <span style={{ fontSize: 12, color: 'var(--txt-dim)' }}>
              {query.trim() ? `${shown.length} of ${users.length} shown` : 'Click a name to open their profile.'}
            </span>
            <button onClick={onClose} className="nf-audit-modal-close">Close</button>
          </div>
        </div>
      </div>
    </div>
  );
}
