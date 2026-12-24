/** Hours as people say them: minutes under an hour, hours up to two days, then days. */
export function resolutionTimeLabel(hours: number | null | undefined): string {
  if (hours == null) return '-';
  if (hours < 1) return `${Math.max(1, Math.round(hours * 60))} min`;
  if (hours < 48) return `${Number(hours.toFixed(1))} h`;
  return `${Number((hours / 24).toFixed(1))} days`;
}
