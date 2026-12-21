import { useCallback, useEffect, useState } from 'react';
import { useToast } from '../../context/ToastContext';
import {
  leaveConfigApi,
  type LeaveYearChangeOption, type LeaveYearChangeOptions, type LeaveYearChangePreview, type LeaveYearChangeView,
  type LeaveYearDays, type LeaveYearSettings,
} from '../../api/leave';
import {
  Badge, ConfirmDialog, Dialog, FormError, Table, days, errMsg, fmtDate, hintS, inputS, labelS, primaryBtn, secondaryBtn, tdS,
} from './leaveConfigUi';

const MONTH_NAMES = ['January', 'February', 'March', 'April', 'May', 'June', 'July', 'August', 'September', 'October',
  'November', 'December'];

/** "April–March" for leave years starting in April. */
export function cycleLabel(startMonth: number): string {
  return `${MONTH_NAMES[startMonth - 1]}–${MONTH_NAMES[(startMonth + 10) % 12]}`;
}

function yearDays(list: LeaveYearDays[]): string {
  return list.map(y => `${y.label}: ${days(y.days)}d`).join(' · ');
}

function who(name: string | null, code: string | null): string {
  if (!name) return code ?? '–';
  return code ? `${name} (${code})` : name;
}

const sectionTitle: React.CSSProperties = { margin: '18px 0 8px', fontSize: 13, fontWeight: 700, color: 'var(--txt)' };
const scrollBox: React.CSSProperties = { maxHeight: 260, overflowY: 'auto' };

/**
 * YE-06: the month the leave year starts in (default January). Before any balance exists it is simply saved. After
 * that, "Change leave year" stretches or shrinks one leave year to meet the new start month, moving approved leave and
 * credits with it (preview first), and the latest change can be undone until its first moved date arrives.
 */
