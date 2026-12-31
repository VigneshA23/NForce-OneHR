interface PayGroupLike { id: string; name: string; active: boolean }

/** Pay groups someone or something can be newly assigned to: active ones, plus the one already in use. */
export function assignablePayGroups<T extends PayGroupLike>(payGroups: T[], currentId?: string | null): T[] {
  return payGroups.filter(pg => pg.active || pg.id === currentId);
}

/** The pay group a screen starts on: the first active one, else the first. */
export function initialPayGroupId(payGroups: PayGroupLike[]): string {
  return (payGroups.find(pg => pg.active) ?? payGroups[0])?.id ?? '';
}

/** Where a deactivated pay group stays reachable (its runs and settings are kept), the name says it is inactive. */
export function payGroupLabel(pg: PayGroupLike): string {
  return pg.active ? pg.name : `${pg.name} (Inactive)`;
}
