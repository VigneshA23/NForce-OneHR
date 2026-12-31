import type { AreaNode, FenceView, GrantView, RuleInput, RuleView, Scope } from '../api/governance';

/** Pure helpers for the Account Governance page (V346). */

export const SCOPES: Scope[] = ['OWN', 'TEAM', 'ALL'];

/** The scopes a permission can be granted at, from its catalogue range (min..max). */
export function scopesBetween(min: Scope, max: Scope): Scope[] {
  const lo = SCOPES.indexOf(min);
  const hi = SCOPES.indexOf(max);
  if (lo < 0 || hi < 0 || lo > hi) return [];
  return SCOPES.slice(lo, hi + 1);
}

export const ruleKey = (r: { module: string; action: string }) => `${r.module}:${r.action}`;

export function scopeLabel(scope: Scope | null | undefined): string {
  switch (scope) {
    case 'ALL': return 'Whole organisation';
    case 'TEAM': return 'Own team';
    case 'OWN': return 'Own records';
    default: return 'Not allowed';
  }
}

export interface RuleChange { key: string; label: string; from: Scope | null | 'NOT_FENCED'; to: Scope | null | 'NOT_FENCED'; }

/**
 * What saving `edited` would change against the fence's saved `rules`: scope changes, permissions newly
 * fenced, and permissions taken out of the fence. Empty = nothing to save.
 */
export function diffRules(rules: RuleView[], edited: (RuleInput & { moduleName?: string })[]): RuleChange[] {
  const saved = new Map(rules.map(r => [ruleKey(r), r] as const));
  const next = new Map(edited.map(r => [ruleKey(r), r] as const));
  const changes: RuleChange[] = [];
  for (const [key, r] of next) {
    const before = saved.get(key);
    const label = `${r.moduleName ?? before?.moduleName ?? r.module} · ${r.action}`;
    if (!before) changes.push({ key, label, from: 'NOT_FENCED', to: r.saMaxScope });
    else if ((before.saMaxScope ?? null) !== (r.saMaxScope ?? null)) changes.push({ key, label, from: before.saMaxScope, to: r.saMaxScope });
  }
  for (const [key, r] of saved) {
    if (!next.has(key)) changes.push({ key, label: `${r.moduleName} · ${r.action}`, from: r.saMaxScope, to: 'NOT_FENCED' });
  }
  return changes.sort((a, b) => a.key.localeCompare(b.key));
}

export function describeChange(c: RuleChange): string {
  const side = (s: RuleChange['from']) => (s === 'NOT_FENCED' ? 'not fenced' : scopeLabel(s));
  return `${c.label}: ${side(c.from)} → ${side(c.to)}`;
}

/** Governance event type -> plain words for the History tab. */
export function eventLabel(type: string): string {
  const labels: Record<string, string> = {
    GOVERNANCE_OWNER_BOOTSTRAPPED: 'First Account Owner set',
    GOVERNANCE_OWNER_ADDED: 'Account Owner added',
    GOVERNANCE_OWNER_REMOVED: 'Account Owner removed',
    GOVERNANCE_FENCE_CREATED: 'Fence created',
    GOVERNANCE_FENCE_CHANGED: 'Fence changed',
    GOVERNANCE_FENCE_DELETED: 'Fence deleted',
    GOVERNANCE_EXEMPTION_GRANTED: 'Exemption granted',
    GOVERNANCE_EXEMPTION_REVOKED: 'Exemption revoked',
    GOVERNANCE_DELEGATION_GRANTED: 'Delegation granted',
    GOVERNANCE_DELEGATION_REVOKED: 'Delegation revoked',
    GOVERNANCE_BOUNDARY_REJECTED: 'Refused at the governance boundary',
  };
  return labels[type] ?? type.replace(/^GOVERNANCE_/, '').replace(/_/g, ' ').toLowerCase().replace(/^./, c => c.toUpperCase());
}

const STATE_WORDS: Record<string, string> = { ALL_AREAS: 'every area', ALL_ACTIONS: 'every action', NOT_ALLOWED: 'not allowed' };
const word = (v: unknown) => (typeof v === 'string' && STATE_WORDS[v]) || String(v);

/** A compact one-line summary of an event's JSON before/after (each a JSON string or null). */
export function summariseState(json: string | null): string {
  if (!json) return '';
  try {
    const v = JSON.parse(json) as unknown;
    if (v && typeof v === 'object' && !Array.isArray(v)) {
      const entries = Object.entries(v as Record<string, unknown>)
        .filter(([k]) => k !== 'reason' && k !== 'highRisk' && k !== 'outcome');
      // An empty state (e.g. a fence's rules before its first permission was added) reads "none", not a blank.
      if (entries.length === 0) return 'none';
      return entries
        .map(([k, val]) => `${k}: ${Array.isArray(val) ? val.map(word).join(', ')
          : typeof val === 'object' && val ? Object.entries(val as Record<string, unknown>).map(([a, b]) => `${a} ${word(b)}`).join(', ') || 'none'
          : word(val)}`)
        .join(' · ');
    }
    return String(v);
  } catch {
    return json;
  }
}

