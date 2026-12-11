import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { createPortal } from 'react-dom';
import { Copy, KeyRound, Plus, Search as SearchIcon, ChevronDown, ChevronRight, Lock, ShieldCheck, Users2, Layers, Trash2, Pencil, Eye } from 'lucide-react';
import { EmployeeAvatar } from '../components/EmployeeAvatar';
import './rolesPermissions.css';
import PageTitleBlock from '../components/PageTitleBlock';
import DashTile from '../components/DashTile';
import { ChipGroup } from '../components/TabBar';
import { useAuthStore } from '../store/authStore';
import { useToast } from '../context/ToastContext';
import { hasPermission } from '../lib/permissions';
import { arrangeBySidebar } from '../lib/sidebarHierarchy';
import { rolesApi, type BulkMemberResult, type CatalogueModule, type CatalogueNode, type RoleDetail, type RoleSummary } from '../api/roles';
import { usersApi, type EmployeeRecord } from '../api/employees';
import { useBackToClose } from '../lib/backToClose';
import {
  Banner, ModalHeader, dangerBtn, inputStyle, labelStyle, overlayStyle, primaryBtn, secondaryBtn, tdStyle, thStyle, useDismiss,
} from './roles/roleUi';
import { BulkAddPanel, CompareRolesModal, ConvertedManagersModal, PermissionHoldersModal, RoleHistory } from './roles/RoleTools';
import { suggestCloneName, summarizeBulk } from '../lib/roleTools';
import {
  ACTION_LABEL, SCOPE_LABEL, fromGrantMap, grantKey, grantableScopes, isFenced, sameGrants,
  setGrant, summarizeGrants, toGrantMap, toGrants, type GrantMap,
} from '../lib/rolePermissions';
import {
  allNodeCodes, applyAction, filterTree, flattenCatalogue, hasToggleable, nodeCounts, nodeState, scopeChoices,
  sensitiveDiff, sensitiveSkipped, setNode,
} from '../lib/roleTree';

/*
 * Roles & Permissions (Super Admin → Administration). Every rule shown here — system-role
 * protection, the Super Admin lock, "only grant what you hold", last Super Admin, no self-change —
 * is enforced by the server (RoleAdminService / UserManagementService); this page mirrors those
 * rules so the admin sees them up front, and always reloads from the server after a save.
 */

function isSuperAdmin(mine: { roles?: string[] } | null | undefined): boolean {
  return !!mine?.roles?.includes('SUPER_ADMIN');
}

function fmtDate(iso: string | null | undefined): string {
  return iso ? new Date(iso).toLocaleDateString('en-US', { month: 'short', day: 'numeric', year: 'numeric' }) : '-';
}

export function RoleTypeBadge({ system }: { system: boolean }) {
  const c = system ? 'var(--info)' : '#8B5CF6';
  return <span className="nf-rl-pill" style={{ ['--pc' as string]: c }}>{system ? 'SYSTEM' : 'CUSTOM'}</span>;
}

function StatusPill({ active }: { active: boolean }) {
  return (
    <span className="nf-rl-pill is-dot" style={{ ['--pc' as string]: active ? 'var(--ok)' : 'var(--txt-dim)' }}>
      <i />
      {active ? 'Active' : 'Inactive'}
    </span>
  );
}

/** Native checkbox with a real `indeterminate` state (React has no prop for it). */
function TriCheckbox({ state, disabled, onChange, label }: { state: 'none' | 'some' | 'all'; disabled?: boolean; onChange: (on: boolean) => void; label: string }) {
  const ref = useRef<HTMLInputElement>(null);
  useEffect(() => { if (ref.current) ref.current.indeterminate = state === 'some'; }, [state]);
  return (
    <input ref={ref} type="checkbox" aria-label={label} checked={state === 'all'} disabled={disabled}
      onChange={() => onChange(state !== 'all')} onClick={e => e.stopPropagation()}
      style={{ width: 15, height: 15, accentColor: 'var(--brand)', cursor: disabled ? 'not-allowed' : 'pointer', flexShrink: 0 }} />
  );
}

