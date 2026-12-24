/** Reading and writing the values of a PF / ESI / Professional Tax rule. Rates are typed as percentages ("0.75") and
 * stored as fractions (0.0075). */

export interface StatutorySlabForm { employeeRatePct: string; employerRatePct: string; wageCeiling: string; amount: string }

/** The number without binary noise: 0.07 * 100 is 7.000000000000001. */
const clean = (n: number) => Number(n.toPrecision(12));

export const toPercent = (v: unknown): string => (typeof v === 'number' ? String(clean(v * 100)) : '');
export const toText = (v: unknown): string => (typeof v === 'number' ? String(v) : '');
const toFraction = (pct: string) => clean(Number(pct) / 100);

export function parseSlab(slabConfig: string | undefined): Record<string, unknown> {
  if (!slabConfig) return {};
  try {
    const p = JSON.parse(slabConfig);
    return p && typeof p === 'object' && !Array.isArray(p) ? p : {};
  } catch { return {}; }
}

/** The rule to save for the three types payroll calculates, or null while a required value is missing. Values of the rule
 * being revised that the form does not show are kept, so a revision never drops one silently; an optional value the
 * user cleared is removed. */
export function buildStatutorySlab(ruleType: string, form: StatutorySlabForm, existing: Record<string, unknown> = {}): Record<string, unknown> | null {
  if (ruleType === 'PROFESSIONAL_TAX') {
    if (!form.amount.trim()) return null;
    return { ...existing, amount: Number(form.amount) };
  }
  if (ruleType !== 'PF' && ruleType !== 'ESI') return null;
  if (!form.employeeRatePct.trim() || !form.wageCeiling.trim()) return null;
  const slab: Record<string, unknown> = { ...existing, employeeRate: toFraction(form.employeeRatePct), wageCeiling: Number(form.wageCeiling) };
  if (form.employerRatePct.trim()) slab.employerRate = toFraction(form.employerRatePct);
  else delete slab.employerRate;
  return slab;
}
