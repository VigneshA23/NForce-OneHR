import { describe, expect, it } from 'vitest';
import type { MyPermissionsResponse } from '../api/me';
import { benchSettings, benchTabs } from './benchAccess';

const perms = (permissions: Record<string, Record<string, string[]>>) => ({ permissions }) as unknown as MyPermissionsResponse;

describe('bench tabs', () => {
  it('gives full bench rights every tab', () => {
    const p = perms({ bench: { VIEW: ['ALL'], CREATE: ['ALL'], EDIT: ['ALL'], CONFIGURE: ['ALL'] } });
    expect(benchTabs(p)).toEqual(['overview', 'list', 'mark', 'history', 'team', 'settings']);
  });

  it('hides Settings without a setting to change, and Overview without the organisation view', () => {
    expect(benchTabs(perms({ bench: { VIEW: ['ALL'], EDIT: ['ALL'] } }))).toEqual(['overview', 'list', 'history', 'team']);
    expect(benchTabs(perms({ bench: { VIEW: ['TEAM'], EDIT: ['ALL'] } }))).toEqual(['team']);
  });

  it('shows only the settings each right allows', () => {
    expect(benchSettings(perms({ bench: { VIEW: ['ALL'], CONFIGURE: ['ALL'] }, compensation: { VIEW: ['ALL'] } })))
      .toEqual({ aging: true, skills: false, bands: true, addBand: false, assignBand: false });
  });
});