// ─── Permission tree (shared by the editor and the read-only details view) ───
// Module > Submodule > Section > Actions (each with a scope). Grants live on the leaves; a parent's checkbox is a
// bulk edit of what is beneath it (see lib/roleTree.ts), so what you see ticked is exactly what gets saved.
function PermissionMatrix({ tree, map, onChange, readOnly, lockedReason }: {
  tree: CatalogueNode[];
  map: GrantMap;
  onChange?: (next: GrantMap) => void;
  readOnly: boolean;
  lockedReason?: string;
}) {
  const mine = useAuthStore(s => s.permissions);
  const [query, setQuery] = useState('');
  const [notice, setNotice] = useState('');
  const [open, setOpen] = useState<Set<string>>(() => new Set());
  const visible = filterTree(tree, query);
  const searching = !!query.trim();
  // While searching, every match is expanded so the hit is actually visible.
  const isOpen = (code: string) => searching || open.has(code);
  const toggleOpen = (code: string) => setOpen(prev => { const n = new Set(prev); if (n.has(code)) n.delete(code); else n.add(code); return n; });

  function renderActions(node: CatalogueNode, depth: number) {
    const editable = !readOnly && node.configurable;
    return (
      <div className="nf-rl-acts" style={{ marginLeft: depth * 18 }}>
        {node.actions.map(a => {
          const k = grantKey(node.code, a.action);
          const scope = map[k];
          const grantable = grantableScopes(mine, node.code, a.action);
          const choices = scopeChoices(a, grantable, scope);
          const canToggle = editable && scopeChoices(a, grantable).length > 0;
          const fenced = isFenced(mine, node.code, a.action);
          const unsupportedNote = a.minScope === a.maxScope
            ? `Only ${SCOPE_LABEL[a.maxScope] ?? a.maxScope} scope is supported here.`
            : `Supported scopes: ${SCOPE_LABEL[a.minScope] ?? a.minScope} to ${SCOPE_LABEL[a.maxScope] ?? a.maxScope}.`;
          return (
            <div key={a.action} className={scope ? 'nf-rl-act is-on' : 'nf-rl-act'}>
              <label style={{ display: 'flex', alignItems: 'center', gap: 8, fontSize: 13, fontWeight: 600, color: scope ? 'var(--txt)' : 'var(--txt-mut)', cursor: canToggle ? 'pointer' : 'default', flex: 1, minWidth: 0 }}
                title={editable && !canToggle
                  ? (fenced ? 'Fenced by the Account Owner: assigning it needs a delegation grant from an Account Owner.' : "You can't grant a permission you don't hold yourself.")
                  : unsupportedNote}>
                <input type="checkbox" checked={!!scope} disabled={!canToggle}
                  onChange={e => {
                    const r = applyAction(map, node, a, e.target.checked ? scopeChoices(a, grantable)[0] : null, mine);
                    setNotice(r.notice ?? '');
                    onChange?.(r.map);
                  }}
                  style={{ width: 15, height: 15, accentColor: 'var(--brand)', cursor: canToggle ? 'pointer' : 'not-allowed' }} />
                {ACTION_LABEL[a.action] ?? a.action}
                {fenced && <span title="Fenced by the Account Owner. Only holders of a delegation grant can add or remove it, and changes need a confirmed reason."
                  style={{ fontSize: 10, fontWeight: 700, color: 'var(--risk)', display: 'inline-flex', alignItems: 'center', gap: 3 }}><Lock size={10} /> FENCED</span>}
              </label>
              {scope && (canToggle && choices.length > 1 ? (
                <select aria-label={`${node.name} ${ACTION_LABEL[a.action] ?? a.action} scope`} value={scope}
                  onChange={e => onChange?.(setGrant(map, node.code, a.action, e.target.value))}
                  style={{ background: 'var(--panel)', border: '1px solid var(--line2)', borderRadius: 8, padding: '3px 6px', fontSize: 11.5, color: 'var(--txt)' }}>
                  {choices.map(s => <option key={s} value={s} disabled={!scopeChoices(a, grantable).includes(s)}>{SCOPE_LABEL[s] ?? s}</option>)}
                </select>
              ) : <span title={unsupportedNote} style={{ fontSize: 11.5, color: 'var(--txt-dim)' }}>{SCOPE_LABEL[scope] ?? scope}</span>)}
            </div>
          );
        })}
      </div>
    );
  }

  function renderNode(node: CatalogueNode, depth: number, first: boolean) {
    const isLeaf = node.actions.length > 0;
    // A sidebar page with no permission of its own (open to everyone, or not built yet): listed so the tree
    // matches the menu, but there is nothing to tick.
    if (!isLeaf && node.children.length === 0) {
      return (
        <div key={node.code} style={{ borderTop: first ? 'none' : '1px solid var(--line)' }}>
          <div className="nf-rl-mod" style={{ paddingLeft: 14 + depth * 18 + 23, cursor: 'default' }} title={node.note ?? node.description}>
            <span className="nf-rl-mod-name" style={{ fontWeight: 500, color: 'var(--txt-mut)' }}>{node.name}</span>
            <span style={{ fontSize: 11.5, color: 'var(--txt-dim)' }}>{node.note}</span>
          </div>
        </div>
      );
    }
    const editable = !readOnly && (isLeaf ? node.configurable : true);
    const state = nodeState(map, node, mine);
    const toggleable = editable && hasToggleable(node, mine);
    const { granted, total } = nodeCounts(map, node);
    const skipped = toggleable ? sensitiveSkipped(map, node, mine) : 0;
    return (
      <div key={node.code} style={{ borderTop: first ? 'none' : '1px solid var(--line)' }}>
        <div role="button" tabIndex={0} aria-expanded={isOpen(node.code)}
          onClick={() => toggleOpen(node.code)} onKeyDown={e => { if (e.key === 'Enter' || e.key === ' ') { e.preventDefault(); toggleOpen(node.code); } }}
          className={`nf-rl-mod${isOpen(node.code) ? ' is-open' : ''}`} style={{ paddingLeft: 14 + depth * 18 }}
          title={node.description || undefined}>
          {isOpen(node.code) ? <ChevronDown size={15} color="var(--txt-dim)" /> : <ChevronRight size={15} color="var(--txt-dim)" />}
          {editable && (
            <TriCheckbox state={state} disabled={!toggleable} label={`Select all ${node.name}`}
              onChange={on => { setNotice(''); onChange?.(setNode(map, node, on, mine)); }} />
          )}
          <span className="nf-rl-mod-name" style={depth === 0 ? undefined : { fontWeight: 600 }}>{node.name}</span>
          {node.sensitive && <span title="High-impact: changes who can administer people, roles, money or sensitive records. Not included when you tick a whole group." className="nf-rl-pill" style={{ ['--pc' as string]: 'var(--warn, #D97706)' }}>HIGH IMPACT</span>}
          {isLeaf && !node.configurable && <span title="Access here is still decided by built-in role logic, so it can't be configured yet." style={{ fontSize: 10.5, fontWeight: 700, color: 'var(--txt-dim)', display: 'inline-flex', alignItems: 'center', gap: 4 }}><Lock size={11} /> SYSTEM-MANAGED</span>}
          {skipped > 0 && <span title="Ticking this group does not include high-impact permissions; open them and tick each one deliberately." style={{ fontSize: 10.5, color: 'var(--txt-dim)' }}>{skipped} high-impact not included</span>}
          <span className={`nf-rl-count${granted ? ' is-on' : ''}`}>{granted}/{total}</span>
        </div>
        {isOpen(node.code) && isLeaf && !node.configurable && (
          <div style={{ padding: `10px 14px 0 ${40 + depth * 18}px` }}>
            <Banner tone="info">
              <Lock size={12} style={{ verticalAlign: -1, marginRight: 6 }} />
              Access to {node.name} is still decided by built-in workflow rules (for example fixed approval stages), so it can't be handed to a custom role yet.
              The grants below are shown for reference only.
            </Banner>
          </div>
        )}
        {isOpen(node.code) && isLeaf && renderActions(node, depth)}
        {isOpen(node.code) && !isLeaf && node.children.map((c, i) => renderNode(c, depth + 1, i === 0))}
      </div>
    );
  }

  return (
    <div style={{ display: 'flex', flexDirection: 'column', gap: 10 }}>
      <div style={{ display: 'flex', gap: 8, flexWrap: 'wrap', alignItems: 'center' }}>
        <div style={{ position: 'relative', flex: '1 1 220px' }}>
          <SearchIcon size={14} style={{ position: 'absolute', left: 11, top: '50%', transform: 'translateY(-50%)', color: 'var(--txt-dim)', pointerEvents: 'none' }} />
          <input value={query} onChange={e => setQuery(e.target.value)} placeholder="Search modules, pages or actions…" aria-label="Search permissions"
            style={{ ...inputStyle, padding: '8px 12px 8px 32px', background: 'var(--raised)' }} />
        </div>
        <button type="button" style={{ ...secondaryBtn, padding: '7px 12px', fontSize: 12 }} onClick={() => setOpen(new Set(allNodeCodes(tree)))}>Expand all</button>
        <button type="button" style={{ ...secondaryBtn, padding: '7px 12px', fontSize: 12 }} onClick={() => setOpen(new Set())}>Collapse all</button>
      </div>
      {lockedReason && <Banner tone="info"><Lock size={12} style={{ verticalAlign: -1, marginRight: 6 }} />{lockedReason}</Banner>}
      {notice && <Banner tone="warn">{notice}</Banner>}
      <div className="nf-rl-matrix">
        {visible.length === 0 && <div style={{ padding: 20, textAlign: 'center', fontSize: 13, color: 'var(--txt-dim)' }}>No permissions match “{query}”.</div>}
        {visible.map((n, i) => renderNode(n, 0, i === 0))}
      </div>
    </div>
  );
}

