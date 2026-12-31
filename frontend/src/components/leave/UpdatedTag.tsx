import { PencilLine } from 'lucide-react';
import './updatedTag.css';

/**
 * The "Updated" tag beside a leave request's Submitted date: the employee changed the request while it was
 * pending, and the date shown is the date of that change. The original submission date is in the tooltip.
 */
export function UpdatedTag({ submittedOn }: { submittedOn: string }) {
  return (
    <span className="nf-updated-tag" title={`Changed by the employee after it was first submitted on ${submittedOn}`}>
      <PencilLine size={10} aria-hidden="true" /> Updated
    </span>
  );
}

/** The date a request list shows as "Submitted": the latest edit when there is one, else the submission. */
export function latestSubmitted(item: { createdAt: string; editedAt?: string | null }): string {
  return item.editedAt ?? item.createdAt;
}
