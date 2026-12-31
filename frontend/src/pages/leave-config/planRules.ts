/**
 * LV-01 plan editor logic, kept free of React so it can be unit tested: a plan version's type rules as
 * editable form rows (one per catalogue type, included or not), validation, and the request payload.
 */
import type {
  CarryForwardPriority, CreditFrequency, CreditTiming, EligibilityConfig, EntitlementMode, LeaveRuleSummary, LeaveType, PlanRuleLimits,
  LeavePreview, PlanProration, PlanTypeRule, PlanTypeRulePayload, PlanYearEndSettings, SandwichAppliesTo,
} from '../../api/leave';

export const EMPTY_RULE_ELIGIBILITY: EligibilityConfig = {
  genders: [], departmentIds: [], locationIds: [], employmentTypes: [], includeEmployeeIds: [], excludeEmployeeIds: [],
  maritalStatuses: [], grades: [], minTenureMonths: null, allowedDuringProbation: true,
};

export interface RuleForm {
  leaveTypeId: string;
  included: boolean;
  days: string;
  creditFrequency: CreditFrequency;
  carryForwardEnabled: boolean;
  carryForwardMaxDays: string;
  carryForwardExpiryMonths: string;
  carryForwardPriority: CarryForwardPriority;
  eligibility: EligibilityConfig;
  limits: LimitsForm;
  accrual: AccrualForm;
  yearEnd: YearEndForm;
}

/** LV-05 year-end settings as typed in the editor ('' = none). */
export interface YearEndForm {
  carryForwardMaxPercent: string;
  /** A fixed expiry date in the next year: month '1'-'12' and day, or both ''. */
  expiryMonth: string;
  expiryDay: string;
  encashEnabled: boolean;
  encashMaxDays: string;
  encashBasis: PlanYearEndSettings['encashBasis'];
  encashDivisor: '26' | '30';
}

export const DEFAULT_YEAR_END: YearEndForm = {
  carryForwardMaxPercent: '', expiryMonth: '', expiryDay: '', encashEnabled: false, encashMaxDays: '', encashBasis: 'BASIC', encashDivisor: '30',
};

function yearEndForm(y: PlanYearEndSettings | null | undefined): YearEndForm {
  if (!y) return DEFAULT_YEAR_END;
  return {
    carryForwardMaxPercent: str(y.carryForwardMaxPercent), expiryMonth: str(y.carryForwardExpiryMonth), expiryDay: str(y.carryForwardExpiryDay),
    encashEnabled: y.encashEnabled, encashMaxDays: str(y.encashMaxDays), encashBasis: y.encashBasis ?? 'BASIC',
    encashDivisor: y.encashDivisor === 26 ? '26' : '30',
  };
}

/** LV-03 crediting timing and pause limits as typed in the editor ('' = never paused). */
export interface AccrualForm {
  timing: CreditTiming;
  pauseLopOverDays: string;
  pauseUnpaidOverDays: string;
}

export const DEFAULT_ACCRUAL: AccrualForm = { timing: 'START', pauseLopOverDays: '', pauseUnpaidOverDays: '' };

/**
 * The file types an attachment rule can allow, as categories of extensions. Ticking none means any file. The server
 * accepts exactly these extensions (LeavePlanService.ATTACHMENT_EXTENSIONS).
 */
export const ATTACHMENT_FILE_TYPES = [
  { key: 'PDF', label: 'PDF', exts: ['pdf'] },
  { key: 'WORD', label: 'Word documents', exts: ['doc', 'docx'] },
  { key: 'IMAGE', label: 'Images', exts: ['jpg', 'jpeg', 'png'] },
  { key: 'EXCEL', label: 'Excel sheets', exts: ['xls', 'xlsx'] },
] as const;
export type AttachmentFileType = typeof ATTACHMENT_FILE_TYPES[number]['key'];

/** Every attachment is limited to this size; plans can't change it. */
export const ATTACHMENT_MAX_MB = 10;

/** The categories a stored extension list covers ("pdf,jpg" -> PDF, Images); unknown extensions are dropped. */
export function fileTypesOf(csv: string | null | undefined): AttachmentFileType[] {
  const exts = new Set((csv ?? '').split(',').map(e => e.trim().toLowerCase().replace(/^\./, '')).filter(Boolean));
  return ATTACHMENT_FILE_TYPES.filter(c => c.exts.some(e => exts.has(e))).map(c => c.key);
}

