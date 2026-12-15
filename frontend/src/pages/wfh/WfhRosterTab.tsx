import { useCallback, useEffect, useId, useMemo, useState } from 'react';
import { CalendarDays, ChevronLeft, ChevronRight, Building2, Trash2 } from 'lucide-react';
import {
  wfhAnchorApi, WEEK_DAYS,
  type AnchorRule, type AnchorScopes, type AnchorScopeType, type Roster, type RosterStatus, type WeekDay,
} from '../../api/wfhAnchor';
import WfhBlackoutPanel from './WfhBlackoutPanel';
import './wfhRoster.css';

/**
 * WFH-05: the hybrid roster. HR or a manager sets the office (anchor) days for a team, department or location,
 * and the week below shows who is planned in the office, working from home, on leave, off or remote, with the
 * headcount per day. Layout is container-query based (wfhRoster.css), so it holds at any width and zoom.
 */
const SCOPE_LABEL: Record<AnchorScopeType | 'ALL', string> = { ALL: 'Everyone', TEAM: 'Team', DEPARTMENT: 'Department', LOCATION: 'Location' };

const STATUS: Record<RosterStatus, { full: string; short: string; tone: string }> = {
  OFFICE: { full: 'Office', short: 'O', tone: 'ok' },
  WFH: { full: 'WFH', short: 'W', tone: 'info' },
  WFH_PENDING: { full: 'WFH pending', short: 'P', tone: 'pend' },
  LEAVE: { full: 'Leave', short: 'L', tone: 'warn' },
  OFF: { full: 'Off', short: '-', tone: 'off' },
  REMOTE: { full: 'Remote', short: 'R', tone: 'remote' },
};

const pad = (n: number) => String(n).padStart(2, '0');
const iso = (d: Date) => `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}`;
const parse = (s: string) => { const [y, m, d] = s.split('-').map(Number); return new Date(y, m - 1, d); };
const addDays = (s: string, n: number) => { const d = parse(s); d.setDate(d.getDate() + n); return iso(d); };
const mondayOf = (d: Date) => { const x = new Date(d); x.setDate(x.getDate() - ((x.getDay() + 6) % 7)); return iso(x); };
const fmt = (s: string, withYear = false) => parse(s).toLocaleDateString('en-IN', { day: 'numeric', month: 'short', ...(withYear ? { year: 'numeric' } : {}) });
const num = (n: number) => String(Math.round(n * 10) / 10);
const sameDays = (a: WeekDay[], b: Set<WeekDay>) => a.length === b.size && a.every(d => b.has(d));

