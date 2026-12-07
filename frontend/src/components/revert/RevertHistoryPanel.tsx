import { useEffect, useState } from 'react';
import { useAuthStore } from '../../store/authStore';
import { revertApi, type HistoryView, type OperationView } from '../../api/revert';
import { operationLabel } from '../../lib/revert';

const when = (iso: string) => new Date(iso).toLocaleString(undefined, { dateStyle: 'medium', timeStyle: 'short' });

/** The original operation and every revert / redo of it since: who, when and why. Nothing here is ever deleted. */
export default function RevertHistoryPanel({ op }: { op: OperationView }) {
  const token = useAuthStore(s => s.token) ?? '';
  const [history, setHistory] = useState<HistoryView | null>(null);
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    let live = true;
    revertApi.history(op.module, op.id, token).then(h => { if (live) setHistory(h); }).catch(e => { if (live) setError((e as Error).message); });
    return () => { live = false; };
  }, [op.module, op.id, token]);

  if (error) return <div role="alert" style={{ fontSize: 12.5, color: 'var(--risk)', padding: '6px 0' }}>{error}</div>;
  if (!history) return <div style={{ fontSize: 12.5, color: 'var(--txt-mut)', padding: '6px 0' }}>Loading history…</div>;

  const rows = [
    { key: 'original', kind: operationLabel(history.original.operationType), who: history.original.actorName, at: history.original.performedAt, reason: null as string | null },
    ...history.transactions.map(t => ({ key: t.id, kind: t.kind === 'REDO' ? 'Redone' : op.module === 'approvals' ? 'Recalled to Pending' : 'Reverted', who: t.actorName, at: t.createdAt, reason: t.reason })),
  ];
  return (
    <ol style={{ listStyle: 'none', margin: '8px 0 4px', padding: '0 0 0 12px', borderLeft: '2px solid var(--line2)' }}>
      {rows.map(r => (
        <li key={r.key} style={{ padding: '4px 0 6px', fontSize: 12.5, color: 'var(--txt)' }}>
          <b>{r.kind}</b> · {r.who ?? 'System'} · <span style={{ color: 'var(--txt-mut)' }}>{when(r.at)}</span>
          {r.reason && <div style={{ color: 'var(--txt-mut)', marginTop: 2 }}>“{r.reason}”</div>}
        </li>
      ))}
    </ol>
  );
}
