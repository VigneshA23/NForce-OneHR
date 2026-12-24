/** Youngest age an employee can be (the server enforces the same, wherever a date of birth is entered). */
export const MINIMUM_WORKING_AGE = 18;

/** What is wrong with a date of birth, or null. Dates are "YYYY-MM-DD"; `todayIso` is passed in to stay deterministic. */
export function dateOfBirthError(dob: string | null | undefined, todayIso: string): string | null {
  if (!dob) return null;
  const [y, m, d] = todayIso.split('-');
  if (dob > todayIso) return 'Date of birth cannot be in the future.';
  if (dob > `${Number(y) - MINIMUM_WORKING_AGE}-${m}-${d}`) return `The employee must be at least ${MINIMUM_WORKING_AGE} years old.`;
  return null;
}

/** For edit forms: the date already on record is never an error, so an old record can still have its other details edited. */
export function changedDateOfBirthError(dob: string, stored: string | null | undefined, todayIso: string): string | null {
  return dob === (stored ?? '') ? null : dateOfBirthError(dob, todayIso);
}