// ───────────────────────────── Fence coverage (V366)

/** Action types a fence can be limited to, in catalogue order. */
export const ACTION_TYPES = ['VIEW', 'CREATE', 'EDIT', 'DELETE', 'APPROVE', 'REVERT', 'EXPORT', 'CONFIGURE', 'ADJUST'] as const;

export function actionLabel(action: string): string {
  return action.charAt(0) + action.slice(1).toLowerCase();
}

/**
 * True when a permission (its catalogue node + ancestors in `permissionAreas`) is inside a fence covering `areas` and
 * `actions`. Empty areas = every area, empty actions = every action. Mirrors the backend's FenceCoverage.
 */
export function withinCoverage(areas: string[], actions: string[], permissionAreas: string[], action: string): boolean {
  const inArea = areas.length === 0 || permissionAreas.some(a => areas.includes(a));
  const inAction = actions.length === 0 || actions.includes(action);
  return inArea && inAction;
}

/** A fence can't cover every action in every area. */
export const coversEverything = (areas: string[], actions: string[]) => areas.length === 0 && actions.length === 0;

/** code -> name for every node of the catalogue tree. */
export function indexAreas(tree: AreaNode[]): Map<string, string> {
  const out = new Map<string, string>();
  const walk = (n: AreaNode) => { out.set(n.code, n.name); n.children.forEach(walk); };
  tree.forEach(walk);
  return out;
}

/** "Payroll & Compensation, Finance · any action" — what a fence is about, in words. */
export function coverageSummary(areas: string[], actions: string[], names: Map<string, string>): string {
  const a = areas.length === 0 ? 'Every area' : areas.map(c => names.get(c) ?? c).sort((x, y) => x.localeCompare(y)).join(', ');
  const b = actions.length === 0 ? 'any action' : `${actions.map(actionLabel).join(', ')} only`;
  return `${a} · ${b}`;
}

/** The fence's own settings as edited on the page. */
export interface FenceDraft { name: string; description: string; areas: string[]; actions: string[]; }

export const draftOf = (f: Pick<FenceView, 'name' | 'description' | 'areas' | 'actions'>): FenceDraft =>
  ({ name: f.name, description: f.description ?? '', areas: [...f.areas], actions: [...f.actions] });

const sameSet = (a: string[], b: string[]) => a.length === b.length && a.every(x => b.includes(x));

/** One line per changed setting, for the save confirmation. Empty = settings unchanged. */
export function diffDetails(before: FenceDraft, after: FenceDraft, names: Map<string, string>): string[] {
  const out: string[] = [];
  if (before.name.trim() !== after.name.trim()) out.push(`Name: ${before.name} → ${after.name.trim()}`);
  if (before.description.trim() !== after.description.trim())
    out.push(`Description: ${before.description.trim() || '(none)'} → ${after.description.trim() || '(none)'}`);
  if (!sameSet(before.areas, after.areas) || !sameSet(before.actions, after.actions))
    out.push(`Covers: ${coverageSummary(before.areas, before.actions, names)} → ${coverageSummary(after.areas, after.actions, names)}`);
  return out;
}

/** What changed in the settings, as the API's partial update (only changed fields). */
export function changedDetails(before: FenceDraft, after: FenceDraft): Partial<FenceDraft> {
  const out: Partial<FenceDraft> = {};
  if (before.name.trim() !== after.name.trim()) out.name = after.name.trim();
  if (before.description.trim() !== after.description.trim()) out.description = after.description.trim();
  if (!sameSet(before.areas, after.areas)) out.areas = after.areas;
  if (!sameSet(before.actions, after.actions)) out.actions = after.actions;
  return out;
}

/** The fence's settings are valid: a 3–100 character name and something to be about. Null = fine, else why not. */
export function draftProblem(d: FenceDraft): string | null {
  const name = d.name.trim();
  if (name.length < 3 || name.length > 100) return 'Give the fence a name of 3 to 100 characters.';
  if (d.description.trim().length > 500) return 'The description can be at most 500 characters.';
  if (coversEverything(d.areas, d.actions)) return 'Choose the areas this fence covers, the action types, or both.';
  return null;
}

/** Exemptions and delegations that end because their permission leaves the fence (taken out, or the fence deleted). */
export function grantsEnding(fence: Pick<FenceView, 'exemptions' | 'delegations'>, keptKeys: Set<string>):
  { exemptions: GrantView[]; delegations: GrantView[] } {
  const ends = (g: GrantView) => !keptKeys.has(ruleKey(g));
  return { exemptions: fence.exemptions.filter(ends), delegations: fence.delegations.filter(ends) };
}

/** What deleting a fence gives Super Admins back: every permission they were held below the whole organisation on. */
export function deletionImpact(fence: Pick<FenceView, 'rules'>): { label: string; was: string }[] {
  return fence.rules
    .filter(r => r.saMaxScope !== 'ALL')
    .map(r => ({ label: `${r.moduleName} · ${r.action}`, was: scopeLabel(r.saMaxScope) }));
}
