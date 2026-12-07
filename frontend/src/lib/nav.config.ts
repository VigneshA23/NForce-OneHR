import type { LucideIcon } from 'lucide-react';
import {
  Home, Clock, Calendar, HelpCircle, FileText, Users, GitBranch, Shield, AlertTriangle, Package, Activity, Briefcase, TrendingUp, UserX, Sparkles, Handshake, KeyRound, Wallet, Settings, ShieldCheck, BarChart3, Timer, CalendarClock, CalendarCheck, LogOut, RotateCcw, Landmark,
} from 'lucide-react';

export type Role = 'Employee' | 'Manager' | 'HR Admin' | 'Super Admin';

export interface NavItem {
  key: string;
  label: string;
  icon: LucideIcon;
  phase: 1 | 2;
  path: string;
  /**
   * Temporarily gates an otherwise-shipped (phase 1) module behind the same
   * disabled/placeholder treatment as a real Phase 2 item, without changing
   * its `phase` — so consumers that read `phase` for roadmap purposes (e.g.
   * RoleGuidePage's "coming soon" section) aren't misled. Reversing the lock
   * is just deleting this flag / setting it false; nothing else changes.
   */
  locked?: boolean;
}

function item(key: string, label: string, icon: LucideIcon, phase: 1 | 2, locked?: boolean): NavItem {
  return { key, label, icon, phase, path: `/${key}`, locked };
}

/** True if this item should render as the disabled, non-interactive placeholder — either a genuine Phase 2 roadmap item, or a Phase 1 item temporarily locked via `locked: true`. */
export function isNavItemDisabled(item: NavItem): boolean {
  return item.phase > 1 || !!item.locked;
}

/**
 * Phase number to show on the placeholder badge/copy. A temporarily-locked
 * Phase 1 item still displays "P2" so its treatment is visually identical to
 * a real Phase 2 module — this is display-only and never touches `item.phase`.
 */
export function navItemDisplayPhase(item: NavItem): number {
  return item.phase > 1 ? item.phase : 2;
}