// ─── Create / edit role ─────────────────────────────────────────────────────────
function RoleEditorModal({ token, catalogue, tree, existing, template, existingNames, onClose, onSaved }: {
  token: string;
  catalogue: CatalogueModule[];
  tree: CatalogueNode[];
  /** null = create. */
  existing: RoleDetail | null;
  /** Create a NEW role pre-filled from this one (clone). Ignored when editing. */
  template?: RoleDetail | null;
  existingNames: string[];
  onClose: () => void;
  onSaved: (saved: RoleDetail) => void;
}) {
  const { showToast } = useToast();
  const mine = useAuthStore(s => s.permissions);
  const role = existing?.role;
  const initialMap = useMemo(() => toGrantMap(existing?.grants ?? []), [existing]);
  // Cloning copies only what THIS administrator may grant (the server's privilege ceiling would refuse the rest).
  const templateGrants = useMemo(
    () => (template && !existing ? template.grants.filter(g => hasPermission(mine, g.module, g.action, g.scope)) : []),
    [template, existing, mine],
  );
  const skippedFromTemplate = template && !existing ? template.grants.length - templateGrants.length : 0;
  const [name, setName] = useState(role?.name ?? (template ? suggestCloneName(template.role.name, existingNames) : ''));
  const [description, setDescription] = useState(role?.description ?? template?.role.description ?? '');
  const [map, setMap] = useState<GrantMap>(() => (existing ? initialMap : toGrantMap(templateGrants)));
  const [error, setError] = useState('');
  const [saving, setSaving] = useState(false);
  const [confirmDiscard, setConfirmDiscard] = useState(false);
  const [warnings, setWarnings] = useState<string[] | null>(null);
  // Optional note kept on the role's new version and in the audit entry.
  const [reason, setReason] = useState('');

  const metadataEditable = !role || role.metadataEditable;
  const canConfigure = hasPermission(mine, 'roles', 'CONFIGURE', 'ALL');
  // Only a Super Admin may change a system role's permissions (enforced in RoleAdminService).
  const systemLocked = !!role?.system && !isSuperAdmin(mine);
  const permissionsEditable = (!role || role.permissionsEditable) && canConfigure && !systemLocked;
  const metaDirty = name.trim() !== (role?.name ?? '') || (description.trim() || '') !== (role?.description ?? '');
  const grantsDirty = !sameGrants(map, initialMap);
  const dirty = (metadataEditable && metaDirty) || (permissionsEditable && grantsDirty);

  // Closing the tab/window with unsaved changes — the overlay already blocks in-app navigation.
  useEffect(() => {
    if (!dirty) return;
    const h = (e: BeforeUnloadEvent) => { e.preventDefault(); };
    window.addEventListener('beforeunload', h);
    return () => window.removeEventListener('beforeunload', h);
  }, [dirty]);

  const requestClose = useCallback(() => { if (dirty && !saving) setConfirmDiscard(true); else onClose(); }, [dirty, saving, onClose]);
  useDismiss(requestClose);
  // Browser Back goes through the same unsaved-changes prompt instead of leaving the page.
  useBackToClose(requestClose);

  /** Changes worth an explicit second look before they hit every holder of the role. */
  function sensitiveChanges(): string[] {
    // "High impact" comes from the catalogue (people, roles, money, sensitive records), not a list kept here.
    const { added, removed } = sensitiveDiff(initialMap, map, tree);
    const out: string[] = [];
    if (removed.length)
      out.push(`Removing high-impact access (${removed.join(', ')}) takes it away from the ${role?.userCount ?? 0} user(s) holding this role on their next action.`);
    if (added.length)
      out.push(`This grants high-impact access: ${added.join(', ')}.`);
    return out;
  }

  async function save(confirmed: boolean) {
    setError('');
    const trimmed = name.trim();
    if (metadataEditable && (trimmed.length < 2 || trimmed.length > 50)) { setError('Role name must be 2 to 50 characters.'); return; }
    if (description.length > 255) { setError('Description must be 255 characters or fewer.'); return; }
    if (!confirmed && permissionsEditable && grantsDirty) {
      const w = sensitiveChanges();
      if (w.length) { setWarnings(w); return; }
    }
    setWarnings(null);
    setSaving(true);
    try {
      let saved: RoleDetail;
      if (!role) {
        saved = await rolesApi.create({ name: trimmed, description: description.trim() || undefined, grants: permissionsEditable ? toGrants(map, catalogue) : [] }, token);
      } else {
        saved = existing!;
        // Each save bumps the role's version, so the second call sends the version the first returned.
        if (metadataEditable && metaDirty) saved = await rolesApi.update(role.id, { name: trimmed, description: description.trim() || undefined, version: saved.role.version, reason: reason.trim() || undefined }, token);
        if (permissionsEditable && grantsDirty) saved = await rolesApi.setPermissions(role.id, toGrants(map, catalogue), saved.role.version, token, reason.trim() || undefined);
      }
      showToast('success', role ? `${saved.role.name} updated` : `${saved.role.name} created`);
      onSaved(saved);
    } catch (e) {
      setError(e instanceof Error ? e.message : 'Could not save the role.');
    } finally {
      setSaving(false);
    }
  }

  const lockedReason = role?.code === 'SUPER_ADMIN'
    ? 'Super Admin is the protected all-access role. Its permissions cannot be changed.'
    : !canConfigure ? "You don't have permission to change role permissions."
    : systemLocked ? 'Only a Super Admin can change the permissions of a system role.' : undefined;

  return (
    <div style={overlayStyle} onMouseDown={e => { if (e.target === e.currentTarget) requestClose(); }}>
      <div role="dialog" aria-modal="true" aria-label={role ? `Edit ${role.name}` : template ? 'Clone role' : 'Create role'}
        className="nf-rl-dlg" style={{ width: '96vw', maxWidth: 880, maxHeight: '92vh', display: 'flex', flexDirection: 'column' }}>
        <ModalHeader title={role ? `Edit role · ${role.name}` : template ? `Clone role · ${template.role.name}` : 'Create role'}
          subtitle={role?.system ? 'System role: name and status are fixed.' : template ? 'Starts with the same permissions; change anything before saving. Nobody is assigned automatically.' : 'Choose what holders of this role can do.'} onClose={requestClose} />
        <div style={{ padding: '18px 22px', overflowY: 'auto', display: 'flex', flexDirection: 'column', gap: 16 }}>
          {skippedFromTemplate > 0 && (
            <Banner tone="warn">{skippedFromTemplate} permission{skippedFromTemplate === 1 ? ' was' : 's were'} not copied because you don't hold {skippedFromTemplate === 1 ? 'it' : 'them'} yourself — you can only grant what you have.</Banner>
          )}
          <div className="nf-grid-2col-collapse" style={{ display: 'grid', gridTemplateColumns: '1fr 1.4fr', gap: 14 }}>
            <div>
              <label style={labelStyle} htmlFor="role-name">Role name *</label>
              <input id="role-name" style={{ ...inputStyle, opacity: metadataEditable ? 1 : 0.6 }} value={name} maxLength={50}
                disabled={!metadataEditable} onChange={e => setName(e.target.value)} placeholder="e.g. Payroll Viewer" autoFocus={!role} />
            </div>
            <div>
              <label style={labelStyle} htmlFor="role-desc">Description</label>
              <input id="role-desc" style={{ ...inputStyle, opacity: metadataEditable ? 1 : 0.6 }} value={description} maxLength={255}
                disabled={!metadataEditable} onChange={e => setDescription(e.target.value)} placeholder="What this role is for" />
            </div>
          </div>
          <div>
            <div style={{ ...labelStyle, display: 'flex', justifyContent: 'space-between' }}>
              <span>Permissions</span>
              <span style={{ textTransform: 'none', letterSpacing: 0, fontWeight: 500 }}>{summarizeGrants(fromGrantMap(map))}</span>
            </div>
            <PermissionMatrix tree={tree} map={map} onChange={setMap} readOnly={!permissionsEditable} lockedReason={lockedReason} />
            <div style={{ fontSize: 11.5, color: 'var(--txt-dim)', marginTop: 8, lineHeight: 1.5 }}>
              You can only grant permissions you hold yourself. <b>Organization</b> scope covers everyone; <b>Team</b> covers the holder's direct reports; <b>Own</b> covers only their own records.
            </div>
          </div>
          {role && dirty && (
            <div>
              <label style={labelStyle} htmlFor="role-reason">Reason for this change (optional)</label>
              <input id="role-reason" style={inputStyle} value={reason} maxLength={500} onChange={e => setReason(e.target.value)}
                placeholder="Saved with this version and in the audit log" />
            </div>
          )}
          {warnings && (
            <Banner tone="warn">
              <div style={{ fontWeight: 700, marginBottom: 4 }}>Please confirm these changes</div>
              <ul style={{ margin: 0, paddingLeft: 18 }}>{warnings.map(w => <li key={w}>{w}</li>)}</ul>
            </Banner>
          )}
          {confirmDiscard && <Banner tone="warn">You have unsaved changes. Discard them?</Banner>}
          {error && <Banner tone="error">{error}</Banner>}
        </div>
        <div className="nf-rl-foot">
          {confirmDiscard ? (
            <>
              <button style={secondaryBtn} onClick={() => setConfirmDiscard(false)}>Keep editing</button>
              <button style={dangerBtn} onClick={onClose}>Discard changes</button>
            </>
          ) : warnings ? (
            <>
              <button style={secondaryBtn} onClick={() => setWarnings(null)}>Back</button>
              <button style={primaryBtn} disabled={saving} onClick={() => save(true)}>{saving ? 'Saving…' : 'Confirm & save'}</button>
            </>
          ) : (
            <>
              <button style={secondaryBtn} onClick={requestClose}>Cancel</button>
              <button style={{ ...primaryBtn, opacity: saving || (role && !dirty) ? 0.6 : 1 }} disabled={saving || (!!role && !dirty)} onClick={() => save(false)}>
                {saving ? 'Saving…' : role ? 'Save changes' : 'Create role'}
              </button>
            </>
          )}
        </div>
      </div>
    </div>
  );
}

