import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { describe, expect, it } from 'vitest';
import type { MyPermissionsResponse } from '../../api/me';
import { navLabel } from '../access';
import { ALL_NAV_ITEMS } from '../nav.config';
import { resolvePageTarget } from './pageTargets';

/**
 * The assistant names pages from the backend's registry.yaml, so those names must be the ones on
 * screen: navLabel() for sidebar pages, NON_NAV_TARGETS for the rest.
 */
type Grants = MyPermissionsResponse['permissions'];

// Only the grants navLabel() looks at, as seeded per role.
const GRANTS: Record<string, Grants> = {
  EMPLOYEE: {},
  MANAGER: {
    attendance: { VIEW: ['TEAM'] }, leave: { VIEW: ['TEAM'] }, assets: { APPROVE: ['TEAM'] },
    expenses: { VIEW: ['TEAM'], APPROVE: ['TEAM'] }, bench: { VIEW: ['TEAM'] },
  },
  HR_ADMIN: {
    attendance: { VIEW: ['ALL'] }, leave: { VIEW: ['ALL'] }, assets: { VIEW: ['ALL'] }, expenses: { VIEW: ['ALL'] },
    helpdesk: { VIEW: ['ALL'] }, bench: { VIEW: ['ALL'], EDIT: ['ALL'] },
  },
};
GRANTS.SUPER_ADMIN = { ...GRANTS.HR_ADMIN, audit_security: { VIEW: ['ALL'] } };

const yml = readFileSync(resolve(__dirname, '../../../../backend/src/main/resources/ai-knowledge/pages/registry.yaml'), 'utf8');
const entries = yml.split(/\n {2}- pageId: /).slice(1).flatMap((page) => {
  const pageId = page.split(/\s/)[0];
  return [...page.matchAll(/- roles: \[([^\]]+)\]\s+label: "([^"]+)"/g)]
    .flatMap((m) => m[1].split(',').map((role) => ({ pageId, role: role.trim(), label: m[2] })));
});

describe('registry.yaml labels', () => {
  it('was actually parsed', () => expect(entries.length).toBeGreaterThan(80));

  it('match what each role sees on screen', () => {
    const wrong: string[] = [];
    for (const { pageId, role, label } of entries) {
      const item = ALL_NAV_ITEMS.find((i) => i.key === pageId);
      if (item && item.phase > 1) continue; // roadmap item, in nobody's sidebar
      const shown = item
        ? navLabel(pageId, item.label, { primaryRole: role, roles: [], permissions: GRANTS[role] })
        : resolvePageTarget(pageId, role)?.label;
      if (shown !== label) wrong.push(`${role}/${pageId}: registry "${label}", screen "${shown}"`);
    }
    expect(wrong).toEqual([]);
  });
});