/** The extension list to store for the ticked categories, in catalogue order; null = any file. */
export function extensionsOf(types: AttachmentFileType[]): string | null {
  const exts = ATTACHMENT_FILE_TYPES.filter(c => types.includes(c.key)).flatMap(c => [...c.exts]);
  return exts.length ? exts.join(',') : null;
}

/** LV-02 request rules as typed in the editor ('' = no limit). */
export interface LimitsForm {
  entitlementMode: EntitlementMode;
  minDaysPerRequest: string;
  maxDaysPerRequest: string;
  maxRequestsPerMonth: string;
  maxConsecutiveDays: string;
  noticeDays: string;
  noticeAppliesOverDays: string;
  allowHalfDay: boolean;
  allowHourly: boolean;
  minHours: string;
  attachmentRequiredOverDays: string;
  /** Allowed file types; none ticked = any file. */
  attachmentFileTypes: AttachmentFileType[];
  notNextToTypeIds: string[];
  sandwichEnabled: boolean;
  sandwichAppliesTo: SandwichAppliesTo;
  sandwichMinDays: string;
  sandwichAcrossRequests: boolean;
  backdateWindowDays: string;
  /** "Below zero up to": days of the year's credits still to come that may be taken in advance ('' = not allowed). */
  negativeBalanceLimitDays: string;
}

export const EMPTY_LIMITS: LimitsForm = {
  entitlementMode: 'QUOTA', minDaysPerRequest: '', maxDaysPerRequest: '', maxRequestsPerMonth: '',
  maxConsecutiveDays: '', noticeDays: '', noticeAppliesOverDays: '', allowHalfDay: true, allowHourly: false, minHours: '',
  attachmentRequiredOverDays: '', attachmentFileTypes: [], notNextToTypeIds: [],
  sandwichEnabled: false, sandwichAppliesTo: 'BOTH', sandwichMinDays: '', sandwichAcrossRequests: false,
  backdateWindowDays: '', negativeBalanceLimitDays: '',
};

function limitsForm(l: PlanRuleLimits | null | undefined): LimitsForm {
  if (!l) return EMPTY_LIMITS;
  return {
    entitlementMode: l.entitlementMode ?? 'QUOTA',
    minDaysPerRequest: str(l.minDaysPerRequest), maxDaysPerRequest: str(l.maxDaysPerRequest),
    maxRequestsPerMonth: str(l.maxRequestsPerMonth),
    maxConsecutiveDays: str(l.maxConsecutiveDays), noticeDays: str(l.noticeDays), noticeAppliesOverDays: str(l.noticeAppliesOverDays),
    allowHalfDay: l.allowHalfDay, allowHourly: l.allowHourly, minHours: str(l.minHours),
    attachmentRequiredOverDays: str(l.attachmentRequiredOverDays), attachmentFileTypes: fileTypesOf(l.attachmentAllowedTypes),
    notNextToTypeIds: l.notNextToTypeIds ?? [],
    sandwichEnabled: l.sandwichEnabled ?? false, sandwichAppliesTo: l.sandwichAppliesTo ?? 'BOTH',
    sandwichMinDays: str(l.sandwichMinDays), sandwichAcrossRequests: l.sandwichAcrossRequests ?? false,
    backdateWindowDays: l.backdateWindowDays ? String(l.backdateWindowDays) : '',
    negativeBalanceLimitDays: l.negativeBalanceLimitDays ? String(Number(l.negativeBalanceLimitDays)) : '',
  };
}

const str = (n: number | null | undefined) => (n == null ? '' : String(Number(n)));

