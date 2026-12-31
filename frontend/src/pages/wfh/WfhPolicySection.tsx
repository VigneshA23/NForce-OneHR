/**
 * WFH-01 / WFH-02: the editor for ONE Work From Home policy: limits per week, month and year, notice
 * and the back-dated window, the durations employees may request, how requests are approved, the days
 * WFH is not allowed, and what happens over a limit. Pass `policy` to edit it, or null for a new
 * one. The server enforces the policy on every WFH request; the seeded default reproduces the old
 * fixed rules (2 days a month, 2 days' notice). `forceEditable` is only for the design-review mock page.
 */
import { useEffect, useMemo, useState } from 'react';
import { Ban, CalendarClock, CalendarOff, Check, Clock, Gauge, ShieldCheck, Sparkles, Timer } from 'lucide-react';
import { wfhPolicyApi } from '../../api/wfhPolicy';
import type { PartialDayMode, WfhApprovalMode, WfhDayMode, WfhOverLimitBehaviour, WfhPolicy, WfhWeekday } from '../../api/attendanceRequests';
import { useToast } from '../../context/ToastContext';
import { useAuthStore } from '../../store/authStore';
import { hasPermission } from '../../lib/permissions';

const WEEKDAYS: { key: WfhWeekday; short: string; full: string }[] = [
  { key: 'MONDAY', short: 'Mon', full: 'Monday' }, { key: 'TUESDAY', short: 'Tue', full: 'Tuesday' },
  { key: 'WEDNESDAY', short: 'Wed', full: 'Wednesday' }, { key: 'THURSDAY', short: 'Thu', full: 'Thursday' },
  { key: 'FRIDAY', short: 'Fri', full: 'Friday' }, { key: 'SATURDAY', short: 'Sat', full: 'Saturday' },
  { key: 'SUNDAY', short: 'Sun', full: 'Sunday' },
];
const MODES: { key: WfhDayMode; label: string }[] = [
  { key: 'FULL_DAY', label: 'Full day' }, { key: 'FIRST_HALF', label: 'First half' }, { key: 'SECOND_HALF', label: 'Second half' },
];
const APPROVALS: { key: WfhApprovalMode; title: string; text: string }[] = [
  { key: 'MANAGER_APPROVAL', title: 'Manager approves', text: 'Every request goes to the employee\'s manager.' },
  { key: 'AUTO_APPROVE', title: 'Auto approve', text: 'Every request that passes the rules is approved at once.' },
  { key: 'AUTO_APPROVE_WITHIN_LIMITS', title: 'Auto approve within limits', text: 'Approved at once while inside the limits; anything over goes to the manager.' },
];
const OVER_LIMIT: { key: WfhOverLimitBehaviour; title: string; text: string }[] = [
  { key: 'BLOCK', title: 'Block the request', text: 'The employee cannot submit a request that goes over a limit.' },
  { key: 'ALLOW_WITH_JUSTIFICATION', title: 'Allow with a justification', text: 'The employee must give a reason. The request is flagged to HR.' },
];

const card: React.CSSProperties = { background: 'var(--panel)', border: '1px solid var(--line)', borderRadius: 14, padding: '16px 18px', display: 'flex', flexDirection: 'column', gap: 12, minWidth: 0 };
const input: React.CSSProperties = { background: 'var(--raised)', border: '1px solid var(--line2)', borderRadius: 8, padding: '8px 10px', fontSize: 13, color: 'var(--txt)', width: '100%', boxSizing: 'border-box', outline: 'none' };
const label: React.CSSProperties = { fontSize: 11.5, fontWeight: 600, color: 'var(--txt-mut)', display: 'block', marginBottom: 5 };

/** The starting point for a new policy: the same rules as the seeded default, with no name yet. */
export const NEW_POLICY: WfhPolicy = {
  name: '', limitPerWeek: null, limitPerMonth: 2, limitPerYear: null, noticeDays: 2, noticeDayType: 'CALENDAR', backDatedDays: 0,
  allowedModes: ['FULL_DAY', 'FIRST_HALF', 'SECOND_HALF'], approvalMode: 'MANAGER_APPROVAL', restrictedWeekdays: [],
  restrictDayBeforeHoliday: false, restrictDayAfterHoliday: false, overLimitBehaviour: 'BLOCK',
  partialDayMonthlyMinutes: 120, partialDayAllowedModes: ['LATE_ARRIVE', 'INTERVENING_TIMEOFF', 'LEAVING_EARLY'], partialDayNoticeDays: 0,
};