// ─── Delete custom role ─────────────────────────────────────────────────────────
/** Confirm-and-delete for a custom role. A role still held by users can only be deleted by
 *  explicitly opting into removing it from them too (server: DELETE ?removeFromUsers=true — each
 *  holder goes through the normal role-assignment guards and is signed out). */
function DeleteRoleDialog({ token, role, onClose, onDeleted }: {
  token: string;
  role: RoleSummary;
  onClose: () => void;
  onDeleted: () => void;
}) {
  const { showToast } = useToast();
  const [removeFromUsers, setRemoveFromUsers] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const assigned = role.userCount > 0;
  const requestClose = useCallback(() => { if (!busy) onClose(); }, [busy, onClose]);
  useDismiss(requestClose);

  async function confirm() {
    setBusy(true); setError('');
    try {
      await rolesApi.remove(role.id, token, assigned && removeFromUsers);
      showToast('success', `${role.name} deleted`);
      onDeleted();
    } catch (e) {
      setError(e instanceof Error ? e.message : 'Could not delete the role.');
      setBusy(false);
    }
  }

  return createPortal(
    <div style={overlayStyle} onMouseDown={e => { if (e.target === e.currentTarget) requestClose(); }}>
      <div role="alertdialog" aria-modal="true" aria-label={`Delete ${role.name}`}
        className="nf-rl-dlg" style={{ width: '94vw', maxWidth: 460 }}>
        <ModalHeader title={`Delete ${role.name}?`} subtitle="This permanently deletes the role and its permissions. It can't be undone." onClose={requestClose} />
        <div style={{ padding: '16px 22px', display: 'flex', flexDirection: 'column', gap: 12 }}>
          {assigned ? (
            <>
              <Banner tone="warn">
                This role is assigned to <b>{role.userCount}</b> user{role.userCount === 1 ? '' : 's'}. If you only want to stop it granting access, deactivate it instead.
              </Banner>
              <label style={{ display: 'flex', alignItems: 'flex-start', gap: 9, fontSize: 13, color: 'var(--txt)', cursor: 'pointer', lineHeight: 1.45 }}>
                <input type="checkbox" checked={removeFromUsers} onChange={e => setRemoveFromUsers(e.target.checked)}
                  style={{ width: 15, height: 15, marginTop: 2, accentColor: 'var(--brand)' }} />
                <span>Remove it from {role.userCount === 1 ? 'that user' : `all ${role.userCount} users`} and delete it. They lose its permissions immediately and will be asked to sign in again.</span>
              </label>
            </>
          ) : (
            <div style={{ fontSize: 13, color: 'var(--txt-mut)' }}>No users hold this role.</div>
          )}
          {error && <Banner tone="error">{error}</Banner>}
        </div>
        <div className="nf-rl-foot">
          <button style={secondaryBtn} onClick={requestClose} disabled={busy}>Cancel</button>
          <button style={{ ...dangerBtn, opacity: busy || (assigned && !removeFromUsers) ? 0.6 : 1 }}
            disabled={busy || (assigned && !removeFromUsers)} onClick={confirm}>
            {busy ? 'Deleting…' : 'Delete role'}
          </button>
        </div>
      </div>
    </div>,
    document.body,
  );
}