/** One row per catalogue type: the plan's rule where it has one, otherwise a not-included row with sensible prefills. */
export function formsFor(types: LeaveType[], rules: PlanTypeRule[]): RuleForm[] {
  const byType = new Map(rules.map(r => [r.leaveTypeId, r]));
  return types
    .filter(t => t.active || byType.has(t.id))
    .map(t => {
      const r = byType.get(t.id);
      if (r) {
        return {
          leaveTypeId: t.id, included: true, days: str(r.days), creditFrequency: r.creditFrequency ?? 'YEARLY',
          carryForwardEnabled: r.carryForwardEnabled, carryForwardMaxDays: str(r.carryForwardMaxDays),
          carryForwardExpiryMonths: str(r.carryForwardExpiryMonths), carryForwardPriority: r.carryForwardPriority,
          eligibility: r.eligibility ?? EMPTY_RULE_ELIGIBILITY, limits: limitsForm(r.limits),
          accrual: r.accrual
            ? { timing: r.accrual.timing ?? 'START', pauseLopOverDays: str(r.accrual.pauseLopOverDays), pauseUnpaidOverDays: str(r.accrual.pauseUnpaidOverDays) }
            : DEFAULT_ACCRUAL,
          yearEnd: yearEndForm(r.yearEnd),
        };
      }
      return {
        leaveTypeId: t.id, included: false, days: t.entitlementBasis === 'PER_OCCURRENCE' ? '182' : '15', creditFrequency: 'MONTHLY',
        carryForwardEnabled: false, carryForwardMaxDays: '', carryForwardExpiryMonths: '', carryForwardPriority: 'CARRY_FORWARD_FIRST',
        eligibility: EMPTY_RULE_ELIGIBILITY, limits: EMPTY_LIMITS, accrual: DEFAULT_ACCRUAL, yearEnd: DEFAULT_YEAR_END,
      };
    });
}

/** The payload for the included rows, or the first problem found (named after the leave type). */
export function toPayload(forms: RuleForm[], types: LeaveType[]): { rules: PlanTypeRulePayload[]; error?: string } {
  const typeById = new Map(types.map(t => [t.id, t]));
  const rules: PlanTypeRulePayload[] = [];
  for (const f of forms) {
    if (!f.included) continue;
    const t = typeById.get(f.leaveTypeId);
    if (!t) continue;
    const paid = t.classification === 'PAID';
    const annual = paid && t.entitlementBasis !== 'PER_OCCURRENCE';
    const daysN = Number(f.days);
    const mode = modeFor(t, f.limits);
    if (paid && mode === 'QUOTA' && (f.days.trim() === '' || isNaN(daysN) || daysN < 0 || daysN > 999)) {
      return { rules: [], error: `${t.name}: days must be between 0 and 999` };
    }
    const cf = annual && f.carryForwardEnabled;
    const maxN = f.carryForwardMaxDays.trim() === '' ? null : Number(f.carryForwardMaxDays);
    const expN = f.carryForwardExpiryMonths.trim() === '' ? null : Number(f.carryForwardExpiryMonths);
    if (cf && maxN != null && (isNaN(maxN) || maxN < 0 || maxN > 999)) {
      return { rules: [], error: `${t.name}: the carry-forward maximum must be between 0 and 999 days` };
    }
    if (cf && expN != null && (!Number.isInteger(expN) || expN < 1 || expN > 24)) {
      return { rules: [], error: `${t.name}: carried-forward days must expire after 1–24 months (or never)` };
    }
    const limits = limitsPayload(t, f.limits, mode);
    if (typeof limits === 'string') return { rules: [], error: limits };
    const advanceError = advanceLimitError(t, limits.negativeBalanceLimitDays ?? null, mode === 'QUOTA' ? daysN : null,
      f.creditFrequency, f.accrual.timing);
    if (advanceError) return { rules: [], error: advanceError };
    if (cf && mode === 'UNLIMITED') return { rules: [], error: `${t.name}: unlimited leave has no balance to carry forward` };
    const lop = num(f.accrual.pauseLopOverDays, `${t.name}: the loss-of-pay pause limit`, 0, 366);
    if (typeof lop === 'string') return { rules: [], error: lop };
    const unpaid = num(f.accrual.pauseUnpaidOverDays, `${t.name}: the unpaid-leave pause limit`, 0, 366);
    if (typeof unpaid === 'string') return { rules: [], error: unpaid };
    const yearEnd = annual && mode !== 'UNLIMITED' ? yearEndPayload(t, f, cf) : null;
    if (typeof yearEnd === 'string') return { rules: [], error: yearEnd };
    rules.push({
      leaveTypeId: t.id,
      days: paid ? (mode === 'QUOTA' ? daysN : 0) : null,
      creditFrequency: annual ? f.creditFrequency : null,
      carryForwardEnabled: cf,
      carryForwardMaxDays: cf ? maxN : null,
      carryForwardExpiryMonths: cf ? expN : null,
      carryForwardPriority: f.carryForwardPriority,
      eligibility: f.eligibility,
      limits,
      accrual: annual ? { timing: f.accrual.timing, pauseLopOverDays: lop, pauseUnpaidOverDays: unpaid } : null,
      yearEnd,
    });
  }
  // A plan with no types would leave its employees nothing to apply for.
  if (!rules.length) return { rules, error: NO_LEAVE_TYPES };
  return { rules };
}

