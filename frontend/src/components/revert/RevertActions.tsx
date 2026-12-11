import { useCallback, useEffect, useMemo, useState, type CSSProperties } from 'react';
import { History, Undo2, X } from 'lucide-react';
import { useAuthStore } from '../../store/authStore';
import { useCan } from '../../lib/access';
import { revertApi, type OperationView, type RevertKind, type RevertModule } from '../../api/revert';
import { actionableTargets, operationLabel, revertVerb, statusLabel } from '../../lib/revert';
import type { KebabItem } from '../KebabMenu';
import RevertDialog from './RevertDialog';
import RevertHistoryPanel from './RevertHistoryPanel';

const when = (iso: string) => new Date(iso).toLocaleString(undefined, { dateStyle: 'medium', timeStyle: 'short' });

const smallBtn = (primary: boolean) => ({
  padding: '6px 12px', borderRadius: 8, fontSize: 12.5, fontWeight: 600, cursor: 'pointer', whiteSpace: 'nowrap' as const,
  border: primary ? 'none' : '1px solid var(--line2)', background: primary ? 'var(--risk)' : 'transparent',
  color: primary ? '#fff' : 'var(--txt)',
});

/**
 * A list of journaled operations (one record's, or a module's recent ones) with Revert / Redo / History on each.
 * Operations that can't be reverted say why (no recorded prior state, already reverted, ...).
 */
