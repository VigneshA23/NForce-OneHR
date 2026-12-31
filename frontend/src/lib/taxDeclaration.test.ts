import { describe, expect, it } from 'vitest';
import { approvalNote, monthlyCutoffNote, proofUploadOpen } from './taxDeclaration';

const closed = { kind: 'PROOF', open: false, opensOn: null, closesOn: null, monthly: false };

describe('tax declaration page', () => {
  it('offers a late proof upload when proofs are not required, because the server accepts it', () => {
    expect(proofUploadOpen({ proofWindow: closed, proofsRequired: false })).toBe(true);
    expect(proofUploadOpen({ proofWindow: closed, proofsRequired: true })).toBe(false);
    expect(proofUploadOpen({ proofWindow: { ...closed, open: true }, proofsRequired: true })).toBe(true);
  });
  it('shows why a declaration was rejected, and nothing while it is waiting', () => {
    expect(approvalNote({ approvalStatus: 'REJECTED', approvalComment: 'No receipt' })).toBe('Reviewer\'s comment: "No receipt"');
    expect(approvalNote({ approvalStatus: 'APPROVED', approvalComment: 'Change refused' })).toContain('Change refused');
    expect(approvalNote({ approvalStatus: 'CHANGE_PENDING', approvalComment: 'old' })).toBeNull();
    expect(approvalNote({ approvalStatus: 'REJECTED', approvalComment: null })).toBeNull();
  });
  it('states the cut-off day from the settings', () => {
    expect(monthlyCutoffNote(15)).toContain('after day 15');
    expect(monthlyCutoffNote(undefined)).toBeUndefined();
  });
});