export const NAV: Record<Role, NavItem[]> = {
  Employee: [
    item('dashboard', 'Home', Home, 1),
    item('my-team', 'My Team', Users, 1),
    item('directory', 'People Directory', Users, 1),
    item('hierarchy', 'Org Hierarchy', GitBranch, 1),
    item('attendance', 'My Attendance', Clock, 1),
    item('leave', 'Leave & Holidays', Calendar, 1),
    item('comp-off', 'My Comp-Off', CalendarClock, 1),
    item('requests', 'My Requests', HelpCircle, 1),
    item('assets', 'Assets & Expenses', Package, 1),
    item('myfinances', 'My Finances', Wallet, 1),
    item('performance', 'Performance & Growth', GitBranch, 2),
    item('my-skills', 'My Skills', Sparkles, 1),
    item('bench-opportunities', 'Internal Opportunities', Handshake, 1),
    item('my-documents', 'My Documents & Policies', FileText, 1),
    item('exit', 'Exit', LogOut, 1),
    item('help', 'Help & Guidance', HelpCircle, 1),
  ],
  Manager: [
    item('dashboard', 'Home', Home, 1),
    item('my-team', 'My Team', Users, 1),
    item('bench', 'Team Bench', UserX, 1),
    item('directory', 'People Directory', Users, 1),
    item('hierarchy', 'Org Hierarchy', GitBranch, 1),
    item('attendance', 'Team Attendance', Clock, 1),
    item('leave', 'Team Leave & Holidays', Calendar, 1),
    item('comp-off', 'My Comp-Off', CalendarClock, 1),
    item('comp-off-management', 'Comp-Off Management', CalendarCheck, 1),
    item('requests', 'My Requests', HelpCircle, 1),
    item('approvals', 'Approval Center', FileText, 1),
    item('exceptions', 'Exception Dashboard', AlertTriangle, 1),
    item('performance', 'Team Performance', GitBranch, 2),
    item('assets', 'Team Assets & Expenses', Package, 1),
    item('myfinances', 'My Finances', Wallet, 1),
    item('my-skills', 'My Skills', Sparkles, 1),
    item('bench-opportunities', 'Internal Opportunities', Handshake, 1),
    item('my-documents', 'My Documents & Policies', FileText, 1),
    item('exit', 'Exit', LogOut, 1),
    item('reports', 'Reports & Analytics', FileText, 1),
    item('audit', 'Audit History', Clock, 1),
    item('help', 'Help & Guidance', HelpCircle, 1),
  ],
  'HR Admin': [
    item('dashboard', 'Home', Home, 1),
    item('my-team', 'My Team', Users, 1),
    item('employees', 'Employee Master', Users, 1),
    item('directory', 'People Directory', Users, 1),
    item('hierarchy', 'Org Hierarchy', GitBranch, 1),
    item('onboarding', 'Onboarding', Users, 1),
    item('attendance', 'Attendance Administration', Clock, 1),
    item('overtime-management', 'Overtime Management', Timer, 1),
    item('leave', 'Leave Administration', Calendar, 1),
    item('comp-off', 'My Comp-Off', CalendarClock, 1),
    item('comp-off-management', 'Comp-Off Management', CalendarCheck, 1),
    item('approvals', 'Approval Center', FileText, 1),
    item('exceptions', 'Exception Dashboard', AlertTriangle, 1),
    item('documents', 'Documents & Compliance', FileText, 1),
    item('policies', 'Policies & Announcements', FileText, 1),
    item('bench-opportunities', 'Internal Opportunities', Handshake, 1),
    item('my-documents', 'My Documents & Policies', FileText, 1),
    item('exit', 'Exit', LogOut, 1),
    item('organization', 'Organization Structure', GitBranch, 1),
    item('allocations', 'Project Allocations', Briefcase, 1),
    item('bench', 'Bench Management', UserX, 1),
    item('talent-performance', 'Performance', TrendingUp, 1),
    item('assets', 'Assets & Expenses', Package, 1),
    item('payroll-runs', 'Payroll Runs', Wallet, 1),
    item('payroll-setup', 'Payroll Setup', Settings, 1),
    item('statutory-compliance', 'Statutory Compliance', ShieldCheck, 1),
    item('payroll-reports', 'Payroll Reports', BarChart3, 1),
    item('payroll-lop-reversal', 'LOP Reversal', RotateCcw, 1),
    item('finances', 'Employee Finances', Wallet, 1),
    item('myfinances', 'My Finances', Wallet, 1),
    item('requests', 'HR Service Requests', HelpCircle, 1),
    item('reports', 'Reports & Analytics', FileText, 1),
    item('audit', 'Audit History', Clock, 1),
    item('help', 'Help & Guidance', HelpCircle, 1),
  ],
  'Super Admin': [
    item('dashboard', 'Home', Home, 1),
    item('directory', 'People Directory', Users, 1),
    item('hierarchy', 'Org Hierarchy', GitBranch, 1),
    item('talent-performance', 'Performance', TrendingUp, 1),
    item('access', 'User Management', Shield, 1),
    item('roles', 'Roles & Permissions', KeyRound, 1),
    // Account Owners only (not a role): lib/access.ts shows it when /api/me/permissions says accountOwner.
    item('governance', 'Account Governance', Landmark, 1),
    item('attendance', 'Attendance Administration', Clock, 1),
    item('overtime-management', 'Overtime Management', Timer, 1),
    item('leave', 'Leave & Holidays', Calendar, 1),
    item('comp-off', 'My Comp-Off', CalendarClock, 1),
    item('comp-off-management', 'Comp-Off Management', CalendarCheck, 1),
    item('approvals', 'Approval Center', FileText, 1),
    item('assets', 'Assets & Expenses', Package, 1),
    item('payroll-runs', 'Payroll Runs', Wallet, 1),
    item('payroll-setup', 'Payroll Setup', Settings, 1),
    item('statutory-compliance', 'Statutory Compliance', ShieldCheck, 1),
    item('payroll-reports', 'Payroll Reports', BarChart3, 1),
    item('payroll-lop-reversal', 'LOP Reversal', RotateCcw, 1),
    item('finances', 'Employee Finances', Wallet, 1),
    item('myfinances', 'My Finances', Wallet, 1),
    item('workflows', 'Workflow Studio', GitBranch, 1),
    item('masters', 'Organization Masters', FileText, 1),
    item('policies', 'Policies & Announcements', FileText, 1),
    item('bench-opportunities', 'Internal Opportunities', Handshake, 1),
    item('my-documents', 'My Documents & Policies', FileText, 1),
    item('exit', 'Exit', LogOut, 1),
    item('requests', 'HR Service Requests', HelpCircle, 1),
    item('integrations', 'Integrations', FileText, 2),
    item('audit', 'Audit & Security', Clock, 1),
    item('featurelab', 'Future Feature Lab', HelpCircle, 2),
    item('reports', 'Reports & Analytics', FileText, 1),
    item('api-usage', 'API Usage', Activity, 1),
    item('help', 'Help & Guidance', HelpCircle, 1),
  ],
};

