import { useCallback, useEffect, useState } from 'react';
import { exitApi, type DocumentsState, type ExitCaseDetail, type ExitDocument, type FnfLine, type FnfSheet } from '../../api/exit';
import { useAuthStore } from '../../store/authStore';
import { useToast } from '../../context/ToastContext';
import { ConfirmDialog } from '../leave-config/leaveConfigUi';
import { btn, btnGhost, card, Field, fmt, fmtTime, input, labelStyle } from './shared';

const money = (n: number) => n.toLocaleString(undefined, { minimumFractionDigits: 2, maximumFractionDigits: 2 });
const DOC_LABEL: Record<string, string> = { RELIEVING: 'Relieving letter', EXPERIENCE: 'Experience letter', FNF_STATEMENT: 'F&F statement' };

function Lines({ title, lines, total, editable, onRemove }: { title: string; lines: FnfLine[]; total: number; editable: boolean; onRemove: (id: string) => void }) {
  return (
    <div style={{ flex: '1 1 320px', minWidth: 280 }}>
      <div style={labelStyle}>{title}</div>
      {lines.length === 0 ? <div style={{ fontSize: 13, color: 'var(--txt-mut)' }}>None</div> : (
        <ul style={{ margin: 0, padding: 0, listStyle: 'none', fontSize: 13 }}>
          {lines.map((l) => (
            <li key={l.id} style={{ display: 'flex', justifyContent: 'space-between', gap: 10, padding: '4px 0', borderBottom: '1px solid var(--line2)' }}>
              <span>{l.description}</span>
              <span style={{ whiteSpace: 'nowrap' }}>
                {money(l.amount)}
                {editable && l.manual && <button style={{ background: 'none', border: 'none', cursor: 'pointer', color: '#E5534B', marginLeft: 6 }} title="Remove" onClick={() => onRemove(l.id)}>×</button>}
              </span>
            </li>
          ))}
        </ul>
      )}
      <div style={{ display: 'flex', justifyContent: 'space-between', fontWeight: 700, fontSize: 13, paddingTop: 6 }}><span>Total {title.toLowerCase()}</span><span>{money(total)}</span></div>
    </div>
  );
}