// ─── Role details drawer ────────────────────────────────────────────────────────
function RoleDetailsDrawer({ token, roleId, catalogue, tree, onClose, onEdit, onClone, onChanged }: {
  token: string;
  roleId: number;
  catalogue: CatalogueModule[];
  tree: CatalogueNode[];
  onClose: () => void;
  onEdit: (detail: RoleDetail) => void;
  /** Present only when the viewer may create roles. */
  onClone?: (detail: RoleDetail) => void;
  onChanged: () => void;
}) {
  const { showToast } = useToast();
  const mine = useAuthStore(s => s.permissions);
  const myEmail = useAuthStore(s => s.user?.email)?.toLowerCase();
  const [detail, setDetail] = useState<RoleDetail | null>(null);
  const [loadError, setLoadError] = useState('');
  const [tab, setTab] = useState<'permissions' | 'members' | 'history'>('permissions');
  const [adding, setAdding] = useState(false);
  const [picked, setPicked] = useState<Set<string>>(() => new Set());
  const [bulkResult, setBulkResult] = useState<{ remove: boolean; results: BulkMemberResult[] } | null>(null);
  const [users, setUsers] = useState<EmployeeRecord[] | null>(null);
  const [pick, setPick] = useState('');
  const [busy, setBusy] = useState(false);
  const [actionError, setActionError] = useState('');
  const [confirm, setConfirm] = useState<null | { label: string; run: () => Promise<void> }>(null);
  const [deleting, setDeleting] = useState(false);

  const canAssign = hasPermission(mine, 'user_roles', 'EDIT', 'ALL');
  const canListUsers = hasPermission(mine, 'user_management', 'VIEW', 'ALL');
  const canEditMeta = hasPermission(mine, 'roles', 'EDIT', 'ALL');
  const canDelete = hasPermission(mine, 'roles', 'DELETE', 'ALL');

  const load = useCallback(() => {
    setLoadError('');
    rolesApi.get(roleId, token).then(setDetail).catch(e => setLoadError(e.message));
  }, [roleId, token]);
  useEffect(load, [load]);
  useBackToClose(onClose);
  // While the delete dialog is open, Escape/backdrop belong to it, not to this drawer.
  const dismissDrawer = useCallback(() => { if (!deleting) onClose(); }, [deleting, onClose]);
  useEffect(() => {
    if (tab === 'members' && canAssign && canListUsers && users === null) usersApi.list(token).then(setUsers).catch(() => setUsers([]));
  }, [tab, canAssign, canListUsers, users, token]);
  useDismiss(dismissDrawer);

  async function run(label: string, fn: () => Promise<RoleDetail | void>, success: string) {
    setBusy(true); setActionError('');
    try {
      const result = await fn();
      if (result) setDetail(result);
      showToast('success', success);
      onChanged();
    } catch (e) {
      setActionError(e instanceof Error ? e.message : `Could not ${label}.`);
    } finally {
      setBusy(false); setConfirm(null);
    }
  }

  /** Add/remove several users; each succeeds or fails on its own, and the outcome is shown per person. */
  async function runBulk(userIds: string[], remove: boolean) {
    if (!detail) return;
    setBusy(true); setActionError(''); setBulkResult(null);
    try {
      const results = await rolesApi.bulkMembers(detail.role.id, userIds, remove, token);
      setBulkResult({ remove, results });
      setPicked(new Set());
      showToast(results.some(r => !r.ok) ? 'error' : 'success', summarizeBulk(results, remove));
      setDetail(await rolesApi.get(detail.role.id, token));
      onChanged();
    } catch (e) {
      setActionError(e instanceof Error ? e.message : 'Could not update those users.');
    } finally {
      setBusy(false); setConfirm(null);
    }
  }

  const role = detail?.role;
  const memberIds = new Set(detail?.members.map(m => m.userId));
  const candidates = (users ?? []).filter(u => !memberIds.has(u.userId) && u.active && u.email.toLowerCase() !== myEmail);

  return createPortal(
    <div style={{ ...overlayStyle, justifyContent: 'flex-end', padding: 0 }} onMouseDown={e => { if (e.target === e.currentTarget) onClose(); }}>
      <aside role="dialog" aria-modal="true" aria-label={role ? `${role.name} details` : 'Role details'}
        className="nf-rl-drawer" style={{ width: 'min(620px, 100vw)', height: '100%', display: 'flex', flexDirection: 'column' }}>
        <ModalHeader title={role?.name ?? 'Role'} subtitle={role?.description ?? undefined} onClose={onClose} />
        {loadError && <div style={{ padding: 22 }}><Banner tone="error">{loadError}</Banner></div>}
        {!detail && !loadError && <div style={{ padding: 40, textAlign: 'center', color: 'var(--txt-dim)' }}>Loading…</div>}
        {detail && role && (
          <>
            <div className="nf-rl-meta">
              <RoleTypeBadge system={role.system} />
              <StatusPill active={role.active} />
              <span style={{ fontSize: 12, color: 'var(--txt-dim)' }}>Code <code>{role.code}</code> · Created {fmtDate(role.createdAt)} · Updated {fmtDate(role.updatedAt)}</span>
              <div style={{ flex: 1 }} />
              <button style={{ ...secondaryBtn, padding: '7px 12px', fontSize: 12 }} onClick={() => onEdit(detail)}>{role.permissionsEditable || role.metadataEditable ? 'Edit' : 'View permissions'}</button>
              {onClone && role.code !== 'EMPLOYEE' && (
                <button style={{ ...secondaryBtn, padding: '7px 12px', fontSize: 12, display: 'inline-flex', alignItems: 'center', gap: 5 }} onClick={() => onClone(detail)}
                  title="Create a new role that starts with the same permissions">
                  <Copy size={12} /> Clone
                </button>
              )}
              {role.metadataEditable && canEditMeta && (
                <button style={{ ...secondaryBtn, padding: '7px 12px', fontSize: 12 }} disabled={busy}
                  onClick={() => role.active
                    ? setConfirm({ label: `Deactivate ${role.name}? Its ${role.userCount} holder(s) keep the assignment but lose its permissions immediately.`, run: () => run('deactivate', () => rolesApi.setStatus(role.id, false, role.version, token), `${role.name} deactivated`) })
                    : run('activate', () => rolesApi.setStatus(role.id, true, role.version, token), `${role.name} activated`)}>
                  {role.active ? 'Deactivate' : 'Activate'}
                </button>
              )}
              {role.metadataEditable && canDelete && (
                <button style={{ ...dangerBtn, padding: '7px 12px', fontSize: 12 }} disabled={busy} onClick={() => setDeleting(true)}>
                  Delete
                </button>
              )}
            </div>
            {deleting && (
              <DeleteRoleDialog token={token} role={role} onClose={() => setDeleting(false)}
                onDeleted={() => { setDeleting(false); onChanged(); onClose(); }} />
            )}
            {confirm && (
              <div style={{ padding: '12px 22px 0' }}>
                <Banner tone="warn">
                  <div style={{ marginBottom: 8 }}>{confirm.label}</div>
                  <div style={{ display: 'flex', gap: 8 }}>
                    <button style={{ ...secondaryBtn, padding: '6px 12px', fontSize: 12 }} onClick={() => setConfirm(null)}>Cancel</button>
                    <button style={{ ...dangerBtn, padding: '6px 12px', fontSize: 12 }} disabled={busy} onClick={confirm.run}>Confirm</button>
                  </div>
                </Banner>
              </div>
            )}
            {actionError && <div style={{ padding: '12px 22px 0' }}><Banner tone="error">{actionError}</Banner></div>}
            <div style={{ display: 'flex', gap: 4, padding: '12px 22px 0' }}>
              <ChipGroup ariaLabel="Role details section" value={tab} onChange={k => setTab(k as typeof tab)}
                options={[{ key: 'permissions', label: `Permissions (${detail.grants.length})` }, { key: 'members', label: `Users (${detail.members.length})` }, ...(role.code === 'EMPLOYEE' ? [] : [{ key: 'history', label: 'History' }])]} />
            </div>
            <div style={{ padding: '14px 22px 22px', overflowY: 'auto', flex: 1 }}>
              {tab === 'permissions' && (
                // Every permission is listed for every role (ticked where the role holds it), so what a role
                // lacks is as visible as what it has.
                <div style={{ display: 'flex', flexDirection: 'column', gap: 10 }}>
                  {detail.grants.length === 0 && (
                    <Banner tone="info">{role.code === 'EMPLOYEE' ? 'The default category holds no permissions. Baseline self-service (attendance, leave, requests…) is available to every signed-in user; anything extra comes from an explicitly assigned role.' : 'This role grants no permissions yet.'}</Banner>
                  )}
                  <PermissionMatrix tree={tree} map={toGrantMap(detail.grants)} readOnly />
                </div>
              )}
              {tab === 'history' && <RoleHistory token={token} roleId={role.id} catalogue={catalogue} roleVersion={role.version}
                canRestore={isSuperAdmin(mine)} onRestored={(d) => { setDetail(d); onChanged(); }} />}
              {tab === 'members' && (
                <div style={{ display: 'flex', flexDirection: 'column', gap: 12 }}>
                  {role.code === 'EMPLOYEE' && (
                    <Banner tone="info">Default category — people with no additional role appear here. Anyone with an administrative or custom role is listed under that role instead. To move someone, assign or remove their other roles.</Banner>
                  )}
                  {canAssign && canListUsers && role.active && role.code !== 'EMPLOYEE' && (
                    <div style={{ display: 'flex', gap: 8, flexWrap: 'wrap' }}>
                      <select aria-label="Add a user to this role" value={pick} onChange={e => setPick(e.target.value)} style={{ ...inputStyle, flex: '1 1 240px', width: 'auto' }}>
                        <option value="">{users === null ? 'Loading users…' : 'Add a user…'}</option>
                        {candidates.map(u => <option key={u.userId} value={u.userId}>{u.fullName} · {u.email}</option>)}
                      </select>
                      <button style={{ ...primaryBtn, opacity: !pick || busy ? 0.6 : 1 }} disabled={!pick || busy}
                        onClick={() => run('add user', () => rolesApi.addMember(role.id, pick, token), 'User added. They will be asked to sign in again').then(() => setPick(''))}>
                        <Plus size={14} /> Add
                      </button>
                      <button style={{ ...secondaryBtn, padding: '8px 12px', fontSize: 12.5 }} disabled={busy} onClick={() => setAdding(a => !a)} aria-expanded={adding}>
                        {adding ? 'Hide' : 'Add several…'}
                      </button>
                    </div>
                  )}
                  {adding && canAssign && canListUsers && role.active && role.code !== 'EMPLOYEE' && (
                    <BulkAddPanel candidates={candidates} busy={busy} onSubmit={ids => runBulk(ids, false)} />
                  )}
                  {bulkResult && (
                    <Banner tone={bulkResult.results.some(r => !r.ok) ? 'warn' : 'info'}>
                      <div style={{ fontWeight: 600, marginBottom: bulkResult.results.some(r => !r.ok) ? 6 : 0 }}>{summarizeBulk(bulkResult.results, bulkResult.remove)}</div>
                      {bulkResult.results.filter(r => !r.ok).map(r => <div key={r.userId}>• {r.name}: {r.message}</div>)}
                    </Banner>
                  )}
                  {!role.active && <Banner tone="info">Inactive roles can't be assigned. Activate the role to add users.</Banner>}
                  {detail.members.length === 0
                    ? <div style={{ fontSize: 13, color: 'var(--txt-dim)' }}>{role.code === 'EMPLOYEE' ? 'Everyone currently has an additional role.' : 'No users hold this role.'}</div>
                    : (
                      <>
                      {picked.size > 0 && canAssign && (
                        <div style={{ display: 'flex', alignItems: 'center', gap: 8 }}>
                          <span style={{ fontSize: 12.5, color: 'var(--txt-mut)' }}>{picked.size} selected</span>
                          <button style={{ ...dangerBtn, padding: '6px 12px', fontSize: 12 }} disabled={busy}
                            onClick={() => setConfirm({ label: `Remove ${role.name} from ${picked.size} user${picked.size === 1 ? '' : 's'}? They lose its permissions and will be asked to sign in again.`, run: () => runBulk([...picked], true) })}>
                            Remove selected
                          </button>
                          <button style={{ ...secondaryBtn, padding: '6px 12px', fontSize: 12 }} onClick={() => setPicked(new Set())}>Clear</button>
                        </div>
                      )}
                      <div className="nf-rl-members">
                        {detail.members.map((m, i) => {
                          const self = m.email.toLowerCase() === myEmail;
                          const removable = canAssign && role.code !== 'EMPLOYEE' && !self;
                          return (
                            <div key={m.userId} className="nf-rl-member" style={{ borderTop: i ? '1px solid var(--line)' : 'none', opacity: m.active ? 1 : 0.6 }}>
                              {removable && (
                                <input type="checkbox" aria-label={`Select ${m.fullName}`} checked={picked.has(m.userId)} disabled={busy}
                                  onChange={() => setPicked(p => { const n = new Set(p); if (n.has(m.userId)) n.delete(m.userId); else n.add(m.userId); return n; })}
                                  style={{ accentColor: 'var(--brand)' }} />
                              )}
                              <EmployeeAvatar userId={m.userId} name={m.fullName} size={34} fontSize={12} background="var(--brand)" />
                              <div style={{ flex: 1, minWidth: 0 }}>
                                <div style={{ fontSize: 13, fontWeight: 600, color: 'var(--txt)', overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>{m.fullName}{self && <span style={{ color: 'var(--txt-dim)', fontWeight: 500 }}> (you)</span>}</div>
                                <div style={{ fontSize: 11.5, color: 'var(--txt-dim)' }}>{m.employeeCode ? `${m.employeeCode} · ` : ''}{m.email}{!m.active && ' · Inactive'}</div>
                              </div>
                              {removable && (
                                <button style={{ ...dangerBtn, padding: '5px 10px', fontSize: 11.5 }} disabled={busy}
                                  onClick={() => setConfirm({ label: `Remove ${role.name} from ${m.fullName}? They lose its permissions and will be asked to sign in again.`, run: () => run('remove user', () => rolesApi.removeMember(role.id, m.userId, token), `${m.fullName} removed from ${role.name}`) })}>
                                  Remove
                                </button>
                              )}
                            </div>
                          );
                        })}
                      </div>
                      </>
                    )}
                </div>
              )}
            </div>
          </>
        )}
      </aside>
    </div>,
    document.body,
  );
}

// ─── Page ───────────────────────────────────────────────────────────────────────
export default function RolesPermissionsPage() {
  const token = useAuthStore(s => s.token) ?? '';
  const mine = useAuthStore(s => s.permissions);
  const [roles, setRoles] = useState<RoleSummary[]>([]);
  const [tree, setTree] = useState<CatalogueNode[]>([]);
  // The flat per-module list the compare / who-has-permission / history tools use, derived from the same tree.
  const catalogue = useMemo<CatalogueModule[]>(() => flattenCatalogue(tree), [tree]);
  const [loading, setLoading] = useState(true);
  const [loadError, setLoadError] = useState('');
  const [search, setSearch] = useState('');
  const [type, setType] = useState<'ALL' | 'SYSTEM' | 'CUSTOM'>('ALL');
  const [status, setStatus] = useState<'ALL' | 'ACTIVE' | 'INACTIVE'>('ALL');
  const [editing, setEditing] = useState<RoleDetail | null | undefined>(undefined); // undefined = closed, null = create
  const [viewing, setViewing] = useState<number | null>(null);
  const [deletingRole, setDeletingRole] = useState<RoleSummary | null>(null);
  const [cloning, setCloning] = useState<RoleDetail | null>(null);
  const [compareIds, setCompareIds] = useState<number[]>([]);
  const [comparing, setComparing] = useState<[number, number] | null>(null);
  const [lookingUp, setLookingUp] = useState(false);
  const [reviewingManagers, setReviewingManagers] = useState(false);

  const canCreate = hasPermission(mine, 'roles', 'CREATE', 'ALL');
  const canDelete = hasPermission(mine, 'roles', 'DELETE', 'ALL');

  const reload = useCallback(() => {
    setLoadError('');
    return Promise.all([rolesApi.list(token), rolesApi.catalogueTree(token)])
      .then(([r, t]) => { setRoles(r); setTree(arrangeBySidebar(t)); })
      .catch(e => setLoadError(e.message))
      .finally(() => setLoading(false));
  }, [token]);
  useEffect(() => { reload(); }, [reload]);

  const filtered = roles.filter(r => {
    const q = search.trim().toLowerCase();
    if (q && !r.name.toLowerCase().includes(q) && !(r.description ?? '').toLowerCase().includes(q)) return false;
    if (type !== 'ALL' && r.system !== (type === 'SYSTEM')) return false;
    if (status !== 'ALL' && r.active !== (status === 'ACTIVE')) return false;
    return true;
  });
  const customCount = roles.filter(r => !r.system).length;

  async function cloneRole(roleId: number) {
    try { setCloning(await rolesApi.get(roleId, token)); setEditing(null); } catch (e) { setLoadError(e instanceof Error ? e.message : 'Could not load the role.'); }
  }

  function toggleCompare(id: number) {
    setCompareIds(prev => prev.includes(id) ? prev.filter(x => x !== id) : prev.length >= 2 ? [prev[1], id] : [...prev, id]);
  }

  async function openEditor(roleId: number) {
    try { setEditing(await rolesApi.get(roleId, token)); } catch (e) { setLoadError(e instanceof Error ? e.message : 'Could not load the role.'); }
  }

  return (
    <div>
      <div className="nf-policy-header nf-page-hdr" style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', marginBottom: 20, flexWrap: 'wrap', gap: 14 }}>
        <PageTitleBlock icon={KeyRound}>
          <h1 style={{ fontFamily: '"Space Grotesk", sans-serif', fontSize: 21, fontWeight: 700, color: 'var(--txt)', margin: 0 }}>Roles & Permissions</h1>
          <p style={{ fontSize: 13, color: 'var(--txt-mut)', marginTop: 3 }}>Define what each role can do, create custom roles, and see who holds them.</p>
        </PageTitleBlock>
        <div style={{ display: 'flex', gap: 8, flexWrap: 'wrap' }}>
          <button style={secondaryBtn} onClick={() => setLookingUp(true)}><SearchIcon size={13} style={{ verticalAlign: -2, marginRight: 6 }} />Who has a permission?</button>
          <button style={secondaryBtn} onClick={() => setReviewingManagers(true)}><Users2 size={13} style={{ verticalAlign: -2, marginRight: 6 }} />Converted Managers</button>
          {canCreate && (
            <button style={primaryBtn} onClick={() => { setCloning(null); setEditing(null); }}><Plus size={14} /> Create Role</button>
          )}
        </div>
      </div>

      {!loading && !loadError && (
        <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(220px, 1fr))', gap: 14, marginBottom: 20 }}>
          <DashTile icon={<Layers size={20} />} accent="var(--info)" label="Roles" value={String(roles.length)} sub={`${roles.length - customCount} system · ${customCount} custom`} />
          <DashTile icon={<ShieldCheck size={20} />} accent="var(--ok)" label="Active Roles" value={String(roles.filter(r => r.active).length)} sub="Inactive roles grant nothing" />
          <DashTile icon={<Users2 size={20} />} accent="var(--brand)" label="Custom Role Assignments" value={String(roles.filter(r => !r.system).reduce((n, r) => n + r.userCount, 0))} sub="Across all custom roles" />
        </div>
      )}

      <div className="nf-rl-filters">
        <div style={{ position: 'relative', flex: '1 1 240px', minWidth: 200 }}>
          <SearchIcon size={14} style={{ position: 'absolute', left: 12, top: '50%', transform: 'translateY(-50%)', color: 'var(--txt-dim)', pointerEvents: 'none' }} />
          <input placeholder="Search roles…" aria-label="Search roles" value={search} onChange={e => setSearch(e.target.value)}
            style={{ ...inputStyle, padding: '10px 14px 10px 36px' }} />
        </div>
        <ChipGroup ariaLabel="Role type" value={type} onChange={setType}
          options={[{ key: 'ALL', label: 'All' }, { key: 'SYSTEM', label: 'System' }, { key: 'CUSTOM', label: 'Custom' }]} />
        <select aria-label="Status" value={status} onChange={e => setStatus(e.target.value as typeof status)}
          style={{ background: 'var(--panel)', border: '1px solid var(--line2)', borderRadius: 12, padding: '10px 14px', color: 'var(--txt-mut)', fontSize: 12.5, fontWeight: 600, cursor: 'pointer' }}>
          <option value="ALL">All Status</option>
          <option value="ACTIVE">Active</option>
          <option value="INACTIVE">Inactive</option>
        </select>
      </div>

      {compareIds.length > 0 && (
        <div style={{ display: 'flex', alignItems: 'center', gap: 10, marginBottom: 12, fontSize: 12.5, color: 'var(--txt-mut)' }}>
          <span>{compareIds.length === 1 ? 'Pick one more role to compare.' : `${compareIds.length} roles selected.`}</span>
          <button style={{ ...primaryBtn, padding: '6px 14px', fontSize: 12, opacity: compareIds.length === 2 ? 1 : 0.5 }} disabled={compareIds.length !== 2}
            onClick={() => setComparing([compareIds[0], compareIds[1]])}>Compare</button>
          <button style={{ ...secondaryBtn, padding: '6px 12px', fontSize: 12 }} onClick={() => setCompareIds([])}>Clear</button>
        </div>
      )}
      <div className="nf-rl-card">
        {loading ? (
          <div style={{ padding: 40, textAlign: 'center', color: 'var(--txt-dim)' }}>Loading…</div>
        ) : loadError ? (
          <div style={{ padding: 24 }}>
            <Banner tone="error">{loadError}</Banner>
            <button style={{ ...secondaryBtn, marginTop: 12 }} onClick={() => { setLoading(true); reload(); }}>Try again</button>
          </div>
        ) : filtered.length === 0 ? (
          <div style={{ padding: 48, textAlign: 'center' }}>
            <div style={{ fontSize: 15, color: 'var(--txt-mut)', marginBottom: 8 }}>{roles.length === 0 ? 'No roles yet' : 'No matching roles'}</div>
            <div style={{ fontSize: 13, color: 'var(--txt-dim)' }}>{roles.length === 0 ? 'Create the first custom role to get started.' : 'Try adjusting the search or filters.'}</div>
          </div>
        ) : (
          <div style={{ overflowX: 'auto' }}>
            <table className="nf-rl-table" style={{ width: '100%', borderCollapse: 'separate', borderSpacing: 0, minWidth: 760 }}>
              <thead>
                <tr>{['', 'Role', 'Type', 'Users', 'Permissions', 'Status', 'Updated', ''].map(h => <th key={h} style={thStyle}>{h}</th>)}</tr>
              </thead>
              <tbody>
                {filtered.map(r => (
                  <tr key={r.id} className="is-click" style={{ opacity: r.active ? 1 : 0.65 }} onClick={() => setViewing(r.id)}>
                    <td style={{ ...tdStyle, width: 34, paddingRight: 0 }} onClick={e => e.stopPropagation()}>
                      {r.code !== 'EMPLOYEE' && (
                        <input type="checkbox" aria-label={`Select ${r.name} to compare`} checked={compareIds.includes(r.id)}
                          onChange={() => toggleCompare(r.id)} style={{ accentColor: 'var(--brand)', cursor: 'pointer' }} />
                      )}
                    </td>
                    <td style={tdStyle}>
                      <div className="nf-rl-role">
                        <span className={`nf-rl-role-ico${r.system ? '' : ' is-custom'}`}>{!r.permissionsEditable ? <Lock size={16} aria-label="Protected" /> : r.system ? <ShieldCheck size={16} /> : <KeyRound size={16} />}</span>
                        <div style={{ minWidth: 0 }}>
                          <div className="nf-rl-role-name">{r.name}</div>
                          {r.description && <div className="nf-rl-role-desc">{r.description}</div>}
                        </div>
                      </div>
                    </td>
                    <td style={tdStyle}><RoleTypeBadge system={r.system} /></td>
                    <td style={tdStyle}><span className="nf-rl-num"><Users2 size={13} />{r.userCount}</span></td>
                    <td style={tdStyle}>{r.code === 'EMPLOYEE' ? <span className="nf-rl-num is-soft">Baseline</span> : <span className="nf-rl-num"><KeyRound size={13} />{r.permissionCount}</span>}</td>
                    <td style={tdStyle}><StatusPill active={r.active} /></td>
                    <td style={{ ...tdStyle, whiteSpace: 'nowrap' }}>{fmtDate(r.updatedAt)}</td>
                    <td style={{ ...tdStyle, textAlign: 'right', whiteSpace: 'nowrap' }}>
                      <button style={{ ...secondaryBtn, padding: '6px 12px', fontSize: 12, display: 'inline-flex', alignItems: 'center', gap: 5 }} onClick={e => { e.stopPropagation(); openEditor(r.id); }}>
                        {r.permissionsEditable || r.metadataEditable ? <><Pencil size={12} />Edit</> : <><Eye size={12} />View</>}
                      </button>
                      {canCreate && r.code !== 'EMPLOYEE' && (
                        <button style={{ ...secondaryBtn, padding: '5px 10px', fontSize: 12, marginLeft: 6 }} aria-label={`Clone ${r.name}`}
                          onClick={e => { e.stopPropagation(); cloneRole(r.id); }}>
                          Clone
                        </button>
                      )}
                      {!r.system && canDelete && (
                        <button style={{ ...dangerBtn, padding: '6px 12px', fontSize: 12, marginLeft: 6, display: 'inline-flex', alignItems: 'center', gap: 5 }} aria-label={`Delete ${r.name}`}
                          onClick={e => { e.stopPropagation(); setDeletingRole(r); }}>
                          <Trash2 size={12} />Delete
                        </button>
                      )}
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}
      </div>

      {editing !== undefined && createPortal(
        <RoleEditorModal token={token} catalogue={catalogue} tree={tree} existing={editing} template={cloning} existingNames={roles.map(r => r.name)}
          onClose={() => { setEditing(undefined); setCloning(null); }}
          onSaved={saved => { setEditing(undefined); setCloning(null); reload(); setViewing(saved.role.id); }} />,
        document.body,
      )}
      {deletingRole && (
        <DeleteRoleDialog token={token} role={deletingRole} onClose={() => setDeletingRole(null)}
          onDeleted={() => { setDeletingRole(null); reload(); }} />
      )}
      {viewing !== null && editing === undefined && (
        <RoleDetailsDrawer token={token} roleId={viewing} catalogue={catalogue} tree={tree} onClose={() => setViewing(null)}
          onEdit={d => { setCloning(null); setEditing(d); }}
          onClone={canCreate ? d => { setCloning(d); setEditing(null); } : undefined} onChanged={reload} />
      )}
      {comparing && <CompareRolesModal token={token} ids={comparing} catalogue={catalogue} onClose={() => setComparing(null)} />}
      {reviewingManagers && <ConvertedManagersModal token={token} canReview={hasPermission(mine, 'user_roles', 'EDIT', 'ALL')} onClose={() => setReviewingManagers(false)} />}
      {lookingUp && <PermissionHoldersModal token={token} catalogue={catalogue} onClose={() => setLookingUp(false)} />}
    </div>
  );
}
