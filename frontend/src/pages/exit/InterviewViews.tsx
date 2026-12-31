import { useEffect, useState } from 'react';
import { exitApi, type InterviewAnswerInput, type InterviewResponse, type InterviewState, type InterviewSummary } from '../../api/exit';
import { useAuthStore } from '../../store/authStore';
import { useToast } from '../../context/ToastContext';
import { btn, card, fmt, fmtTime, input, labelStyle } from './shared';

// ---------------------------------------------------------------------------------------------------- employee

/** The employee's exit interview: a pending task once the window opens, locked after submission. */
export function MyInterviewCard() {
  const token = useAuthStore((s) => s.token)!;
  const { showToast } = useToast();
  const [state, setState] = useState<InterviewState | null>(null);
  const [answers, setAnswers] = useState<Record<string, InterviewAnswerInput>>({});
  const [errors, setErrors] = useState<Record<string, string>>({});
  const [busy, setBusy] = useState(false);

  useEffect(() => { exitApi.myInterview(token).then(setState).catch(() => setState(null)); }, [token]);
  if (!state || state.state === 'UNAVAILABLE') return null;

  if (state.state === 'NOT_OPEN') {
    return <div style={{ ...card, fontSize: 13, color: 'var(--txt-mut)' }}>Your exit interview opens on {fmt(state.opensOn)}.</div>;
  }
  if (state.state === 'SUBMITTED') {
    return <div style={{ ...card, fontSize: 13 }}><strong>Exit interview</strong> – submitted{state.submittedAt ? ` on ${fmtTime(state.submittedAt)}` : ''}. Your answers are locked and visible only to HR.</div>;
  }

  const set = (id: string, patch: Partial<InterviewAnswerInput>) => {
    setAnswers((a) => ({ ...a, [id]: { ...a[id], questionId: id, ...patch } }));
    setErrors((e) => { const { [id]: _drop, ...rest } = e; return rest; });
  };
  const submit = async () => {
    const e: Record<string, string> = {};
    for (const q of state.questions) {
      const a = answers[q.id!];
      const empty = q.kind === 'RATING' ? !a?.rating : !a?.text?.trim();
      if (q.required && empty) e[q.id!] = 'This question is required';
    }
    setErrors(e);
    if (Object.keys(e).length) return;
    if (!window.confirm('Submit your exit interview? Your answers cannot be changed afterwards.')) return;
    setBusy(true);
    try {
      setState(await exitApi.submitInterview(token, Object.values(answers)));
      showToast('success', 'Thank you – your exit interview was submitted');
    } catch (err) {
      showToast('error', err instanceof Error ? err.message : 'Could not submit the exit interview');
    } finally { setBusy(false); }
  };

  return (
    <div style={{ ...card, display: 'grid', gap: 16, borderColor: 'var(--accent, #3b82f6)' }}>
      <div>
        <div style={{ fontSize: 15, fontWeight: 700, color: 'var(--txt)' }}>Exit interview</div>
        <div style={{ fontSize: 12, color: 'var(--txt-mut)' }}>Pending task. Your answers are visible only to HR – never to your manager.</div>
      </div>
      {state.questions.map((q) => (
        <div key={q.id}>
          <label style={{ ...labelStyle, textTransform: 'none', fontSize: 13, letterSpacing: 0, color: 'var(--txt)' }}>{q.prompt}{q.required ? ' *' : ''}</label>
          {q.kind === 'RATING' ? (
            <div style={{ display: 'flex', gap: 8, alignItems: 'center' }}>
              {[1, 2, 3, 4, 5].map((n) => (
                <button key={n} type="button" onClick={() => set(q.id!, { rating: n })}
                  style={{ width: 36, height: 36, borderRadius: 18, border: '1px solid var(--line2)', cursor: 'pointer', fontWeight: 600,
                    background: answers[q.id!]?.rating === n ? 'var(--accent, #3b82f6)' : 'transparent', color: answers[q.id!]?.rating === n ? '#fff' : 'var(--txt)' }}>{n}</button>
              ))}
              <span style={{ fontSize: 11, color: 'var(--txt-mut)' }}>1 = poor · 5 = excellent</span>
            </div>
          ) : (
            <textarea style={{ ...input, minHeight: 70 }} maxLength={4000} value={answers[q.id!]?.text ?? ''} onChange={(e) => set(q.id!, { text: e.target.value })} />
          )}
          {errors[q.id!] && <div style={{ color: '#E5534B', fontSize: 12, marginTop: 4 }}>{errors[q.id!]}</div>}
        </div>
      ))}
      <div><button style={btn} disabled={busy} onClick={submit}>{busy ? 'Submitting…' : 'Submit exit interview'}</button></div>
    </div>
  );
}