export default function LeaveYearSetting({ token, canConfigure }: { token: string; canConfigure: boolean }) {
  const { showToast } = useToast();
  const [settings, setSettings] = useState<LeaveYearSettings | null>(null);
  const [history, setHistory] = useState<LeaveYearChangeView[]>([]);
  const [month, setMonth] = useState(1);
  const [error, setError] = useState('');
  const [busy, setBusy] = useState(false);
  // the month the change dialog is for, fixed when it opens (a reload of the settings must not change it)
  const [changingTo, setChangingTo] = useState<number | null>(null);
  const [undoing, setUndoing] = useState<LeaveYearChangeView | null>(null);

  /** {@code resetMonth}: put the picker back on the saved month (first load, after a change or an undo), not on every reload. */
  const load = useCallback(async (resetMonth: boolean) => {
    try {
      const s = await leaveConfigApi.leaveYear(token);
      setSettings(s);
      if (resetMonth) setMonth(s.startMonth);
      setHistory(await leaveConfigApi.leaveYearChanges(token));
    } catch (e) {
      setError(errMsg(e));
    }
  }, [token]);
  // the picker follows the first answer only: a second load (React's dev double effect) must not undo a month just picked
  const [loadedOnce, setLoadedOnce] = useState(false);
  useEffect(() => {
    if (settings && !loadedOnce) { setMonth(settings.startMonth); setLoadedOnce(true); }
  }, [settings, loadedOnce]);
  useEffect(() => { void load(false); }, [load]);

  async function save() {
    setBusy(true);
    setError('');
    try {
      const s = await leaveConfigApi.updateLeaveYear(month, token);
      setSettings(s);
      showToast('success', `The leave year now starts in ${s.startMonthName}. Reload the page to see it everywhere.`);
    } catch (e) {
      setError(errMsg(e));
    } finally {
      setBusy(false);
    }
  }

  const editable = canConfigure && settings != null;
  const unchanged = settings == null || month === settings.startMonth;
  const current = settings?.current;
  const waiting = history.find(h => h.canUndo);
  return (
    <div style={{ border: '1px solid var(--line)', borderRadius: 10, padding: 16, marginBottom: 18, background: 'var(--panel)' }}>
      <h2 style={{ margin: '0 0 4px', fontSize: 15, fontWeight: 700 }}>Leave year</h2>
      <p style={hintS}>
        Balances, crediting, carry forward and year-end all follow the leave year.
        {current && <> The current leave year is <b>{current.label}</b> ({fmtDate(current.start)} – {fmtDate(current.end)}{current.months !== 12 && <>, {current.months} months</>}).</>}
        {waiting && settings?.next && <> From {fmtDate(settings.next.start)} leave years run {cycleLabel(waiting.startMonth)}{' '}
          ({settings.next.label} first).</>}
      </p>
      <div style={{ display: 'flex', gap: 12, alignItems: 'flex-end', flexWrap: 'wrap' }}>
        <div style={{ width: 180 }}>
          <label style={labelS} htmlFor="leave-year-start">Leave year starts in</label>
          <select id="leave-year-start" style={inputS} value={month} disabled={!editable || busy}
            onChange={e => setMonth(Number(e.target.value))}>
            {MONTH_NAMES.map((m, i) => <option key={m} value={i + 1}>{m}</option>)}
          </select>
        </div>
        {editable && !settings.locked && (
          <button type="button" style={primaryBtn(busy || unchanged)} disabled={busy || unchanged} onClick={save}>
            {busy ? 'Saving…' : 'Save'}
          </button>
        )}
        {editable && settings.locked && (
          <button type="button" style={primaryBtn(unchanged)} disabled={unchanged} onClick={() => setChangingTo(month)}>
            Change leave year…
          </button>
        )}
      </div>
      {settings?.locked && settings.lockReason && (
        <p style={{ ...hintS, margin: '10px 0 0' }}>{settings.lockReason}</p>
      )}
      {error && <FormError error={error} />}

      {history.length > 0 && (
        <>
          <h3 style={sectionTitle}>Leave-year changes</h3>
          <Table head={['Changed on', 'Change', 'Stretched / shrunk year', 'Reason', 'By', '']}>
            {history.map(h => {
              const summary = h.summary as Record<string, string | number | undefined>;
              return (
                <tr key={h.id}>
                  <td style={tdS}>{fmtDate(h.createdAt)}</td>
                  <td style={{ ...tdS, color: 'var(--txt)' }}>
                    {cycleLabel(h.previousStartMonth)} → {cycleLabel(h.startMonth)}
                    {summary.firstNewYearLabel && <div style={{ color: 'var(--txt-dim)', fontSize: 11.5 }}>
                      from {String(summary.firstNewYearLabel)} ({fmtDate(String(summary.firstNewYearStart ?? ''))})</div>}
                  </td>
                  <td style={tdS}>
                    {String(summary.reshapedLabelBefore ?? h.reshapedYear)}: ends {fmtDate(h.newEnd)} instead of {fmtDate(h.oldEnd)}
                    {summary.monthsAfter != null && <> ({String(summary.monthsAfter)} months)</>}
                  </td>
                  <td style={{ ...tdS, maxWidth: 240 }}>{h.reason ?? '–'}</td>
                  <td style={tdS}>{h.createdByName ?? '–'}</td>
                  <td style={{ ...tdS, textAlign: 'right' }}>
                    {h.status === 'UNDONE'
                      ? <Badge tone="dim">Undone {fmtDate(h.undoneAt)}</Badge>
                      : h.canUndo && canConfigure
                        ? <button type="button" style={secondaryBtn} onClick={() => setUndoing(h)}>Undo</button>
                        : <Badge tone="ok">Applied</Badge>}
                  </td>
                </tr>
              );
            })}
          </Table>
        </>
      )}

      {changingTo != null && settings && (
        <ChangeLeaveYearDialog token={token} startMonth={changingTo} onClose={() => setChangingTo(null)}
          onDone={async () => {
            const to = changingTo;
            setChangingTo(null);
            await load(true);
            showToast('success', `Leave years now run ${cycleLabel(to)}. Reload the page to see the new leave years everywhere.`);
          }} />
      )}
      {undoing && (
        <ConfirmDialog title="Undo the leave-year change?" danger confirmLabel="Undo change"
          body={`Leave years go back to ${cycleLabel(undoing.previousStartMonth)}: ${String(undoing.summary.reshapedLabelBefore ?? undoing.reshapedYear)} `
            + `ends on ${fmtDate(undoing.oldEnd)} again, and approved leave and credits move back. Everyone is told.`}
          onClose={() => setUndoing(null)}
          onConfirm={async () => {
            await leaveConfigApi.undoLeaveYearChange(undoing.id, token);
            await load(true);
            showToast('success', 'The leave-year change was undone. Reload the page to see the leave years everywhere.');
          }} />
      )}
    </div>
  );
}

