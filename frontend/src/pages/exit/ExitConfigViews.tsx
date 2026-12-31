import { useEffect, useState } from 'react';
import { exitApi, type ClearanceOwner, type ClearanceTemplateItem, type InterviewQuestion } from '../../api/exit';
import { employeesApi, type EmployeeRecord } from '../../api/employees';
import { useAuthStore } from '../../store/authStore';
import { useCan } from '../../lib/access';
import { useToast } from '../../context/ToastContext';
import { btn, btnGhost, card, DEPARTMENT_LABEL, input, labelStyle } from './shared';

const DEPARTMENTS = ['LINE_MANAGER', 'IT', 'ADMIN', 'FINANCE', 'HR'];
const check = (label: string, checked: boolean, disabled: boolean, onChange: (v: boolean) => void) => (
  <label style={{ fontSize: 12, display: 'flex', gap: 5, alignItems: 'center', whiteSpace: 'nowrap' }}>
    <input type="checkbox" disabled={disabled} checked={checked} onChange={(e) => onChange(e.target.checked)} />{label}
  </label>
);

/** The checklist template (department, task, due = LWD minus X days) and who owns each department. */
export function ClearanceConfig() {
  const token = useAuthStore((s) => s.token)!;
  const can = useCan();
  const { showToast } = useToast();
  const editable = can('exit_management', 'CONFIGURE');
  const [items, setItems] = useState<ClearanceTemplateItem[] | null>(null);
  const [owners, setOwners] = useState<ClearanceOwner[]>([]);
  const [people, setPeople] = useState<EmployeeRecord[]>([]);
  const [busy, setBusy] = useState(false);

  useEffect(() => {
    exitApi.clearanceTemplate(token).then(setItems).catch(() => setItems([]));
    exitApi.clearanceOwners(token).then(setOwners).catch(() => setOwners([]));
    employeesApi.list(token).then(setPeople).catch(() => setPeople([]));
  }, [token]);
  if (!items) return <div style={{ color: 'var(--txt-mut)' }}>Loading…</div>;

  const patch = (i: number, p: Partial<ClearanceTemplateItem>) => setItems(items.map((x, j) => (j === i ? { ...x, ...p } : x)));
  const save = async () => {
    if (items.some((i) => !i.title.trim())) { showToast('error', 'Every task needs a title'); return; }
    setBusy(true);
    try {
      setItems(await exitApi.saveClearanceTemplate(token, items));
      setOwners(await exitApi.saveClearanceOwners(token, owners));
      showToast('success', 'Clearance configuration saved. Exits already approved keep their tasks.');
    } catch (e) {
      showToast('error', e instanceof Error ? e.message : 'Could not save');
    } finally { setBusy(false); }
  };
  const nameOf = (id: string) => people.find((p) => p.userId === id)?.fullName ?? 'Unknown';

  return (
    <div style={{ display: 'grid', gap: 16 }}>
      <div style={{ ...card, display: 'grid', gap: 10 }}>
        <div style={labelStyle}>Checklist template</div>
        <div style={{ fontSize: 12, color: 'var(--txt-mut)' }}>Tasks are created when an exit is approved. Due date = last working day minus the days shown.</div>
        {items.map((t, i) => (
          <div key={t.id ?? i} style={{ display: 'flex', gap: 8, flexWrap: 'wrap', alignItems: 'center' }}>
            <select style={{ ...input, width: 130 }} disabled={!editable} value={t.department} onChange={(e) => patch(i, { department: e.target.value })}>
              {[...new Set([...DEPARTMENTS, t.department])].map((d) => <option key={d} value={d}>{DEPARTMENT_LABEL(d)}</option>)}
            </select>
            <input style={{ ...input, flex: '1 1 240px', width: 'auto' }} disabled={!editable} maxLength={200} value={t.title} onChange={(e) => patch(i, { title: e.target.value })} />
            <input type="number" min={0} max={365} title="Due (days before LWD)" style={{ ...input, width: 80 }} disabled={!editable} value={t.dueDaysBeforeLwd} onChange={(e) => patch(i, { dueDaysBeforeLwd: Number(e.target.value) })} />
            {check('Tracks assets', t.tracksAssets, !editable, (v) => patch(i, { tracksAssets: v }))}
            {check('Active', t.active, !editable, (v) => patch(i, { active: v }))}
            {editable && <button style={btnGhost} onClick={() => setItems(items.filter((_, j) => j !== i))}>Remove</button>}
          </div>
        ))}
        {editable && <div><button style={btnGhost} onClick={() => setItems([...items, { department: 'HR', title: '', dueDaysBeforeLwd: 3, tracksAssets: false, autoKey: null, active: true }])}>+ Add task</button></div>}
      </div>

      <div style={{ ...card, display: 'grid', gap: 10 }}>
        <div style={labelStyle}>Department owners</div>
        <div style={{ fontSize: 12, color: 'var(--txt-mut)' }}>The reporting manager owns the manager task. A department without an owner falls back to HR approvers.</div>
        {DEPARTMENTS.filter((d) => d !== 'LINE_MANAGER').map((d) => (
          <div key={d} style={{ display: 'flex', gap: 8, flexWrap: 'wrap', alignItems: 'center' }}>
            <strong style={{ width: 80, fontSize: 13 }}>{DEPARTMENT_LABEL(d)}</strong>
            {owners.filter((o) => o.department === d).map((o) => (
              <span key={o.userId} style={{ border: '1px solid var(--line2)', borderRadius: 12, padding: '2px 10px', fontSize: 12 }}>
                {o.userName ?? nameOf(o.userId)}
                {editable && <button style={{ background: 'none', border: 'none', cursor: 'pointer', color: 'var(--txt-mut)' }} onClick={() => setOwners(owners.filter((x) => !(x.department === d && x.userId === o.userId)))}>×</button>}
              </span>
            ))}
            {editable && (
              <select style={{ ...input, width: 200 }} value="" onChange={(e) => e.target.value && setOwners([...owners, { department: d, userId: e.target.value }])}>
                <option value="">+ Add owner…</option>
                {people.filter((p) => !owners.some((o) => o.department === d && o.userId === p.userId)).map((p) => <option key={p.userId} value={p.userId}>{p.fullName}</option>)}
              </select>
            )}
          </div>
        ))}
      </div>
      {editable && <div><button style={btn} disabled={busy} onClick={save}>{busy ? 'Saving…' : 'Save clearance configuration'}</button></div>}
    </div>
  );
}

