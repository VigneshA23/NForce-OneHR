import { useEffect, useState } from 'react';
import { useAuthStore } from '../../store/authStore';
import { revertApi, type Page, type TransactionView } from '../../api/revert';
import { ALL_REVERT_MODULES, REVERT_MODULES, operationLabel } from '../../lib/revert';

const PAGE_SIZE = 25;
const when = (iso: string) => new Date(iso).toLocaleString(undefined, { dateStyle: 'medium', timeStyle: 'short' });
const th = { padding: '10px 12px', textAlign: 'left' as const, fontSize: 11, fontWeight: 700, color: 'var(--txt-dim)', textTransform: 'uppercase' as const,
  letterSpacing: '.06em', borderBottom: '1px solid var(--line)', whiteSpace: 'nowrap' as const };
const td = { padding: '10px 12px', fontSize: 13, color: 'var(--txt)', borderBottom: '1px solid var(--line)', verticalAlign: 'top' as const };

/**
 * Reversals: every HR revert / redo / recall across the organisation, newest first, with who, what, whose record
 * and why. Read-only — the history itself can never be edited or deleted (the backend table is append-only).
 */
export function ReversalsView() {
  const token = useAuthStore(s => s.token) ?? '';
  const [module, setModule] = useState('');
  const [page, setPage] = useState(0);
  const [data, setData] = useState<Page<TransactionView> | null>(null);
  const [error, setError] = useState<string | null>(null);

  useEffect(() => { setPage(0); }, [module]);
  useEffect(() => {
    let live = true;
    setError(null);
    revertApi.search(token, { module: module || undefined, page, size: PAGE_SIZE })
      .then(d => { if (live) setData(d); })
      .catch(e => { if (live) setError((e as Error).message); });
    return () => { live = false; };
  }, [token, module, page]);

  return (
    <div style={{ background: 'var(--panel)', border: '1px solid var(--line)', borderRadius: 14, overflow: 'hidden' }}>
      <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', gap: 12, padding: '14px 16px', flexWrap: 'wrap', borderBottom: '1px solid var(--line)' }}>
        <div>
          <div style={{ fontWeight: 700, fontSize: 15, color: 'var(--txt)' }}>Reversals</div>
          <div style={{ fontSize: 12.5, color: 'var(--txt-mut)', marginTop: 2 }}>HR reverts, redos and recalls, with the reason given for each.</div>
        </div>
        <select className="nf-filter-select" aria-label="Module" value={module} onChange={e => setModule(e.target.value)}>
          <option value="">All modules</option>
          {ALL_REVERT_MODULES.map(m => <option key={m} value={m}>{REVERT_MODULES[m].label}</option>)}
        </select>
      </div>
      {error && <div role="alert" style={{ padding: 16, color: 'var(--risk)', fontSize: 13 }}>{error}</div>}
      {!data && !error && <div style={{ padding: 16, color: 'var(--txt-mut)', fontSize: 13 }}>Loading…</div>}
      {data && (
        <div style={{ overflowX: 'auto' }}>
          <table style={{ width: '100%', borderCollapse: 'collapse', minWidth: 760 }}>
            <thead>
              <tr>{['When', 'Action', 'What', 'Employee', 'By', 'Reason'].map(h => <th key={h} style={th}>{h}</th>)}</tr>
            </thead>
            <tbody>
              {data.content.length === 0 ? (
                <tr><td colSpan={6} style={{ ...td, color: 'var(--txt-mut)', textAlign: 'center', padding: 24 }}>No reversals yet.</td></tr>
              ) : data.content.map(t => (
                <tr key={t.id}>
                  <td style={{ ...td, whiteSpace: 'nowrap', color: 'var(--txt-mut)' }}>{when(t.createdAt)}</td>
                  <td style={{ ...td, fontWeight: 600, whiteSpace: 'nowrap' }}>
                    {t.kind === 'REDO' ? 'Redone' : t.module === 'approvals' ? 'Recalled' : 'Reverted'}
                    <div style={{ fontSize: 11.5, fontWeight: 400, color: 'var(--txt-mut)' }}>{t.module ? REVERT_MODULES[t.module]?.label ?? t.module : ''}</div>
                  </td>
                  <td style={td}>
                    {operationLabel(t.operationType)}
                    {t.summary && <div style={{ fontSize: 12, color: 'var(--txt-mut)' }}>{t.summary}</div>}
                  </td>
                  <td style={td}>{t.subjectName ?? '—'}</td>
                  <td style={td}>{t.actorName ?? '—'}</td>
                  <td style={{ ...td, maxWidth: 320, wordBreak: 'break-word' }}>{t.reason}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
      {data && data.totalPages > 1 && (
        <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', padding: '10px 16px', fontSize: 12.5, color: 'var(--txt-mut)' }}>
          <span>Page {data.page + 1} of {data.totalPages} · {data.totalElements} total</span>
          <span style={{ display: 'flex', gap: 6 }}>
            <button className="nf-act-btn" disabled={page === 0} onClick={() => setPage(p => p - 1)}>Previous</button>
            <button className="nf-act-btn" disabled={page + 1 >= data.totalPages} onClick={() => setPage(p => p + 1)}>Next</button>
          </span>
        </div>
      )}
    </div>
  );
}