/** Step 1: which leave year is stretched or shrunk. Step 2: the preview, a reason, apply. */
function ChangeLeaveYearDialog({ token, startMonth, onClose, onDone }: {
  token: string; startMonth: number; onClose(): void; onDone(): void | Promise<void>;
}) {
  const [options, setOptions] = useState<LeaveYearChangeOptions | null>(null);
  const [chosen, setChosen] = useState<string>('');
  const [preview, setPreview] = useState<LeaveYearChangePreview | null>(null);
  const [reason, setReason] = useState('');
  const [error, setError] = useState('');
  const [busy, setBusy] = useState(false);

  useEffect(() => {
    leaveConfigApi.leaveYearChangeOptions(startMonth, token)
      .then(o => { setOptions(o); if (o.options.length) setChosen(o.options[0].firstNewYearStart); })
      .catch(e => setError(errMsg(e)));
  }, [startMonth, token]);

  async function showPreview() {
    setBusy(true);
    setError('');
    try {
      setPreview(await leaveConfigApi.previewLeaveYearChange(startMonth, chosen, token));
    } catch (e) {
      setError(errMsg(e));
    } finally {
      setBusy(false);
    }
  }

  async function apply() {
    if (!reason.trim()) { setError('Give a reason for changing the leave year.'); return; }
    setBusy(true);
    setError('');
    try {
      await leaveConfigApi.applyLeaveYearChange(startMonth, chosen, reason.trim(), token);
      await onDone();
    } catch (e) {
      setError(errMsg(e));
      setBusy(false);
    }
  }

  return (
    <Dialog title={`Change the leave year to ${cycleLabel(startMonth)}`} kind="warn" width={820} onClose={onClose}>
      {!options && !error && <p style={hintS}>Loading…</p>}
      {options && !preview && (
        <>
          {options.blockedReason && <p style={{ ...hintS, color: 'var(--txt)' }}>{options.blockedReason}</p>}
          {options.direct && <p style={hintS}>No leave balances exist yet, so close this and use Save instead.</p>}
          {options.options.length > 0 && (
            <>
              <p style={hintS}>
                One leave year is stretched or shrunk so that the new start month begins the following calendar year. Credits
                follow the monthly rate for months added or removed, and approved leave dated after the change moves to its new
                leave year. Choose when the first {cycleLabel(startMonth)} leave year starts:
              </p>
              <div style={{ display: 'grid', gap: 10, marginBottom: 16 }}>
                {options.options.map(o => <OptionCard key={o.firstNewYearStart} option={o} checked={chosen === o.firstNewYearStart}
                  onSelect={() => setChosen(o.firstNewYearStart)} />)}
              </div>
            </>
          )}
          <FormError error={error} />
          <div style={{ display: 'flex', gap: 10, justifyContent: 'flex-end' }}>
            <button type="button" style={secondaryBtn} onClick={onClose}>Cancel</button>
            {options.options.length > 0 && (
              <button type="button" style={primaryBtn(busy || !chosen)} disabled={busy || !chosen} onClick={showPreview}>
                {busy ? 'Working…' : 'Preview the change'}
              </button>
            )}
          </div>
        </>
      )}
      {preview && <PreviewView preview={preview} />}
      {preview && (
        <>
          <label style={{ ...labelS, marginTop: 18 }} htmlFor="leave-year-reason">Reason (kept with the change and in the audit log)</label>
          <textarea id="leave-year-reason" style={{ ...inputS, minHeight: 64, resize: 'vertical' }} value={reason}
            onChange={e => setReason(e.target.value)} placeholder="e.g. Align the leave year with the financial year" />
          <div style={{ height: 12 }} />
          <FormError error={error} />
          <div style={{ display: 'flex', gap: 10, justifyContent: 'flex-end' }}>
            <button type="button" style={secondaryBtn} disabled={busy} onClick={() => { setPreview(null); setError(''); }}>Back</button>
            <button type="button" style={{ ...primaryBtn(busy), background: 'var(--risk)' }} disabled={busy} onClick={apply}>
              {busy ? 'Applying…' : 'Apply the change'}
            </button>
          </div>
        </>
      )}
      {!options && error && <FormError error={error} />}
    </Dialog>
  );
}

