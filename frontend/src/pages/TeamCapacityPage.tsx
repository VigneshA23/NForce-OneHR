import { useEffect, useMemo, useState } from 'react';
import PageTitleBlock from '../components/PageTitleBlock';
import { Search, Gauge } from 'lucide-react';
import { useAuthStore } from '../store/authStore';
import { capacityApi, type EmployeeCapacityResponse } from '../api/projectAllocations';
import { usePaged } from '../components/usePaged';
import { TablePagination } from '../components/TablePagination';

const card: React.CSSProperties = { background: 'var(--panel)', border: '1px solid var(--line)', borderRadius: 10 };
const inputStyle: React.CSSProperties = {
  background: 'var(--raised)', border: '1px solid var(--line2)', borderRadius: 6,
  padding: '7px 10px', fontSize: 12.5, color: 'var(--txt)', outline: 'none', fontFamily: 'inherit',
};

type CapacityStatus = 'OVER' | 'UNACCOUNTED' | 'ON_BENCH' | 'FULL';

function statusFor(row: EmployeeCapacityResponse): { key: CapacityStatus; label: string; colorVar: string } {
  if (row.totalCapacityPercent > 100) return { key: 'OVER', label: 'Over-allocated', colorVar: '--risk' };
  if (row.totalCapacityPercent < 100 && !row.onBench) return { key: 'UNACCOUNTED', label: 'Unaccounted capacity', colorVar: '--warn' };
  if (row.totalCapacityPercent < 100) return { key: 'ON_BENCH', label: 'On bench', colorVar: '--txt-mut' };
  return { key: 'FULL', label: 'Fully allocated', colorVar: '--ok' };
}

function StatusBadge({ row }: { row: EmployeeCapacityResponse }) {
  const { label, colorVar } = statusFor(row);
  return (
    <span style={{
      display: 'inline-flex', alignItems: 'center', gap: 6, fontSize: 11, fontWeight: 700,
      padding: '3px 10px', borderRadius: 999, whiteSpace: 'nowrap',
      color: `var(${colorVar})`,
      background: `color-mix(in srgb, var(${colorVar}) 13%, var(--panel))`,
      border: `1px solid color-mix(in srgb, var(${colorVar}) 32%, transparent)`,
    }}>
      {label}
    </span>
  );
}

function SummaryTile({ count, label, colorVar }: { count: number; label: string; colorVar: string }) {
  return (
    <div style={{ ...card, padding: '12px 16px', flex: 1, minWidth: 140 }}>
      <div style={{ fontSize: 22, fontWeight: 800, color: `var(${colorVar})` }}>{count}</div>
      <div style={{ fontSize: 12, color: 'var(--txt-mut)', marginTop: 2 }}>{label}</div>
    </div>
  );
}

