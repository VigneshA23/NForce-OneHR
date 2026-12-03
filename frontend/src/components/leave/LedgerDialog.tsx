import { useEffect, useState } from 'react';
import { createPortal } from 'react-dom';
import { X } from 'lucide-react';
import * as XLSX from 'xlsx';
import type { LedgerView } from '../../api/leave';
import { autoSizeColumns } from '../../lib/xlsxColumns';
import { leaveYearLabel } from '../../utils/leaveDays';
import { ENTRY_LABEL, LEDGER_HEADERS, ledgerSheetRows, signedDays } from '../../utils/leaveLedger';

const overlay: React.CSSProperties = { position: 'fixed', inset: 0, background: 'rgba(0,0,0,.6)', display: 'flex', alignItems: 'center', justifyContent: 'center', zIndex: 600, padding: 16 };
const card: React.CSSProperties = { background: 'var(--panel)', border: '1px solid var(--line)', borderRadius: 12, width: '100%', maxWidth: 860, maxHeight: '90vh', display: 'flex', flexDirection: 'column', boxShadow: '0 24px 64px rgba(0,0,0,.5)' };
const btn: React.CSSProperties = { padding: '7px 12px', borderRadius: 7, fontSize: 12.5, fontWeight: 600, cursor: 'pointer', border: '1px solid var(--line2)', background: 'var(--raised)', color: 'var(--txt)' };
const th: React.CSSProperties = { textAlign: 'left', fontSize: 11, fontWeight: 600, color: 'var(--txt-mut)', textTransform: 'uppercase', letterSpacing: '.05em', padding: '7px 8px', borderBottom: '1px solid var(--line)', whiteSpace: 'nowrap' };
const td: React.CSSProperties = { fontSize: 12.5, padding: '7px 8px', borderBottom: '1px solid var(--line)', verticalAlign: 'top' };

/**
 * LV-11: a leave ledger — every credit and debit of each paid leave type for a year, with the running balance —
 * and its Excel export. `load` fetches a year (the employee's own, or HR's view of anyone's).
 */
export function LedgerDialog({ title, years, initialYear, load, fileStem, onClose }: {
  title: string; years: number[]; initialYear: number; fileStem: string;
  load(year: number): Promise<LedgerView>; onClose(): void;
}) {
  const [year, setYear] = useState(initialYear);
  const [view, setView] = useState<LedgerView | null>(null);
  const [error, setError] = useState('');

  useEffect(() => {
    let live = true;
    setView(null); setError('');
    load(year).then(v => { if (live) setView(v); }).catch(e => { if (live) setError(e instanceof Error ? e.message : String(e)); });
    return () => { live = false; };
  }, [year, load]);

  function exportSheet() {
    if (!view) return;
    const rows = ledgerSheetRows(view);
    const headers = [...LEDGER_HEADERS];
    const ws = XLSX.utils.json_to_sheet(rows, { header: headers });
    autoSizeColumns(ws, rows, headers);
    const wb = XLSX.utils.book_new();
    XLSX.utils.book_append_sheet(wb, ws, `Ledger ${view.year}`);
    XLSX.writeFile(wb, `${fileStem}-${view.year}.xlsx`);
  }

  return createPortal(
    <div style={overlay} role="dialog" aria-modal="true" aria-label={title}>
      <div style={card}>
        <div style={{ display: 'flex', alignItems: 'center', gap: 10, padding: '14px 18px', borderBottom: '1px solid var(--line)', flexWrap: 'wrap' }}>
          <div style={{ fontSize: 15, fontWeight: 700, flex: 1, minWidth: 180 }}>{title}</div>
          <select aria-label="Leave year" value={year} onChange={e => setYear(Number(e.target.value))}
            style={{ ...btn, fontWeight: 500 }}>
            {years.map(y => <option key={y} value={y}>{leaveYearLabel(y)}</option>)}
          </select>
          <button type="button" style={btn} disabled={!view || view.types.every(t => t.entries.length === 0)} onClick={exportSheet}>Export to Excel</button>
          <button type="button" aria-label="Close" onClick={onClose} style={{ ...btn, border: 'none', background: 'none', padding: 6 }}><X size={16} /></button>
        </div>
        <div style={{ padding: 18, overflowY: 'auto' }}>
          {error && <div style={{ color: 'var(--risk)', fontSize: 13 }}>{error}</div>}
          {!view && !error && <div style={{ color: 'var(--txt-dim)', fontSize: 13 }}>Loading…</div>}
          {view && view.types.length === 0 && <div style={{ color: 'var(--txt-dim)', fontSize: 13 }}>No paid leave balance in {leaveYearLabel(view.year)}.</div>}
          {view?.types.map(t => (
            <section key={t.leaveTypeId} style={{ marginBottom: 22 }}>
              <div style={{ display: 'flex', alignItems: 'baseline', gap: 10, marginBottom: 6, flexWrap: 'wrap' }}>
                <h3 style={{ margin: 0, fontSize: 14 }}>{t.leaveTypeName}</h3>
                <span style={{ fontSize: 12.5, color: 'var(--txt-dim)' }}>Balance {Number(t.ledgerTotal)} day(s)</span>
                {!t.reconciled && (
                  <span style={{ fontSize: 11.5, color: 'var(--warn)', fontWeight: 600 }}>
                    Ledger {Number(t.ledgerTotal)} vs balance {Number(t.balanceTotal)}: report this to HR
                  </span>
                )}
              </div>
              <div style={{ overflowX: 'auto' }}>
                <table style={{ width: '100%', borderCollapse: 'collapse' }}>
                  <thead><tr>{['Date', 'Entry', 'Days', 'Balance', 'Note', 'By'].map(h => <th key={h} style={th}>{h}</th>)}</tr></thead>
                  <tbody>
                    {t.entries.length === 0 && <tr><td style={{ ...td, color: 'var(--txt-dim)' }} colSpan={6}>No movements yet.</td></tr>}
                    {t.entries.map(e => (
                      <tr key={e.id}>
                        <td style={{ ...td, whiteSpace: 'nowrap' }}>{e.date}</td>
                        <td style={td}>
                          {ENTRY_LABEL[e.type] ?? e.type}
                          {e.bucket === 'CARRIED_FORWARD' && <div style={{ fontSize: 11, color: 'var(--txt-dim)' }}>carried forward</div>}
                        </td>
                        <td style={{ ...td, fontWeight: 600, color: Number(e.days) < 0 ? 'var(--risk)' : 'var(--ok)', whiteSpace: 'nowrap' }}>{signedDays(e.days)}</td>
                        <td style={td}>{Number(e.balanceAfter)}</td>
                        <td style={{ ...td, maxWidth: 280, overflowWrap: 'anywhere' }}>{e.note ?? ''}</td>
                        <td style={{ ...td, whiteSpace: 'nowrap' }}>{e.byName}</td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>
            </section>
          ))}
        </div>
      </div>
    </div>,
    document.body,
  );
}