/** US-E11: the F&F sheet - earnings, deductions, net payable or recoverable; locked once finalized. Read-only without approve rights. */
export function FnfCard({ caseId, editable, onChanged }: { caseId: string; editable: boolean; onChanged: () => void }) {
  const token = useAuthStore((s) => s.token)!;
  const { showToast } = useToast();
  const [sheet, setSheet] = useState<FnfSheet | null>(null);
  const [busy, setBusy] = useState(false);
  const [adding, setAdding] = useState(false);
  const [kind, setKind] = useState<'BONUS' | 'TDS' | 'MANUAL_EARNING' | 'MANUAL_DEDUCTION'>('BONUS');
  const [desc, setDesc] = useState('');
  const [amount, setAmount] = useState('');
  const [reopening, setReopening] = useState(false);
  const [reason, setReason] = useState('');
  const [error, setError] = useState('');
  const [confirmingFinalize, setConfirmingFinalize] = useState(false);

  useEffect(() => { exitApi.fnf(token, caseId).then(setSheet).catch((e) => showToast('error', e instanceof Error ? e.message : 'Could not load the F&F')); }, [token, caseId, showToast]);

  const run = async (fn: () => Promise<FnfSheet>, ok: string) => {
    setBusy(true);
    try { setSheet(await fn()); showToast('success', ok); onChanged(); }
    catch (e) { showToast('error', e instanceof Error ? e.message : 'Something went wrong'); }
    finally { setBusy(false); }
  };

  if (!sheet) return <div style={card}><div style={labelStyle}>Full &amp; Final settlement</div><div style={{ fontSize: 13, color: 'var(--txt-mut)' }}>Loading…</div></div>;
  const finalized = sheet.status === 'FINALIZED';
  const addLine = async () => {
    if (!desc.trim()) { setError('Enter a description'); return; }
    if (!(Number(amount) > 0)) { setError('Enter an amount greater than zero'); return; }
    setError('');
    await run(() => exitApi.addFnfLine(token, caseId, { kind, description: desc.trim(), amount: Number(amount) }), 'Line added');
    setAdding(false); setDesc(''); setAmount('');
  };

  return (
    <div style={{ ...card, display: 'grid', gap: 14 }}>
      <div style={{ display: 'flex', justifyContent: 'space-between', gap: 10, flexWrap: 'wrap', alignItems: 'center' }}>
        <div style={labelStyle}>Full &amp; Final settlement</div>
        <span style={{ fontSize: 11, fontWeight: 600, color: finalized ? '#3FB27F' : '#E0A93B', border: `1px solid ${finalized ? '#3FB27F' : '#E0A93B'}`, borderRadius: 10, padding: '2px 8px' }}>
          {finalized ? `Finalized ${fmtTime(sheet.finalizedAt!)}` : sheet.status === 'NOT_STARTED' ? 'Not started' : 'Draft'}
        </span>
      </div>
      {sheet.onHold && <div style={{ fontSize: 13, color: '#E0A93B' }}>F&amp;F is on hold. Release it from the case actions before finalizing.</div>}
      {sheet.reopenCount > 0 && <div style={{ fontSize: 12, color: 'var(--txt-mut)' }}>Reopened {sheet.reopenCount} time{sheet.reopenCount === 1 ? '' : 's'}. Last reason: {sheet.reopenReason}</div>}

      {!sheet.calculated ? (
        <div style={{ fontSize: 13, color: 'var(--txt-mut)' }}>The settlement has not been calculated yet.</div>
      ) : (
        <>
          <div style={{ display: 'flex', gap: 24, flexWrap: 'wrap' }}>
            <Lines title="Earnings" lines={sheet.earnings} total={sheet.totalEarnings} editable={editable && !finalized} onRemove={(id) => run(() => exitApi.removeFnfLine(token, caseId, id), 'Line removed')} />
            <Lines title="Deductions" lines={sheet.deductions} total={sheet.totalDeductions} editable={editable && !finalized} onRemove={(id) => run(() => exitApi.removeFnfLine(token, caseId, id), 'Line removed')} />
          </div>
          <div style={{ borderTop: '1px solid var(--line2)', paddingTop: 10, display: 'flex', justifyContent: 'space-between', flexWrap: 'wrap', gap: 8 }}>
            <div>
              <div style={{ fontSize: 12, color: sheet.recoverable ? '#E5534B' : 'var(--txt-mut)' }}>{sheet.netLabel}</div>
              <div style={{ fontSize: 24, fontWeight: 700, color: sheet.recoverable ? '#E5534B' : 'var(--txt)' }}>{money(Math.abs(sheet.netAmount))}</div>
            </div>
            <div style={{ fontSize: 13, color: 'var(--txt-mut)' }}>Payment date: <strong style={{ color: 'var(--txt)' }}>{fmt(sheet.paymentDate)}</strong></div>
          </div>
        </>
      )}
      {sheet.warnings.length > 0 && (
        <ul style={{ margin: 0, paddingLeft: 18, fontSize: 12, color: '#E0A93B' }}>{sheet.warnings.map((w, i) => <li key={i}>{w}</li>)}</ul>
      )}

      {editable && adding && !finalized && (
        <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(170px, 1fr))', gap: 12 }}>
          <Field label="Type">
            <select style={input} value={kind} onChange={(e) => setKind(e.target.value as typeof kind)}>
              <option value="BONUS">Bonus / incentive due</option><option value="TDS">TDS</option>
              <option value="MANUAL_EARNING">Other earning</option><option value="MANUAL_DEDUCTION">Other deduction</option>
            </select>
          </Field>
          <Field label="Description" error={error}><input style={input} maxLength={300} value={desc} onChange={(e) => { setDesc(e.target.value); setError(''); }} /></Field>
          <Field label="Amount"><input type="number" min={0} style={input} value={amount} onChange={(e) => { setAmount(e.target.value); setError(''); }} /></Field>
          <div style={{ display: 'flex', gap: 8, alignItems: 'end' }}>
            <button style={btn} disabled={busy} onClick={addLine}>Add</button>
            <button style={btnGhost} onClick={() => setAdding(false)}>Cancel</button>
          </div>
        </div>
      )}
      {editable && reopening && (
        <div style={{ display: 'grid', gap: 10 }}>
          <Field label="Reason for reopening" error={error}><input style={input} maxLength={2000} value={reason} onChange={(e) => { setReason(e.target.value); setError(''); }} /></Field>
          <div style={{ display: 'flex', gap: 8 }}>
            <button style={btn} disabled={busy} onClick={async () => {
              if (!reason.trim()) { setError('A reason is required to reopen'); return; }
              await run(() => exitApi.reopenFnf(token, caseId, reason.trim()), 'F&F reopened'); setReopening(false); setReason('');
            }}>Reopen</button>
            <button style={btnGhost} onClick={() => setReopening(false)}>Cancel</button>
          </div>
        </div>
      )}

      {editable && <div style={{ display: 'flex', gap: 8, flexWrap: 'wrap' }}>
        {!finalized && <button style={btnGhost} disabled={busy} onClick={() => run(() => exitApi.calculateFnf(token, caseId), 'F&F calculated')}>{sheet.calculated ? 'Recalculate' : 'Calculate F&F'}</button>}
        {!finalized && sheet.calculated && !adding && <button style={btnGhost} onClick={() => setAdding(true)}>+ Add line</button>}
        {!finalized && sheet.canFinalize && <button style={btn} disabled={busy} onClick={() => setConfirmingFinalize(true)}>Finalize</button>}
        {finalized && !reopening && <button style={btnGhost} onClick={() => setReopening(true)}>Reopen…</button>}
      </div>}
      {confirmingFinalize && (
        <ConfirmDialog title="Finalize F&F" body="Finalize the F&F? It cannot be edited afterwards without a reopen." confirmLabel="Finalize"
          onConfirm={() => run(() => exitApi.finalizeFnf(token, caseId), 'F&F finalized')} onClose={() => setConfirmingFinalize(false)} />
      )}
    </div>
  );
}