const PD_MODES: { key: PartialDayMode; label: string }[] = [
  { key: 'LATE_ARRIVE', label: 'Late Arrival' },
  { key: 'INTERVENING_TIMEOFF', label: 'Intervening Time-off' },
  { key: 'LEAVING_EARLY', label: 'Leaving Early' },
];

/** 90 becomes "1 hr 30 min", 120 "2 hrs", 45 "45 min". */
export function minutesLabel(m: number): string {
  const h = Math.floor(m / 60), r = m % 60;
  const hp = h > 0 ? `${h} hr${h === 1 ? '' : 's'}` : '';
  const mp = r > 0 || h === 0 ? `${r} min` : '';
  return [hp, mp].filter(Boolean).join(' ');
}

const num = (v: string): number | null => (v.trim() === '' ? null : Number(v));
const days = (n: number | null) => (n == null ? null : String(Math.round(n * 100) / 100));

/** The same policy as a few short labelled facts, for lists. */
export function policyFacts(p: WfhPolicy): { k: string; v: string }[] {
  const limits = [
    p.limitPerWeek != null && `${days(p.limitPerWeek)} a week`,
    p.limitPerMonth != null && `${days(p.limitPerMonth)} a month`,
    p.limitPerYear != null && `${days(p.limitPerYear)} a year`,
  ].filter(Boolean) as string[];
  const out = [
    { k: 'Limit', v: limits.length === 0 ? 'Unlimited' : limits.join(', ') },
    { k: 'Notice', v: p.noticeDays > 0 ? `${p.noticeDays} ${p.noticeDayType === 'WORKING' ? 'working' : 'calendar'} day${p.noticeDays === 1 ? '' : 's'}` : 'None' },
    { k: 'Approval', v: p.approvalMode === 'AUTO_APPROVE' ? 'Automatic' : p.approvalMode === 'AUTO_APPROVE_WITHIN_LIMITS' ? 'Automatic within limits' : 'Manager approves' },
    { k: 'Over limit', v: p.overLimitBehaviour === 'BLOCK' ? 'Blocked' : 'Needs a reason' },
    { k: 'Partial Day', v: p.partialDayMonthlyMinutes == null ? 'Unlimited' : `${minutesLabel(p.partialDayMonthlyMinutes)} a month` },
  ];
  if (p.backDatedDays > 0) out.splice(2, 0, { k: 'Back-dating', v: `${p.backDatedDays} day${p.backDatedDays === 1 ? '' : 's'}` });
  const restricted = [
    p.restrictedWeekdays.length > 0 && p.restrictedWeekdays.map((d) => WEEKDAYS.find((w) => w.key === d)?.short).join(', '),
    p.restrictDayBeforeHoliday && 'before holidays',
    p.restrictDayAfterHoliday && 'after holidays',
  ].filter(Boolean) as string[];
  if (restricted.length) out.push({ k: 'Not on', v: restricted.join(', ') });
  return out;
}

/** One plain sentence of what the policy means, kept live while HR edits. */
export function summarisePolicy(p: WfhPolicy): string {
  const limits = [
    p.limitPerWeek != null && `${days(p.limitPerWeek)} a week`,
    p.limitPerMonth != null && `${days(p.limitPerMonth)} a month`,
    p.limitPerYear != null && `${days(p.limitPerYear)} a year`,
  ].filter(Boolean) as string[];
  const parts: string[] = [];
  parts.push(limits.length === 0 ? 'Employees can work from home on any number of days' : `Employees can work from home up to ${limits.join(', ')}`);
  parts.push(p.noticeDays > 0 ? `with ${p.noticeDays} ${p.noticeDayType === 'WORKING' ? 'working' : 'calendar'} day${p.noticeDays === 1 ? '' : 's'} of notice` : 'with no minimum notice');
  if (p.backDatedDays > 0) parts.push(`and requests can be back-dated by up to ${p.backDatedDays} day${p.backDatedDays === 1 ? '' : 's'}`);
  const approval = p.approvalMode === 'AUTO_APPROVE' ? 'Requests are approved automatically.'
    : p.approvalMode === 'AUTO_APPROVE_WITHIN_LIMITS' ? 'Requests inside the limits are approved automatically.' : 'The manager approves each request.';
  const restricted = [
    p.restrictedWeekdays.length > 0 && `on ${p.restrictedWeekdays.map((d) => WEEKDAYS.find((w) => w.key === d)?.full + 's').join(', ')}`,
    p.restrictDayBeforeHoliday && 'the day before a holiday',
    p.restrictDayAfterHoliday && 'the day after a holiday',
  ].filter(Boolean) as string[];
  const over = p.overLimitBehaviour === 'BLOCK' ? 'Going over a limit is blocked.' : 'Going over a limit needs a justification and is flagged to HR.';
  return `${parts.join(', ')}. ${approval}${restricted.length ? ` Not allowed ${restricted.join(', ')}.` : ''} ${over}`;
}

