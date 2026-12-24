/** Formatting of audit-log values, shared by the audit table and its detail popup (kept in a .ts file so it can be unit-tested). */

export function fmtDateTime(iso: string): string {
  const d = new Date(iso);
  return d.toLocaleString(undefined, { year: 'numeric', month: 'short', day: '2-digit', hour: '2-digit', minute: '2-digit' });
}

/** Text that comes from the server can contain long dashes or arrows; show plain wording instead. */
export function plain(text: string): string {
  return text.replace(/\s*[→]\s*/g, ' to ').replace(/\s*[—–]\s*/g, ' - ').replace(/^\s*-\s*$/, '-');
}

/** The affected person as "NF-00001 - Name": employee number first, then the name. Just the name when there is no number. */
export function affectedPersonText(code: string | null | undefined, name: string | null | undefined): string {
  const n = (name ?? '').trim();
  const c = (code ?? '').trim();
  if (!n || n === '—' || n === '-') return c || '-';
  return c ? `${c} - ${plain(n)}` : plain(n);
}

/** The role a role-level entry is about ("Role: Sales Lead" from the server), or null for an entry about a person. */
export function affectedRoleName(targetLabel: string | null | undefined): string | null {
  const m = /^Role: (.+)$/.exec((targetLabel ?? '').trim());
  return m ? m[1] : null;
}

export function fmtValue(v: unknown): string {
  if (v === null || v === undefined || v === '') return '-';
  if (typeof v === 'boolean') return v ? 'Yes' : 'No';
  return plain(String(v));
}

// "effectiveFrom" always means "the point this configuration starts governing behavior from" —
// a previous version's own effective date isn't a "before" state worth comparing against (it's
// simply when the SUPERSEDED version took effect, not something this change moved from), so this
// renders just the new date rather than the generic key's "before → after" arrow. Formatted like
// the Timestamp row above rather than left as the raw "2026-10-01T00:00:00" the backend sends.
export function fmtSnapshotValue(key: string, beforeVal: unknown, afterVal: unknown): string {
  if (key === 'effectiveFrom') {
    const raw = afterVal ?? beforeVal;
    return typeof raw === 'string' ? fmtDateTime(raw) : fmtValue(raw);
  }
  // A field only the new state has (e.g. the reason of a leave balance adjustment, or any field of a
  // newly created record) is information about this change, not a value that changed: show it alone,
  // not as "- to <value>".
  if (beforeVal === undefined) return fmtValue(afterVal);
  return `${fmtValue(beforeVal)} to ${fmtValue(afterVal)}`;
}
