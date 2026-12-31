import type { MyPermissionsResponse } from '../api/me';
import { hasPermission } from './permissions';

export type BenchTab = 'overview' | 'list' | 'mark' | 'history' | 'team' | 'settings';

/** The Bench settings cards this person may really use; each mirrors what its server endpoints require. */
export function benchSettings(p: MyPermissionsResponse | null | undefined) {
  const has = (module: string, action: string) => hasPermission(p, module, action, 'ALL');
  const bands = has('compensation', 'VIEW');
  return {
    aging: has('bench', 'VIEW') && has('bench', 'CONFIGURE'),
    skills: has('talent_skills', 'CONFIGURE'),
    bands,
    addBand: bands && has('compensation', 'CREATE'),
    assignBand: bands && has('compensation', 'EDIT'),
  };
}

/** The tabs of the full Bench Management page whose content the server will actually return. */
export function benchTabs(p: MyPermissionsResponse | null | undefined): BenchTab[] {
  const viewAll = hasPermission(p, 'bench', 'VIEW', 'ALL');
  const s = benchSettings(p);
  const tabs: [BenchTab, boolean][] = [
    ['overview', viewAll],
    ['list', viewAll],
    ['mark', hasPermission(p, 'bench', 'CREATE', 'ALL')],
    ['history', viewAll],
    ['team', hasPermission(p, 'bench', 'VIEW', 'TEAM')],
    ['settings', s.aging || s.skills || s.addBand || s.assignBand],
  ];
  return tabs.filter(([, ok]) => ok).map(([key]) => key);
}