function Head({ icon: Icon, title, hint }: { icon: typeof Gauge; title: string; hint: string }) {
  return (
    <div style={{ display: 'flex', alignItems: 'flex-start', gap: 10 }}>
      <span style={{ width: 32, height: 32, borderRadius: 10, flexShrink: 0, display: 'inline-flex', alignItems: 'center', justifyContent: 'center', color: 'var(--brand)', background: 'color-mix(in srgb, var(--brand) 12%, var(--panel))' }}><Icon size={16} /></span>
      <div>
        <div style={{ fontSize: 14, fontWeight: 700, color: 'var(--txt)' }}>{title}</div>
        <div style={{ fontSize: 12, color: 'var(--txt-mut)', marginTop: 2, lineHeight: 1.5 }}>{hint}</div>
      </div>
    </div>
  );
}

function Choice<K extends string>({ options, value, onChange, disabled }: {
  options: { key: K; title: string; text: string }[]; value: K; onChange: (k: K) => void; disabled: boolean;
}) {
  return (
    <div style={{ display: 'flex', flexDirection: 'column', gap: 8 }}>
      {options.map((o) => {
        const on = o.key === value;
        return (
          <button key={o.key} type="button" role="radio" aria-checked={on} disabled={disabled} onClick={() => onChange(o.key)}
            style={{ textAlign: 'left', cursor: disabled ? 'default' : 'pointer', padding: '10px 12px', borderRadius: 10, display: 'flex', gap: 10, alignItems: 'flex-start',
              background: on ? 'color-mix(in srgb, var(--brand) 9%, var(--panel))' : 'var(--raised)',
              border: '1px solid ' + (on ? 'color-mix(in srgb, var(--brand) 45%, var(--line))' : 'var(--line2)') }}>
            <span style={{ width: 16, height: 16, borderRadius: '50%', flexShrink: 0, marginTop: 2, border: '2px solid ' + (on ? 'var(--brand)' : 'var(--line2)'), background: on ? 'var(--brand)' : 'transparent', boxShadow: on ? 'inset 0 0 0 2px var(--panel)' : 'none' }} />
            <span>
              <span style={{ display: 'block', fontSize: 13, fontWeight: 600, color: 'var(--txt)' }}>{o.title}</span>
              <span style={{ display: 'block', fontSize: 12, color: 'var(--txt-mut)', lineHeight: 1.45, marginTop: 1 }}>{o.text}</span>
            </span>
          </button>
        );
      })}
    </div>
  );
}

/** Problems that would be rejected by the server, so HR sees them before saving. */
export function policyErrors(p: WfhPolicy): string[] {
  const errs: string[] = [];
  if (!p.name.trim()) errs.push('Give the policy a name.');
  for (const [label, v] of [['weekly', p.limitPerWeek], ['monthly', p.limitPerMonth], ['yearly', p.limitPerYear]] as const) {
    if (v != null && (Number.isNaN(v) || v < 0)) errs.push(`The ${label} limit must be zero or more.`);
    else if (v != null && (v * 2) % 1 !== 0) errs.push(`The ${label} limit is counted in days; use whole or half days.`);
  }
  if (p.allowedModes.length === 0) errs.push('Allow at least one duration.');
  if (p.restrictedWeekdays.length >= 7) errs.push('Restricting every day of the week would block all Work From Home.');
  if (p.noticeDays < 0 || p.backDatedDays < 0) errs.push('Notice and the back-dated window cannot be negative.');
  if (p.partialDayAllowedModes.length === 0) errs.push('Allow at least one Partial Day mode.');
  if (p.partialDayMonthlyMinutes != null && (Number.isNaN(p.partialDayMonthlyMinutes) || p.partialDayMonthlyMinutes < 0)) errs.push('Partial Day minutes must be zero or more.');
  if (p.partialDayNoticeDays < 0) errs.push('Partial Day notice cannot be negative.');
  return errs;
}