// ---------------------------------------------------------------------------------------------------- HR

/** One employee's answers on the HR case page. The API answers 403 to anyone without exit_management. */
export function CaseInterviewCard({ caseId }: { caseId: string }) {
  const token = useAuthStore((s) => s.token)!;
  const [r, setR] = useState<InterviewResponse | null | undefined>(undefined);
  useEffect(() => { exitApi.caseInterview(token, caseId).then((x) => setR(x && x.answers ? x : null)).catch(() => setR(null)); }, [token, caseId]);
  if (r === undefined) return null;
  return (
    <div style={card}>
      <div style={labelStyle}>Exit interview (HR only)</div>
      {r === null ? <div style={{ fontSize: 13, color: 'var(--txt-mut)' }}>Not submitted yet.</div> : (
        <div style={{ display: 'grid', gap: 10 }}>
          <div style={{ fontSize: 12, color: 'var(--txt-mut)' }}>Submitted {fmtTime(r.submittedAt)}</div>
          {r.answers.map((a, i) => (
            <div key={i} style={{ fontSize: 13 }}>
              <div style={{ color: 'var(--txt-mut)' }}>{a.prompt}</div>
              <div style={{ whiteSpace: 'pre-wrap' }}>{a.kind === 'RATING' ? `${a.rating} / 5` : a.text}</div>
            </div>
          ))}
        </div>
      )}
    </div>
  );
}

/** Aggregated, anonymous answers across every submitted interview (feeds the exit analytics). */
export function InterviewAnalytics() {
  const token = useAuthStore((s) => s.token)!;
  const [s, setS] = useState<InterviewSummary | null>(null);
  useEffect(() => { exitApi.interviewSummary(token).then(setS).catch(() => setS(null)); }, [token]);
  if (!s) return <div style={{ color: 'var(--txt-mut)' }}>Loading…</div>;
  if (s.hidden) return <div style={{ ...card, fontSize: 13, color: 'var(--txt-mut)' }}>Insights appear once at least {s.minGroup} exit interviews are submitted, so no one can be identified ({s.responses} so far).</div>;
  if (s.responses === 0) return <div style={{ ...card, fontSize: 13, color: 'var(--txt-mut)' }}>No exit interviews have been submitted yet.</div>;
  return (
    <div style={{ display: 'grid', gap: 12 }}>
      <div style={{ fontSize: 13, color: 'var(--txt-mut)' }}>{s.responses} interview{s.responses === 1 ? '' : 's'} submitted · results are anonymous</div>
      {s.questions.map((q, i) => (
        <div key={i} style={card}>
          <div style={{ fontSize: 13, fontWeight: 600, color: 'var(--txt)' }}>{q.prompt}{q.category ? <span style={{ color: 'var(--txt-mut)', fontWeight: 400 }}> · {q.category.toLowerCase()}</span> : null}</div>
          {q.answered < s.minGroup ? (
            <div style={{ marginTop: 6, fontSize: 12, color: 'var(--txt-mut)' }}>Not enough responses to show ({q.answered}).</div>
          ) : q.kind === 'RATING' ? (
            <div style={{ marginTop: 8 }}>
              <div style={{ fontSize: 22, fontWeight: 700 }}>{q.average ?? '—'}<span style={{ fontSize: 12, color: 'var(--txt-mut)', fontWeight: 400 }}> / 5 · {q.answered} answer{q.answered === 1 ? '' : 's'}</span></div>
              {[5, 4, 3, 2, 1].map((n) => {
                const count = q.distribution[String(n)] ?? 0;
                return (
                  <div key={n} style={{ display: 'flex', alignItems: 'center', gap: 8, fontSize: 12, marginTop: 3 }}>
                    <span style={{ width: 10 }}>{n}</span>
                    <div style={{ flex: 1, height: 8, background: 'var(--line2)', borderRadius: 4, overflow: 'hidden' }}>
                      <div style={{ width: `${q.answered ? (count / q.answered) * 100 : 0}%`, height: '100%', background: '#5B8DEF' }} />
                    </div>
                    <span style={{ width: 24, textAlign: 'right' }}>{count}</span>
                  </div>
                );
              })}
            </div>
          ) : (
            <ul style={{ margin: '8px 0 0', paddingLeft: 18, fontSize: 13, display: 'grid', gap: 6 }}>
              {q.comments.length === 0 ? <li style={{ color: 'var(--txt-mut)' }}>No comments.</li> : q.comments.map((c, j) => <li key={j} style={{ whiteSpace: 'pre-wrap' }}>{c}</li>)}
            </ul>
          )}
        </div>
      ))}
    </div>
  );
}
