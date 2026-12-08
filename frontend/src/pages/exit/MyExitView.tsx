import { useCallback, useEffect, useState } from 'react';
import { MyDocumentsCard } from './FnfViews';
import { MyInterviewCard } from './InterviewViews';
import { exitApi, type ExitCase, type MyExit, type ReasonCategory, type ResignPreview } from '../../api/exit';
import { useAuthStore } from '../../store/authStore';
import { useToast } from '../../context/ToastContext';
import {
  btn, btnGhost, btnDanger, card, CaseSummary, ClearanceProgress, Field, fmt, input, REASON_LABEL, StatusBadge, Timeline,
  today, WithdrawalNote, labelStyle, td, th, effectiveLwd,
} from './shared';

const EMAIL_RE = /^[^\s@]+@[^\s@]+\.[^\s@]+$/;
const PHONE_RE = /^[0-9+()\-\s]{7,20}$/;
const MAX_LETTER_BYTES = 5 * 1024 * 1024;

const daysBetween = (a: string, b: string) => Math.round((new Date(`${b}T00:00:00`).getTime() - new Date(`${a}T00:00:00`).getTime()) / 86400000);

function ResignForm({ preview, onCancel, onDone }: { preview: ResignPreview; onCancel: () => void; onDone: () => void }) {
  const token = useAuthStore((s) => s.token)!;
  const { showToast } = useToast();
  const [reasonCategory, setReasonCategory] = useState<ReasonCategory | ''>('');
  const [reasonDetail, setReasonDetail] = useState('');
  const [requestedLwd, setRequestedLwd] = useState('');
  const [personalEmail, setPersonalEmail] = useState(preview.personalEmail ?? '');
  const [personalPhone, setPersonalPhone] = useState(preview.personalPhone ?? '');
  const [letter, setLetter] = useState<File | null>(null);
  const [errors, setErrors] = useState<Record<string, string>>({});
  const [busy, setBusy] = useState(false);

  const shortfall = requestedLwd && requestedLwd < preview.calculatedLwd ? daysBetween(requestedLwd, preview.calculatedLwd) : 0;

  const validate = () => {
    const e: Record<string, string> = {};
    if (!reasonCategory) e.reasonCategory = 'Select a reason category';
    if (!reasonDetail.trim()) e.reasonDetail = 'Enter the detailed reason';
    if (requestedLwd && (requestedLwd < today() || requestedLwd > preview.calculatedLwd)) e.requestedLwd = `Choose a date between today and ${fmt(preview.calculatedLwd)}`;
    if (!personalEmail.trim()) e.personalEmail = 'Personal email is required';
    else if (!EMAIL_RE.test(personalEmail.trim())) e.personalEmail = 'Enter a valid email address';
    if (!personalPhone.trim()) e.personalPhone = 'Phone is required';
    else if (!PHONE_RE.test(personalPhone.trim())) e.personalPhone = 'Enter a valid phone number';
    if (letter && letter.size > MAX_LETTER_BYTES) e.letter = 'The letter must be 5 MB or smaller';
    setErrors(e);
    return Object.keys(e).length === 0;
  };

  const submit = async () => {
    if (!validate()) return;
    setBusy(true);
    try {
      await exitApi.resign(token, {
        reasonCategory: reasonCategory as ReasonCategory, reasonDetail: reasonDetail.trim(),
        requestedLwd: requestedLwd || null, personalEmail: personalEmail.trim(), personalPhone: personalPhone.trim(),
      }, letter);
      showToast('success', 'Resignation submitted');
      onDone();
    } catch (e) {
      showToast('error', e instanceof Error ? e.message : 'Could not submit the resignation');
    } finally { setBusy(false); }
  };

  return (
    <div style={{ ...card, display: 'grid', gap: 16, maxWidth: 760 }}>
      <h3 style={{ margin: 0, fontSize: 16, color: 'var(--txt)' }}>Submit resignation</h3>
      <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(220px, 1fr))', gap: 14 }}>
        <Field label="Resignation date"><input style={{ ...input, opacity: .7 }} value={fmt(preview.resignationDate)} readOnly /></Field>
        <Field label={`Notice period as per policy${preview.probation ? ' (probation)' : ''}`}><input style={{ ...input, opacity: .7 }} value={`${preview.noticeDays} days`} readOnly /></Field>
        <Field label="System-calculated last working day"><input style={{ ...input, opacity: .7 }} value={fmt(preview.calculatedLwd)} readOnly /></Field>
        <Field label="Requested last working day (optional)" error={errors.requestedLwd}>
          <input type="date" style={input} value={requestedLwd} min={today()} max={preview.calculatedLwd} onChange={(e) => setRequestedLwd(e.target.value)} />
        </Field>
      </div>
      {shortfall > 0 && (
        <div style={{ ...card, borderColor: '#E0A93B', fontSize: 13 }}>
          Your requested date is {shortfall} day{shortfall === 1 ? '' : 's'} earlier than your notice period ends. The shortfall may be recovered or need a buyout, as decided by HR.
        </div>
      )}
      <Field label="Reason category" error={errors.reasonCategory}>
        <select style={input} value={reasonCategory} onChange={(e) => setReasonCategory(e.target.value as ReasonCategory)}>
          <option value="">Select…</option>
          {(Object.keys(REASON_LABEL) as ReasonCategory[]).map((k) => <option key={k} value={k}>{REASON_LABEL[k]}</option>)}
        </select>
      </Field>
      <Field label="Detailed reason" error={errors.reasonDetail}>
        <textarea style={{ ...input, minHeight: 90, resize: 'vertical' }} maxLength={4000} value={reasonDetail} onChange={(e) => setReasonDetail(e.target.value)} />
      </Field>
      <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(220px, 1fr))', gap: 14 }}>
        <Field label="Personal email (post-exit contact)" error={errors.personalEmail}>
          <input style={input} type="email" value={personalEmail} onChange={(e) => setPersonalEmail(e.target.value)} />
        </Field>
        <Field label="Phone (post-exit contact)" error={errors.personalPhone}>
          <input style={input} value={personalPhone} onChange={(e) => setPersonalPhone(e.target.value)} />
        </Field>
      </div>
      <Field label="Resignation letter (optional, PDF / Word / image, up to 5 MB)" error={errors.letter}>
        <input type="file" accept=".pdf,.doc,.docx,.png,.jpg,.jpeg" onChange={(e) => setLetter(e.target.files?.[0] ?? null)} />
      </Field>
      <div style={{ display: 'flex', gap: 10 }}>
        <button style={btn} disabled={busy} onClick={submit}>{busy ? 'Submitting…' : 'Submit resignation'}</button>
        <button style={btnGhost} disabled={busy} onClick={onCancel}>Cancel</button>
      </div>
    </div>
  );
}