export default function WfhPolicyEditor({ token, policy, template, forceEditable = false, onSaved, onClose }: {
  token: string; policy: WfhPolicy | null;
  /** The values a new policy starts from (Duplicate passes a copy); ignored when editing an existing one. */
  template?: WfhPolicy;
  forceEditable?: boolean; onSaved?: (p: WfhPolicy) => void; onClose?: () => void;
}) {
  const { showToast } = useToast();
  const permissions = useAuthStore((s) => s.permissions);
  const canEdit = forceEditable || hasPermission(permissions, 'organization_shifts', 'CONFIGURE', 'ALL');

  // A new policy has nothing saved yet, so it always counts as changed until it is created.
  const [saved, setSaved] = useState<WfhPolicy | null>(policy);
  const [form, setForm] = useState<WfhPolicy>(policy ?? template ?? { ...NEW_POLICY });
  const [saveError, setSaveError] = useState('');
  const [saving, setSaving] = useState(false);

  useEffect(() => { setSaved(policy); setForm(policy ?? template ?? { ...NEW_POLICY }); setSaveError(''); }, [policy, template]);

  const dirty = useMemo(() => !saved || JSON.stringify(form) !== JSON.stringify(saved), [form, saved]);
  const errors = useMemo(() => policyErrors(form), [form]);

  const set = (patch: Partial<WfhPolicy>) => setForm((f) => ({ ...f, ...patch }));
  const togglePdMode = (m: PartialDayMode) => set({ partialDayAllowedModes: form.partialDayAllowedModes.includes(m) ? form.partialDayAllowedModes.filter((x) => x !== m) : PD_MODES.map((x) => x.key).filter((k) => k === m || form.partialDayAllowedModes.includes(k)) });
  const toggleMode = (m: WfhDayMode) => set({ allowedModes: form.allowedModes.includes(m) ? form.allowedModes.filter((x) => x !== m) : MODES.map((x) => x.key).filter((k) => k === m || form.allowedModes.includes(k)) });
  const toggleDay = (d: WfhWeekday) => set({ restrictedWeekdays: form.restrictedWeekdays.includes(d) ? form.restrictedWeekdays.filter((x) => x !== d) : WEEKDAYS.map((w) => w.key).filter((k) => k === d || form.restrictedWeekdays.includes(k)) });

  async function save() {
    if (errors.length > 0) return;
    setSaving(true); setSaveError('');
    try {
      const updated = saved?.id ? await wfhPolicyApi.update(saved.id, form, token) : await wfhPolicyApi.create(form, token);
      setSaved(updated); setForm(updated);
      showToast('success', saved?.id ? 'Work From Home policy saved' : 'Work From Home policy created');
      onSaved?.(updated);
    } catch (e) {
      setSaveError(e instanceof Error ? e.message : 'Could not save the policy.');
    } finally {
      setSaving(false);
    }
  }

  const limitField = (title: string, hint: string, value: number | null, key: 'limitPerWeek' | 'limitPerMonth' | 'limitPerYear') => (
    <div style={{ minWidth: 0 }}>
      <label htmlFor={`wp-${title.toLowerCase().replace(/ /g, '-')}`} style={label}>{title}</label>
      <input id={`wp-${title.toLowerCase().replace(/ /g, '-')}`} aria-label={title} type="number" min={0} step={0.5} placeholder="Unlimited" disabled={!canEdit} style={input}
        value={value ?? ''} onChange={(e) => set({ [key]: num(e.target.value) } as Partial<WfhPolicy>)} />
      <span style={{ display: 'block', fontSize: 11, color: 'var(--txt-dim)', marginTop: 4 }}>{hint}</span>
    </div>
  );

  return (
    <div data-testid="wfh-policy" style={{ display: 'flex', flexDirection: 'column', gap: 14, padding: '16px 18px' }}>
      <div style={{ display: 'flex', alignItems: 'flex-start', justifyContent: 'space-between', gap: 12, flexWrap: 'wrap' }}>
        <div style={{ minWidth: 0 }}>
          <h2 style={{ margin: 0, fontSize: 16, fontWeight: 700 }}>{saved?.id ? 'Edit Work From Home policy' : 'New Work From Home policy'}</h2>
          <p style={{ margin: '4px 0 0', fontSize: 12.5, color: 'var(--txt-mut)', lineHeight: 1.55, maxWidth: 640 }}>
            The rules employees follow when they request to work from home. Changes apply to new requests straight away.
            {saved?.defaultPolicy ? ' This is the default policy: everyone not assigned another policy follows it.' : ''}
          </p>
        </div>
        <div style={{ minWidth: 220, flex: '0 1 280px' }}>
          <label htmlFor="wp-policy-name" style={label}>Policy name</label>
          <input id="wp-policy-name" aria-label="Policy name" style={input} value={form.name} disabled={!canEdit} onChange={(e) => set({ name: e.target.value })} maxLength={150} />
        </div>
      </div>

      <div data-testid="wfh-summary" style={{ display: 'flex', gap: 10, alignItems: 'flex-start', padding: '12px 14px', borderRadius: 12, fontSize: 12.5, lineHeight: 1.6, color: 'var(--txt)',
        background: 'color-mix(in srgb, var(--brand) 9%, var(--panel))', border: '1px solid color-mix(in srgb, var(--brand) 28%, var(--line))' }}>
        <Sparkles size={15} style={{ color: 'var(--brand)', flexShrink: 0, marginTop: 2 }} />
        <span>{summarisePolicy(form)}</span>
      </div>

      <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(300px, 1fr))', gap: 14, alignItems: 'start' }}>
        <div style={card}>
          <Head icon={Gauge} title="Limits" hint="Days of work from home allowed. A half day counts 0.5. Leave a box blank for no limit." />
          <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(110px, 1fr))', gap: 10 }}>
            {limitField('Per week', 'Monday to Sunday', form.limitPerWeek, 'limitPerWeek')}
            {limitField('Per month', 'Calendar month', form.limitPerMonth, 'limitPerMonth')}
            {limitField('Per year', 'Calendar year', form.limitPerYear, 'limitPerYear')}
          </div>
        </div>

        <div style={card}>
          <Head icon={Clock} title="Notice and back-dating" hint="How far ahead a request must be made, and whether a past day can be requested." />
          <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(130px, 1fr))', gap: 10 }}>
            <div style={{ minWidth: 0 }}>
              <label htmlFor="wp-minimum-notice-in-days" style={label}>Minimum notice (days)</label>
              <input id="wp-minimum-notice-in-days" aria-label="Minimum notice in days" type="number" min={0} step={1} disabled={!canEdit} style={input} value={form.noticeDays}
                onChange={(e) => set({ noticeDays: Math.max(0, Math.floor(Number(e.target.value) || 0)) })} />
            </div>
            <div style={{ minWidth: 0 }}>
              <label htmlFor="wp-notice-counted-as" style={label}>Counted as</label>
              <select id="wp-notice-counted-as" aria-label="Notice counted as" disabled={!canEdit} style={input} value={form.noticeDayType} onChange={(e) => set({ noticeDayType: e.target.value as WfhPolicy['noticeDayType'] })}>
                <option value="CALENDAR">Calendar days</option>
                <option value="WORKING">Working days</option>
              </select>
            </div>
          </div>
          <div style={{ minWidth: 0 }}>
            <label htmlFor="wp-back-dated-window-in-days" style={label}>Back-dated window (days)</label>
            <input id="wp-back-dated-window-in-days" aria-label="Back-dated window in days" type="number" min={0} step={1} disabled={!canEdit} style={{ ...input, maxWidth: 160 }} value={form.backDatedDays}
              onChange={(e) => set({ backDatedDays: Math.max(0, Math.floor(Number(e.target.value) || 0)) })} />
            <span style={{ display: 'block', fontSize: 11, color: 'var(--txt-dim)', marginTop: 4 }}>0 means a request cannot be dated in the past.</span>
          </div>
        </div>

        <div style={card}>
          <Head icon={CalendarClock} title="Allowed durations" hint="Which parts of a day an employee can request." />
          <div style={{ display: 'flex', gap: 8, flexWrap: 'wrap' }}>
            {MODES.map((m) => {
              const on = form.allowedModes.includes(m.key);
              return (
                <button key={m.key} type="button" aria-pressed={on} disabled={!canEdit} onClick={() => toggleMode(m.key)}
                  style={{ display: 'inline-flex', alignItems: 'center', gap: 6, padding: '7px 12px', borderRadius: 999, fontSize: 12.5, fontWeight: 600, cursor: canEdit ? 'pointer' : 'default',
                    background: on ? 'var(--brand)' : 'var(--raised)', color: on ? '#fff' : 'var(--txt-mut)', border: '1px solid ' + (on ? 'var(--brand)' : 'var(--line2)') }}>
                  {on && <Check size={13} />}{m.label}
                </button>
              );
            })}
          </div>
        </div>

        <div style={card} data-testid="partial-day-policy">
          <Head icon={Timer} title="Partial Day" hint="Late arrival, time off in between and leaving early. Leave the minutes blank for no limit." />
          <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(130px, 1fr))', gap: 10 }}>
            <div style={{ minWidth: 0 }}>
              <label htmlFor="wp-partial-day-minutes-per-month" style={label}>Minutes per month</label>
              <input id="wp-partial-day-minutes-per-month" aria-label="Partial Day minutes per month" type="number" min={0} step={1} disabled={!canEdit} style={input} placeholder="Unlimited"
                value={form.partialDayMonthlyMinutes ?? ''}
                onChange={(e) => set({ partialDayMonthlyMinutes: e.target.value.trim() === '' ? null : Math.max(0, Math.floor(Number(e.target.value) || 0)) })} />
              <span style={{ display: 'block', fontSize: 11, color: 'var(--txt-dim)', marginTop: 4 }}>
                {form.partialDayMonthlyMinutes == null ? 'No monthly limit.' : minutesLabel(form.partialDayMonthlyMinutes) + ' a month.'}
              </span>
            </div>
            <div style={{ minWidth: 0 }}>
              <label htmlFor="wp-partial-day-minimum-notice-in-days" style={label}>Minimum notice (days)</label>
              <input id="wp-partial-day-minimum-notice-in-days" aria-label="Partial Day minimum notice in days" type="number" min={0} step={1} disabled={!canEdit} style={input} value={form.partialDayNoticeDays}
                onChange={(e) => set({ partialDayNoticeDays: Math.max(0, Math.floor(Number(e.target.value) || 0)) })} />
              <span style={{ display: 'block', fontSize: 11, color: 'var(--txt-dim)', marginTop: 4 }}>0 means no notice rule.</span>
            </div>
          </div>
          <div>
            <span style={label}>Allowed modes</span>
            <div style={{ display: 'flex', gap: 8, flexWrap: 'wrap' }}>
              {PD_MODES.map((m) => {
                const on = form.partialDayAllowedModes.includes(m.key);
                return (
                  <button key={m.key} type="button" aria-pressed={on} disabled={!canEdit} onClick={() => togglePdMode(m.key)}
                    style={{ display: 'inline-flex', alignItems: 'center', gap: 6, padding: '7px 12px', borderRadius: 999, fontSize: 12.5, fontWeight: 600, cursor: canEdit ? 'pointer' : 'default',
                      background: on ? 'var(--brand)' : 'var(--raised)', color: on ? '#fff' : 'var(--txt-mut)', border: '1px solid ' + (on ? 'var(--brand)' : 'var(--line2)') }}>
                    {on && <Check size={13} />}{m.label}
                  </button>
                );
              })}
            </div>
          </div>
        </div>

        <div style={card}>
          <Head icon={ShieldCheck} title="Approval" hint="Who decides a request." />
          <Choice options={APPROVALS} value={form.approvalMode} onChange={(k) => set({ approvalMode: k })} disabled={!canEdit} />
        </div>

        <div style={card}>
          <Head icon={CalendarOff} title="Restricted days" hint="Days on which work from home is not allowed." />
          <div style={{ display: 'flex', gap: 6, flexWrap: 'wrap' }}>
            {WEEKDAYS.map((d) => {
              const on = form.restrictedWeekdays.includes(d.key);
              return (
                <button key={d.key} type="button" aria-pressed={on} aria-label={d.full} disabled={!canEdit} onClick={() => toggleDay(d.key)}
                  style={{ minWidth: 46, padding: '7px 8px', borderRadius: 9, fontSize: 12.5, fontWeight: 600, cursor: canEdit ? 'pointer' : 'default',
                    background: on ? 'var(--risk)' : 'var(--raised)', color: on ? '#fff' : 'var(--txt-mut)', border: '1px solid ' + (on ? 'var(--risk)' : 'var(--line2)') }}>{d.short}</button>
              );
            })}
          </div>
          <label style={{ display: 'flex', gap: 8, alignItems: 'center', fontSize: 13, color: 'var(--txt)', cursor: canEdit ? 'pointer' : 'default' }}>
            <input type="checkbox" disabled={!canEdit} checked={form.restrictDayBeforeHoliday} onChange={(e) => set({ restrictDayBeforeHoliday: e.target.checked })} />
            Not the day before a holiday
          </label>
          <label style={{ display: 'flex', gap: 8, alignItems: 'center', fontSize: 13, color: 'var(--txt)', cursor: canEdit ? 'pointer' : 'default' }}>
            <input type="checkbox" disabled={!canEdit} checked={form.restrictDayAfterHoliday} onChange={(e) => set({ restrictDayAfterHoliday: e.target.checked })} />
            Not the day after a holiday
          </label>
          <span style={{ fontSize: 11, color: 'var(--txt-dim)' }}>Holidays are the ones set for the employee's location.</span>
        </div>

        <div style={card}>
          <Head icon={Ban} title="When a limit is exceeded" hint="What happens when a request would take an employee over a limit." />
          <Choice options={OVER_LIMIT} value={form.overLimitBehaviour} onChange={(k) => set({ overLimitBehaviour: k })} disabled={!canEdit} />
        </div>
      </div>

      {errors.length > 0 && canEdit && (
        <div role="alert" style={{ background: 'color-mix(in srgb, var(--risk) 9%, var(--panel))', border: '1px solid color-mix(in srgb, var(--risk) 28%, var(--line))', borderRadius: 10, padding: '9px 12px', color: 'var(--risk)', fontSize: 12.5 }}>
          {errors.map((e) => <div key={e}>{e}</div>)}
        </div>
      )}
      {saveError && <div role="alert" style={{ color: 'var(--risk)', fontSize: 12.5 }}>{saveError}</div>}

      <div style={{ display: 'flex', alignItems: 'center', gap: 10, justifyContent: 'flex-end', flexWrap: 'wrap', borderTop: '1px solid var(--line)', paddingTop: 14 }}>
        {!canEdit && <span style={{ marginRight: 'auto', fontSize: 12, color: 'var(--txt-dim)' }}>You can view this policy. Changing it needs the Configure permission for shifts and weekly offs.</span>}
        {canEdit && dirty && <span style={{ marginRight: 'auto', fontSize: 12, color: 'var(--txt-dim)' }}>{saved ? 'Unsaved changes' : 'Not created yet'}</span>}
        {canEdit && (
          <>
            {onClose && <button type="button" onClick={onClose} disabled={saving} style={{ padding: '8px 14px', borderRadius: 8, fontSize: 12.5, fontWeight: 600, background: 'var(--raised)', color: 'var(--txt-mut)', border: '1px solid var(--line2)', cursor: 'pointer' }}>Back to policies</button>}
            <button type="button" onClick={() => { setForm(saved ?? template ?? { ...NEW_POLICY }); setSaveError(''); }} disabled={!dirty || saving}
              style={{ padding: '8px 14px', borderRadius: 8, fontSize: 12.5, fontWeight: 600, background: 'var(--raised)', color: 'var(--txt-mut)', border: '1px solid var(--line2)', cursor: !dirty || saving ? 'not-allowed' : 'pointer', opacity: !dirty || saving ? 0.6 : 1 }}>
              Reset
            </button>
            <button type="button" data-testid="wfh-save" onClick={save} disabled={!dirty || saving || errors.length > 0}
              style={{ padding: '8px 18px', borderRadius: 8, fontSize: 12.5, fontWeight: 600, background: 'var(--brand)', color: '#fff', border: 'none', cursor: !dirty || saving || errors.length > 0 ? 'not-allowed' : 'pointer', opacity: !dirty || saving || errors.length > 0 ? 0.6 : 1 }}>
              {saving ? 'Saving...' : saved?.id ? 'Save policy' : 'Create policy'}
            </button>
          </>
        )}
      </div>
    </div>
  );
}
