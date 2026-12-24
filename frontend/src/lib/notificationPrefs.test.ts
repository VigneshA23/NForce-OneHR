import { describe, expect, it } from 'vitest';
import { notificationQuery } from '../api/notifications';
import { alertsFor } from './browserAlerts';
import { toDensity } from './density';
import { getCategory } from './notificationPriority';

const item = (n: number) => ({ title: `T${n}`, message: `M${n}`, linkPath: `/p${n}` });

describe('browser alerts', () => {
  it('only when switched on and the tab is in the background', () => {
    expect(alertsFor([item(1)], true, true)).toEqual([{ title: 'T1', body: 'M1', linkPath: '/p1' }]);
    expect(alertsFor([item(1)], false, true)).toEqual([]);
    expect(alertsFor([item(1)], true, false)).toEqual([]);
  });

  it('a burst becomes one alert', () => {
    const alerts = alertsFor([1, 2, 3, 4].map(item), true, true);
    expect(alerts).toHaveLength(1);
    expect(alerts[0]).toMatchObject({ title: '4 new notifications', linkPath: '/notifications' });
  });
});

it('density falls back to Comfortable for anything unknown', () => {
  expect(toDensity('Compact')).toBe('Compact');
  expect(toDensity(null)).toBe('Comfortable');
  expect(toDensity('Tiny')).toBe('Comfortable');
});

it('the notifications page sends its search and filters to the server', () => {
  const q = new URLSearchParams(notificationQuery(2, 20, { search: '  payslip ', category: 'Payroll & Tax', read: false, oldestFirst: true }));
  expect(Object.fromEntries(q)).toEqual({ page: '2', size: '20', search: 'payslip', category: 'Payroll & Tax', read: 'false', oldestFirst: 'true' });
  expect(notificationQuery(0, 20)).toBe('page=0&size=20');
});

it('the category comes from the server; an unknown one is General', () => {
  expect(getCategory({ category: 'Payroll & Tax' } as never)).toBe('Payroll & Tax');
  expect(getCategory({} as never)).toBe('General');
});