function OptionCard({ option: o, checked, onSelect }: { option: LeaveYearChangeOption; checked: boolean; onSelect(): void }) {
  const longer = o.monthsAfter > o.monthsBefore;
  return (
    <label style={{ display: 'flex', gap: 10, alignItems: 'flex-start', padding: 12, borderRadius: 8, cursor: 'pointer',
      border: `1px solid ${checked ? 'var(--brand)' : 'var(--line2)'}`, background: checked ? 'rgba(79,110,247,.06)' : 'var(--raised)' }}>
      <input type="radio" name="leave-year-option" checked={checked} onChange={onSelect} style={{ marginTop: 3 }} />
      <span style={{ fontSize: 13, color: 'var(--txt)', lineHeight: 1.5 }}>
        <b>{o.firstNewYearLabel} starts on {fmtDate(o.firstNewYearStart)}</b>
        <span style={{ display: 'block', color: 'var(--txt-mut)', fontSize: 12.5 }}>
          {o.reshapedLabelBefore}{o.currentYear ? ' (the current leave year)' : ' (next leave year)'} is {longer ? 'stretched' : 'shrunk'} to
          {' '}{fmtDate(o.reshapedStart)} – {fmtDate(o.newEnd)}: {o.monthsAfter} months instead of {o.monthsBefore}, shown as
          {' '}“{o.reshapedLabelAfter}”.
        </span>
      </span>
    </label>
  );
}