function WithdrawBox({ c, onDone }: { c: ExitCase; onDone: () => void }) {
  const token = useAuthStore((s) => s.token)!;
  const { showToast } = useToast();
  const [open, setOpen] = useState(false);
  const [reason, setReason] = useState('');
  const [error, setError] = useState('');
  const [busy, setBusy] = useState(false);
  const approved = c.status === 'APPROVED';

  const submit = async () => {
    if (!reason.trim()) { setError('A reason is required'); return; }
    setBusy(true);
    try {
      await exitApi.withdraw(token, reason.trim());
      showToast('success', approved ? 'Withdrawal request sent for approval' : 'Resignation withdrawn');
      setOpen(false); setReason('');
      onDone();
    } catch (e) {
      showToast('error', e instanceof Error ? e.message : 'Could not withdraw');
    } finally { setBusy(false); }
  };

  if (!open) return <button style={btnGhost} onClick={() => setOpen(true)}>Withdraw</button>;
  return (
    <div style={{ ...card, display: 'grid', gap: 10, maxWidth: 560 }}>
      <div style={{ fontSize: 13, color: 'var(--txt-mut)' }}>
        {approved ? 'Your resignation is approved, so a withdrawal needs your manager’s and then HR’s approval.' : 'Your resignation has not been approved yet, so it will be withdrawn immediately.'}
      </div>
      <Field label="Reason for withdrawal" error={error}>
        <textarea style={{ ...input, minHeight: 70 }} maxLength={4000} value={reason} onChange={(e) => { setReason(e.target.value); setError(''); }} />
      </Field>
      <div style={{ display: 'flex', gap: 10 }}>
        <button style={btnDanger} disabled={busy} onClick={submit}>{approved ? 'Request withdrawal' : 'Withdraw resignation'}</button>
        <button style={btnGhost} disabled={busy} onClick={() => setOpen(false)}>Cancel</button>
      </div>
    </div>
  );
}

