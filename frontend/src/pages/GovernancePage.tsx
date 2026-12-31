import { useCallback, useEffect, useMemo, useState } from 'react';
import { Landmark, Pencil, Plus, Trash2, X } from 'lucide-react';
import PageTitleBlock from '../components/PageTitleBlock';
import ReasonConfirmDialog from '../components/ReasonConfirmDialog';
import { TabBar } from '../components/TabBar';
import { useAuthStore } from '../store/authStore';
import { useToast } from '../context/ToastContext';
import {
  governanceApi, type AreaNode, type EventView, type FenceView, type GrantView, type OwnerView, type PermissionOption, type RuleInput,
  type Scope, type UserOption, type Confirmed,
} from '../api/governance';
import {
  ACTION_TYPES, actionLabel, changedDetails, coverageSummary, deletionImpact, describeChange, diffDetails, diffRules, draftOf,
  draftProblem, eventLabel, grantsEnding, indexAreas, ruleKey, scopeLabel, scopesBetween, summariseState, withinCoverage,
  type FenceDraft,
} from '../lib/governance';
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
  const [tree] = useLoad(() => governanceApi.areas(token), [token]);
  const [creating, setCreating] = useState(false);
  const names = useMemo(() => indexAreas(tree ?? []), [tree]);

  return (
    <>
      <div style={{ display: 'flex', gap: 12, alignItems: 'flex-start', flexWrap: 'wrap', marginBottom: 12 }}>
        <p style={{ fontSize: 13, color: 'var(--txt-mut)', margin: 0, flex: 1, minWidth: 280, maxWidth: 860 }}>
          A fence groups high-risk permissions from the areas it covers and decides how far Super Admins may use them.
          Account Owners are never restricted by a fence, and need no delegation to assign fenced permissions.
        </p>
        {!creating && <BtnPrimary onClick={() => setCreating(true)}><Plus size={14} style={{ marginRight: 4 }} /> New fence</BtnPrimary>}
      </div>
      {creating && (
        <div style={{ ...panelStyle, padding: 16, marginBottom: 16 }}>
          <div style={{ fontWeight: 700, fontSize: 15, color: 'var(--txt)', marginBottom: 10 }}>New fence</div>
          <FenceDetailsForm
            initial={{ name: '', description: '', areas: [], actions: [] }}
            tree={tree ?? []}
            submitLabel="Create fence"
            onCancel={() => setCreating(false)}
            onSubmit={d => ask({
              title: `Create the ${d.name.trim()} fence?`,
              message: 'The fence starts empty: add the permissions it governs once it is created.',
              confirmLabel: 'Create fence',
              details: <p style={{ margin: '4px 0 12px', fontSize: 13, color: 'var(--txt)' }}>Covers: {coverageSummary(d.areas, d.actions, names)}</p>,
              run: reason => governanceApi.createFence({ name: d.name.trim(), description: d.description.trim(), areas: d.areas, actions: d.actions },
                [], confirmed(reason), token).then(() => setCreating(false)),
              success: `${d.name.trim()} fence created`,
            })}
          />
        </div>
      )}
      <ErrorNote error={error} />
      {fences === null && !error && <div style={{ ...panelStyle, padding: 20, color: 'var(--txt-mut)' }}>Loading…</div>}
      {fences?.length === 0 && <div style={{ ...panelStyle, padding: 20, color: 'var(--txt-mut)' }}>No fences. Super Admins can use everything their role grants.</div>}
      {/* Keyed by version: a saved fence starts afresh, while unsaved edits on the other fences survive the reload. */}
      {fences?.map(f => <FenceCard key={`${f.code}:${f.version}`} fence={f} options={options ?? []} tree={tree ?? []} names={names} ask={ask} />)}
    </>
  );
}

type EditableRule = RuleInput & { moduleName: string; minScope: Scope; maxScope: Scope };