export const NO_LEAVE_TYPES = 'Select at least one leave type for this plan.';

/** A number field: null when blank, within [min, max] (whole numbers when `int`), or an error message. */
function num(v: string, label: string, min: number, max: number, int = false): number | null | string {
  if (v.trim() === '') return null;
  const n = Number(v);
  if (isNaN(n) || n < min || n > max || (int && !Number.isInteger(n))) {
    return `${label} must be ${int ? 'a whole number ' : ''}between ${min} and ${max}`;
  }
  return n;
}

/** 0.5, 1, 1.5, … (positive and a whole number of half hours). */
export function isHalfHourStep(hours: number): boolean {
  return hours > 0 && Number.isInteger(hours * 2);
}

/** 0, 0.25, 0.5, 0.75, 1, … ("below zero" days are in quarter-day steps, like the smallest leave). */
export function isQuarterDayStep(days: number): boolean {
  return Number.isInteger(Math.round(days * 1e6) / 1e6 * 4);
}

/** The largest quarter-day step not above {@code days}: the most "below zero" can be set to. */
export function quarterDayFloor(days: number): number {
  return Math.floor(days * 4 + 1e-9) / 4;
}

type NumericLimit ='minDaysPerRequest' | 'maxDaysPerRequest' | 'maxRequestsPerMonth' | 'maxConsecutiveDays'
  | 'noticeDays' | 'noticeAppliesOverDays' | 'minHours' | 'attachmentRequiredOverDays' | 'sandwichMinDays'
  | 'backdateWindowDays' | 'negativeBalanceLimitDays';

