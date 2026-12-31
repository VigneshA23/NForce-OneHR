/**
 * Keeps a duration field in hh:mm as it is typed: digits only, at most four, with the colon added after the
 * hours. A colon typed after a single digit ("1:") is read as that many hours.
 */
export function formatHhmmInput(raw: string): string {
  const short = raw.match(/^\s*(\d):(\d{0,2})/);
  if (short) return `0${short[1]}:${short[2]}`;
  const digits = raw.replace(/\D/g, '').slice(0, 4);
  return digits.length > 2 ? `${digits.slice(0, 2)}:${digits.slice(2)}` : digits;
}