function FenceCard({ fence, options, tree, names, ask }: {
  fence: FenceView; options: PermissionOption[]; tree: AreaNode[]; names: Map<string, string>; ask: Ask;
}) {
  const token = useAuthStore(s => s.token) ?? '';
  const initial = useMemo<EditableRule[]>(() => fence.rules.map(r => ({
    module: r.module, action: r.action, saMaxScope: r.saMaxScope, moduleName: r.moduleName, minScope: r.minScope, maxScope: r.maxScope,
  })), [fence]);
  const savedDraft = useMemo(() => draftOf(fence), [fence]);
  const [rules, setRules] = useState<EditableRule[]>(initial);
  const [draft, setDraft] = useState<FenceDraft>(savedDraft);
  const [editingDetails, setEditingDetails] = useState(false);
  const [adding, setAdding] = useState('');

  const byKey = useMemo(() => new Map(options.map(o => [ruleKey(o), o] as const)), [options]);
  const inside = (r: { module: string; action: string }) => {
    const o = byKey.get(ruleKey(r));
    return o ? withinCoverage(draft.areas, draft.actions, o.areas, r.action) : false;
  };
  const outside = rules.filter(r => !inside(r));
  const ruleChanges = diffRules(fence.rules, rules);
  const detailChanges = diffDetails(savedDraft, draft, names);
  const changeCount = ruleChanges.length + detailChanges.length;
  const ending = grantsEnding(fence, new Set(rules.map(ruleKey)));
  const inFence = new Set(rules.map(ruleKey));
  const addable = options.filter(o => !o.fenceCode && !inFence.has(ruleKey(o)) && withinCoverage(draft.areas, draft.actions, o.areas, o.action));
  const groups = groupByArea(addable, names);
  const setScope = (key: string, scope: Scope | null) => setRules(rs => rs.map(r => (ruleKey(r) === key ? { ...r, saMaxScope: scope } : r)));
  const discard = () => { setRules(initial); setDraft(savedDraft); setEditingDetails(false); };

  const save = () => ask({
    title: `Change the ${fence.name} fence?`,
    message: ruleChanges.length > 0 ? 'Super Admins are affected immediately, including any open sessions.' : 'Only the fence\'s own settings change.',
    confirmLabel: 'Save fence',
    details: (
      <>
        <ul style={{ margin: '4px 0 12px', paddingLeft: 18, fontSize: 13, color: 'var(--txt)' }}>
          {detailChanges.map(c => <li key={c}>{c}</li>)}
          {ruleChanges.map(c => <li key={c.key}>{describeChange(c)}</li>)}
        </ul>
        <EndingGrants exemptions={ending.exemptions} delegations={ending.delegations} />
      </>
    ),
    run: reason => governanceApi.updateFence(fence.code, rules.map(({ module, action, saMaxScope }) => ({ module, action, saMaxScope })),
      fence.version, confirmed(reason), token, changedDetails(savedDraft, draft)),
    success: `${draft.name.trim() || fence.name} fence saved`,
  });

  const remove = () => {
    const regained = deletionImpact(fence);
    const grants = grantsEnding(fence, new Set());
    const reverts = fence.rules.some(r => r.action === 'REVERT' && r.saMaxScope !== 'ALL');
    ask({
      title: `Delete the ${fence.name} fence?`,
      message: fence.rules.length === 0 ? 'The fence holds no permissions, so nobody\'s access changes.'
        : `Its ${fence.rules.length} permission${fence.rules.length === 1 ? '' : 's'} stop being fenced: Super Admins can use them again as their role allows, immediately.`,
      confirmLabel: 'Delete fence',
      details: (
        <>
          {regained.length > 0 && (
            <>
              <div style={{ fontSize: 12.5, fontWeight: 700, color: 'var(--txt)', margin: '4px 0' }}>Super Admins get back</div>
              <ul style={{ margin: '0 0 12px', paddingLeft: 18, fontSize: 13, color: 'var(--txt)' }}>
                {regained.map(r => <li key={r.label}>{r.label} (now: {r.was})</li>)}
              </ul>
            </>
          )}
          {fence.rules.length > 0 && regained.length === 0 && (
            <p style={{ margin: '4px 0 12px', fontSize: 13, color: 'var(--txt-mut)' }}>Super Admins already use all of them across the organisation, so their access doesn&apos;t change.</p>
          )}
          {reverts && (
            <p role="alert" style={{ margin: '0 0 12px', fontSize: 13, color: 'var(--risk)' }}>
              Super Admins will be able to revert completed HR operations. Revert permissions added by future updates won&apos;t be fenced either.
            </p>
          )}
          <EndingGrants exemptions={grants.exemptions} delegations={grants.delegations} />
        </>
      ),
      run: reason => governanceApi.deleteFence(fence.code, fence.version, confirmed(reason), token),
      success: `${fence.name} fence deleted`,
    });
  };

  return (
    <div style={{ ...panelStyle, padding: 0, marginBottom: 16 }}>
      <div style={{ padding: '14px 16px', borderBottom: '1px solid var(--line)', display: 'flex', gap: 12, alignItems: 'flex-start', flexWrap: 'wrap' }}>
        <div style={{ flex: 1, minWidth: 240 }}>
          <div style={{ fontWeight: 700, fontSize: 15, color: 'var(--txt)' }}>{draft.name.trim() || fence.name}</div>
          {draft.description.trim() && <div style={{ fontSize: 12.5, color: 'var(--txt-mut)', marginTop: 2 }}>{draft.description.trim()}</div>}
          <div style={{ fontSize: 12.5, color: 'var(--txt)', marginTop: 6 }}>
            <span style={{ color: 'var(--txt-dim)' }}>Covers: </span>{coverageSummary(draft.areas, draft.actions, names)}
          </div>
          <div style={{ fontSize: 11.5, color: 'var(--txt-dim)', marginTop: 4 }}>
            Last changed {fmtDateTime(fence.updatedAt)}{fence.updatedByName ? ` by ${fence.updatedByName}` : ''}
          </div>
        </div>
        {!editingDetails && <BtnGhost onClick={() => setEditingDetails(true)}><Pencil size={13} style={{ marginRight: 5 }} />Edit details</BtnGhost>}
        <BtnGhost onClick={remove}><Trash2 size={13} style={{ marginRight: 5 }} />Delete fence</BtnGhost>
      </div>
      {editingDetails && (
        <div style={{ padding: 16, borderBottom: '1px solid var(--line)', background: 'color-mix(in srgb, var(--brand) 4%, transparent)' }}>
          <FenceDetailsForm
            initial={draft}
            tree={tree}
            submitLabel="Apply"
            onCancel={() => setEditingDetails(false)}
            onSubmit={d => { setDraft(d); setEditingDetails(false); }}
          />
          <p style={{ fontSize: 12, color: 'var(--txt-dim)', margin: '8px 0 0' }}>Applied settings are saved with &ldquo;Save changes&rdquo; below.</p>
        </div>
      )}
      <table style={{ width: '100%', borderCollapse: 'collapse' }}>
        <thead><tr>{['Permission', 'Super Admins may use it', ''].map(h => <th key={h} style={thStyle}>{h}</th>)}</tr></thead>
        <tbody>
          {rules.length === 0 && <EmptyRow cols={3} msg="Nothing fenced yet" />}
          {rules.map(r => {
            const key = ruleKey(r);
            return (
              <tr key={key}>
                <td style={tdStyle}>
                  <b style={{ color: 'var(--txt)' }}>{r.moduleName}</b> · {r.action}
                  {!inside(r) && <div style={{ fontSize: 11.5, fontWeight: 600, color: 'var(--warn)' }}>Outside what this fence covers: take it out or widen the areas</div>}
                </td>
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
      {outside.length > 0 && (
        <div role="alert" style={{ padding: '10px 16px', fontSize: 12.5, color: 'var(--warn)', display: 'flex', gap: 10, alignItems: 'center', flexWrap: 'wrap' }}>
          {outside.length} permission{outside.length === 1 ? ' is' : 's are'} outside what this fence covers. The fence can&apos;t be saved until
          {outside.length === 1 ? ' it is' : ' they are'} taken out or the areas are widened.
          <BtnGhost onClick={() => setRules(rs => rs.filter(r => inside(r)))}>Take {outside.length === 1 ? 'it' : 'them'} out</BtnGhost>
        </div>
      )}
      <div style={{ display: 'flex', gap: 8, flexWrap: 'wrap', alignItems: 'center', padding: '12px 16px' }}>
        <select aria-label="Add a permission to this fence" value={adding} onChange={e => setAdding(e.target.value)} style={{ ...selectStyle, minWidth: 260 }}>
          <option value="">{addable.length === 0 ? 'No more permissions in this fence\'s areas' : 'Add a permission to this fence…'}</option>
          {groups.map(g => (
            <optgroup key={g.label} label={g.label}>
              {g.options.map(o => <option key={ruleKey(o)} value={ruleKey(o)}>{o.moduleName} · {o.action}{o.high ? ' (high sensitivity)' : ''}</option>)}
            </optgroup>
          ))}
        </select>
        <BtnGhost disabled={!adding} onClick={() => {
          const o = options.find(x => ruleKey(x) === adding);
          if (!o) return;
          // A newly fenced permission starts closed to Super Admins; the owner can widen it before saving.
          setRules(rs => [...rs, { module: o.module, action: o.action, saMaxScope: null, moduleName: o.moduleName, minScope: o.minScope, maxScope: o.maxScope }]);
          setAdding('');
        }}><Plus size={14} style={{ verticalAlign: -2 }} /> Add</BtnGhost>
        <span style={{ flex: 1 }} />
        {changeCount > 0 && <BtnGhost onClick={discard}>Discard</BtnGhost>}
        <BtnPrimary disabled={changeCount === 0 || outside.length > 0 || editingDetails} onClick={save}>
          Save changes{changeCount > 0 ? ` (${changeCount})` : ''}
        </BtnPrimary>
      </div>
      {fence.superAdmins.length > 0 && (
        <div style={{ padding: '0 16px 14px', fontSize: 12.5, color: 'var(--txt-mut)' }}>
          <div style={{ fontWeight: 700, color: 'var(--txt)', margin: '4px 0 6px' }}>Super Admins under this fence</div>
          {fence.superAdmins.map(sa => (
            <div key={sa.userId} style={{ padding: '3px 0' }}>
              <b style={{ color: 'var(--txt)' }}>{sa.name}</b>{' — '}
              {sa.accountOwner ? 'Account Owner: not restricted by fences'
                : sa.restrictions.length === 0 ? 'full access (fence allows the whole organisation)'
                : sa.restrictions.map(r => `${r.moduleName} ${r.action}: ${scopeLabel(r.allowedScope)}${r.exempt ? ' (exempt)' : ''}`).join('; ')}
            </div>
          ))}
        </div>
      )}
    </div>
  );
}

/** The add-permission list grouped by top-level catalogue area, in catalogue order. */
function groupByArea(options: PermissionOption[], names: Map<string, string>): { label: string; options: PermissionOption[] }[] {
  const groups = new Map<string, PermissionOption[]>();
  for (const o of options) {
    const top = o.areas[0] ?? '';
    if (!groups.has(top)) groups.set(top, []);
    groups.get(top)!.push(o);
  }
  return [...groups.entries()].map(([code, opts]) => ({
    label: names.get(code) ?? (code || 'Other'),
    options: [...opts].sort((a, b) => `${a.moduleName}${a.action}`.localeCompare(`${b.moduleName}${b.action}`)),
  }));
}

function EndingGrants({ exemptions, delegations }: { exemptions: GrantView[]; delegations: GrantView[] }) {
  if (exemptions.length === 0 && delegations.length === 0) return null;
  const row = (g: GrantView, what: string) => <li key={g.id}>{g.userName}: {what} {g.moduleName} · {g.action}</li>;
  return (
    <>
      <div style={{ fontSize: 12.5, fontWeight: 700, color: 'var(--txt)', margin: '4px 0' }}>These grants end, since their permission is no longer fenced</div>
      <ul style={{ margin: '0 0 12px', paddingLeft: 18, fontSize: 13, color: 'var(--txt)' }}>
        {exemptions.map(g => row(g, 'exemption for'))}
        {delegations.map(g => row(g, 'delegation of'))}
      </ul>
    </>
  );
}

/** Name, description and what a fence covers: catalogue areas (or every area) and action types (or any). */
function FenceDetailsForm({ initial, tree, submitLabel, onSubmit, onCancel }: {
  initial: FenceDraft; tree: AreaNode[]; submitLabel: string; onSubmit: (d: FenceDraft) => void; onCancel: () => void;
}) {
  const [d, setD] = useState<FenceDraft>(initial);
  const [allAreas, setAllAreas] = useState(initial.areas.length === 0 && initial.name !== '');
  const [anyAction, setAnyAction] = useState(initial.actions.length === 0);
  const [open, setOpen] = useState<Set<string>>(() => new Set(tree.filter(t => hasSelected(t, initial.areas)).map(t => t.code)));
  const value: FenceDraft = { ...d, areas: allAreas ? [] : d.areas, actions: anyAction ? [] : d.actions };
  const problem = draftProblem(value)
    ?? (!allAreas && d.areas.length === 0 ? 'Choose at least one area, or every area.' : null)
    ?? (!anyAction && d.actions.length === 0 ? 'Choose at least one action type, or any action.' : null);
  const toggle = (list: string[], v: string) => (list.includes(v) ? list.filter(x => x !== v) : [...list, v]);
  const chip = (on: boolean, disabled = false): React.CSSProperties => ({
    display: 'inline-flex', alignItems: 'center', gap: 5, padding: '4px 10px', borderRadius: 999, fontSize: 12.5, cursor: disabled ? 'default' : 'pointer',
    border: `1px solid ${on ? 'var(--brand)' : 'var(--line2)'}`, color: on ? 'var(--txt)' : 'var(--txt-mut)', opacity: disabled ? 0.55 : 1,
    background: on ? 'color-mix(in srgb, var(--brand) 12%, transparent)' : 'transparent',
  });

  return (
    <div style={{ display: 'grid', gap: 12 }}>
      <div style={{ display: 'flex', gap: 12, flexWrap: 'wrap' }}>
        <div style={{ flex: '1 1 240px' }}>
          <label style={labelStyle} htmlFor="fence-name">Name</label>
          <input id="fence-name" value={d.name} maxLength={100} onChange={e => setD({ ...d, name: e.target.value })} style={inputStyle} placeholder="e.g. Exit governance" />
        </div>
        <div style={{ flex: '2 1 320px' }}>
          <label style={labelStyle} htmlFor="fence-description">Description</label>
          <input id="fence-description" value={d.description} maxLength={500} onChange={e => setD({ ...d, description: e.target.value })} style={inputStyle}
            placeholder="What this fence protects" />
        </div>
      </div>

      <div>
        <div style={labelStyle}>Areas it covers</div>
        <label style={{ display: 'inline-flex', gap: 6, alignItems: 'center', fontSize: 13, color: 'var(--txt)', marginBottom: 8 }}>
          <input type="checkbox" checked={allAreas} onChange={e => setAllAreas(e.target.checked)} /> Every area (then limit the action types below)
        </label>
        {!allAreas && (
          <div style={{ display: 'grid', gap: 6, gridTemplateColumns: 'repeat(auto-fill, minmax(260px, 1fr))' }}>
            {tree.map(top => {
              const whole = d.areas.includes(top.code);
              const expanded = open.has(top.code);
              return (
                <div key={top.code} style={{ border: '1px solid var(--line)', borderRadius: 10, padding: '8px 10px' }}>
                  <div style={{ display: 'flex', alignItems: 'center', gap: 6 }}>
                    <label style={{ display: 'inline-flex', gap: 6, alignItems: 'center', fontSize: 13, fontWeight: 600, color: 'var(--txt)', flex: 1 }}>
                      <input type="checkbox" checked={whole} onChange={() => setD({ ...d, areas: toggle(d.areas.filter(a => !descendants(top).includes(a)), top.code) })} />
                      {top.name}
                    </label>
                    <button type="button" aria-label={`${expanded ? 'Hide' : 'Show'} parts of ${top.name}`} aria-expanded={expanded}
                      onClick={() => setOpen(o => { const n = new Set(o); if (n.has(top.code)) n.delete(top.code); else n.add(top.code); return n; })}
                      style={{ background: 'none', border: 'none', color: 'var(--txt-mut)', cursor: 'pointer', fontSize: 12 }}>
                      {expanded ? 'Hide parts' : 'Choose parts'}
                    </button>
                  </div>
                  {expanded && (
                    <div style={{ display: 'flex', flexWrap: 'wrap', gap: 6, marginTop: 6 }}>
                      {flatten(top.children).map(n => {
                        const on = whole || d.areas.includes(n.code);
                        return (
                          <button type="button" key={n.code} disabled={whole} aria-pressed={on} style={chip(on, whole)}
                            onClick={() => setD({ ...d, areas: toggle(d.areas, n.code) })}>{n.name}</button>
                        );
                      })}
                    </div>
                  )}
                </div>
              );
            })}
          </div>
        )}
      </div>

      <div>
        <div style={labelStyle}>Action types it covers</div>
        <div style={{ display: 'flex', gap: 14, flexWrap: 'wrap', fontSize: 13, color: 'var(--txt)', marginBottom: 8 }}>
          <label style={{ display: 'inline-flex', gap: 6, alignItems: 'center' }}>
            <input type="radio" name={`actions-${initial.name}`} checked={anyAction} onChange={() => setAnyAction(true)} /> Any action
          </label>
          <label style={{ display: 'inline-flex', gap: 6, alignItems: 'center' }}>
            <input type="radio" name={`actions-${initial.name}`} checked={!anyAction} onChange={() => setAnyAction(false)} /> Only these
          </label>
        </div>
        {!anyAction && (
          <div style={{ display: 'flex', flexWrap: 'wrap', gap: 6 }}>
            {ACTION_TYPES.map(a => (
              <button type="button" key={a} aria-pressed={d.actions.includes(a)} style={chip(d.actions.includes(a))}
                onClick={() => setD({ ...d, actions: toggle(d.actions, a) })}>{actionLabel(a)}</button>
            ))}
          </div>
        )}
      </div>

      <div style={{ display: 'flex', gap: 8, alignItems: 'center', flexWrap: 'wrap' }}>
        {problem && <span style={{ fontSize: 12.5, color: 'var(--warn)' }}>{problem}</span>}
        <span style={{ flex: 1 }} />
        <BtnGhost onClick={onCancel}>Cancel</BtnGhost>
        <BtnPrimary disabled={!!problem} onClick={() => onSubmit({ ...value, name: value.name.trim(), description: value.description.trim() })}>{submitLabel}</BtnPrimary>
      </div>
    </div>
  );
}

/** Every node below the given ones, depth first (sub-areas and their sections). */
function flatten(nodes: AreaNode[]): AreaNode[] {
  return nodes.flatMap(n => [n, ...flatten(n.children)]);
}

function descendants(n: AreaNode): string[] {
  return flatten(n.children).map(c => c.code);
}

function hasSelected(n: AreaNode, areas: string[]): boolean {
  return descendants(n).some(c => areas.includes(c));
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
  // Account Owners are never fenced and assign fenced permissions anyway, so they need neither.
  const people: UserOption[] = (users ?? []).filter(u => !u.accountOwner && (kind === 'delegation' || u.superAdmin));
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
  'GOVERNANCE_OWNER_BOOTSTRAPPED', 'GOVERNANCE_OWNER_ADDED', 'GOVERNANCE_OWNER_REMOVED',
  'GOVERNANCE_FENCE_CREATED', 'GOVERNANCE_FENCE_CHANGED', 'GOVERNANCE_FENCE_DELETED',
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
                <td style={tdStyle}>{[e.targetName, e.fenceName ?? e.fenceCode, e.permission].filter(Boolean).join(' · ') || '—'}</td>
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