/** The limits payload for one type, or the first problem. Mirrors the server's checks. */
export function limitsPayload(t: LeaveType, f: LimitsForm, mode: EntitlementMode): PlanRuleLimits | string {
  const fields: [NumericLimit, string, number, number, boolean][] = [
    ['minDaysPerRequest', 'minimum days per request', 0.5, 366, false],
    ['maxDaysPerRequest', 'maximum days per request', 0.5, 366, false],
    ['maxRequestsPerMonth', 'requests a month', 1, 31, true],
    ['maxConsecutiveDays', 'days in a row', 0.5, 366, false],
    ['noticeDays', 'notice days', 1, 365, true],
    ['noticeAppliesOverDays', 'notice applies over', 0, 366, false],
    ['minHours', 'minimum hours', 0.5, 23.5, false],
    ['attachmentRequiredOverDays', 'attachment required over', 0, 366, false],
    ['sandwichMinDays', 'sandwich minimum days', 0.5, 366, false],
    ['backdateWindowDays', 'back-dated days', 0, 365, true],
    ['negativeBalanceLimitDays', 'days below zero', 0, 365, false],
  ];
  const out = {} as Record<NumericLimit, number | null>;
  for (const [key, label, min, max, int] of fields) {
    const n = num(f[key], label, min, max, int);
    if (typeof n === 'string') return `${t.name}: ${n}`;
    out[key] = n;
  }
  // Leave by the hour always has a minimum, in 0.5-hour steps (requests are in 0.5-hour steps too).
  if (f.allowHourly && out.minHours == null) {
    return `${t.name}: set the minimum hours when leave by the hour is allowed`;
  }
  if (f.allowHourly && out.minHours != null && !isHalfHourStep(out.minHours)) {
    return `${t.name}: minimum hours must be in steps of 0.5 (e.g. 1, 1.5, 2)`;
  }
  if (out.negativeBalanceLimitDays != null && !isQuarterDayStep(out.negativeBalanceLimitDays)) {
    return `${t.name}: "below zero" days must be in steps of 0.25 (e.g. 0.25, 0.5, 0.75, 1)`;
  }
  if (out.minDaysPerRequest != null && out.maxDaysPerRequest != null && out.minDaysPerRequest > out.maxDaysPerRequest) {
    return `${t.name}: the minimum days per request can't be more than the maximum`;
  }
  if (out.maxDaysPerRequest != null && out.maxConsecutiveDays != null && out.maxConsecutiveDays < out.maxDaysPerRequest) {
    return `${t.name}: the maximum days in a row can't be less than the maximum days per request`;
  }
  if (out.noticeAppliesOverDays != null && out.noticeDays == null) {
    return `${t.name}: set the notice days for "notice applies over" to mean anything`;
  }
  if (out.negativeBalanceLimitDays && (mode !== 'QUOTA' || !negativeBalanceAllowed(t))) {
    return `${t.name}: a negative balance is only possible for regular paid leave with a number of days`;
  }
  return {
    entitlementMode: mode,
    minDaysPerRequest: out.minDaysPerRequest, maxDaysPerRequest: out.maxDaysPerRequest,
    // The yearly cap on requests is gone: the leave year and its balance already limit a year.
    maxRequestsPerMonth: out.maxRequestsPerMonth, maxRequestsPerYear: null,
    maxConsecutiveDays: out.maxConsecutiveDays, noticeDays: out.noticeDays,
    noticeAppliesOverDays: out.noticeDays == null ? null : out.noticeAppliesOverDays,
    allowHalfDay: f.allowHalfDay, allowHourly: f.allowHourly, minHours: f.allowHourly ? out.minHours : null,
    attachmentRequiredOverDays: out.attachmentRequiredOverDays,
    attachmentAllowedTypes: extensionsOf(f.attachmentFileTypes),
    attachmentMaxMb: null, // always ATTACHMENT_MAX_MB
    notNextToTypeIds: f.notNextToTypeIds.filter(id => id !== t.id),
    // Per-occurrence leave (Maternity) counts calendar days, so the sandwich rule never applies to it.
    ...(f.sandwichEnabled && t.entitlementBasis !== 'PER_OCCURRENCE'
      ? { sandwichEnabled: true, sandwichAppliesTo: f.sandwichAppliesTo, sandwichMinDays: out.sandwichMinDays, sandwichAcrossRequests: f.sandwichAcrossRequests }
      : { sandwichEnabled: false, sandwichAppliesTo: 'BOTH' as const, sandwichMinDays: null, sandwichAcrossRequests: false }),
    backdateWindowDays: out.backdateWindowDays ? out.backdateWindowDays : null,
    negativeBalanceLimitDays: out.negativeBalanceLimitDays ? out.negativeBalanceLimitDays : null,
  };
}

/** "All at once": the year's days are credited at the start of the year, so none are left to take in advance. */
export function creditedAllAtOnce(frequency: CreditFrequency, timing: CreditTiming): boolean {
  return frequency === 'YEARLY' && timing !== 'END';
}

const PERIOD_MONTHS: Record<CreditFrequency, number> = { MONTHLY: 1, QUARTERLY: 3, HALF_YEARLY: 6, YEARLY: 12 };

/**
 * The most "below zero" can ever be: the year's credits still to come after the first credit, for an employee there
 * the whole year (the best case). Credited at the start of each period, the first period's share arrives on day one
 * (2-decimal schedule, half up, as LeaveAccrualService#monthShare); credited at the end, all of the year is still to
 * come. Null when the year's days aren't known. Mirrors LeavePlanService#advanceCeiling.
 */
export function advanceCeiling(days: number | null, frequency: CreditFrequency, timing: CreditTiming): number | null {
  if (days == null || !Number.isFinite(days) || days < 0) return null;
  if (timing === 'END') return days;
  // In hundredths so the half-up rounding and the subtraction stay exact.
  const quota = Math.round(days * 100);
  const firstCredit = Math.round((quota * PERIOD_MONTHS[frequency]) / 12 + 1e-9);
  return Math.max(0, quota - firstCredit) / 100;
}

/**
 * "Below zero up to" takes the year's credits still to come in advance: not available when they're all credited at
 * once, and never more than what is still to come after the first credit (mirrors LeavePlanService#validateAdvanceLimit).
 */