export function RevertOperationsModal({ title, subtitle, load, onChanged, onClose }: {
  title: string;
  subtitle?: string;
  load: () => Promise<OperationView[]>;
  onChanged?: () => void;
  onClose: () => void;
}) {
  const [ops, setOps] = useState<OperationView[] | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [acting, setActing] = useState<{ op: OperationView; kind: RevertKind } | null>(null);
  const [historyOf, setHistoryOf] = useState<string | null>(null);
  const [tick, setTick] = useState(0);

  useEffect(() => {
    let live = true;
    setError(null);
    load().then(o => { if (live) setOps(o); }).catch(e => { if (live) setError((e as Error).message); });
    return () => { live = false; };
  // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [tick]);

  useEffect(() => {
    const onKey = (e: KeyboardEvent) => { if (e.key === 'Escape' && !acting) onClose(); };
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, [acting, onClose]);

  return (
    <>
      <div className="nf-modal-overlay-in" role="presentation"
        style={{ position: 'fixed', inset: 0, background: 'rgba(0,0,0,.6)', display: 'flex', alignItems: 'center', justifyContent: 'center', zIndex: 850, padding: 16 }}>
        <div role="dialog" aria-modal="true" aria-labelledby="revert-ops-title" className="nf-modal-panel-in"
          style={{ background: 'var(--panel)', border: '1px solid var(--line)', borderRadius: 14, width: '100%', maxWidth: 720,
            maxHeight: '88vh', display: 'flex', flexDirection: 'column', boxShadow: '0 24px 64px rgba(0,0,0,.5)' }}>
          <div style={{ display: 'flex', alignItems: 'flex-start', gap: 12, padding: '18px 20px 12px', borderBottom: '1px solid var(--line)' }}>
            <span style={{ color: 'var(--brand)', marginTop: 2 }}><History size={18} /></span>
            <div style={{ flex: 1 }}>
              <div id="revert-ops-title" style={{ fontWeight: 700, fontSize: 16, color: 'var(--txt)' }}>{title}</div>
              <div style={{ fontSize: 12.5, color: 'var(--txt-mut)', marginTop: 3 }}>
                {subtitle ?? 'Changes recorded since HR Revert went live. Older changes have no recorded prior state and can’t be reverted.'}
              </div>
            </div>
            <button onClick={onClose} aria-label="Close" style={{ background: 'none', border: 'none', color: 'var(--txt-mut)', cursor: 'pointer', padding: 4 }}>
              <X size={16} />
            </button>
          </div>
          <div style={{ overflowY: 'auto', padding: '8px 20px 16px' }}>
            {error && <div role="alert" style={{ padding: '10px 0', color: 'var(--risk)', fontSize: 13 }}>{error}</div>}
            {!ops && !error && <div style={{ padding: '16px 0', color: 'var(--txt-mut)', fontSize: 13 }}>Loading…</div>}
            {ops && ops.length === 0 && (
              <div style={{ padding: '16px 0', color: 'var(--txt-mut)', fontSize: 13 }}>
                Not revertible: no recorded changes here. Only changes made after HR Revert went live keep their prior state.
              </div>
            )}
            {ops?.map(o => (
              <div key={o.id} style={{ padding: '12px 0', borderBottom: '1px solid var(--line)' }}>
                <div style={{ display: 'flex', gap: 12, alignItems: 'flex-start', flexWrap: 'wrap' }}>
                  <div style={{ flex: '1 1 260px', minWidth: 0 }}>
                    <div style={{ fontWeight: 600, fontSize: 13.5, color: 'var(--txt)' }}>
                      {operationLabel(o.operationType)}
                      <span style={{ marginLeft: 8, fontSize: 11, fontWeight: 700, padding: '2px 8px', borderRadius: 999,
                        color: o.status === 'ACTIVE' ? 'var(--brand)' : 'var(--txt-mut)', border: '1px solid var(--line2)' }}>{statusLabel(o)}</span>
                    </div>
                    {o.summary && <div style={{ fontSize: 12.5, color: 'var(--txt)', marginTop: 3, wordBreak: 'break-word' }}>{o.summary}</div>}
                    <div style={{ fontSize: 12, color: 'var(--txt-mut)', marginTop: 3 }}>
                      {o.subjectName ? <>{o.subjectName} · </> : null}by {o.actorName ?? 'System'} · {when(o.performedAt)}
                    </div>
                    {!o.revertable && !o.redoable && o.unavailableReason && (
                      <div style={{ fontSize: 12, color: 'var(--txt-dim)', marginTop: 3 }}>{o.unavailableReason}</div>
                    )}
                  </div>
                  <div style={{ display: 'flex', gap: 6, flexShrink: 0 }}>
                    {o.revertable && <button style={smallBtn(true)} onClick={() => setActing({ op: o, kind: 'REVERT' })}><Undo2 size={13} style={{ verticalAlign: -2, marginRight: 4 }} />{revertVerb(o.module)}</button>}
                    {o.redoable && <button style={smallBtn(false)} onClick={() => setActing({ op: o, kind: 'REDO' })}>Redo</button>}
                    <button style={smallBtn(false)} aria-expanded={historyOf === o.id} onClick={() => setHistoryOf(historyOf === o.id ? null : o.id)}>History</button>
                  </div>
                </div>
                {historyOf === o.id && <RevertHistoryPanel op={o} />}
              </div>
            ))}
          </div>
        </div>
      </div>
      {acting && (
        <RevertDialog op={acting.op} kind={acting.kind} onClose={() => setActing(null)}
          onDone={() => { setActing(null); setHistoryOf(null); setTick(t => t + 1); onChanged?.(); }} />
      )}
    </>
  );
}

/**
 * Row-level revert for a list page: `item(id, title)` gives a "Revert…" row action only when the viewer holds
 * `<module>:REVERT:ALL` and that record has an operation that can be reverted or redone now; render `modal`.
 */
export function useRecordRevert(module: RevertModule, targetType: string, targetIds: string[], onChanged?: () => void) {
  const token = useAuthStore(s => s.token) ?? '';
  const allowed = useCan()(module, 'REVERT', 'ALL');
  const [actionable, setActionable] = useState<Set<string>>(new Set());
  const [open, setOpen] = useState<{ id: string; title: string } | null>(null);
  const [tick, setTick] = useState(0);
  const key = useMemo(() => [...new Set(targetIds.filter(Boolean))].sort().join(','), [targetIds]);

  useEffect(() => {
    if (!allowed || !key) { setActionable(new Set()); return; }
    let live = true;
    revertApi.operationsFor(module, targetType, key.split(','), token)
      .then(ops => { if (live) setActionable(actionableTargets(ops)); })
      .catch(() => { if (live) setActionable(new Set()); });
    return () => { live = false; };
  }, [allowed, key, module, targetType, token, tick]);

  const has = useCallback((id: string) => allowed && actionable.has(id), [allowed, actionable]);
  const item = useCallback((id: string, title: string): KebabItem | null =>
    has(id) ? { label: module === 'approvals' ? 'Recall…' : 'Revert…', onClick: () => setOpen({ id, title }), dividerBefore: true } : null,
  [has, module]);

  const modal = open ? (
    <RevertOperationsModal title={open.title} onClose={() => setOpen(null)}
      load={() => revertApi.operations(module, targetType, open.id, token)}
      onChanged={() => { setTick(t => t + 1); onChanged?.(); }} />
  ) : null;

  return { allowed, has, item, open: (id: string, title: string) => setOpen({ id, title }), modal };
}

/** "Recent changes" for a module page: its journaled operations of the last 30 days, including records no longer listed. */
export function RecentChangesButton({ module, title, onChanged, style, label = 'Recent changes', subtitle, load, anyOf }: {
  module: RevertModule; title?: string; onChanged?: () => void; style?: CSSProperties;
  label?: string; subtitle?: string;
  /** Defaults to the module's recorded operations of the last 30 days. */
  load?: (token: string) => Promise<OperationView[]>;
  /** Shown to holders of REVERT on any of these modules (default: `module` only) — for a list spanning modules. */
  anyOf?: RevertModule[];
}) {
  const token = useAuthStore(s => s.token) ?? '';
  const can = useCan();
  const allowed = (anyOf ?? [module]).some(m => can(m, 'REVERT', 'ALL'));
  const [open, setOpen] = useState(false);
  if (!allowed) return null;
  return (
    <span style={style}>
      <button onClick={() => setOpen(true)} title="Revert a recent change"
        style={{ display: 'inline-flex', alignItems: 'center', gap: 6, padding: '8px 14px', borderRadius: 9, border: '1px solid var(--line2)',
          background: 'transparent', color: 'var(--txt)', cursor: 'pointer', fontWeight: 600, fontSize: 13 }}>
        <Undo2 size={14} /> {label}
      </button>
      {open && (
        <RevertOperationsModal title={title ?? 'Recent changes'} onClose={() => setOpen(false)}
          subtitle={subtitle ?? 'The last 30 days of recorded changes. Revert one to restore exactly what it changed; most can be redone once.'}
          load={() => (load ? load(token) : revertApi.recent(module, token))} onChanged={onChanged} />
      )}
    </span>
  );
}
