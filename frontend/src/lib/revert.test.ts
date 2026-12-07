import { describe, expect, it } from 'vitest';
import {
  ALL_REVERT_MODULES, actionableTargets, canRevert, canViewReversals, formatValue, operationLabel, revertAuthority,
  revertVerb, statusLabel,
} from './revert';
import type { MyPermissionsResponse } from '../api/me';
import type { OperationView } from '../api/revert';

const perms = (permissions: MyPermissionsResponse['permissions']): MyPermissionsResponse =>
  ({ primaryRole: 'HR_ADMIN', roles: ['HR_ADMIN'], permissions });

const op = (targetId: string, o: Partial<OperationView> = {}): OperationView => ({
  id: 'op-' + targetId, module: 'expenses', operationType: 'EXPENSE_DECISION', targetType: 'EXPENSE_CLAIM', targetId,
  summary: null, performedAt: '2026-12-07T10:00:00Z', actorId: null, actorName: null, subjectUserId: null, subjectName: null,
  status: 'ACTIVE', revertable: true, redoable: false, unavailableReason: null, ...o,
});

describe('revert permissions', () => {
  it('maps every module to <module>:REVERT:ALL', () => {
    expect(ALL_REVERT_MODULES).toHaveLength(8);
    expect(revertAuthority('approvals')).toBe('approvals:REVERT:ALL');
  });

  it('needs REVERT itself — EDIT, DELETE or APPROVE never imply it', () => {
    const hr = perms({ leave: { EDIT: ['ALL'], DELETE: ['ALL'], APPROVE: ['ALL'] } });
    expect(canRevert(hr, 'leave')).toBe(false);
    expect(canRevert(perms({ leave: { REVERT: ['ALL'] } }), 'leave')).toBe(true);
    expect(canRevert(null, 'leave')).toBe(false);
  });

  it('opens the Reversals history to audit-security viewers or any REVERT holder', () => {
    expect(canViewReversals(perms({ audit_security: { VIEW: ['ALL'] } }))).toBe(true);
    expect(canViewReversals(perms({ documents: { REVERT: ['ALL'] } }))).toBe(true);
    expect(canViewReversals(perms({ documents: { EDIT: ['ALL'] } }))).toBe(false);
  });
});

describe('labels', () => {
  it('names known operations and humanizes unknown ones', () => {
    expect(operationLabel('POLICY_ARCHIVED')).toBe('Policy deleted (archived)');
    expect(operationLabel('SOMETHING_NEW')).toBe('Something new');
    expect(operationLabel(null)).toBe('Operation');
  });

  it('calls the approvals action a recall', () => {
    expect(revertVerb('approvals')).toBe('Recall to Pending');
    expect(revertVerb('leave')).toBe('Revert');
  });

  it('describes the operation status', () => {
    expect(statusLabel({ status: 'ACTIVE', redoable: false })).toBe('In effect');
    expect(statusLabel({ status: 'REVERTED', redoable: true })).toBe('Reverted (redo available)');
    expect(statusLabel({ status: 'REVERTED', redoable: false })).toBe('Reverted');
    expect(statusLabel({ status: 'REDONE', redoable: false })).toBe('Redone');
  });
});

describe('formatValue', () => {
  it('formats blanks, flags, codes and ids', () => {
    expect(formatValue(null)).toBe('—');
    expect(formatValue('')).toBe('—');
    expect(formatValue(true)).toBe('Yes');
    expect(formatValue(false)).toBe('No');
    expect(formatValue(2.5)).toBe('2.5');
    expect(formatValue('PENDING_VERIFICATION')).toBe('Pending verification');
    expect(formatValue('3de454b9-deeb-444c-9d22-bb21aedd4807')).toBe('ID …dd4807');
    expect(formatValue('Maya Manager')).toBe('Maya Manager');
  });

  it('formats times and dates for reading', () => {
    expect(formatValue('2026-12-04T10:15:30.123Z')).not.toContain('T10');
    expect(formatValue('2026-12-04')).not.toBe('2026-12-04');
  });
});

describe('actionableTargets', () => {
  it('marks records with something to revert or redo now', () => {
    const t = actionableTargets([
      op('a'), op('b', { status: 'REVERTED', revertable: false, redoable: true }),
      op('c', { status: 'REDONE', revertable: false }), op('d', { revertable: false, unavailableReason: 'x' }),
    ]);
    expect([...t].sort()).toEqual(['a', 'b']);
  });
});
