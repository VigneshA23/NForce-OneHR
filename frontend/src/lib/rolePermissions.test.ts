import { describe, expect, it } from 'vitest';
import {
  categoryState, filterCatalogue, grantableScopes, isFenced, sameGrants, setCategory, setGrant, summarizeGrants, toGrantMap, toGrants,
} from './rolePermissions';
import type { CatalogueModule } from '../api/roles';
import type { MyPermissionsResponse } from '../api/me';

const catalogue: CatalogueModule[] = [
  { code: 'employees', name: 'Employee Master', configurable: true, actions: ['VIEW', 'CREATE', 'EDIT'] },
  { code: 'roles', name: 'Roles & Permissions', configurable: true, actions: ['VIEW', 'CONFIGURE'] },
  { code: 'leave', name: 'Leave', configurable: false, actions: ['VIEW', 'APPROVE'] },
];

const me = (permissions: MyPermissionsResponse['permissions'], custom?: MyPermissionsResponse['permissions']): MyPermissionsResponse =>
  ({ primaryRole: 'EMPLOYEE', roles: [], permissions, customRolePermissions: custom });

describe('role editor selection', () => {
  it('category state is tri-state over the given actions only', () => {
    const map = toGrantMap([{ module: 'employees', action: 'VIEW', scope: 'ALL' }]);
    expect(categoryState(map, 'employees', ['VIEW', 'CREATE', 'EDIT'])).toBe('some');
    expect(categoryState(map, 'employees', ['VIEW'])).toBe('all');
    expect(categoryState(map, 'roles', ['VIEW', 'CONFIGURE'])).toBe('none');
  });

  it('select-all touches only the visible, grantable actions of that one module', () => {
    const start = toGrantMap([{ module: 'roles', action: 'VIEW', scope: 'ALL' }]);
    const next = setCategory(start, 'employees', ['VIEW', 'EDIT'], true, () => 'ALL');
    expect(next).toEqual({ 'roles:VIEW': 'ALL', 'employees:VIEW': 'ALL', 'employees:EDIT': 'ALL' });
    expect(next['employees:CREATE']).toBeUndefined();
  });

  it('select-all keeps an existing narrower scope and skips actions with no grantable scope', () => {
    const start = toGrantMap([{ module: 'employees', action: 'VIEW', scope: 'TEAM' }]);
    const next = setCategory(start, 'employees', ['VIEW', 'EDIT', 'CREATE'], true, (a) => (a === 'CREATE' ? undefined : 'ALL'));
    expect(next).toEqual({ 'employees:VIEW': 'TEAM', 'employees:EDIT': 'ALL' });
  });

  it('clear-all removes only that module', () => {
    const start = toGrantMap([
      { module: 'employees', action: 'VIEW', scope: 'ALL' },
      { module: 'roles', action: 'VIEW', scope: 'ALL' },
    ]);
    expect(setCategory(start, 'employees', ['VIEW', 'CREATE', 'EDIT'], false, () => 'ALL')).toEqual({ 'roles:VIEW': 'ALL' });
  });

  it('toGrants never sends non-configurable modules', () => {
    const map = { 'employees:VIEW': 'ALL', 'leave:APPROVE': 'TEAM' };
    expect(toGrants(map, catalogue)).toEqual([{ module: 'employees', action: 'VIEW', scope: 'ALL' }]);
  });

  it('dirty tracking compares scopes too', () => {
    const a = { 'employees:VIEW': 'ALL' };
    expect(sameGrants(a, { 'employees:VIEW': 'ALL' })).toBe(true);
    expect(sameGrants(a, setGrant(a, 'employees', 'VIEW', 'TEAM'))).toBe(false);
    expect(sameGrants(a, setGrant(a, 'employees', 'VIEW', null))).toBe(false);
  });

  it('only offers scopes the admin holds (cascade: ALL implies TEAM and OWN)', () => {
    expect(grantableScopes(me({ employees: { VIEW: ['ALL'] } }), 'employees', 'VIEW')).toEqual(['OWN', 'TEAM', 'ALL']);
    expect(grantableScopes(me({ employees: { VIEW: ['TEAM'] } }), 'employees', 'VIEW')).toEqual(['OWN', 'TEAM']);
    expect(grantableScopes(me({}), 'employees', 'EDIT')).toEqual([]);
  });

  it('search matches module names and action labels', () => {
    expect(filterCatalogue(catalogue, 'employee').map((m) => m.code)).toEqual(['employees']);
    expect(filterCatalogue(catalogue, 'approve').map((m) => m.code)).toEqual(['leave']);
    expect(filterCatalogue(catalogue, '  ')).toHaveLength(3);
  });

  it('summarizes grants', () => {
    expect(summarizeGrants([])).toBe('No permissions');
    expect(summarizeGrants([{ module: 'a', action: 'VIEW', scope: 'ALL' }, { module: 'a', action: 'EDIT', scope: 'ALL' }]))
      .toBe('2 permissions · 1 module');
  });
});

describe('Account Owner fences (V346)', () => {
  const base = { primaryRole: 'SUPER_ADMIN', roles: ['SUPER_ADMIN'], permissions: { payroll: { VIEW: ['ALL'] }, employees: { VIEW: ['ALL'] } } };

  it('a fenced permission is grantable only through a delegation, even when held', () => {
    const fencedOnly = { ...base, fencedPermissions: ['payroll:VIEW'] };
    expect(grantableScopes(fencedOnly, 'payroll', 'VIEW')).toEqual([]);
    expect(isFenced(fencedOnly, 'payroll', 'VIEW')).toBe(true);
    expect(grantableScopes({ ...fencedOnly, delegablePermissions: { 'payroll:VIEW': 'TEAM' } }, 'payroll', 'VIEW')).toEqual(['OWN', 'TEAM']);
  });

  it('a delegation is enough without holding the permission', () => {
    const delegatedNotHeld = { ...base, permissions: {}, fencedPermissions: ['payroll:VIEW'], delegablePermissions: { 'payroll:VIEW': 'ALL' } };
    expect(grantableScopes(delegatedNotHeld, 'payroll', 'VIEW')).toEqual(['OWN', 'TEAM', 'ALL']);
  });

  it('unfenced permissions keep the hold-it-yourself rule', () => {
    expect(grantableScopes({ ...base, fencedPermissions: ['payroll:VIEW'] }, 'employees', 'VIEW')).toEqual(['OWN', 'TEAM', 'ALL']);
    expect(isFenced(base, 'payroll', 'VIEW')).toBe(false);
  });
});
