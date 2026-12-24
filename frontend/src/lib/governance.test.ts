import { describe, expect, it } from 'vitest';
import {
  changedDetails, coverageSummary, coversEverything, deletionImpact, describeChange, diffDetails, diffRules, draftProblem, eventLabel,
  grantsEnding, indexAreas, scopeLabel, scopesBetween, summariseState, withinCoverage, type FenceDraft,
} from './governance';
import { canAccessPath, isOwnerOnlyPath } from './access';
import type { AreaNode, GrantView, RuleView } from '../api/governance';
import type { MyPermissionsResponse } from '../api/me';

const rule = (module: string, action: string, saMaxScope: RuleView['saMaxScope']): RuleView =>
  ({ module, moduleName: module === 'payroll' ? 'Payroll' : module, action, saMaxScope, minScope: 'ALL', maxScope: 'ALL', withinCoverage: true });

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
    expect(summariseState('{}')).toBe('none');
    expect(summariseState('{"reason":"x"}')).toBe('none');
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

describe('fence coverage (V366)', () => {
  const tree: AreaNode[] = [
    { code: 'mod.payroll', name: 'Payroll & Compensation', children: [
      { code: 'payroll', name: 'Payroll', children: [] }, { code: 'compensation', name: 'Compensation Bands', children: [] }] },
    { code: 'mod.talent', name: 'Talent & Performance', children: [{ code: 'kudos', name: 'Kudos', children: [] }] },
  ];
  const names = indexAreas(tree);

  it('matches a permission by its node or any ancestor, and by action type', () => {
    expect(withinCoverage(['mod.payroll'], [], ['mod.payroll', 'payroll'], 'CONFIGURE')).toBe(true);
    expect(withinCoverage(['mod.payroll'], [], ['mod.talent', 'kudos'], 'CREATE')).toBe(false);
    expect(withinCoverage(['payroll'], [], ['mod.payroll', 'compensation'], 'EDIT')).toBe(false);
    expect(withinCoverage([], ['REVERT'], ['mod.leave', 'leave'], 'REVERT')).toBe(true);
    expect(withinCoverage([], ['REVERT'], ['mod.leave', 'leave'], 'APPROVE')).toBe(false);
  });

  it('refuses a fence about everything, and names what a fence covers', () => {
    expect(coversEverything([], [])).toBe(true);
    expect(coversEverything(['mod.payroll'], [])).toBe(false);
    expect(coverageSummary(['mod.payroll'], [], names)).toBe('Payroll & Compensation · any action');
    expect(coverageSummary([], ['REVERT'], names)).toBe('Every area · Revert only');
  });

  const draft = (over: Partial<FenceDraft> = {}): FenceDraft => ({ name: 'Payroll', description: '', areas: ['mod.payroll'], actions: [], ...over });

  it('validates the settings', () => {
    expect(draftProblem(draft())).toBeNull();
    expect(draftProblem(draft({ name: 'ab' }))).toMatch(/name/);
    expect(draftProblem(draft({ areas: [] }))).toMatch(/areas/);
  });

  it('diffs only what changed, for the confirmation and the API', () => {
    expect(diffDetails(draft(), draft(), names)).toEqual([]);
    expect(changedDetails(draft(), draft())).toEqual({});
    const after = draft({ name: 'Pay data ', areas: ['mod.payroll', 'mod.talent'] });
    expect(diffDetails(draft(), after, names)).toEqual([
      'Name: Payroll → Pay data',
      'Covers: Payroll & Compensation · any action → Payroll & Compensation, Talent & Performance · any action',
    ]);
    expect(changedDetails(draft(), after)).toEqual({ name: 'Pay data', areas: ['mod.payroll', 'mod.talent'] });
  });

  const grant = (id: string, module: string, action: string): GrantView => ({
    id, userId: id, userName: id, userEmail: `${id}@x.com`, module, moduleName: module, action, maxScope: 'ALL', reason: 'r',
    grantedBy: null, grantedByName: null, grantedAt: '2026-12-17T00:00:00Z',
  });

  it('lists the exemptions and delegations that end with an un-fenced permission', () => {
    const fence = { exemptions: [grant('a', 'payroll', 'VIEW')], delegations: [grant('b', 'payroll', 'CONFIGURE')] };
    expect(grantsEnding(fence, new Set(['payroll:VIEW', 'payroll:CONFIGURE']))).toEqual({ exemptions: [], delegations: [] });
    expect(grantsEnding(fence, new Set(['payroll:VIEW'])).delegations.map(g => g.id)).toEqual(['b']);
    expect(grantsEnding(fence, new Set()).exemptions.map(g => g.id)).toEqual(['a']);
  });

  it('says what deleting a fence gives Super Admins back', () => {
    expect(deletionImpact({ rules: [rule('payroll', 'VIEW', null), rule('payroll', 'CONFIGURE', 'ALL'), rule('leave', 'ADJUST', 'TEAM')] }))
      .toEqual([{ label: 'Payroll · VIEW', was: 'Not allowed' }, { label: 'leave · ADJUST', was: 'Own team' }]);
  });

  it('labels the new history events and summarises a deleted fence', () => {
    expect(eventLabel('GOVERNANCE_FENCE_CREATED')).toBe('Fence created');
    expect(eventLabel('GOVERNANCE_FENCE_DELETED')).toBe('Fence deleted');
    expect(summariseState('{"name":"Payroll","areas":["ALL_AREAS"],"actions":["REVERT"],"rules":{"leave:REVERT":"NOT_ALLOWED"}}'))
      .toBe('name: Payroll · areas: every area · actions: REVERT · rules: leave:REVERT not allowed');
  });
});