/** US-E12 (HR): generate the relieving and experience letters once clearance is complete and the F&F is final. */
export function DocumentsCard({ caseId, editable, refreshKey }: { caseId: string; editable: boolean; refreshKey?: unknown }) {
  const token = useAuthStore((s) => s.token)!;
  const { showToast } = useToast();
  const [state, setState] = useState<DocumentsState | null>(null);
  const [includeExp, setIncludeExp] = useState(false);
  const [override, setOverride] = useState('');
  const [error, setError] = useState('');
  const [busy, setBusy] = useState(false);
  const load = useCallback(() => { exitApi.documents(token, caseId).then(setState).catch(() => setState(null)); }, [token, caseId]);
  useEffect(load, [load, refreshKey]);
  if (!state) return null;

  const generate = async () => {
    if (state.experienceNeedsOverride && includeExp && !override.trim()) { setError('An override reason is required for an experience letter'); return; }
    setBusy(true);
    try {
      setState(await exitApi.generateDocuments(token, caseId, { includeExperience: includeExp, overrideReason: override.trim() || undefined }));
      showToast('success', 'Letters generated and emailed to the employee’s personal email');
    } catch (e) { showToast('error', e instanceof Error ? e.message : 'Could not generate the letters'); }
    finally { setBusy(false); }
  };

  return (
    <div style={{ ...card, display: 'grid', gap: 12 }}>
      <div style={labelStyle}>Exit documents</div>
      {state.documents.length > 0 && (
        <ul style={{ margin: 0, padding: 0, listStyle: 'none', fontSize: 13, display: 'grid', gap: 6 }}>
          {state.documents.map((d) => (
            <li key={d.id} style={{ display: 'flex', justifyContent: 'space-between', gap: 10 }}>
              <span>{DOC_LABEL[d.docType] ?? d.docType}{d.override ? ' (HR override)' : ''} <span style={{ color: 'var(--txt-mut)' }}>· {fmtTime(d.generatedAt)}{d.emailedAt ? ' · emailed' : ''}</span></span>
              <button style={btnGhost} onClick={() => exitApi.downloadDocument(token, d).catch((e) => showToast('error', e.message))}>Download</button>
            </li>
          ))}
        </ul>
      )}
      {state.blockedReason ? <div style={{ fontSize: 13, color: 'var(--txt-mut)' }}>{state.blockedReason}</div> : !editable ? (
        state.documents.length === 0 && <div style={{ fontSize: 13, color: 'var(--txt-mut)' }}>No letters have been generated yet.</div>
      ) : (
        <>
          {state.experienceNeedsOverride ? (
            <>
              <label style={{ fontSize: 13, display: 'flex', gap: 8, alignItems: 'center' }}>
                <input type="checkbox" checked={includeExp} onChange={(e) => { setIncludeExp(e.target.checked); setError(''); }} />
                Also generate an experience letter (not issued by default for this exit type)
              </label>
              {includeExp && <Field label="Override reason" error={error}><input style={input} maxLength={2000} value={override} onChange={(e) => { setOverride(e.target.value); setError(''); }} /></Field>}
            </>
          ) : <div style={{ fontSize: 12, color: 'var(--txt-mut)' }}>Generates the relieving and experience letters and emails them, with the F&amp;F statement, to the employee’s personal email.</div>}
          <div><button style={btn} disabled={busy} onClick={generate}>{state.documents.some((d) => d.docType !== 'FNF_STATEMENT') ? 'Regenerate letters' : 'Generate letters'}</button></div>
        </>
      )}
    </div>
  );
}