export function advanceLimitError(t: LeaveType, limit: number | null, days: number | null, frequency: CreditFrequency,
  timing: CreditTiming): string | null {
  if (!limit) return null;
  if (creditedAllAtOnce(frequency, timing)) {
    return `${t.name}: "below zero" isn't available when the leave is credited all at once`;
  }
  const ceiling = advanceCeiling(days, frequency, timing);
  if (ceiling != null && limit > ceiling) {
    // Shown as the largest quarter-day step allowed: 1.12 still to come means at most 1 can be set.
    return `${t.name}: "below zero" can't be more than ${dayText(quarterDayFloor(ceiling))} (${timing === 'END'
      ? 'the year\'s days, all still to come' : 'the credits still to come after the first credit'})`;
  }
  return null;
}

/** Only regular paid leave (a yearly balance) can go below zero. */
export function negativeBalanceAllowed(t: LeaveType): boolean {
  return t.classification === 'PAID' && (t.entitlementBasis ?? 'ANNUAL') === 'ANNUAL' && t.code !== 'COMP_OFF' && t.code !== 'OPTIONAL_HOLIDAY';
}

const SANDWICH_WHAT: Record<SandwichAppliesTo, string> = {
  BOTH: 'Weekly offs and holidays', WEEK_OFFS: 'Weekly offs', HOLIDAYS: 'Holidays',
};

const plural = (n: number, one: string, many = `${one}s`) => `${n} ${n === 1 ? one : many}`;
const dayText = (n: number) => plural(n, 'day');

/**
 * LV-02: a type's rules as short sentences — the plan editor's collapsed row and the apply form's rules panel
 * both use this. Only rules that restrict something are listed.
 */
export function ruleLines(r: LeaveRuleSummary): string[] {
  const out: string[] = [];
  if (r.entitlementMode === 'UNLIMITED') out.push('Unlimited: nothing is deducted from a balance');
  if (r.entitlementMode === 'EARNED_ONLY') out.push('Only days credited to you (e.g. earned) can be used');
  if (r.minDaysPerRequest != null && r.maxDaysPerRequest != null) out.push(`${r.minDaysPerRequest}–${dayText(r.maxDaysPerRequest)} per request`);
  else if (r.minDaysPerRequest != null) out.push(`At least ${dayText(r.minDaysPerRequest)} per request`);
  else if (r.maxDaysPerRequest != null) out.push(`At most ${dayText(r.maxDaysPerRequest)} per request`);
  if (r.maxRequestsPerMonth != null) out.push(`At most ${plural(r.maxRequestsPerMonth, 'request')} a month`);
  if (r.maxConsecutiveDays != null) out.push(`At most ${dayText(r.maxConsecutiveDays)} in a row`);
  if (r.noticeDays != null) {
    out.push(`Apply ${dayText(r.noticeDays)} ahead${r.noticeAppliesOverDays != null ? ` for more than ${dayText(r.noticeAppliesOverDays)}` : ''}`);
  }
  if (r.backdateWindowDays > 0) out.push(`Can be applied for up to ${dayText(r.backdateWindowDays)} back`);
  if (r.negativeBalanceLimitDays) out.push(`Up to ${dayText(Number(r.negativeBalanceLimitDays))} can be taken in advance (balance below zero)`);
  if (!r.allowHalfDay) out.push('No half days');
  if (r.allowHourly) out.push(`Can be taken by the hour${r.minHours != null ? ` (at least ${plural(r.minHours, 'hour')})` : ''}`);
  if (r.attachmentRequiredOverDays != null) {
    const what = [r.attachmentAllowedTypes.map(e => e.toUpperCase()).join(', '), `max ${ATTACHMENT_MAX_MB} MB`]
      .filter(Boolean).join(', ');
    out.push(`Attachment needed${r.attachmentRequiredOverDays > 0 ? ` over ${dayText(r.attachmentRequiredOverDays)}` : ''}${what ? ` (${what})` : ''}`);
  }
  if (r.notNextTo.length) out.push(`Not next to ${r.notNextTo.join(', ')}`);
  if (r.sandwichEnabled) {
    out.push(`${SANDWICH_WHAT[r.sandwichAppliesTo] ?? SANDWICH_WHAT.BOTH} between leave days count as leave`
      + `${r.sandwichMinDays != null ? ` (leave of ${dayText(r.sandwichMinDays)} or more)` : ''}`
      + `${r.sandwichAcrossRequests ? ', also between separate requests' : ''}`);
  }
  return out;
}

