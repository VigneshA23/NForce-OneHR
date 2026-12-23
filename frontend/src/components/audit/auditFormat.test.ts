import { describe, expect, it } from 'vitest';
import { affectedPersonText, affectedRoleName, fmtSnapshotValue, plain } from './auditFormat';

describe('fmtSnapshotValue', () => {
  it('shows a changed value as "before to after"', () => {
    expect(fmtSnapshotValue('entitlementDays', 6, 10)).toBe('6 to 10');
  });

  it('shows a field that only the new state has on its own, without a "- to" prefix', () => {
    expect(fmtSnapshotValue('reason', undefined, 'Opening balance upload: Carry-forward correction from legacy system'))
      .toBe('Opening balance upload: Carry-forward correction from legacy system');
  });

  it('still shows a value set from empty as "- to value"', () => {
    expect(fmtSnapshotValue('comment', null, 'Approved')).toBe('- to Approved');
  });

  it('shows a removed field as "value to -"', () => {
    expect(fmtSnapshotValue('name', 'Interns', undefined)).toBe('Interns to -');
  });
});

describe('plain', () => {
  it('turns the backend\'s "no affected user" dash into a plain dash', () => {
    expect(plain('—')).toBe('-');
  });
});

describe('affectedPersonText', () => {
  it('shows the employee number then the name', () => {
    expect(affectedPersonText('NF-00012', 'Neha Joshi')).toBe('NF-00012 - Neha Joshi');
  });
  it('falls back to the name, or a dash, never an id', () => {
    expect(affectedPersonText(null, 'Neha Joshi')).toBe('Neha Joshi');
    expect(affectedPersonText('', '—')).toBe('-');
  });
});

describe('affectedRoleName', () => {
  it('reads the role out of a role-level entry\'s label', () => {
    expect(affectedRoleName('Role: Sales Lead')).toBe('Sales Lead');
  });
  it('is null for an entry about a person, or with no label', () => {
    expect(affectedRoleName('Asha Rao')).toBeNull();
    expect(affectedRoleName('—')).toBeNull();
    expect(affectedRoleName(null)).toBeNull();
  });
});
