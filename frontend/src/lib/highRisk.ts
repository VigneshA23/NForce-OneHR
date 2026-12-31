/**
 * High-risk change confirmation (backend V346, HighRiskChangePolicy).
 *
 * A change that touches a HIGH-sensitivity or Account-Owner-fenced permission, the Super Admin role, or any
 * governance setting is refused with 428 HIGH_RISK_CONFIRMATION_REQUIRED until it is re-sent with
 * `confirmHighRisk: true` and a reason. The backend decides what is high-risk; the UI only asks for the reason
 * and re-sends. {@link withHighRiskConfirm} does that for any API call, using the dialog registered by
 * HighRiskConfirmHost (mounted once in the app shell), so screens need no per-call handling.
 */

export const HIGH_RISK_CODE = 'HIGH_RISK_CONFIRMATION_REQUIRED';
export const MIN_REASON = 10;
export const MAX_REASON = 500;

export type HighRiskKind = 'FENCED' | 'HIGH_SENSITIVITY' | 'SUPER_ADMIN' | 'GOVERNANCE' | string;

export interface HighRiskItem {
  key: string;
  label: string;
  kind: HighRiskKind;
}

/** What a confirmed re-send adds to the request (body fields, or query params for DELETE endpoints). */
export interface HighRiskConfirmation {
  reason: string;
  confirmHighRisk: true;
}

export class HighRiskConfirmationError extends Error {
  readonly items: HighRiskItem[];
  constructor(message: string, items: HighRiskItem[]) {
    super(message);
    this.name = 'HighRiskConfirmationError';
    this.items = items;
  }
}

/** The person closed the confirmation dialog: nothing was saved. */
export class HighRiskCancelledError extends Error {
  constructor() {
    super('Change cancelled — nothing was saved.');
    this.name = 'HighRiskCancelledError';
  }
}

/** The 428 error a response represents, or null. `body` is the parsed JSON body (or null). */
export function highRiskErrorFrom(status: number, body: unknown): HighRiskConfirmationError | null {
  if (status !== 428 || !body || typeof body !== 'object') return null;
  const b = body as { code?: unknown; message?: unknown; items?: unknown };
  if (b.code !== HIGH_RISK_CODE) return null;
  const items = Array.isArray(b.items)
    ? b.items.filter((i): i is HighRiskItem => !!i && typeof i === 'object' && typeof (i as HighRiskItem).key === 'string')
    : [];
  return new HighRiskConfirmationError(typeof b.message === 'string' ? b.message : 'This change needs confirmation.', items);
}

/** Why `reason` can't be sent yet, or null when it is acceptable (the backend re-checks). */
export function reasonProblem(reason: string): string | null {
  const r = reason.trim();
  if (r.length < MIN_REASON) return `Give a reason of at least ${MIN_REASON} characters.`;
  if (r.length > MAX_REASON) return `The reason can be at most ${MAX_REASON} characters.`;
  return null;
}

export function kindLabel(kind: HighRiskKind): string {
  switch (kind) {
    case 'FENCED': return 'Fenced by Account Owner';
    case 'HIGH_SENSITIVITY': return 'High sensitivity';
    case 'SUPER_ADMIN': return 'Super Admin role';
    case 'GOVERNANCE': return 'Governance';
    default: return kind;
  }
}

/** Shows the confirmation dialog; resolves with the reason, or null if the person cancelled. */
export type HighRiskPrompt = (items: HighRiskItem[], message: string, initialReason?: string) => Promise<string | null>;

let registeredPrompt: HighRiskPrompt | null = null;

/** Called by HighRiskConfirmHost on mount (and with null on unmount). */
export function registerHighRiskPrompt(prompt: HighRiskPrompt | null): void {
  registeredPrompt = prompt;
}

/**
 * Runs `call`; if the backend answers 428, asks for a reason and runs it once more with the confirmation.
 * Without a registered dialog the 428 error is passed on unchanged, so nothing is ever confirmed silently.
 */
export async function withHighRiskConfirm<T>(
  call: (confirmation?: HighRiskConfirmation) => Promise<T>,
  options: { prompt?: HighRiskPrompt; initialReason?: string } = {},
): Promise<T> {
  try {
    return await call();
  } catch (e) {
    if (!(e instanceof HighRiskConfirmationError)) throw e;
    const prompt = options.prompt ?? registeredPrompt;
    if (!prompt) throw e;
    const reason = await prompt(e.items, e.message, options.initialReason);
    if (reason == null) throw new HighRiskCancelledError();
    return call({ reason: reason.trim(), confirmHighRisk: true });
  }
}

/** Query-string form of a confirmation, for endpoints without a body (DELETE). Starts with '&'. */
export function confirmationQuery(confirmation?: HighRiskConfirmation): string {
  if (!confirmation) return '';
  return `&reason=${encodeURIComponent(confirmation.reason)}&confirmHighRisk=true`;
}