function PreviewView({ preview: p }: { preview: LeaveYearChangePreview }) {
  const o = p.option;
  return (
    <div>
      <p style={{ ...hintS, color: 'var(--txt)' }}>
        <b>{o.reshapedLabelBefore}</b> will run {fmtDate(o.reshapedStart)} – {fmtDate(o.newEnd)} ({o.monthsAfter} months instead
        of {o.monthsBefore}), and leave years run {cycleLabel(p.startMonth)} from <b>{o.firstNewYearLabel}</b> ({fmtDate(o.firstNewYearStart)}).
        {' '}{p.employeesNotified} employee{p.employeesNotified === 1 ? '' : 's'} will be notified. Nothing changes until you apply.
      </p>

      <h3 style={sectionTitle}>Credits in {o.reshapedLabelAfter}</h3>
      {p.credits.length === 0
        ? <p style={hintS}>No employee's entitlement for this leave year changes.</p>
        : (
          <Table head={['Leave type', 'Employees', 'Entitlement change (all employees)', 'Credits taken back now']}>
            {p.credits.map(c => (
              <tr key={c.leaveTypeName}>
                <td style={{ ...tdS, color: 'var(--txt)' }}>{c.leaveTypeName}</td>
                <td style={tdS}>{c.employees}</td>
                <td style={tdS}>{c.entitlementChange > 0 ? '+' : ''}{days(c.entitlementChange)} days</td>
                <td style={tdS}>{c.creditsTakenBack > 0 ? `${days(c.creditsTakenBack)} days` : '–'}</td>
              </tr>
            ))}
          </Table>
        )}
      {p.creditChanges.length > 0 && (
        <details style={{ marginTop: 8 }}>
          <summary style={{ fontSize: 12.5, cursor: 'pointer', color: 'var(--txt-mut)' }}>Per employee ({p.creditChanges.length})</summary>
          <div style={{ ...scrollBox, marginTop: 8 }}>
            <Table head={['Employee', 'Leave type', 'Year entitlement', 'Credited now → after']}>
              {p.creditChanges.map(c => (
                <tr key={`${c.employeeUserId}-${c.leaveTypeName}`}>
                  <td style={{ ...tdS, color: 'var(--txt)' }}>{who(c.employeeName, c.employeeCode)}</td>
                  <td style={tdS}>{c.leaveTypeName}</td>
                  <td style={tdS}>{days(c.entitlementBefore)} → {days(c.entitlementAfter)}</td>
                  <td style={tdS}>{days(c.creditedNow)} → {days(c.creditedAfter)}</td>
                </tr>
              ))}
            </Table>
          </div>
        </details>
      )}

      <h3 style={sectionTitle}>Approved leave that moves to another leave year ({p.approvedMoves.length})</h3>
      {p.approvedMoves.length === 0
        ? <p style={hintS}>No approved leave is dated where the leave years change.</p>
        : (
          <div style={scrollBox}>
            <Table head={['Employee', 'Leave', 'Dates', 'Counted now', 'Counted after']}>
              {p.approvedMoves.map(m => (
                <tr key={m.requestId}>
                  <td style={{ ...tdS, color: 'var(--txt)' }}>{who(m.employeeName, m.employeeCode)}</td>
                  <td style={tdS}>{m.leaveTypeName}</td>
                  <td style={tdS}>{fmtDate(m.startDate)}{m.endDate !== m.startDate && <> – {fmtDate(m.endDate)}</>}</td>
                  <td style={tdS}>{yearDays(m.before)}</td>
                  <td style={{ ...tdS, color: 'var(--txt)' }}>{yearDays(m.after)}</td>
                </tr>
              ))}
            </Table>
          </div>
        )}
      {p.pendingMoves.length > 0 && (
        <p style={{ ...hintS, marginTop: 8 }}>
          {p.pendingMoves.length} pending request{p.pendingMoves.length === 1 ? '' : 's'} will count in other leave years too; the
          balance is checked again when {p.pendingMoves.length === 1 ? 'it is' : 'they are'} approved.
        </p>
      )}

      {p.leaveDebts.length > 0 && (
        <>
          <h3 style={sectionTitle}>Would be in leave debt ({p.leaveDebts.length})</h3>
          <p style={hintS}>
            These balances would be below zero by more than the credits still to come. The days go to the next payroll run's
            review (loss of pay or waived), like any leave debt.
          </p>
          <div style={scrollBox}>
            <Table head={['Employee', 'Leave', 'Leave year', 'Balance now → after', 'Still to come', 'Debt']}>
              {p.leaveDebts.map(d => (
                <tr key={`${d.employeeUserId}-${d.leaveTypeName}-${d.yearLabel}`}>
                  <td style={{ ...tdS, color: 'var(--txt)' }}>{who(d.employeeName, d.employeeCode)}</td>
                  <td style={tdS}>{d.leaveTypeName}</td>
                  <td style={tdS}>{d.yearLabel}</td>
                  <td style={tdS}>{days(d.before)} → {days(d.after)}</td>
                  <td style={tdS}>{days(d.upcoming)}</td>
                  <td style={{ ...tdS, color: 'var(--risk)' }}>{days(d.debt)} days</td>
                </tr>
              ))}
            </Table>
          </div>
        </>
      )}

      {p.optionalHolidays.length > 0 && (
        <>
          <h3 style={sectionTitle}>Optional holidays over the allowance ({p.optionalHolidays.length})</h3>
          <p style={hintS}>Already chosen optional holidays stay; these employees just can't choose more in that leave year.</p>
          <Table head={['Employee', 'Leave year', 'Chosen', 'Allowed']}>
            {p.optionalHolidays.map(w => (
              <tr key={`${w.employeeUserId}-${w.yearLabel}`}>
                <td style={{ ...tdS, color: 'var(--txt)' }}>{who(w.employeeName, w.employeeCode)}</td>
                <td style={tdS}>{w.yearLabel}</td>
                <td style={tdS}>{w.picks}</td>
                <td style={tdS}>{w.allowance}</td>
              </tr>
            ))}
          </Table>
        </>
      )}

      <p style={{ ...hintS, marginTop: 16 }}>
        Not changed: closed leave years, leave already taken, attendance penalties, payroll runs and encashments. They are all
        dated before the change.
      </p>
    </div>
  );
}