/**
 * Every distinct NavItem across all 4 roles, deduped by key (picking whichever role's copy is
 * encountered first — only `key`/`path` matter for this, and those never differ between roles
 * for the same key; a label like "Organization Structure" vs "Organization Masters" is cosmetic).
 *
 * Exists for one reason: a route-level permission check must not be scoped to NAV[role] for the
 * CURRENT user's role, or a path that role's own array doesn't even mention (e.g. an Employee
 * directly visiting /organization, a key that only ever appears in HR Admin's/Super Admin's
 * arrays) would never be checked at all and the real page would mount unguarded — exactly the
 * gap a nav-hiding-only defense leaves open. See Shell.tsx's deniedByPermission.
 */
export const ALL_NAV_ITEMS: NavItem[] = Array.from(
  new Map(Object.values(NAV).flat().map((i) => [i.key, i] as const)).values()
);

// ---------------------------------------------------------------------------
// Hierarchical grouping — purely a presentation layer on top of NAV above.
// It never adds/removes access: buildRoleNav() only ever surfaces NavItems
// that already exist in NAV[role]; a group that ends up with no resolved
// children (because the role has none of its items) is dropped entirely.
// ---------------------------------------------------------------------------

/** A leaf in the hierarchy definition is just the NavItem key it points to. */
type HierarchyLeaf = string;

interface HierarchyGroup {
  key: string;
  label: string;
  icon: LucideIcon;
  children: HierarchyEntry[];
}

type HierarchyEntry = HierarchyLeaf | HierarchyGroup;

/**
 * Global module hierarchy. Every role's NAV items are slotted into this same
 * tree (by NavItem key); roles simply see whichever branches contain at
 * least one item they already have access to. This is categorization only —
 * it never grants/hides a module beyond what NAV[role] already decides.
 */
const NAV_HIERARCHY: HierarchyEntry[] = [
  { key: 'home', label: 'Home', icon: Home, children: ['dashboard'] },
  {
    key: 'people', label: 'People', icon: Users, children: [
      'my-team',
      'employees',
      { key: 'people-organization', label: 'Organization', icon: GitBranch, children: ['hierarchy', 'organization', 'directory', 'talent-performance'] },
    ],
  },
  { key: 'administration', label: 'Administration', icon: Shield, children: ['access', 'roles', 'governance', 'masters', 'workflows', 'templates', 'integrations', 'featurelab'] },
  { key: 'time-leave', label: 'Time & Leave', icon: Clock, children: ['attendance', 'overtime-management', 'leave', 'comp-off', 'comp-off-management', 'exceptions'] },
  { key: 'requests-approvals', label: 'Requests & Approvals', icon: FileText, children: ['approvals', 'requests'] },
  { key: 'insights', label: 'Insights', icon: FileText, children: ['audit', 'reports', 'api-usage'] },
  { key: 'employee-services', label: 'Employee Services', icon: Package, children: ['onboarding', 'assets', 'allocations', 'bench', 'bench-opportunities', 'my-skills', 'performance', 'documents', 'policies', 'my-documents', 'exit'] },
  { key: 'payroll', label: 'Payroll', icon: Wallet, children: ['payroll-runs', 'payroll-setup', 'statutory-compliance', 'payroll-reports', 'payroll-lop-reversal'] },
  { key: 'finance', label: 'Finance', icon: Wallet, children: ['myfinances', 'finances'] },
  'help',
];

