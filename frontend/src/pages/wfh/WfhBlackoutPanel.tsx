import { useCallback, useEffect, useId, useState } from 'react';
import { CalendarOff, Pencil, Plus, Trash2 } from 'lucide-react';
import { wfhBlackoutApi, type BlackoutScopeType, type WfhBlackout } from '../../api/wfhBlackout';
import type { AnchorScopes } from '../../api/wfhAnchor';
import './wfhRoster.css';

/**
 * WFH-06, HR: block Work From Home on a date range for the whole organisation, a location or a department.
 * Each blackout shows how many already approved days it touches; those are flagged to the managers, never cancelled.
 * Uses the roster's container-query styles (wfhRoster.css), so it holds at any width and zoom.
 */
const SCOPE_LABEL: Record<BlackoutScopeType, string> = { ORGANISATION: 'Whole organisation', LOCATION: 'Location', DEPARTMENT: 'Department' };

const pad = (n: number) => String(n).padStart(2, '0');
const iso = (d: Date) => `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}`;
const parse = (s: string) => { const [y, m, d] = s.split('-').map(Number); return new Date(y, m - 1, d); };
const fmt = (s: string, year = true) => parse(s).toLocaleDateString('en-IN', { day: 'numeric', month: 'short', ...(year ? { year: 'numeric' } : {}) });
const span = (b: { startDate: string; endDate: string }) => b.startDate === b.endDate ? fmt(b.startDate) : `${fmt(b.startDate, false)} to ${fmt(b.endDate)}`;
const openPicker = (e: React.MouseEvent<HTMLInputElement>) => { try { e.currentTarget.showPicker?.(); } catch { /* not allowed here */ } };

interface Draft { id: string | null; startDate: string; endDate: string; reason: string; scopeType: BlackoutScopeType; scopeId: string }
const blank = (): Draft => ({ id: null, startDate: '', endDate: '', reason: '', scopeType: 'ORGANISATION', scopeId: '' });

