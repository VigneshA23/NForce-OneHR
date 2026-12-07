import { useCallback, useEffect, useState } from 'react';
import ReasonConfirmDialog from '../ReasonConfirmDialog';
import { useAuthStore } from '../../store/authStore';
import { useToast } from '../../context/ToastContext';
import { revertApi, RevertApiError, type OperationView, type PreviewView, type ResultView, type RevertKind } from '../../api/revert';
import { formatValue, operationLabel, revertVerb } from '../../lib/revert';

const box = (color: string) => ({
  margin: '0 0 12px', padding: '10px 12px', borderRadius: 10, fontSize: 13, lineHeight: 1.5,
  background: `color-mix(in srgb, ${color} 10%, transparent)`, border: `1px solid color-mix(in srgb, ${color} 35%, transparent)`,
});
const heading = { fontSize: 11, fontWeight: 600, color: 'var(--txt-mut)', textTransform: 'uppercase' as const, letterSpacing: '.06em', margin: '2px 0 6px' };

/**
 * Revert (or redo) one journaled operation: shows the backend's preview — what changes from what to what, anything
 * blocking it, side effects, who is told — and asks for the reason. The preview's state hash goes with the request,
 * so if the record changed meanwhile the server refuses (409) and the dialog shows the fresh preview instead.
 */
export default function RevertDialog({ op, kind, onDone, onClose }: {
  op: OperationView;
  kind: RevertKind;
  onDone: (result: ResultView) => void;
  onClose: () => void;
}) {
  const token = useAuthStore(s => s.token) ?? '';
  const { showToast } = useToast();
  const [preview, setPreview] = useState<PreviewView | null>(null);
  const [loadError, setLoadError] = useState<string | null>(null);

  const load = useCallback(async () => {
    setLoadError(null);
    try {
      const p = await revertApi.preview(op.module, op.id, kind, token);
      setPreview(p);
      return p;
    } catch (e) {
      setLoadError((e as Error).message);
      return null;
    }
  }, [op.module, op.id, kind, token]);

  useEffect(() => { void load(); }, [load]);

  const verb = kind === 'REDO' ? 'Redo' : revertVerb(op.module);

  async function confirm(reason: string) {
    if (!preview) return;
    try {
      const result = await revertApi.act(op.module, op.id, kind, reason, preview.stateHash, token);
      showToast('success', kind === 'REDO' ? 'Redone.' : op.module === 'approvals' ? 'Recalled to Pending.' : 'Reverted.');
      onDone(result);
    } catch (e) {
      if (e instanceof RevertApiError && e.status === 409) {
        await load();
        throw new Error(`${e.message} The preview above has been refreshed.`);
      }
      throw e;
    }
  }

  return (
    <ReasonConfirmDialog
      title={`${verb}: ${operationLabel(op.operationType)}`}
      message={<>{op.summary ?? ''}{op.subjectName ? <> · <b>{op.subjectName}</b></> : null}</>}
      confirmLabel={verb}
      maxWidth={600}
      confirmDisabled={!preview || !preview.eligible}
      onConfirm={confirm}
      onClose={onClose}>
      {!preview && !loadError && <div style={{ fontSize: 13, color: 'var(--txt-mut)', margin: '6px 0 14px' }}>Checking what would change…</div>}
      {loadError && <div role="alert" style={box('var(--risk)')}>{loadError}</div>}
      {preview && (
        <div style={{ margin: '4px 0 6px' }}>
          {preview.blockers.length > 0 && (
            <div role="alert" style={box('var(--risk)')}>
              <div style={{ fontWeight: 700, color: 'var(--risk)', marginBottom: 4 }}>This can't be done right now</div>
              <ul style={{ margin: 0, paddingLeft: 18, color: 'var(--txt)' }}>{preview.blockers.map(b => <li key={b}>{b}</li>)}</ul>
            </div>
          )}
          {preview.changes.length > 0 && (
            <>
              <div style={heading}>What changes</div>
              <table style={{ width: '100%', borderCollapse: 'collapse', fontSize: 13, marginBottom: 12 }}>
                <thead>
                  <tr style={{ color: 'var(--txt-mut)', textAlign: 'left' }}>
                    <th style={{ padding: '6px 8px', fontWeight: 600 }}>Field</th>
                    <th style={{ padding: '6px 8px', fontWeight: 600 }}>Now</th>
                    <th style={{ padding: '6px 8px', fontWeight: 600 }}>{kind === 'REDO' ? 'After redo' : 'Restored to'}</th>
                  </tr>
                </thead>
                <tbody>
                  {preview.changes.map(c => (
                    <tr key={c.field} style={{ borderTop: '1px solid var(--line)' }}>
                      <td style={{ padding: '6px 8px', color: 'var(--txt-mut)' }}>{c.label}</td>
                      <td style={{ padding: '6px 8px', color: 'var(--txt)', wordBreak: 'break-word' }}>{formatValue(c.current)}</td>
                      <td style={{ padding: '6px 8px', color: 'var(--txt)', fontWeight: 600, wordBreak: 'break-word' }}>{formatValue(c.restored)}</td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </>
          )}
          {preview.notes.length > 0 && (
            <div style={box('var(--brand)')}>
              <ul style={{ margin: 0, paddingLeft: 18, color: 'var(--txt)' }}>{preview.notes.map(n => <li key={n}>{n}</li>)}</ul>
            </div>
          )}
          <div style={{ fontSize: 12.5, color: 'var(--txt-mut)', marginBottom: 12, lineHeight: 1.5 }}>
            {preview.notifies.length > 0 && <div>Notified: {preview.notifies.join(', ')}</div>}
            {kind === 'REVERT' && (
              <div>{preview.redoAvailableAfter ? 'It can be redone once afterwards.' : 'This one can’t be redone afterwards.'}</div>
            )}
            {kind === 'REDO' && <div>A redo is final: it can’t be reverted again.</div>}
          </div>
        </div>
      )}
    </ReasonConfirmDialog>
  );
}