export interface ResolvedNavGroup {
  type: 'group';
  key: string;
  label: string;
  icon: LucideIcon;
  children: ResolvedNavNode[];
}

export interface ResolvedNavLeaf {
  type: 'item';
  item: NavItem;
}

export type ResolvedNavNode = ResolvedNavGroup | ResolvedNavLeaf;

function resolveEntry(entry: HierarchyEntry, itemsByKey: Map<string, NavItem>): ResolvedNavNode | null {
  if (typeof entry === 'string') {
    const found = itemsByKey.get(entry);
    return found ? { type: 'item', item: found } : null;
  }
  const children = entry.children
    .map((child) => resolveEntry(child, itemsByKey))
    .filter((n): n is ResolvedNavNode => n !== null);
  if (children.length === 0) return null;
  // A header that ends up fronting exactly one thing (because this role lacks the rest of the
  // branch) isn't a category — it's just that one thing with a redundant extra click in front of
  // it. Promote it directly so every role only ever sees a header when it's actually grouping 2+.
  if (children.length === 1) return children[0];
  return { type: 'group', key: entry.key, label: entry.label, icon: entry.icon, children };
}

/**
 * Resolves the global NAV_HIERARCHY down to exactly what a role can see,
 * reusing the role's existing NAV items verbatim (same key/label/icon/phase/
 * path). Branches with no accessible items are omitted; branches reduced to
 * a single item are flattened to that item (see resolveEntry).
 *
 * `isVisible`, when given, additionally filters NAV[role] before resolving —
 * an item failing it is treated exactly like one absent from the role's array
 * to begin with (same group-collapsing behavior). Omitted entirely by
 * RoleGuidePage, which deliberately shows a role's full reference nav
 * regardless of any one user's live, possibly-narrower permissions.
 *
 * `extraItems` are items outside NAV[role] that this user's custom roles grant (see
 * permissions.ts permissionNavItems) — slotted into the same hierarchy.
 */
export function buildRoleNav(role: Role, isVisible?: (item: NavItem) => boolean, extraItems: NavItem[] = []): ResolvedNavNode[] {
  const all = [...NAV[role], ...extraItems];
  return buildNavTree(isVisible ? all.filter(isVisible) : all);
}

/**
 * Slots an already-decided list of items into the global hierarchy. The list is the whole access
 * decision (see lib/access.ts visibleNavItems — permissions, not roles); this only groups it.
 */
export function buildNavTree(items: NavItem[]): ResolvedNavNode[] {
  const itemsByKey = new Map(items.map((i) => [i.key, i] as const));
  return NAV_HIERARCHY
    .map((entry) => resolveEntry(entry, itemsByKey))
    .filter((n): n is ResolvedNavNode => n !== null);
}

/** True when `pathname` is this item's page or lives under it ('/bench' must not claim '/bench-opportunities'). */
export function pathBelongsTo(pathname: string, itemPath: string): boolean {
  return pathname === itemPath || pathname.startsWith(itemPath + '/');
}

/**
 * Returns the chain of ancestor group keys leading to `currentKey`, or null
 * if `currentKey` isn't present in this tree. Used to auto-expand a module's
 * parent categories when it becomes the active route.
 */
export function findActiveAncestors(nodes: ResolvedNavNode[], currentKey: string): string[] | null {
  for (const node of nodes) {
    if (node.type === 'item') {
      if (node.item.key === currentKey) return [];
    } else {
      const sub = findActiveAncestors(node.children, currentKey);
      if (sub) return [node.key, ...sub];
    }
  }
  return null;
}

/** Maps the raw DB role on the auth store to the UI role union. */
export function toShellRole(dbRole: string | undefined): Role {
  switch (dbRole) {
    case 'SUPER_ADMIN':  return 'Super Admin';
    case 'HR_ADMIN':     return 'HR Admin';
    case 'MANAGER':      return 'Manager';
    case 'EMPLOYEE':
    case 'DELIVERY':
    case 'FINANCE':
    case 'LEADERSHIP':
    default:             return 'Employee';
  }
}

export const ROLE_LANDING: Record<Role, string> = {
  Employee: '/dashboard',
  Manager: '/dashboard',
  'HR Admin': '/dashboard',
  'Super Admin': '/dashboard',
};
