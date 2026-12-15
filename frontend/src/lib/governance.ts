import type { RuleInput, RuleView, Scope } from '../api/governance';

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
    GOVERNANCE_FENCE_CHANGED: 'Fence changed',
    GOVERNANCE_EXEMPTION_GRANTED: 'Exemption granted',
    GOVERNANCE_EXEMPTION_REVOKED: 'Exemption revoked',
    GOVERNANCE_DELEGATION_GRANTED: 'Delegation granted',
    GOVERNANCE_DELEGATION_REVOKED: 'Delegation revoked',
    GOVERNANCE_BOUNDARY_REJECTED: 'Refused at the governance boundary',
  };
  return labels[type] ?? type.replace(/^GOVERNANCE_/, '').replace(/_/g, ' ').toLowerCase().replace(/^./, c => c.toUpperCase());
}

/** A compact one-line summary of an event's JSON before/after (each a JSON string or null). */
export function summariseState(json: string | null): string {
  if (!json) return '';
  try {
    const v = JSON.parse(json) as unknown;
    if (v && typeof v === 'object' && !Array.isArray(v)) {
      return Object.entries(v as Record<string, unknown>)
        .filter(([k]) => k !== 'reason' && k !== 'highRisk' && k !== 'outcome')
        .map(([k, val]) => `${k}: ${Array.isArray(val) ? val.join(', ') : typeof val === 'object' && val ? JSON.stringify(val) : String(val)}`)
        .join(' · ');
    }
    return String(v);
  } catch {
    return json;
  }
}
