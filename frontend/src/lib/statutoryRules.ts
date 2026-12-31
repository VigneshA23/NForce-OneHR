/** Current rules of one type, one per country, in country order: each country's rule applies to its own employees. */
export function rulesOfType<T extends { country: string; ruleType: string }>(rules: T[], ruleType: string): T[] {
  return rules.filter(r => r.ruleType === ruleType).sort((a, b) => a.country.localeCompare(b.country));
}

/** Rows of the rules table: every current rule, grouped by type. No country hides another. */
export function sortedRules<T extends { country: string; ruleType: string }>(rules: T[]): T[] {
  return [...rules].sort((a, b) => a.ruleType.localeCompare(b.ruleType) || a.country.localeCompare(b.country));
}