export default function WfhBlackoutPanel({ token, scopes }: { token: string; scopes: AnchorScopes | null }) {
  const uid = useId();
  const [items, setItems] = useState<WfhBlackout[] | null>(null);
  const [draft, setDraft] = useState<Draft | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [notice, setNotice] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  const load = useCallback(() => {
    wfhBlackoutApi.list(token).then(setItems).catch(e => setError(e instanceof Error ? e.message : 'Could not load the blackout dates.'));
  }, [token]);
  useEffect(() => { load(); }, [load]);

  const options = draft?.scopeType === 'LOCATION' ? scopes?.locations ?? [] : draft?.scopeType === 'DEPARTMENT' ? scopes?.departments ?? [] : [];

  function begin(b?: WfhBlackout) {
    setError(null); setNotice(null);
    setDraft(b ? { id: b.id, startDate: b.startDate, endDate: b.endDate, reason: b.reason, scopeType: b.scopeType, scopeId: b.scopeId ?? '' }
      : { ...blank(), startDate: iso(new Date()), endDate: iso(new Date()) });
  }

  function changeScope(t: BlackoutScopeType) {
    if (!draft) return;
    const first = t === 'LOCATION' ? scopes?.locations[0] : t === 'DEPARTMENT' ? scopes?.departments[0] : undefined;
    setDraft({ ...draft, scopeType: t, scopeId: first?.id ?? '' });
  }

  async function save() {
    if (!draft) return;
    if (!draft.startDate || !draft.endDate) { setError('Pick the start and end dates.'); return; }
    if (draft.endDate < draft.startDate) { setError('The end date cannot be before the start date.'); return; }
    if (!draft.reason.trim()) { setError('Give a reason, so people know why Work From Home is blocked.'); return; }
    if (draft.scopeType !== 'ORGANISATION' && !draft.scopeId) { setError(`Choose a ${SCOPE_LABEL[draft.scopeType].toLowerCase()}.`); return; }
    setBusy(true); setError(null); setNotice(null);
    const payload = { startDate: draft.startDate, endDate: draft.endDate, reason: draft.reason.trim(), scopeType: draft.scopeType, scopeId: draft.scopeType === 'ORGANISATION' ? null : draft.scopeId };
    try {
      const saved = draft.id ? await wfhBlackoutApi.update(draft.id, payload, token) : await wfhBlackoutApi.create(payload, token);
      setDraft(null); load();
      setNotice(saved.flaggedCount > 0
        ? `Saved. ${saved.flaggedCount} approved Work From Home ${saved.flaggedCount === 1 ? 'day falls' : 'days fall'} in it. Their managers were told. Nothing was cancelled.`
        : 'Blackout saved.');
    } catch (e) { setError(e instanceof Error ? e.message : 'Could not save.'); }
    finally { setBusy(false); }
  }

  async function remove(b: WfhBlackout) {
    setBusy(true); setError(null); setNotice(null);
    try { await wfhBlackoutApi.remove(b.id, token); load(); setNotice('Blackout removed.'); }
    catch (e) { setError(e instanceof Error ? e.message : 'Could not remove.'); }
    finally { setBusy(false); }
  }

  const label: React.CSSProperties = { fontSize: 11.5, fontWeight: 600, color: 'var(--txt-mut)' };
  const today = iso(new Date());

  return (
    <div className="wr-card" data-testid="wfh-blackouts">
      <div className="wb-head">
        <div className="wr-card-title" style={{ marginBottom: 0 }}><CalendarOff size={15} aria-hidden /> Blackout dates</div>
        {!draft && <button type="button" className="wr-btn wr-btn--primary" onClick={() => begin()} data-testid="blackout-add"><Plus size={14} aria-hidden /> Add blackout</button>}
      </div>
      <p className="wr-sub">Block Work From Home on dates when everyone has to be in the office, such as an audit week or a client visit. People cannot request those dates, and the reason is shown to them.</p>

      {error && <div role="alert" className="wr-msg wr-msg--err" style={{ marginTop: 10 }}>{error}</div>}
      {notice && <div role="status" className="wr-msg wr-msg--ok" style={{ marginTop: 10 }}>{notice}</div>}

      {draft && (
        <div className="wb-form" data-testid="blackout-form">
          <div className="wb-grid">
            <div className="wr-field">
              <label htmlFor={`${uid}-from`} style={label}>From</label>
              <input id={`${uid}-from`} type="date" className="wr-input" value={draft.startDate} onClick={openPicker}
                onChange={e => setDraft({ ...draft, startDate: e.target.value, endDate: draft.endDate && draft.endDate < e.target.value ? e.target.value : draft.endDate })} />
            </div>
            <div className="wr-field">
              <label htmlFor={`${uid}-to`} style={label}>To</label>
              <input id={`${uid}-to`} type="date" className="wr-input" value={draft.endDate} min={draft.startDate || undefined} onClick={openPicker}
                onChange={e => setDraft({ ...draft, endDate: e.target.value })} />
            </div>
            <div className="wr-field">
              <label htmlFor={`${uid}-scope`} style={label}>Applies to</label>
              <select id={`${uid}-scope`} className="wr-input" value={draft.scopeType} onChange={e => changeScope(e.target.value as BlackoutScopeType)}>
                {(['ORGANISATION', 'LOCATION', 'DEPARTMENT'] as const).map(t => <option key={t} value={t}>{SCOPE_LABEL[t]}</option>)}
              </select>
            </div>
            {draft.scopeType !== 'ORGANISATION' && (
              <div className="wr-field">
                <label htmlFor={`${uid}-target`} style={label}>{SCOPE_LABEL[draft.scopeType]}</label>
                <select id={`${uid}-target`} className="wr-input" value={draft.scopeId} onChange={e => setDraft({ ...draft, scopeId: e.target.value })}>
                  {options.length === 0 && <option value="">None available</option>}
                  {options.map(o => <option key={o.id} value={o.id}>{o.name} ({o.memberCount})</option>)}
                </select>
              </div>
            )}
          </div>
          <div className="wr-field" style={{ marginTop: 10 }}>
            <label htmlFor={`${uid}-reason`} style={label}>Reason (required)</label>
            <textarea id={`${uid}-reason`} className="wr-input wb-text" rows={2} maxLength={500} value={draft.reason}
              onChange={e => setDraft({ ...draft, reason: e.target.value })} placeholder="For example: Audit week, everyone in the office" />
          </div>
          <div className="wr-actions">
            <button type="button" className="wr-btn wr-btn--primary" disabled={busy} onClick={save} data-testid="blackout-save">{draft.id ? 'Save changes' : 'Save blackout'}</button>
            <button type="button" className="wr-btn" disabled={busy} onClick={() => { setDraft(null); setError(null); }}>Cancel</button>
          </div>
        </div>
      )}

      {items === null ? (
        <p className="wr-hint">Loading.</p>
      ) : items.length === 0 ? (
        <p className="wr-hint" data-testid="blackout-empty">No blackout dates are set.</p>
      ) : (
        <div className="wb-list">
          {items.map(b => {
            const past = b.endDate < today;
            return (
              <div key={b.id} className={`wb-item${past ? ' is-past' : ''}`} data-testid="blackout-row">
                <div className="wb-when">
                  <span className="wb-dates">{span(b)}</span>
                  <span className="wb-scope">{b.scopeType === 'ORGANISATION' ? b.scopeName : `${SCOPE_LABEL[b.scopeType]}: ${b.scopeName}`}</span>
                </div>
                <div className="wb-reason">{b.reason}</div>
                <div className="wb-flag">
                  {past ? <span className="wb-tag">Past</span>
                    : b.flaggedCount > 0 ? <span className="wb-tag wb-tag--warn" data-testid="blackout-flagged" title="Approved days that were not cancelled. Their managers were told.">{b.flaggedCount} approved {b.flaggedCount === 1 ? 'day' : 'days'} flagged</span>
                    : <span className="wb-tag wb-tag--ok">No approved days affected</span>}
                </div>
                <div className="wb-actions">
                  <button type="button" className="wr-btn wr-btn--icon" aria-label={`Edit blackout ${span(b)}`} title="Edit" disabled={busy} onClick={() => begin(b)}><Pencil size={14} /></button>
                  <button type="button" className="wr-btn wr-btn--icon wr-btn--danger" aria-label={`Remove blackout ${span(b)}`} title="Remove" disabled={busy} onClick={() => remove(b)}><Trash2 size={14} /></button>
                </div>
              </div>
            );
          })}
        </div>
      )}
    </div>
  );
}
