import { useEffect, useState } from 'react';
import { Heart, Send } from 'lucide-react';
import type { LucideIcon } from 'lucide-react';
import { kudosApi, type KudosRecord } from '../../../api/kudos';
import { PersonCell } from '../../../components/PersonCell';
import { SectionHeader } from '../shared';

function KudosList({ title, icon, rows, person, empty }: {
  title: string; icon: LucideIcon; rows: KudosRecord[] | null; person: (k: KudosRecord) => { userId: string; name: string }; empty: string;
}) {
  return (
    <div className="nf-profile-card" style={{ background: 'var(--panel)', border: '1px solid var(--line)', borderRadius: 10, padding: '20px 24px' }}>
      <SectionHeader title={title} badge={rows?.length ? String(rows.length) : undefined} icon={icon} />
      {rows === null ? (
        <div style={{ fontSize: 13, color: 'var(--txt-mut)' }}>Loading…</div>
      ) : rows.length === 0 ? (
        <div style={{ fontSize: 13, color: 'var(--txt-dim)' }}>{empty}</div>
      ) : (
        <div style={{ display: 'flex', flexDirection: 'column' }}>
          {rows.map((k, i) => {
            const who = person(k);
            return (
              <div key={k.id} style={{ display: 'flex', flexWrap: 'wrap', alignItems: 'center', gap: '6px 16px', padding: '12px 0', borderTop: i ? '1px solid var(--line)' : 'none' }}>
                <div style={{ flex: '1 1 180px', minWidth: 0 }}><PersonCell userId={who.userId} name={who.name} /></div>
                <span style={{ fontSize: 11.5, fontWeight: 600, padding: '3px 10px', borderRadius: 20, background: 'color-mix(in srgb, var(--brand) 14%, transparent)', color: 'var(--brand-bright)' }}>{k.category}</span>
                <span style={{ fontSize: 12, color: 'var(--txt-dim)' }}>
                  {new Date(k.createdAt).toLocaleDateString('en-IN', { day: 'numeric', month: 'short', year: 'numeric' })}
                </span>
                {k.note && <div style={{ flexBasis: '100%', fontSize: 13, color: 'var(--txt-mut)', overflowWrap: 'anywhere' }}>{k.note}</div>}
              </div>
            );
          })}
        </div>
      )}
    </div>
  );
}

/** The kudos this person received and sent, newest first. Kudos are given from My Team. */
export function KudosTab({ token }: { token: string }) {
  const [received, setReceived] = useState<KudosRecord[] | null>(null);
  const [sent, setSent] = useState<KudosRecord[] | null>(null);
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    let cancelled = false;
    Promise.all([kudosApi.received(token), kudosApi.sent(token)])
      .then(([r, s]) => { if (!cancelled) { setReceived(r); setSent(s); } })
      .catch(e => { if (!cancelled) setError(e instanceof Error ? e.message : 'Could not load your kudos'); });
    return () => { cancelled = true; };
  }, [token]);

  if (error) return <div role="alert" style={{ fontSize: 13, color: 'var(--risk)' }}>{error}</div>;

  return (
    <div style={{ display: 'flex', flexDirection: 'column', gap: 20 }}>
      <KudosList title="Received" icon={Heart} rows={received} person={k => ({ userId: k.fromUserId, name: k.fromName })} empty="No kudos yet." />
      <KudosList title="Sent" icon={Send} rows={sent} person={k => ({ userId: k.toUserId, name: k.toName })} empty="You haven't sent any kudos yet." />
    </div>
  );
}
