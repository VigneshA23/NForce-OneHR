import { useEffect, useState } from 'react';
import { exitApi, type PendingOnboardingItem } from '../../api/exit';
import { useAuthStore } from '../../store/authStore';
import { useToast } from '../../context/ToastContext';
import { btn, btnGhost, card } from './shared';

/** After an exit is approved: the onboarding tasks still open, in a pop-up, to be marked Not Applicable. */
export function OnboardingPendingCard({ caseId }: { caseId: string }) {
  const token = useAuthStore((s) => s.token)!;
  const { showToast } = useToast();
  const [items, setItems] = useState<PendingOnboardingItem[]>([]);
  const [chosen, setChosen] = useState<Set<string>>(new Set());
  const [open, setOpen] = useState(false);
  const [busy, setBusy] = useState(false);

  useEffect(() => {
    exitApi.onboardingPending(token, caseId)
      .then((list) => { setItems(list); setOpen(list.length > 0); })
      .catch(() => setItems([]));
  }, [token, caseId]);

  if (items.length === 0) return null;

  const toggle = (id: string) => setChosen((prev) => {
    const next = new Set(prev);
    if (next.has(id)) next.delete(id); else next.add(id);
    return next;
  });

  const save = async () => {
    setBusy(true);
    try {
      const left = await exitApi.onboardingNotApplicable(token, caseId, [...chosen]);
      setItems(left);
      setChosen(new Set());
      setOpen(false);
      showToast('success', 'Marked as Not Applicable');
    } catch (e) {
      showToast('error', e instanceof Error ? e.message : 'Could not update the tasks');
    } finally {
      setBusy(false);
    }
  };

  return (
    <div style={card}>
      <div style={{ display: 'flex', gap: 12, alignItems: 'center', justifyContent: 'space-between', flexWrap: 'wrap' }}>
        <span style={{ fontSize: 13 }}>{items.length} onboarding task{items.length === 1 ? ' is' : 's are'} incomplete.</span>
        <button style={btnGhost} onClick={() => setOpen(true)}>Review tasks</button>
      </div>
      {open && (
        <div role="dialog" aria-modal="true" aria-label="Incomplete onboarding tasks"
          style={{ position: 'fixed', inset: 0, background: 'rgba(0,0,0,.5)', display: 'grid', placeItems: 'center', zIndex: 1000, padding: 16 }}>
          <div style={{ ...card, background: 'var(--bg, #fff)', width: 'min(460px, 100%)', maxHeight: '85vh', overflowY: 'auto', display: 'grid', gap: 10 }}>
            <strong>Incomplete onboarding tasks</strong>
            <span style={{ fontSize: 12.5, color: 'var(--txt-mut)' }}>
              This exit is approved, so these can no longer be completed. Select the ones that are not applicable.
            </span>
            {items.map((i) => (
              <label key={i.id} style={{ display: 'flex', gap: 8, fontSize: 13, cursor: 'pointer' }}>
                <input type="checkbox" checked={chosen.has(i.id)} onChange={() => toggle(i.id)} />
                {i.label}
              </label>
            ))}
            <div style={{ display: 'flex', gap: 8, justifyContent: 'flex-end', flexWrap: 'wrap' }}>
              <button style={btnGhost} onClick={() => setChosen(new Set(items.map((i) => i.id)))}>Select all</button>
              <button style={btnGhost} onClick={() => setOpen(false)}>Close</button>
              <button style={btn} disabled={busy || chosen.size === 0} onClick={save}>Mark as Not Applicable</button>
            </div>
          </div>
        </div>
      )}
    </div>
  );
}