/** The configurable questionnaire: rating scales (manager, growth, compensation, culture) and open-text questions. */
export function InterviewQuestionsConfig() {
  const token = useAuthStore((s) => s.token)!;
  const can = useCan();
  const { showToast } = useToast();
  const editable = can('exit_management', 'CONFIGURE');
  const [items, setItems] = useState<InterviewQuestion[] | null>(null);
  const [busy, setBusy] = useState(false);
  useEffect(() => { exitApi.interviewQuestions(token).then(setItems).catch(() => setItems([])); }, [token]);
  if (!items) return <div style={{ color: 'var(--txt-mut)' }}>Loading…</div>;

  const patch = (i: number, p: Partial<InterviewQuestion>) => setItems(items.map((x, j) => (j === i ? { ...x, ...p } : x)));
  const save = async () => {
    if (items.some((q) => !q.prompt.trim())) { showToast('error', 'Every question needs text'); return; }
    setBusy(true);
    try {
      setItems(await exitApi.saveInterviewQuestions(token, items));
      showToast('success', 'Questions saved');
    } catch (e) {
      showToast('error', e instanceof Error ? e.message : 'Could not save');
    } finally { setBusy(false); }
  };

  return (
    <div style={{ ...card, display: 'grid', gap: 10 }}>
      <div style={labelStyle}>Exit interview questions</div>
      <div style={{ fontSize: 12, color: 'var(--txt-mut)' }}>Questions that already have answers can be switched off but not deleted, so past interviews still read correctly.</div>
      {items.map((q, i) => (
        <div key={q.id ?? i} style={{ display: 'flex', gap: 8, flexWrap: 'wrap', alignItems: 'center' }}>
          <select style={{ ...input, width: 110 }} disabled={!editable} value={q.kind} onChange={(e) => patch(i, { kind: e.target.value as 'RATING' | 'TEXT' })}>
            <option value="RATING">Rating</option><option value="TEXT">Open text</option>
          </select>
          {q.kind === 'RATING' && (
            <input style={{ ...input, width: 130 }} disabled={!editable} maxLength={20} placeholder="Theme e.g. MANAGER" value={q.category ?? ''} onChange={(e) => patch(i, { category: e.target.value })} />
          )}
          <input style={{ ...input, flex: '1 1 260px', width: 'auto' }} disabled={!editable} maxLength={500} value={q.prompt} onChange={(e) => patch(i, { prompt: e.target.value })} />
          {check('Required', q.required, !editable, (v) => patch(i, { required: v }))}
          {check('Active', q.active, !editable, (v) => patch(i, { active: v }))}
          {editable && <button style={btnGhost} onClick={() => setItems(items.filter((_, j) => j !== i))}>Remove</button>}
        </div>
      ))}
      {editable && (
        <div style={{ display: 'flex', gap: 10 }}>
          <button style={btnGhost} onClick={() => setItems([...items, { kind: 'RATING', category: null, prompt: '', required: true, active: true }])}>+ Add question</button>
          <button style={btn} disabled={busy} onClick={save}>{busy ? 'Saving…' : 'Save questions'}</button>
        </div>
      )}
    </div>
  );
}