export default function TeamCapacityPage() {
  const token = useAuthStore(s => s.token) ?? '';

  const [rows, setRows] = useState<EmployeeCapacityResponse[]>([]);
  const [loading, setLoading] = useState(true);
  const [loadError, setLoadError] = useState('');
  const [search, setSearch] = useState('');

  function load() {
    setLoading(true);
    setLoadError('');
    capacityApi.list(token)
      .then(setRows)
      .catch(e => setLoadError(e instanceof Error ? e.message : 'Failed to load team capacity'))
      .finally(() => setLoading(false));
  }

  useEffect(load, [token]);

  const filteredRows = useMemo(() => {
    const q = search.trim().toLowerCase();
    const matching = q ? rows.filter(r => r.employeeName.toLowerCase().includes(q)) : rows;
    return [...matching].sort((a, b) => b.totalCapacityPercent - a.totalCapacityPercent);
  }, [rows, search]);

  const counts = useMemo(() => {
    const acc = { OVER: 0, UNACCOUNTED: 0, ON_BENCH: 0, FULL: 0 } as Record<CapacityStatus, number>;
    for (const r of rows) acc[statusFor(r).key]++;
    return acc;
  }, [rows]);

  const paged = usePaged(filteredRows, [search]);

  if (loading) return <div style={{ padding: 24, color: 'var(--txt-mut)' }}>Loading…</div>;
  if (loadError) return <div style={{ padding: 24, color: 'var(--risk)' }}>{loadError}</div>;

  return (
    <div>
      <PageTitleBlock card icon={Gauge} style={{ marginBottom: 18 }}>
        <h1 style={{ fontSize: 20, fontWeight: 700, color: 'var(--txt)', margin: 0, fontFamily: 'Inter, sans-serif' }}>Team Capacity</h1>
        <p style={{ margin: '4px 0 0', color: 'var(--txt-mut)', fontSize: 13 }}>
          Total project allocation % per employee, across their currently active projects — spot under- or over-allocation at a glance.
        </p>
      </PageTitleBlock>

      <div style={{ display: 'flex', gap: 12, marginBottom: 16, flexWrap: 'wrap' }}>
        <SummaryTile count={counts.OVER} label="Over-allocated" colorVar="--risk" />
        <SummaryTile count={counts.UNACCOUNTED} label="Unaccounted capacity" colorVar="--warn" />
        <SummaryTile count={counts.FULL} label="Fully allocated" colorVar="--ok" />
        <SummaryTile count={counts.ON_BENCH} label="On bench" colorVar="--txt-mut" />
      </div>

      <div style={{ ...card, padding: '14px 16px' }}>
        <div style={{ position: 'relative', marginBottom: 12, maxWidth: 320 }}>
          <Search size={13} style={{ position: 'absolute', left: 9, top: 9, color: 'var(--txt-dim)' }} />
          <input
            placeholder="Search by employee name"
            value={search}
            onChange={e => setSearch(e.target.value)}
            style={{ ...inputStyle, width: '100%', paddingLeft: 28, boxSizing: 'border-box' }}
          />
        </div>

        <table style={{ width: '100%', borderCollapse: 'collapse' }}>
          <thead>
            <tr>
              {['Employee', 'Department', 'Active Projects', 'Total %', 'Status'].map(h => (
                <th key={h} style={{ textAlign: 'left', padding: '6px 8px', fontSize: 11, color: 'var(--txt-dim)', textTransform: 'uppercase', borderBottom: '1px solid var(--line)' }}>
                  {h}
                </th>
              ))}
            </tr>
          </thead>
          <tbody>
            {paged.pageRows.map(r => (
              <tr key={r.employeeId}>
                <td style={{ padding: '8px 8px', fontSize: 12.5, color: 'var(--txt)', borderBottom: '1px solid var(--line)' }}>{r.employeeName}</td>
                <td style={{ padding: '8px 8px', fontSize: 12.5, color: 'var(--txt-mut)', borderBottom: '1px solid var(--line)' }}>{r.departmentName ?? '–'}</td>
                <td style={{ padding: '8px 8px', borderBottom: '1px solid var(--line)' }}>
                  {r.allocations.length === 0 ? (
                    <span style={{ fontSize: 12, color: 'var(--txt-dim)' }}>No active allocations</span>
                  ) : (
                    <div style={{ display: 'flex', flexWrap: 'wrap', gap: 6 }}>
                      {r.allocations.map(a => (
                        <span key={a.projectId} style={{
                          fontSize: 11, padding: '2px 8px', borderRadius: 999, background: 'var(--raised)',
                          border: '1px solid var(--line2)', color: 'var(--txt)', whiteSpace: 'nowrap',
                        }}>
                          {a.projectName ?? 'Unknown project'} · {a.capacityPercent}%
                        </span>
                      ))}
                    </div>
                  )}
                </td>
                <td style={{ padding: '8px 8px', fontSize: 13, fontWeight: 700, color: 'var(--txt)', borderBottom: '1px solid var(--line)' }}>
                  {r.totalCapacityPercent}%
                </td>
                <td style={{ padding: '8px 8px', borderBottom: '1px solid var(--line)' }}>
                  <StatusBadge row={r} />
                </td>
              </tr>
            ))}
            {filteredRows.length === 0 && (
              <tr>
                <td colSpan={5} style={{ padding: 20, textAlign: 'center', fontSize: 12.5, color: 'var(--txt-dim)' }}>
                  No team members match
                </td>
              </tr>
            )}
          </tbody>
        </table>
        <TablePagination {...paged.pagerProps} noun="employees" />
      </div>
    </div>
  );
}
