import { describe, expect, it } from 'vitest';
import { describeChange, diffRules, eventLabel, scopeLabel, scopesBetween, summariseState } from './governance';
import { canAccessPath, isOwnerOnlyPath } from './access';
import type { RuleView } from '../api/governance';
import type { MyPermissionsResponse } from '../api/me';

const rule = (module: string, action: string, saMaxScope: RuleView['saMaxScope']): RuleView =>
  ({ module, moduleName: module === 'payroll' ? 'Payroll' : module, action, saMaxScope, minScope: 'ALL', maxScope: 'ALL' });

describe('scopesBetween', () => {
  it('follows the catalogue range', () => {
    expect(scopesBetween('OWN', 'ALL')).toEqual(['OWN', 'TEAM', 'ALL']);
    expect(scopesBetween('ALL', 'ALL')).toEqual(['ALL']);
    expect(scopesBetween('ALL', 'OWN')).toEqual([]);
  });
});

describe('diffRules', () => {
  const saved = [rule('payroll', 'VIEW', 'ALL'), rule('payroll', 'CONFIGURE', 'ALL')];

  it('is empty when nothing changed', () => {
    expect(diffRules(saved, saved.map(r => ({ module: r.module, action: r.action, saMaxScope: r.saMaxScope })))).toEqual([]);
  });

  it('reports closing, adding and removing permissions', () => {
    const changes = diffRules(saved, [
      { module: 'payroll', action: 'VIEW', saMaxScope: null },
      { module: 'compensation', action: 'VIEW', saMaxScope: 'ALL', moduleName: 'Compensation' },
    ]);
    expect(changes.map(describeChange)).toEqual([
      'Compensation · VIEW: not fenced → Whole organisation',
      'Payroll · CONFIGURE: Whole organisation → not fenced',
      'Payroll · VIEW: Whole organisation → Not allowed',
    ]);
  });
});

describe('labels', () => {
  it('names scopes and events in plain words', () => {
    expect(scopeLabel(null)).toBe('Not allowed');
    expect(scopeLabel('TEAM')).toBe('Own team');
    expect(eventLabel('GOVERNANCE_FENCE_CHANGED')).toBe('Fence changed');
    expect(eventLabel('GOVERNANCE_SOMETHING_NEW')).toBe('Something new');
  });

  it('summarises event state without repeating the reason', () => {
    expect(summariseState('{"payroll:VIEW":"ALL","reason":"x","owners":["a","b"]}')).toBe('payroll:VIEW: ALL · owners: a, b');
    expect(summariseState(null)).toBe('');
    expect(summariseState('not json')).toBe('not json');
  });
});

describe('owner-only page', () => {
  const perms = (accountOwner: boolean): MyPermissionsResponse =>
    ({ primaryRole: 'SUPER_ADMIN', roles: ['SUPER_ADMIN'], permissions: { roles: { CONFIGURE: ['ALL'] } }, accountOwner });

  it('Account Governance opens only for an Account Owner, whatever their permissions', () => {
    expect(isOwnerOnlyPath('/governance')).toBe(true);
    expect(isOwnerOnlyPath('/governance-x')).toBe(false);
    expect(canAccessPath('/governance', perms(false), { routes: [] })).toBe(false);
    expect(canAccessPath('/governance', perms(true), { routes: [] })).toBe(true);
    expect(canAccessPath('/governance', null, { routes: [] })).toBe(false);
  });
});
