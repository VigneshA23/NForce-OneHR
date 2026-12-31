/** "2026-12-24" as "24 Dec 2026". */
export function dayLabel(iso: string): string {
  return new Date(`${iso}T00:00:00Z`).toLocaleDateString('en-GB', { day: 'numeric', month: 'short', year: 'numeric', timeZone: 'UTC' });
}

/** What is wrong with a bench start date, or null (the server enforces the same). Dates are "YYYY-MM-DD". */
export function benchStartError(startDate: string, joiningDate: string | null | undefined): string | null {
  if (!startDate) return 'Choose a start date.';
  if (joiningDate && startDate < joiningDate) return `Bench cannot start before the employee's date of joining (${dayLabel(joiningDate)}).`;
  return null;
}
