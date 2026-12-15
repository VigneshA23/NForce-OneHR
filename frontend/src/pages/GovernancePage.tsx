import { useCallback, useEffect, useMemo, useState } from 'react';
import { Landmark, Plus, X } from 'lucide-react';
import PageTitleBlock from '../components/PageTitleBlock';
import ReasonConfirmDialog from '../components/ReasonConfirmDialog';
import { TabBar } from '../components/TabBar';
import { useAuthStore } from '../store/authStore';
import { useToast } from '../context/ToastContext';
import {
  governanceApi, type EventView, type FenceView, type GrantView, type OwnerView, type PermissionOption, type RuleInput,
  type Scope, type UserOption, type Confirmed,
} from '../api/governance';
import { describeChange, diffRules, eventLabel, ruleKey, scopeLabel, scopesBetween, summariseState } from '../lib/governance';
import { panelStyle, thStyle, tdStyle, inputStyle, labelStyle, EmptyRow, BtnPrimary, BtnGhost, fmtDateTime } from './payroll/payrollShared';
import './payroll/payroll.css';

/**
 * Account Governance (V346): the 1–2 Account Owners decide which high-risk areas Super Admins may use (fences),
 * which Super Admins are exempt, and who may assign fenced permissions (delegations). Everything here is
 * enforced by the backend — owner-only endpoints, reason + confirmation on every change, immutable history.
 */

type Tab = 'owners' | 'fences' | 'exemptions' | 'delegations' | 'history';

const confirmed = (reason: string): Confirmed => ({ reason, confirmHighRisk: true });

/** One pending confirmation: the dialog's copy plus what to run with the reason. */
interface Pending {
  title: string;
  message: React.ReactNode;
  confirmLabel: string;
  details?: React.ReactNode;
  run: (reason: string) => Promise<unknown>;
  success: string;
}

export default function GovernancePage() {
  const permissions = useAuthStore(s => s.permissions);
  const [tab, setTab] = useState<Tab>('owners');
  const [pending, setPending] = useState<Pending | null>(null);
  const [refresh, setRefresh] = useState(0);
  const { showToast } = useToast();

  if (!permissions?.accountOwner) {
    return (
      <div style={{ padding: 24 }}>
        <div style={{ ...panelStyle, padding: 24, color: 'var(--txt-mut)' }}>
          Account Governance is available to Account Owners only.
        </div>
      </div>
    );
  }

  const ask = (p: Pending) => setPending(p);

  return (
    <div style={{ padding: 24 }}>
      <PageTitleBlock icon={Landmark} card>
        <h1 style={{ margin: 0, fontSize: 22 }}>Account Governance</h1>
        <p style={{ margin: '4px 0 0', color: 'var(--txt-mut)', fontSize: 13, maxWidth: 820 }}>
          Decide which high-risk areas Super Admins can use, who may assign those permissions to roles, and who the
          Account Owners are. Every change needs a reason, is recorded permanently and is reported to the other owner.
        </p>
      </PageTitleBlock>

      <TabBar<Tab>
        style={{ margin: '18px 0' }}
        active={tab}
        onChange={setTab}
        ariaLabel="Account governance sections"
        tabs={[
          { key: 'owners', label: 'Account Owners' },
          { key: 'fences', label: 'Fences' },
          { key: 'exemptions', label: 'Super Admin exemptions' },
          { key: 'delegations', label: 'Delegations' },
          { key: 'history', label: 'History' },
        ]}
      />

      {tab === 'owners' && <OwnersTab refresh={refresh} ask={ask} />}
      {tab === 'fences' && <FencesTab refresh={refresh} ask={ask} />}
      {tab === 'exemptions' && <GrantsTab kind="exemption" refresh={refresh} ask={ask} />}
      {tab === 'delegations' && <GrantsTab kind="delegation" refresh={refresh} ask={ask} />}
      {tab === 'history' && <HistoryTab refresh={refresh} />}

      {pending && (
        <ReasonConfirmDialog
          title={pending.title}
          message={pending.message}
          confirmLabel={pending.confirmLabel}
          onClose={() => setPending(null)}
          onConfirm={async reason => {
            await pending.run(reason); // an error keeps the dialog open and is shown in it
            showToast('success', pending.success);
            setPending(null);
            setRefresh(r => r + 1);
          }}
        >
          {pending.details}
        </ReasonConfirmDialog>
      )}
    </div>
  );
}

