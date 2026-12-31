import { useEffect, useState } from 'react';
import { UserPlus } from 'lucide-react';
import { benchApi, BENCH_REASON_LABELS, type BenchReasonCode, type EligibleEmployee } from '../../api/bench';
import { benchStartError, dayLabel } from './benchStart';
import { card, CardTitle, ErrorBox, inputStyle, labelStyle, primaryBtn, todayLocal } from './ui';

const REASONS = Object.keys(BENCH_REASON_LABELS) as BenchReasonCode[];

/** US-A01: HR marks an employee On Bench with a controlled reason and an editable start date. */
export default function MarkBenchSection({ token, onMarked }: { token: string; onMarked: (employeeName: string) => void }) {
  const [employees, setEmployees] = useState<EligibleEmployee[]>([]);
  const [employeeId, setEmployeeId] = useState('');
  const [reasonCode, setReasonCode] = useState<BenchReasonCode>('PROJECT_ENDED');
  const [startDate, setStartDate] = useState(() => todayLocal());
  const [submitting, setSubmitting] = useState(false);
  const [error, setError] = useState('');

  useEffect(() => {
    benchApi.eligibleEmployees(token).then(setEmployees)
      .catch(e => { setEmployees([]); setError(e instanceof Error ? e.message : 'Failed to load employees'); });
  }, [token]);

  const joiningDate = employees.find(e => e.userId === employeeId)?.joiningDate ?? null;
  const dateError = benchStartError(startDate, joiningDate);

  async function submit() {
    setError('');
    if (!employeeId) { setError('Select an employee'); return; }
    if (dateError) return; // shown under the field
    setSubmitting(true);
    try {
      const created = await benchApi.start(token, { employeeId, reasonCode, startDate });
      setEmployeeId('');
      onMarked(created.employeeName);
    } catch (e) {
      setError(e instanceof Error ? e.message : 'Failed to mark employee on bench');
    } finally {
      setSubmitting(false);
    }
  }

  return (
    <div style={{ ...card, maxWidth: 560 }}>
      <CardTitle icon={<UserPlus size={16} />}>Mark employee On Bench</CardTitle>

      <label style={labelStyle}>Employee</label>
      <select value={employeeId} onChange={e => setEmployeeId(e.target.value)} style={{ ...inputStyle, marginBottom: 14 }}>
        <option value="">Select an employee</option>
        {employees.map(e => <option key={e.userId} value={e.userId}>{e.fullName} ({e.employeeCode})</option>)}
      </select>

      <label style={labelStyle}>Reason</label>
      <select value={reasonCode} onChange={e => setReasonCode(e.target.value as BenchReasonCode)} style={{ ...inputStyle, marginBottom: 14 }}>
        {REASONS.map(r => <option key={r} value={r}>{BENCH_REASON_LABELS[r]}</option>)}
      </select>

      <label style={labelStyle}>Start date</label>
      <input type="date" value={startDate} min={joiningDate ?? undefined} onChange={e => setStartDate(e.target.value)}
        aria-invalid={!!dateError} aria-describedby="bench-start-note" style={{ ...inputStyle, ...(dateError ? { borderColor: 'var(--risk)' } : {}) }} />
      <div id="bench-start-note" role={dateError ? 'alert' : undefined} style={{ fontSize: 11.5, margin: '5px 0 18px', color: dateError ? 'var(--risk)' : 'var(--txt-dim)' }}>
        {dateError ?? (joiningDate ? `Joined on ${dayLabel(joiningDate)}. Bench can start on that day or later.` : '')}
      </div>

      <ErrorBox message={error} />
      <button type="button" onClick={submit} disabled={submitting || !!dateError} style={{ ...primaryBtn(submitting || !!dateError), width: '100%' }}>
        {submitting ? 'Saving…' : 'Mark On Bench'}
      </button>
    </div>
  );
}