/** The editor's limits as a summary, for {@link ruleLines}. */
export function summaryOf(l: PlanRuleLimits, typeName: (id: string) => string): LeaveRuleSummary {
  return {
    ...l,
    attachmentAllowedTypes: (l.attachmentAllowedTypes ?? '').split(',').filter(Boolean),
    notNextTo: l.notNextToTypeIds.map(typeName),
    hoursPerDay: 8,
    backdateWindowDays: l.backdateWindowDays ?? 0,
  };
}

/** yyyy-mm-dd of a local date (no time-zone shift). */
export function isoDate(d: Date): string {
  const p = (n: number) => String(n).padStart(2, '0');
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())}`;
}

/** The default "effective from" of a change: the 1st of next month. */
export function firstOfNextMonth(today: Date): string {
  return isoDate(new Date(today.getFullYear(), today.getMonth() + 1, 1));
}


/** Days of an hourly request: hours / hours-per-day, to 2 decimals (as the server stores it). */
export function hourlyDays(hours: number, hoursPerDay: number): number {
  return Math.round((hours / hoursPerDay) * 100) / 100;
}

/** The file against the type's allowed extensions and the 10 MB limit; null = fine. Mirrors the server. */
export function attachmentProblem(r: LeaveRuleSummary, typeName: string, fileName: string, sizeBytes: number): string | null {
  const ext = fileName.includes('.') ? fileName.slice(fileName.lastIndexOf('.') + 1).toLowerCase() : '';
  if (r.attachmentAllowedTypes.length && !r.attachmentAllowedTypes.includes(ext)) {
    return `${typeName} attachments must be ${r.attachmentAllowedTypes.map(e => e.toUpperCase()).join(', ')}.`;
  }
  const maxMb = ATTACHMENT_MAX_MB;
  if (sizeBytes > maxMb * 1024 * 1024) return `${typeName} attachments can be at most ${maxMb} MB.`;
  return null;
}

/** The entitlement mode a type can have: Comp-Off is always earned-only; only regular paid leave can choose. */
export function modeFor(t: LeaveType, f: LimitsForm): EntitlementMode {
  if (t.code === 'COMP_OFF') return 'EARNED_ONLY';
  return t.classification === 'PAID' && t.entitlementBasis !== 'PER_OCCURRENCE' ? f.entitlementMode : 'QUOTA';
}

const shortDay = (iso: string) => {
  const [y, m, d] = iso.split('-').map(Number);
  return new Date(y, m - 1, d).toLocaleDateString('en-GB', { weekday: 'short', day: 'numeric', month: 'short' });
};

/** LV-07: the preview's dates as two short lines — what is sandwiched and what isn't counted. */
export function previewNotes(p: LeavePreview): string[] {
  const label = (d: LeavePreview['days'][number]) => `${shortDay(d.date)}${d.note ? ` (${d.note})` : ''}`;
  const sandwiched = p.days.filter(d => d.kind === 'SANDWICHED');
  const skipped = p.days.filter(d => d.kind === 'WEEKLY_OFF' || d.kind === 'HOLIDAY');
  const out: string[] = [];
  if (sandwiched.length) out.push(`Counted as leave (sandwich): ${sandwiched.map(label).join(', ')}`);
  if (skipped.length) out.push(`Not counted: ${skipped.map(label).join(', ')}`);
  return out;
}

/** "Joined 16 Oct with 15 days a year: …" — the effect of the settings on a sample joiner. */
export function prorationExample(p: PlanProration): string {
  const month = 15 / 12; // 1.25
  const oct = p.method === 'CALENDAR_DAYS' ? Math.round(month * 16 / 31 * 100) / 100
    : p.cutoffDay != null && 16 > p.cutoffDay ? 0 : month;
  const raw = Math.round((oct + 2 * month) * 100) / 100;
  const half = (x: number, f: (n: number) => number) => f(x * 2) / 2;
  const rounded = p.rounding === 'NONE' ? raw : p.rounding === 'DOWN_HALF' ? half(raw, Math.floor)
    : p.rounding === 'UP_HALF' ? half(raw, Math.ceil) : half(raw, Math.round);
  return `Example: 15 days a year, joined 16 Oct → ${raw} days for Oct–Dec${rounded !== raw ? `, rounded to ${rounded}` : ''}.`;
}

const PERIOD_NAME: Record<CreditFrequency, string> = { MONTHLY: 'month', QUARTERLY: 'quarter', HALF_YEARLY: 'half-year', YEARLY: 'year' };

/** LV-03: how a type is credited, in words, e.g. "credited quarterly, at the end of each quarter; paused after more than 3 days of LOP". */
export function accrualSummary(frequency: CreditFrequency, a: AccrualForm): string {
  const how = frequency === 'YEARLY' ? 'credited all at once' : `credited ${frequency === 'HALF_YEARLY' ? 'half-yearly' : frequency.toLowerCase()}`;
  const when = a.timing === 'END' ? `at the end of each ${PERIOD_NAME[frequency]}` : `at the start of each ${PERIOD_NAME[frequency]}`;
  const pauses: string[] = [];
  if (a.pauseLopOverDays.trim() !== '') pauses.push(`more than ${Number(a.pauseLopOverDays)} day(s) of loss of pay`);
  if (a.pauseUnpaidOverDays.trim() !== '') pauses.push(`more than ${Number(a.pauseUnpaidOverDays)} day(s) of unpaid leave`);
  return `${how}, ${when}${pauses.length ? `; withheld after ${pauses.join(' or ')}` : ''}`;
}

const MONTH_NAMES = ['Jan', 'Feb', 'Mar', 'Apr', 'May', 'Jun', 'Jul', 'Aug', 'Sep', 'Oct', 'Nov', 'Dec'];
const MONTH_DAYS = [31, 28, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31];

/** LV-05: the year-end payload for a regular paid type, or the first problem. Mirrors the server's checks. */
export function yearEndPayload(t: LeaveType, f: RuleForm, cf: boolean): PlanYearEndSettings | string {
  const y = f.yearEnd;
  const pct = cf ? num(y.carryForwardMaxPercent, `${t.name}: the carry-forward percentage`, 0, 100) : null;
  if (typeof pct === 'string') return pct;
  let month: number | null = null, day: number | null = null;
  if (cf && (y.expiryMonth !== '' || y.expiryDay.trim() !== '')) {
    month = Number(y.expiryMonth);
    day = Number(y.expiryDay);
    if (!y.expiryMonth || !Number.isInteger(day) || day < 1 || day > MONTH_DAYS[month - 1]) {
      return `${t.name}: the carry-forward expiry date isn't a valid day and month`;
    }
    if (f.carryForwardExpiryMonths.trim() !== '') {
      return `${t.name}: choose either an expiry after N months or a fixed date, not both`;
    }
  }
  const encashMax = y.encashEnabled ? num(y.encashMaxDays, `${t.name}: the encashment maximum`, 0, 999) : null;
  if (typeof encashMax === 'string') return encashMax;
  return {
    carryForwardMaxPercent: pct, carryForwardExpiryMonth: month, carryForwardExpiryDay: day,
    encashEnabled: y.encashEnabled, encashMaxDays: encashMax, encashBasis: y.encashBasis, encashDivisor: y.encashDivisor === '26' ? 26 : 30,
  };
}