/** US-E13: people who still report to the leaver; HR assigns a new manager before the last working day. */
export function ReporteesCard({ detail }: { detail: ExitCaseDetail }) {
  const token = useAuthStore((s) => s.token)!;
  const [rows, setRows] = useState<{ userId: string; name: string; code: string | null }[]>([]);
  const live = detail.exitCase.status === 'APPROVED' || detail.exitCase.status === 'CLEARANCE_COMPLETED';
  useEffect(() => { if (live) exitApi.reportees(token, detail.exitCase.id).then(setRows).catch(() => setRows([])); }, [token, detail.exitCase.id, live]);
  if (!live || rows.length === 0) return null;
  return (
    <div style={{ ...card, borderColor: '#E0A93B' }}>
      <div style={labelStyle}>Reportees need a new manager</div>
      <div style={{ fontSize: 13, marginBottom: 6 }}>
        {rows.length} employee{rows.length === 1 ? '' : 's'} still report to {detail.exitCase.employeeName}. Assign a new reporting manager before {fmt(detail.exitCase.finalLwd)}; otherwise they move to {detail.exitCase.employeeName}’s manager on the last working day.
      </div>
      <div style={{ fontSize: 13, color: 'var(--txt-mut)' }}>{rows.map((r) => r.name).join(', ')}</div>
    </div>
  );
}

/** US-E12 (employee): Me → Exit → Documents. */
export function MyDocumentsCard() {
  const token = useAuthStore((s) => s.token)!;
  const { showToast } = useToast();
  const [docs, setDocs] = useState<ExitDocument[] | null>(null);
  useEffect(() => { exitApi.myDocuments(token).then(setDocs).catch(() => setDocs([])); }, [token]);
  if (!docs || docs.length === 0) return null;
  return (
    <div style={{ ...card, display: 'grid', gap: 10 }}>
      <div style={labelStyle}>Documents</div>
      <ul style={{ margin: 0, padding: 0, listStyle: 'none', display: 'grid', gap: 8, fontSize: 13 }}>
        {docs.map((d) => (
          <li key={d.id} style={{ display: 'flex', justifyContent: 'space-between', gap: 10, alignItems: 'center' }}>
            <span>{DOC_LABEL[d.docType] ?? d.docType} <span style={{ color: 'var(--txt-mut)' }}>· {fmtTime(d.generatedAt)}</span></span>
            <button style={btn} onClick={() => exitApi.downloadDocument(token, d).catch((e) => showToast('error', e.message))}>Download</button>
          </li>
        ))}
      </ul>
    </div>
  );
}
