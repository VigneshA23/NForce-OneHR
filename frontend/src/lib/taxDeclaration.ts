import type { DeclItem, DeclOverview } from '../api/myTax';

/** Whether an upload is accepted: the window only matters while proofs are required (same rule as the server). */
export const proofUploadOpen = (d: Pick<DeclOverview, 'proofWindow' | 'proofsRequired'>) =>
  d.proofWindow.open || d.proofsRequired === false;

/** The monthly cut-off never closes the window; it only decides which month an entry starts to count from. */
export const monthlyCutoffNote = (cutoffDay: number | undefined) =>
  cutoffDay ? `Entries made after day ${cutoffDay} of a month count from the next month's TDS.` : undefined;

/** What the reviewer wrote when deciding a late declaration or a change. Nothing while a decision is still awaited. */
export function approvalNote(i: Pick<DeclItem, 'approvalStatus' | 'approvalComment'>): string | null {
  const comment = i.approvalComment?.trim();
  if (!comment || i.approvalStatus === 'PENDING' || i.approvalStatus === 'CHANGE_PENDING') return null;
  return `Reviewer's comment: "${comment}"`;
}