export default function MyExitView() {
  const token = useAuthStore((s) => s.token)!;
  const { showToast } = useToast();
  const [data, setData] = useState<MyExit | null>(null);
  const [resigning, setResigning] = useState(false);

  const load = useCallback(() => {
    exitApi.mine(token).then(setData).catch((e) => showToast('error', e instanceof Error ? e.message : 'Could not load your exit'));
  }, [token, showToast]);
  useEffect(load, [load]);

  if (!data) return <div style={{ color: 'var(--txt-mut)' }}>Loading…</div>;
  const active = data.active;

  if (resigning && data.canResign) {
    return <ResignForm preview={data.preview} onCancel={() => setResigning(false)} onDone={() => { setResigning(false); load(); }} />;
  }

  return (
    <div style={{ display: 'grid', gap: 16 }}>
      {!active && (
        <div style={{ ...card, textAlign: 'center', padding: 40 }}>
          <div style={{ fontSize: 16, fontWeight: 600, color: 'var(--txt)' }}>You have no active exit request</div>
          <div style={{ fontSize: 13, color: 'var(--txt-mut)', margin: '6px 0 16px' }}>
            If you decide to leave, you can submit your resignation here and track it until your last working day.
          </div>
          <button style={btn} onClick={() => setResigning(true)}>Resign</button>
        </div>
      )}

      {active && (
        <>
          <div style={{ ...card, display: 'grid', gap: 12 }}>
            <div style={{ display: 'flex', alignItems: 'center', gap: 12, flexWrap: 'wrap' }}>
              <StatusBadge status={active.exitCase.status} immediate={active.exitCase.immediate} />
              <span style={{ fontSize: 13, color: 'var(--txt)' }}>
                Last working day: <strong>{fmt(effectiveLwd(active.exitCase))}</strong>
                {!active.exitCase.finalLwd && <span style={{ color: 'var(--txt-mut)' }}> (proposed – not confirmed yet)</span>}
              </span>
            </div>
            {active.exitCase.status === 'UNDER_DISCUSSION' && active.exitCase.managerComment && (
              <div style={{ ...card, borderColor: '#5B8DEF', fontSize: 13 }}>
                <strong>Your manager’s note:</strong> {active.exitCase.managerComment}
              </div>
            )}
            <div>
              <div style={labelStyle}>Clearance progress</div>
              {active.exitCase.clearanceTotal > 0
                ? <ClearanceProgress cleared={active.exitCase.clearanceCleared} total={active.exitCase.clearanceTotal} />
                : <div style={{ fontSize: 13, color: 'var(--txt-mut)' }}>Clearance starts once HR approves your exit.</div>}
            </div>
            <WithdrawalNote c={active.exitCase} />
            {active.exitCase.actions.includes('WITHDRAW') && <WithdrawBox c={active.exitCase} onDone={load} />}
          </div>
          {(active.exitCase.status === 'APPROVED' || active.exitCase.status === 'CLEARANCE_COMPLETED') && <MyInterviewCard />}
          <CaseSummary detail={active} />
          <Timeline detail={active} />
        </>
      )}

      <MyDocumentsCard />

      {data.history.length > 0 && (
        <div style={card}>
          <div style={labelStyle}>Earlier requests</div>
          <table style={{ width: '100%', borderCollapse: 'collapse' }}>
            <thead><tr><th style={th}>Submitted</th><th style={th}>Status</th><th style={th}>Last working day</th></tr></thead>
            <tbody>
              {data.history.map((h) => (
                <tr key={h.id}><td style={td}>{fmt(h.resignationDate)}</td><td style={td}><StatusBadge status={h.status} /></td><td style={td}>{fmt(effectiveLwd(h))}</td></tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
    </div>
  );
}