export default function WfhRosterTab({ token }: { token: string }) {
  const uid = useId();
  const [scopes, setScopes] = useState<AnchorScopes | null>(null);
  const [rules, setRules] = useState<AnchorRule[]>([]);
  const [scopeType, setScopeType] = useState<AnchorScopeType | 'ALL'>('TEAM');
  const [scopeId, setScopeId] = useState<string>('');
  const [weekStart, setWeekStart] = useState(() => mondayOf(new Date()));
  const [roster, setRoster] = useState<Roster | null>(null);
  const [draft, setDraft] = useState<Set<WeekDay>>(new Set());
  const [error, setError] = useState<string | null>(null);
  const [notice, setNotice] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  // scopes and rules, once
  useEffect(() => {
    let live = true;
    Promise.all([wfhAnchorApi.scopes(token), wfhAnchorApi.rules(token)]).then(([s, r]) => {
      if (!live) return;
      setScopes(s); setRules(r);
      if (s.canSetOrgWide) { setScopeType('ALL'); setScopeId(''); }
      else { setScopeType('TEAM'); setScopeId(s.teams[0]?.id ?? ''); }
    }).catch(e => live && setError(e instanceof Error ? e.message : 'Could not load.'));
    return () => { live = false; };
  }, [token]);

  const loadRoster = useCallback(() => {
    if (!scopes) return;
    if (scopeType !== 'ALL' && !scopeId) { setRoster(null); return; }
    wfhAnchorApi.roster(token, weekStart, scopeType, scopeType === 'ALL' ? undefined : scopeId)
      .then(r => { setRoster(r); setError(null); })
      .catch(e => setError(e instanceof Error ? e.message : 'Could not load the roster.'));
  }, [token, scopes, scopeType, scopeId, weekStart]);
  useEffect(() => { loadRoster(); }, [loadRoster]);

  const options = useMemo(() => {
    if (!scopes) return [];
    return scopeType === 'TEAM' ? scopes.teams : scopeType === 'DEPARTMENT' ? scopes.departments : scopeType === 'LOCATION' ? scopes.locations : [];
  }, [scopes, scopeType]);

  const ownRule = useMemo(() => rules.find(r => r.scopeType === scopeType && r.scopeId === scopeId) ?? null, [rules, scopeType, scopeId]);
  useEffect(() => { setDraft(new Set(ownRule?.days ?? [])); setNotice(null); }, [ownRule, scopeType, scopeId]);

  const canEdit = !!scopes && scopeType !== 'ALL' && !!scopeId && (scopes.canSetOrgWide || scopeType === 'TEAM');
  const dirty = !sameDays(ownRule?.days ?? [], draft);

  function changeScopeType(t: AnchorScopeType | 'ALL') {
    setScopeType(t);
    if (t === 'ALL') { setScopeId(''); return; }
    const first = (t === 'TEAM' ? scopes?.teams : t === 'DEPARTMENT' ? scopes?.departments : scopes?.locations)?.[0];
    setScopeId(first?.id ?? '');
  }

  async function reloadRules() { setRules(await wfhAnchorApi.rules(token)); }

  async function save() {
    if (!canEdit) return;
    setBusy(true); setError(null); setNotice(null);
    try {
      await wfhAnchorApi.save(scopeType, scopeId, [...draft], token);
      await reloadRules(); loadRoster();
      setNotice('Office days saved.');
    } catch (e) { setError(e instanceof Error ? e.message : 'Could not save.'); }
    finally { setBusy(false); }
  }

  async function remove(rule: AnchorRule) {
    setBusy(true); setError(null); setNotice(null);
    try {
      await wfhAnchorApi.remove(rule.id, token);
      await reloadRules(); loadRoster();
      setNotice(`Office days removed for ${rule.scopeName}.`);
    } catch (e) { setError(e instanceof Error ? e.message : 'Could not remove.'); }
    finally { setBusy(false); }
  }

  const toggle = (d: WeekDay) => setDraft(prev => { const n = new Set(prev); if (n.has(d)) n.delete(d); else n.add(d); return n; });

  // hide weekend columns nobody works, but keep at least Monday to Friday
  const shownIdx = useMemo(() => {
    if (!roster) return [0, 1, 2, 3, 4];
    const idx = roster.days.map((_, i) => i).filter(i => i < 5 || roster.members.some(m => m.cells[i]?.status !== 'OFF'));
    return idx.length ? idx : [0, 1, 2, 3, 4];
  }, [roster]);

  const wfhTotal = roster ? roster.occupancy.reduce((s, o) => s + o.wfh, 0) : 0;
  const anchorWfh = roster ? roster.members.reduce((s, m) => s + m.cells.filter(c => c.anchor && (c.status === 'WFH' || c.status === 'WFH_PENDING')).length, 0) : 0;
  const names = (ds: WeekDay[]) => ds.map(d => WEEK_DAYS.find(w => w.key === d)?.short ?? d).join(', ');

  const label: React.CSSProperties = { fontSize: 11.5, fontWeight: 600, color: 'var(--txt-mut)' };

  return (
    <div className="wr-wrap" data-testid="wfh-roster">
      <div className="wr-card">
        <div className="wr-head">
          <div className="wr-title"><CalendarDays size={18} aria-hidden /> <span>Hybrid roster</span></div>
          <p className="wr-sub">Set the days a group is in the office, and see who is planned in the office or working from home each week.</p>
        </div>

        <div className="wr-controls">
          {scopes?.canSetOrgWide ? (
            <>
              <div className="wr-field">
                <label htmlFor={`${uid}-type`} style={label}>Show</label>
                <select id={`${uid}-type`} className="wr-input" value={scopeType} onChange={e => changeScopeType(e.target.value as AnchorScopeType | 'ALL')}>
                  {(['ALL', 'TEAM', 'DEPARTMENT', 'LOCATION'] as const).map(t => <option key={t} value={t}>{SCOPE_LABEL[t]}</option>)}
                </select>
              </div>
              {scopeType !== 'ALL' && (
                <div className="wr-field wr-field--grow">
                  <label htmlFor={`${uid}-scope`} style={label}>{SCOPE_LABEL[scopeType]}</label>
                  <select id={`${uid}-scope`} className="wr-input" value={scopeId} onChange={e => setScopeId(e.target.value)}>
                    {options.length === 0 && <option value="">None available</option>}
                    {options.map(o => <option key={o.id} value={o.id}>{o.name} ({o.memberCount})</option>)}
                  </select>
                </div>
              )}
            </>
          ) : (
            <div className="wr-field wr-field--grow">
              <span style={label}>Showing</span>
              <div className="wr-static">{scopes?.teams[0]?.name ?? 'Your team'}</div>
            </div>
          )}
          <div className="wr-week" role="group" aria-label="Week">
            <button type="button" className="wr-btn wr-btn--icon" aria-label="Previous week" onClick={() => setWeekStart(addDays(weekStart, -7))}><ChevronLeft size={16} /></button>
            <button type="button" className="wr-btn" onClick={() => setWeekStart(mondayOf(new Date()))}>This week</button>
            <button type="button" className="wr-btn wr-btn--icon" aria-label="Next week" onClick={() => setWeekStart(addDays(weekStart, 7))}><ChevronRight size={16} /></button>
          </div>
        </div>
        <div className="wr-range" data-testid="wfh-roster-range">{fmt(weekStart)} to {fmt(addDays(weekStart, 6), true)}</div>
      </div>

      {error && <div role="alert" className="wr-msg wr-msg--err">{error}</div>}
      {notice && <div role="status" className="wr-msg wr-msg--ok">{notice}</div>}

      {scopeType !== 'ALL' && scopeId && (
        <div className="wr-card" data-testid="wfh-anchor-editor">
          <div className="wr-card-title">Office days</div>
          <p className="wr-sub">
            {ownRule
              ? <>Set for {ownRule.scopeName}: <strong>{names(ownRule.days)}</strong>. WFH on these days needs a reason and is flagged to the approver. Remote work mode employees are exempt.</>
              : <>No office days are set for this {SCOPE_LABEL[scopeType].toLowerCase()} yet.{roster && roster.anchorDays.length > 0 ? <> Its members follow <strong>{names(roster.anchorDays)}</strong> from another rule.</> : null}</>}
          </p>
          <div className="wr-days" role="group" aria-label="Office days">
            {WEEK_DAYS.map(d => {
              const on = draft.has(d.key);
              return (
                <button key={d.key} type="button" className={`wr-day${on ? ' is-on' : ''}`} aria-pressed={on} disabled={!canEdit || busy}
                  onClick={() => toggle(d.key)} title={d.long} data-testid={`anchor-day-${d.key}`}>
                  <span className="wr-day-long">{d.long}</span><span className="wr-day-short">{d.short}</span>
                </button>
              );
            })}
          </div>
          {canEdit ? (
            <div className="wr-actions">
              <button type="button" className="wr-btn wr-btn--primary" disabled={busy || !dirty || draft.size === 0} onClick={save} data-testid="anchor-save">Save office days</button>
              {ownRule && <button type="button" className="wr-btn wr-btn--danger" disabled={busy} onClick={() => remove(ownRule)} data-testid="anchor-remove"><Trash2 size={14} aria-hidden /> Remove</button>}
              {draft.size === 0 && dirty && <span className="wr-hint">Pick at least one day.</span>}
            </div>
          ) : (
            <p className="wr-hint">Only HR can set office days for a department or a location.</p>
          )}
        </div>
      )}

      <div className="wr-card" data-testid="wfh-roster-week">
        <div className="wr-card-title">Week view{roster ? `: ${roster.scopeName}` : ''}</div>
        {roster && (
          <div className="wr-stats">
            <span className="wr-stat"><b>{roster.members.length}</b> {roster.members.length === 1 ? 'person' : 'people'}</span>
            <span className="wr-stat"><b>{roster.anchorDays.length ? names(roster.anchorDays) : 'None'}</b> office days</span>
            <span className="wr-stat"><b>{num(wfhTotal)}</b> WFH days planned</span>
            {anchorWfh > 0 && <span className="wr-stat wr-stat--warn" data-testid="wfh-anchor-exceptions"><b>{anchorWfh}</b> on office days</span>}
          </div>
        )}

        {!roster ? (
          <p className="wr-hint">{scopeType !== 'ALL' && !scopeId ? 'Nothing to show yet.' : 'Loading the week.'}</p>
        ) : roster.members.length === 0 ? (
          <p className="wr-hint" data-testid="wfh-roster-empty">No one is in this group.</p>
        ) : (
          <div className="wr-matrix" style={{ ['--wr-cols' as string]: shownIdx.length }} role="table" aria-label="Weekly roster">
            <div className="wr-row wr-row--head" role="row">
              <div className="wr-name-h" role="columnheader">Team member</div>
              {shownIdx.map(i => {
                const d = roster.days[i];
                return (
                  <div key={d.date} role="columnheader" className={`wr-dayh${d.anchor ? ' is-anchor' : ''}`} data-testid={`roster-day-${i}`}>
                    <span className="wr-dayh-name">{d.dayName}</span>
                    <span className="wr-dayh-date">{fmt(d.date)}</span>
                    {d.anchor && <span className="wr-dayh-tag">Office day</span>}
                  </div>
                );
              })}
            </div>
            {roster.members.map(m => (
              <div key={m.userId} className="wr-row" role="row" data-testid="roster-row">
                <div className="wr-name" role="rowheader" title={`${m.name} (${m.workMode})`}>
                  <span className="wr-name-main">{m.name}</span>
                  <span className="wr-name-mode">{m.workMode}</span>
                </div>
                {shownIdx.map(i => {
                  const c = m.cells[i];
                  const s = STATUS[c.status];
                  const half = (c.status === 'WFH' || c.status === 'WFH_PENDING') && c.fraction < 1;
                  const tip = `${m.name}, ${roster.days[i].dayName} ${fmt(c.date)}: ${s.full}${half ? ' (half day)' : ''}${c.anchor ? ', office day' : ''}`;
                  const exception = c.anchor && (c.status === 'WFH' || c.status === 'WFH_PENDING');
                  return (
                    <div key={c.date} role="cell" title={tip} aria-label={tip} data-status={c.status}
                      className={`wr-cell tone-${s.tone}${c.anchor ? ' is-anchor' : ''}${exception ? ' is-exception' : ''}`}>
                      <span className="wr-full">{s.full}{half ? ' 1/2' : ''}</span>
                      <span className="wr-short">{s.short}</span>
                    </div>
                  );
                })}
              </div>
            ))}
            <div className="wr-row wr-row--occ" role="row" data-testid="roster-occupancy">
              <div className="wr-name-h" role="rowheader">Planned headcount</div>
              {shownIdx.map(i => {
                const o = roster.occupancy[i];
                return (
                  <div key={o.date} role="cell" className="wr-occ" title={`${fmt(o.date)}: ${num(o.office)} in the office, ${num(o.wfh)} working from home`}>
                    <span className="wr-occ-line wr-occ-line--office"><b>{num(o.office)}</b><i>in</i></span>
                    <span className="wr-occ-line wr-occ-line--wfh"><b>{num(o.wfh)}</b><i>home</i></span>
                  </div>
                );
              })}
            </div>
          </div>
        )}

        <div className="wr-legend" aria-label="Legend">
          {(['OFFICE', 'WFH', 'WFH_PENDING', 'LEAVE', 'OFF', 'REMOTE'] as RosterStatus[]).map(k => (
            <span key={k} className="wr-legend-item"><span className={`wr-dot tone-${STATUS[k].tone}`} aria-hidden />{STATUS[k].full}</span>
          ))}
          <span className="wr-legend-item"><span className="wr-dot wr-dot--ring" aria-hidden />Office day</span>
        </div>
        <p className="wr-hint">A pending WFH request counts as in the office until it is approved.</p>
      </div>

      {scopes?.canSetOrgWide && <WfhBlackoutPanel token={token} scopes={scopes} />}

      {rules.length > 0 && (
        <div className="wr-card" data-testid="wfh-anchor-rules">
          <div className="wr-card-title"><Building2 size={15} aria-hidden /> Office day rules</div>
          <div className="wr-rules">
            {rules.map(r => (
              <div key={r.id} className="wr-rule">
                <div className="wr-rule-main">
                  <span className="wr-rule-name">{r.scopeName}</span>
                  <span className="wr-rule-meta">{SCOPE_LABEL[r.scopeType]}, {r.memberCount} {r.memberCount === 1 ? 'person' : 'people'}</span>
                </div>
                <div className="wr-rule-days">{names(r.days)}</div>
                <button type="button" className="wr-btn" onClick={() => { setScopeType(r.scopeType); setScopeId(r.scopeId); }}>Open</button>
              </div>
            ))}
          </div>
          <p className="wr-hint">The most specific rule wins: team first, then department, then location.</p>
        </div>
      )}
    </div>
  );
}
