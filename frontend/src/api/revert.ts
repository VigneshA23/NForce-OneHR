import { API_ORIGIN } from './config';

const BASE = `${API_ORIGIN}/api/reverts`;

/**
 * HR Revert / Undo (backend RevertController). Every call needs `<module>:REVERT:ALL` on the server, which also
 * repeats every check (reason, own-record block, conflicts, payroll locks); nothing here is a security boundary.
 */

export type RevertModule =
  | 'leave' | 'approvals' | 'attendance' | 'penalization' | 'expenses' | 'employees' | 'documents' | 'policies';

export type RevertKind = 'REVERT' | 'REDO';

export interface OperationView {
  id: string; module: RevertModule; operationType: string; targetType: string; targetId: string;
  summary: string | null; performedAt: string; actorId: string | null; actorName: string | null;
  subjectUserId: string | null; subjectName: string | null;
  status: 'ACTIVE' | 'REVERTED' | 'REDONE';
  revertable: boolean; redoable: boolean; unavailableReason: string | null;
}

export interface Change { field: string; label: string; current: unknown; restored: unknown; }

export interface PreviewView {
  operationId: string; kind: RevertKind; summary: string | null; eligible: boolean; blockers: string[];
  changes: Change[]; notes: string[]; redoAvailableAfter: boolean; notifies: string[]; stateHash: string;
}

export interface ResultView { transactionId: string; operationId: string; operationStatus: string; redoAvailable: boolean; }

export interface TransactionView {
  id: string; operationId: string; module: RevertModule | null; operationType: string | null; summary: string | null;
  kind: RevertKind; actorId: string | null; actorName: string | null; reason: string; createdAt: string;
  subjectUserId: string | null; subjectName: string | null;
  stateBefore: Record<string, unknown> | null; stateAfter: Record<string, unknown> | null; redoAvailable: boolean;
}

export interface HistoryView {
  original: OperationView; before: Record<string, unknown> | null; after: Record<string, unknown> | null;
  transactions: TransactionView[];
}

export interface Page<T> { content: T[]; page: number; size: number; totalElements: number; totalPages: number; }

/** A failed call, with the HTTP status so a 409 (record changed / blocked) can be told apart. */
export class RevertApiError extends Error {
  readonly status: number;
  constructor(message: string, status: number) {
    super(message);
    this.status = status;
  }
}

function headers(token: string) {
  return { 'Content-Type': 'application/json', Authorization: `Bearer ${token}` };
}

async function handle<T>(res: Response): Promise<T> {
  let body: unknown = null;
  try { body = await res.json(); } catch { /* empty body */ }
  if (!res.ok) {
    const message = (body as { message?: string } | null)?.message
      ?? (res.status === 403 ? "You don't have permission to do this." : `Request failed (${res.status})`);
    throw new RevertApiError(message, res.status);
  }
  return body as T;
}

const get = <T,>(path: string, token: string) => fetch(`${BASE}${path}`, { headers: headers(token) }).then(handle<T>);

/** Several records' operations, in chunks so the query string stays short. */
async function operationsFor(module: RevertModule, targetType: string, targetIds: string[], token: string): Promise<OperationView[]> {
  const ids = [...new Set(targetIds.filter(Boolean))];
  const out: OperationView[] = [];
  for (let i = 0; i < ids.length; i += 80) {
    const q = new URLSearchParams({ targetType });
    ids.slice(i, i + 80).forEach(id => q.append('targetIds', id));
    out.push(...await get<OperationView[]>(`/${module}/operations?${q}`, token));
  }
  return out;
}

export const revertApi = {
  operations: (module: RevertModule, targetType: string, targetId: string, token: string) =>
    get<OperationView[]>(`/${module}/operations?${new URLSearchParams({ targetType, targetId })}`, token),
  operationsFor,
  recent: (module: RevertModule, token: string, days = 30) => get<OperationView[]>(`/${module}/recent?days=${days}`, token),
  preview: (module: RevertModule, operationId: string, kind: RevertKind, token: string) =>
    get<PreviewView>(`/${module}/operations/${operationId}/preview?kind=${kind}`, token),
  act: (module: RevertModule, operationId: string, kind: RevertKind, reason: string, stateHash: string, token: string) =>
    fetch(`${BASE}/${module}/operations/${operationId}/${kind === 'REVERT' ? 'revert' : 'redo'}`, {
      method: 'POST', headers: headers(token), body: JSON.stringify({ reason, stateHash }),
    }).then(handle<ResultView>),
  history: (module: RevertModule, operationId: string, token: string) =>
    get<HistoryView>(`/${module}/operations/${operationId}/history`, token),
  search: (token: string, filter: { module?: string; from?: string; to?: string; page?: number; size?: number } = {}) => {
    const q = new URLSearchParams();
    if (filter.module) q.set('module', filter.module);
    if (filter.from) q.set('from', filter.from);
    if (filter.to) q.set('to', filter.to);
    q.set('page', String(filter.page ?? 0));
    q.set('size', String(filter.size ?? 25));
    return get<Page<TransactionView>>(`?${q}`, token);
  },
  /** Approval Center "Decided": decisions that can still be recalled to Pending (approvals:REVERT:ALL). */
  decided: (token: string, days = 30) =>
    fetch(`${API_ORIGIN}/api/approvals/decided?days=${days}`, { headers: headers(token) }).then(handle<OperationView[]>),
};