/** LV-05: what happens to unused days at year-end, in words (the plan editor's summary line). */
export function yearEndSummary(f: RuleForm): string {
  const y = f.yearEnd;
  const parts: string[] = [];
  if (f.carryForwardEnabled) {
    const caps = [f.carryForwardMaxDays && `${f.carryForwardMaxDays} day(s)`, y.carryForwardMaxPercent && `${y.carryForwardMaxPercent}%`]
      .filter(Boolean);
    let s = `carries forward ${caps.length ? `up to ${caps.join(' or ')}` : 'all unused days'}`;
    if (y.expiryMonth && y.expiryDay) s += `, use by ${Number(y.expiryDay)} ${MONTH_NAMES[Number(y.expiryMonth) - 1]}`;
    else if (f.carryForwardExpiryMonths) s += `, expiring after ${f.carryForwardExpiryMonths} month(s)`;
    parts.push(s);
  }
  if (y.encashEnabled) {
    parts.push(`encashes ${y.encashMaxDays ? `up to ${y.encashMaxDays} day(s)` : 'the rest'} at ${y.encashBasis === 'BASIC_DA' ? 'Basic + DA' : 'Basic'} ÷ ${y.encashDivisor}`);
  }
  if (!f.carryForwardEnabled && !y.encashEnabled) return 'unused days lapse at year end';
  return `${parts.join('; ')}; the rest lapses`;
}