type Ask = (p: Pending) => void;

function useLoad<T>(load: () => Promise<T>, deps: unknown[]): [T | null, string | null] {
  const [data, setData] = useState<T | null>(null);
  const [error, setError] = useState<string | null>(null);
  useEffect(() => {
    let live = true;
    setError(null);
    load().then(d => { if (live) setData(d); }).catch(e => { if (live) { setData(null); setError((e as Error).message); } });
    return () => { live = false; };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, deps);
  return [data, error];
}

function ErrorNote({ error }: { error: string | null }) {
  if (!error) return null;
  return <div role="alert" style={{ margin: '0 0 12px', padding: '10px 14px', borderRadius: 10, fontSize: 13,
    background: 'color-mix(in srgb, var(--risk) 12%, transparent)', color: 'var(--risk)' }}>{error}</div>;
}

const selectStyle: React.CSSProperties = { ...inputStyle, width: 'auto', minWidth: 160, padding: '8px 10px' };

// ───────────────────────────── Owners

function OwnersTab({ refresh, ask }: { refresh: number; ask: Ask }) {
  const token = useAuthStore(s => s.token) ?? '';
  const [owners, ownersError] = useLoad(() => governanceApi.owners(token), [token, refresh]);
  const [users] = useLoad(() => governanceApi.users(token), [token, refresh]);
  const [nominee, setNominee] = useState('');

  const candidates = (users ?? []).filter(u => !u.accountOwner);
  const full = (owners?.length ?? 0) >= 2;
  const nomineeUser = candidates.find(u => u.userId === nominee);

  return (
    <>
      <ErrorNote error={ownersError} />
      <div style={panelStyle}>
        <table style={{ width: '100%', borderCollapse: 'collapse' }}>
          <thead><tr>{['Owner', 'Seat', 'Nominated', 'Reason', ''].map(h => <th key={h} style={thStyle}>{h}</th>)}</tr></thead>
          <tbody>
            {owners === null && !ownersError && <EmptyRow cols={5} msg="Loading…" />}
            {owners?.map(o => (
              <tr key={o.userId}>
                <td style={tdStyle}><b style={{ color: 'var(--txt)' }}>{o.name}</b>{o.you && <span style={{ marginLeft: 6, fontSize: 11, color: 'var(--brand)' }}>(you)</span>}
                  <div style={{ fontSize: 11.5, color: 'var(--txt-dim)' }}>{o.email}</div></td>
                <td style={tdStyle}>{o.slot}</td>
                <td style={tdStyle}>{fmtDateTime(o.nominatedAt)}<div style={{ fontSize: 11.5, color: 'var(--txt-dim)' }}>{o.nominatedByName ?? 'Set at start-up'}</div></td>
                <td style={{ ...tdStyle, maxWidth: 320 }}>{o.nominationReason ?? '—'}</td>
                <td style={tdStyle}>
                  <BtnGhost disabled={(owners?.length ?? 0) < 2} onClick={() => ask(removeOwner(o, token))}>
                    {o.you ? 'Step down' : 'Remove'}
                  </BtnGhost>
                </td>
              </tr>
            ))}
          </tbody>
        </table>
        {(owners?.length ?? 0) < 2 && owners && (
          <div style={{ padding: '10px 16px', fontSize: 12.5, color: 'var(--warn)' }}>
            There is only one Account Owner. Nominate a second so governance can't be lost if this account is unavailable.
            The only owner can't be removed or step down.
          </div>
        )}
      </div>

      <div style={{ ...panelStyle, marginTop: 16, padding: 16 }}>
        <label style={labelStyle} htmlFor="nominee">Nominate an Account Owner</label>
        <div style={{ display: 'flex', gap: 8, flexWrap: 'wrap', alignItems: 'center' }}>
          <select id="nominee" value={nominee} disabled={full} onChange={e => setNominee(e.target.value)} style={{ ...selectStyle, minWidth: 280 }}>
            <option value="">{full ? 'Both owner seats are filled' : 'Choose an active employee…'}</option>
            {candidates.map(u => <option key={u.userId} value={u.userId}>{u.name} — {u.email}{u.superAdmin ? ' (Super Admin)' : ''}</option>)}
          </select>
          <BtnPrimary disabled={!nomineeUser || full} onClick={() => nomineeUser && ask({
            title: `Make ${nomineeUser.name} an Account Owner?`,
            message: 'Account Owners control which high-risk areas Super Admins can use and who may assign them. Being an owner grants no other permission.',
            confirmLabel: 'Nominate',
            run: reason => governanceApi.nominate(nomineeUser.userId, confirmed(reason), token).then(() => setNominee('')),
            success: `${nomineeUser.name} is now an Account Owner`,
          })}>Nominate</BtnPrimary>
        </div>
        <p style={{ fontSize: 12, color: 'var(--txt-dim)', margin: '8px 0 0' }}>At most two Account Owners. You can't nominate yourself.</p>
      </div>
    </>
  );
}

function removeOwner(o: OwnerView, token: string): Pending {
  return {
    title: o.you ? 'Step down as Account Owner?' : `Remove ${o.name} as Account Owner?`,
    message: o.you ? 'You will lose access to Account Governance. The other owner keeps it.' : `${o.name} will lose access to Account Governance.`,
    confirmLabel: o.you ? 'Step down' : 'Remove owner',
    run: reason => governanceApi.removeOwner(o.userId, confirmed(reason), token),
    success: o.you ? 'You stepped down as Account Owner' : `${o.name} is no longer an Account Owner`,
  };
}

// ───────────────────────────── Fences

function FencesTab({ refresh, ask }: { refresh: number; ask: Ask }) {
  const token = useAuthStore(s => s.token) ?? '';
  const [fences, error] = useLoad(() => governanceApi.fences(token), [token, refresh]);
  const [options] = useLoad(() => governanceApi.permissions(token), [token, refresh]);
  return (
    <>
      <ErrorNote error={error} />
      {fences === null && !error && <div style={{ ...panelStyle, padding: 20, color: 'var(--txt-mut)' }}>Loading…</div>}
      {fences?.map(f => <FenceCard key={`${f.code}:${f.version}`} fence={f} options={options ?? []} ask={ask} />)}
    </>
  );
}

type EditableRule = RuleInput & { moduleName: string; minScope: Scope; maxScope: Scope };

function FenceCard({ fence, options, ask }: { fence: FenceView; options: PermissionOption[]; ask: Ask }) {
  const token = useAuthStore(s => s.token) ?? '';
  const initial = useMemo<EditableRule[]>(() => fence.rules.map(r => ({
    module: r.module, action: r.action, saMaxScope: r.saMaxScope, moduleName: r.moduleName, minScope: r.minScope, maxScope: r.maxScope,
  })), [fence]);
  const [rules, setRules] = useState<EditableRule[]>(initial);
  const [adding, setAdding] = useState('');
  useEffect(() => setRules(initial), [initial]);

  const changes = diffRules(fence.rules, rules);
  const inFence = new Set(rules.map(ruleKey));
  const addable = options.filter(o => !o.fenceCode && !inFence.has(ruleKey(o)));
  const setScope = (key: string, scope: Scope | null) => setRules(rs => rs.map(r => (ruleKey(r) === key ? { ...r, saMaxScope: scope } : r)));

  return (
    <div style={{ ...panelStyle, padding: 0, marginBottom: 16 }}>
      <div style={{ padding: '14px 16px', borderBottom: '1px solid var(--line)' }}>
        <div style={{ fontWeight: 700, fontSize: 15, color: 'var(--txt)' }}>{fence.name}</div>
        {fence.description && <div style={{ fontSize: 12.5, color: 'var(--txt-mut)', marginTop: 2 }}>{fence.description}</div>}
        <div style={{ fontSize: 11.5, color: 'var(--txt-dim)', marginTop: 4 }}>
          Last changed {fmtDateTime(fence.updatedAt)}{fence.updatedByName ? ` by ${fence.updatedByName}` : ''}
        </div>
      </div>
      <table style={{ width: '100%', borderCollapse: 'collapse' }}>
        <thead><tr>{['Permission', 'Super Admins may use it', ''].map(h => <th key={h} style={thStyle}>{h}</th>)}</tr></thead>
        <tbody>
          {rules.length === 0 && <EmptyRow cols={3} msg="Nothing fenced yet" />}
          {rules.map(r => {
            const key = ruleKey(r);
            return (
              <tr key={key}>
                <td style={tdStyle}><b style={{ color: 'var(--txt)' }}>{r.moduleName}</b> · {r.action}</td>
                <td style={tdStyle}>
                  <select aria-label={`Super Admin access to ${r.moduleName} ${r.action}`} value={r.saMaxScope ?? ''} style={selectStyle}
                    onChange={e => setScope(key, (e.target.value || null) as Scope | null)}>
                    <option value="">Not allowed</option>
                    {scopesBetween(r.minScope, r.maxScope).map(s => <option key={s} value={s}>{scopeLabel(s)}</option>)}
                  </select>
                </td>
                <td style={{ ...tdStyle, width: 40 }}>
                  <button aria-label={`Take ${r.moduleName} ${r.action} out of this fence`} title="Take out of this fence"
                    onClick={() => setRules(rs => rs.filter(x => ruleKey(x) !== key))}
                    style={{ background: 'none', border: 'none', color: 'var(--txt-mut)', cursor: 'pointer' }}><X size={15} /></button>
                </td>
              </tr>
            );
          })}
        </tbody>
      </table>
      <div style={{ display: 'flex', gap: 8, flexWrap: 'wrap', alignItems: 'center', padding: '12px 16px' }}>
        <select aria-label="Add a permission to this fence" value={adding} onChange={e => setAdding(e.target.value)} style={{ ...selectStyle, minWidth: 260 }}>
          <option value="">Add a permission to this fence…</option>
          {addable.map(o => <option key={ruleKey(o)} value={ruleKey(o)}>{o.moduleName} · {o.action}{o.high ? ' (high sensitivity)' : ''}</option>)}
        </select>
        <BtnGhost disabled={!adding} onClick={() => {
          const o = options.find(x => ruleKey(x) === adding);
          if (!o) return;
          // A newly fenced permission starts closed to Super Admins; the owner can widen it before saving.
          setRules(rs => [...rs, { module: o.module, action: o.action, saMaxScope: null, moduleName: o.moduleName, minScope: o.minScope, maxScope: o.maxScope }]);
          setAdding('');
        }}><Plus size={14} style={{ verticalAlign: -2 }} /> Add</BtnGhost>
        <span style={{ flex: 1 }} />
        {changes.length > 0 && <BtnGhost onClick={() => setRules(initial)}>Discard</BtnGhost>}
        <BtnPrimary disabled={changes.length === 0} onClick={() => ask({
          title: `Change the ${fence.name} fence?`,
          message: 'Super Admins are affected immediately, including any open sessions.',
          confirmLabel: 'Save fence',
          details: (
            <ul style={{ margin: '4px 0 12px', paddingLeft: 18, fontSize: 13, color: 'var(--txt)' }}>
              {changes.map(c => <li key={c.key}>{describeChange(c)}</li>)}
            </ul>
          ),
          run: reason => governanceApi.updateFence(fence.code, rules.map(({ module, action, saMaxScope }) => ({ module, action, saMaxScope })),
            fence.version, confirmed(reason), token),
          success: `${fence.name} fence saved`,
        })}>Save changes{changes.length > 0 ? ` (${changes.length})` : ''}</BtnPrimary>
      </div>
      {fence.superAdmins.length > 0 && (
        <div style={{ padding: '0 16px 14px', fontSize: 12.5, color: 'var(--txt-mut)' }}>
          <div style={{ fontWeight: 700, color: 'var(--txt)', margin: '4px 0 6px' }}>Super Admins under this fence</div>
          {fence.superAdmins.map(sa => (
            <div key={sa.userId} style={{ padding: '3px 0' }}>
              <b style={{ color: 'var(--txt)' }}>{sa.name}</b>{' — '}
              {sa.restrictions.length === 0 ? 'full access (fence allows the whole organisation)'
                : sa.restrictions.map(r => `${r.moduleName} ${r.action}: ${scopeLabel(r.allowedScope)}${r.exempt ? ' (exempt)' : ''}`).join('; ')}
            </div>
          ))}
        </div>
      )}
    </div>
  );
}

// ───────────────────────────── Exemptions & delegations

function GrantsTab({ kind, refresh, ask }: { kind: 'exemption' | 'delegation'; refresh: number; ask: Ask }) {
  const token = useAuthStore(s => s.token) ?? '';
  const load = useCallback(() => (kind === 'exemption' ? governanceApi.exemptions(token) : governanceApi.delegations(token)), [kind, token]);
  const [grants, error] = useLoad(load, [load, refresh]);
  const [options] = useLoad(() => governanceApi.permissions(token), [token, refresh]);
  const [users] = useLoad(() => governanceApi.users(token), [token, refresh]);
  const [userId, setUserId] = useState('');
  const [perm, setPerm] = useState('');
  const [scope, setScope] = useState<Scope | ''>('');

  const fenced = (options ?? []).filter(o => o.fenceCode);
  const people: UserOption[] = (users ?? []).filter(u => kind === 'delegation' || u.superAdmin);
  const option = fenced.find(o => ruleKey(o) === perm);
  const scopes = option ? scopesBetween(option.minScope, option.maxScope) : [];
  const person = people.find(u => u.userId === userId);
  const isExemption = kind === 'exemption';

  return (
    <>
      <p style={{ fontSize: 13, color: 'var(--txt-mut)', margin: '0 0 12px', maxWidth: 860 }}>
        {isExemption
          ? 'An exemption lets one Super Admin use a fenced permission beyond the fence default, up to the scope you choose.'
          : 'A delegation lets someone add or remove a fenced permission on roles, up to the scope you choose. It does not let them use the permission themselves — and they can never put it on a role they hold.'}
      </p>
      <ErrorNote error={error} />
      <div style={panelStyle}>
        <table style={{ width: '100%', borderCollapse: 'collapse' }}>
          <thead><tr>{['Person', 'Permission', 'Up to', 'Reason', 'Granted', ''].map(h => <th key={h} style={thStyle}>{h}</th>)}</tr></thead>
          <tbody>
            {grants === null && !error && <EmptyRow cols={6} msg="Loading…" />}
            {grants?.length === 0 && <EmptyRow cols={6} msg={isExemption ? 'No exemptions' : 'No delegations'} />}
            {grants?.map((g: GrantView) => (
              <tr key={g.id}>
                <td style={tdStyle}><b style={{ color: 'var(--txt)' }}>{g.userName}</b><div style={{ fontSize: 11.5, color: 'var(--txt-dim)' }}>{g.userEmail}</div></td>
                <td style={tdStyle}>{g.moduleName} · {g.action}</td>
                <td style={tdStyle}>{scopeLabel(g.maxScope)}</td>
                <td style={{ ...tdStyle, maxWidth: 280 }}>{g.reason}</td>
                <td style={tdStyle}>{fmtDateTime(g.grantedAt)}<div style={{ fontSize: 11.5, color: 'var(--txt-dim)' }}>{g.grantedByName ?? ''}</div></td>
                <td style={tdStyle}>
                  <BtnGhost onClick={() => ask({
                    title: `Revoke this ${kind}?`,
                    message: `${g.userName} loses ${isExemption ? 'the exemption for' : 'the right to assign'} ${g.moduleName} · ${g.action}.`,
                    confirmLabel: 'Revoke',
                    run: reason => (isExemption ? governanceApi.revokeExemption(g.id, confirmed(reason), token)
                      : governanceApi.revokeDelegation(g.id, confirmed(reason), token)),
                    success: `${isExemption ? 'Exemption' : 'Delegation'} revoked`,
                  })}>Revoke</BtnGhost>
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>

      <div style={{ ...panelStyle, marginTop: 16, padding: 16 }}>
        <div style={{ ...labelStyle, marginBottom: 8 }}>{isExemption ? 'Grant an exemption' : 'Grant a delegation'}</div>
        <div style={{ display: 'flex', gap: 8, flexWrap: 'wrap', alignItems: 'center' }}>
          <select aria-label="Person" value={userId} onChange={e => setUserId(e.target.value)} style={{ ...selectStyle, minWidth: 240 }}>
            <option value="">{isExemption ? 'Choose a Super Admin…' : 'Choose a person…'}</option>
            {people.map(u => <option key={u.userId} value={u.userId}>{u.name} — {u.email}</option>)}
          </select>
          <select aria-label="Fenced permission" value={perm} onChange={e => { setPerm(e.target.value); setScope(''); }} style={{ ...selectStyle, minWidth: 220 }}>
            <option value="">Choose a fenced permission…</option>
            {fenced.map(o => <option key={ruleKey(o)} value={ruleKey(o)}>{o.moduleName} · {o.action}</option>)}
          </select>
          <select aria-label="Up to scope" value={scope} disabled={!option} onChange={e => setScope(e.target.value as Scope)} style={selectStyle}>
            <option value="">Up to…</option>
            {scopes.map(s => <option key={s} value={s}>{scopeLabel(s)}</option>)}
          </select>
          <BtnPrimary disabled={!person || !option || !scope} onClick={() => person && option && scope && ask({
            title: isExemption ? `Exempt ${person.name}?` : `Delegate ${option.moduleName} · ${option.action} to ${person.name}?`,
            message: isExemption
              ? `${person.name} will be able to use ${option.moduleName} · ${option.action} up to "${scopeLabel(scope)}", whatever the fence allows other Super Admins.`
              : `${person.name} will be able to add or remove ${option.moduleName} · ${option.action} on roles (up to "${scopeLabel(scope)}"), but not use it.`,
            confirmLabel: isExemption ? 'Grant exemption' : 'Grant delegation',
            run: reason => {
              const g = { userId: person.userId, module: option.module, action: option.action, maxScope: scope };
              return (isExemption ? governanceApi.grantExemption(g, confirmed(reason), token) : governanceApi.grantDelegation(g, confirmed(reason), token))
                .then(() => { setUserId(''); setPerm(''); setScope(''); });
            },
            success: isExemption ? 'Exemption granted' : 'Delegation granted',
          })}>Grant</BtnPrimary>
        </div>
      </div>
    </>
  );
}

// ───────────────────────────── History

const EVENT_TYPES = [
  'GOVERNANCE_OWNER_BOOTSTRAPPED', 'GOVERNANCE_OWNER_ADDED', 'GOVERNANCE_OWNER_REMOVED', 'GOVERNANCE_FENCE_CHANGED',
  'GOVERNANCE_EXEMPTION_GRANTED', 'GOVERNANCE_EXEMPTION_REVOKED', 'GOVERNANCE_DELEGATION_GRANTED', 'GOVERNANCE_DELEGATION_REVOKED',
  'GOVERNANCE_BOUNDARY_REJECTED',
];

function HistoryTab({ refresh }: { refresh: number }) {
  const token = useAuthStore(s => s.token) ?? '';
  const [type, setType] = useState('');
  const [outcome, setOutcome] = useState('');
  const [page, setPage] = useState(0);
  const [data, error] = useLoad(() => governanceApi.events(token, { type: type || undefined, outcome: outcome || undefined, page, size: 25 }),
    [token, type, outcome, page, refresh]);
  const rows: EventView[] | null = data ? data.content : null;

  return (
    <>
      <div style={{ display: 'flex', gap: 8, flexWrap: 'wrap', marginBottom: 12 }}>
        <select aria-label="Event type" value={type} onChange={e => { setType(e.target.value); setPage(0); }} style={selectStyle}>
          <option value="">All events</option>
          {EVENT_TYPES.map(t => <option key={t} value={t}>{eventLabel(t)}</option>)}
        </select>
        <select aria-label="Outcome" value={outcome} onChange={e => { setOutcome(e.target.value); setPage(0); }} style={selectStyle}>
          <option value="">Applied and refused</option>
          <option value="APPLIED">Applied</option>
          <option value="REJECTED">Refused</option>
        </select>
      </div>
      <ErrorNote error={error} />
      <div style={panelStyle}>
        <table style={{ width: '100%', borderCollapse: 'collapse' }}>
          <thead><tr>{['When', 'Event', 'By', 'About', 'Change', 'Reason'].map(h => <th key={h} style={thStyle}>{h}</th>)}</tr></thead>
          <tbody>
            {rows === null && !error && <EmptyRow cols={6} msg="Loading…" />}
            {rows?.length === 0 && <EmptyRow cols={6} msg="No governance events" />}
            {rows?.map(e => (
              <tr key={e.id}>
                <td style={{ ...tdStyle, whiteSpace: 'nowrap' }}>{fmtDateTime(e.createdAt)}</td>
                <td style={tdStyle}>
                  {eventLabel(e.eventType)}
                  {e.outcome === 'REJECTED' && <div style={{ fontSize: 11, fontWeight: 700, color: 'var(--risk)' }}>REFUSED</div>}
                </td>
                <td style={tdStyle}>{e.actorName ?? (e.actorId ? '—' : 'System')}</td>
                <td style={tdStyle}>{[e.targetName, e.fenceCode, e.permission].filter(Boolean).join(' · ') || '—'}</td>
                <td style={{ ...tdStyle, fontSize: 12, maxWidth: 360 }}>
                  {e.before && <div><span style={{ color: 'var(--txt-dim)' }}>Before: </span>{summariseState(e.before)}</div>}
                  {e.after && <div><span style={{ color: 'var(--txt-dim)' }}>After: </span>{summariseState(e.after)}</div>}
                </td>
                <td style={{ ...tdStyle, maxWidth: 260 }}>{e.reason ?? '—'}</td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
      {data && data.totalPages > 1 && (
        <div style={{ display: 'flex', gap: 8, justifyContent: 'flex-end', marginTop: 10, alignItems: 'center', fontSize: 12.5, color: 'var(--txt-mut)' }}>
          <BtnGhost disabled={page === 0} onClick={() => setPage(p => p - 1)}>Previous</BtnGhost>
          Page {page + 1} of {data.totalPages}
          <BtnGhost disabled={page + 1 >= data.totalPages} onClick={() => setPage(p => p + 1)}>Next</BtnGhost>
        </div>
      )}
    </>
  );
}
