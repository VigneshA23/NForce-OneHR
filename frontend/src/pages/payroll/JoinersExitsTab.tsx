import { useCallback, useEffect, useState } from 'react';
import { useAuthStore } from '../../store/authStore';
import { useToast } from '../../context/ToastContext';
import { payrollApi, type PayAction, type PayrollJoinersExitsResponse } from '../../api/payroll';
import { panelStyle, thStyle, tdStyle, fmtDate, fmtCurrency, EmptyRow, SectionHead, FilterBar, StatusBadge, inputStyle } from './payrollShared';

export const PAY_ACTION_LABEL: Record<PayAction, string> = {
  PAY: 'Pay this month',
  HOLD: 'Hold salary',
  ARREARS_NEXT: 'Pay as arrears next month',
};

const days = (n: number | null | undefined) => (n == null ? '-' : String(Number(n)));

/** Loads the step's data once and reloads after a change. Shared by the three sub-steps of New Joinees & Exits. */
function useJoinersExits(runId: string) {
  const token = useAuthStore(s => s.token)!;
  const { showToast } = useToast();
  const [data, setData] = useState<PayrollJoinersExitsResponse | null>(null);
  const reload = useCallback(() => {
    payrollApi.getJoinersExits(runId, token).then(setData).catch(() => showToast('error', 'Failed to load joiners & exits'));
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [runId, token]);
  useEffect(reload, [reload]);
  return { data, reload, token, showToast };
}

/** Pay Action select + Comments box for one row. Saves on change (action) or on leaving the box (comment); applies at the next Process Payroll. */
function PayActionCells({ runId, employeeId, action, comment, canConfigure, onSaved }: {
  runId: string; employeeId: string; action: PayAction; comment: string | null; canConfigure: boolean; onSaved: () => void;
}) {
  const token = useAuthStore(s => s.token)!;
  const { showToast } = useToast();
  const [text, setText] = useState(comment ?? '');
  useEffect(() => setText(comment ?? ''), [comment]);

  async function save(nextAction: PayAction, nextComment: string) {
    try {
      await payrollApi.setPayAction(runId, { employeeId, action: nextAction, comment: nextComment.trim() || undefined }, token);
      onSaved();
    } catch (e) {
      showToast('error', e instanceof Error ? e.message : 'Could not save the pay action');
      setText(comment ?? '');
    }
  }

  return (
    <>
      <td style={tdStyle}>
        <select aria-label="Pay Action" value={action} disabled={!canConfigure} onChange={e => save(e.target.value as PayAction, text)} style={{ ...inputStyle, width: 200 }}>
          {(Object.keys(PAY_ACTION_LABEL) as PayAction[]).map(k => <option key={k} value={k}>{PAY_ACTION_LABEL[k]}</option>)}
        </select>
      </td>
      <td style={tdStyle}>
        <input aria-label="Comments" value={text} disabled={!canConfigure} placeholder={canConfigure ? 'Add a comment' : '-'} maxLength={500}
          onChange={e => setText(e.target.value)} onBlur={() => { if (text.trim() !== (comment ?? '')) save(action, text); }}
          style={{ ...inputStyle, width: 200 }} />
      </td>
    </>
  );
}

const person = (name: string, code: string | null) => (
  <td style={tdStyle}>{name}{code && <div style={{ fontSize: 11.5, color: 'var(--txt-dim)' }}>{code}</div>}</td>
);

const matches = (needle: string, name: string, code: string | null) =>
  !needle || name.toLowerCase().includes(needle) || (code ?? '').toLowerCase().includes(needle);

/** PRK-04 - New Joinees: joining date within the cycle, with the prorated salary and how each is paid. */
export function NewJoineesTab({ runId, canConfigure }: { runId: string; canConfigure: boolean }) {
  const { data, reload } = useJoinersExits(runId);
  const [search, setSearch] = useState('');
  if (!data) return <div style={{ padding: 24, color: 'var(--txt-mut)' }}>Loading…</div>;
  const needle = search.trim().toLowerCase();
  const rows = data.joiners.filter(j => matches(needle, j.employeeName, j.employeeCode));
  return (
    <div>
      <SectionHead title={`New Joinees (${rows.length})`} />
      <FilterBar search={search} onSearchChange={setSearch} placeholder="Search name or employee number" />
      <div style={panelStyle}>
        <table className="nf-pr-center nf-pr-table" style={{ width: '100%', borderCollapse: 'collapse' }}>
          <thead><tr>{['Employee', 'Date of Joining', 'No. of Units Worked', 'Salary (prorated)', 'Pay Action', 'Comments'].map(h => <th key={h} style={thStyle}>{h}</th>)}</tr></thead>
          <tbody>
            {rows.map(j => (
              <tr key={j.employeeId}>
                {person(j.employeeName, j.employeeCode)}
                <td style={tdStyle}>{fmtDate(j.dateOfJoining)}</td>
                <td style={tdStyle}>{days(j.unitsWorked)} of {j.cycleDays}</td>
                <td style={tdStyle}>{j.salary == null ? '-' : fmtCurrency(j.salary)}</td>
                <PayActionCells runId={runId} employeeId={j.employeeId} action={j.payAction} comment={j.comment} canConfigure={canConfigure} onSaved={reload} />
              </tr>
            ))}
            {rows.length === 0 && <EmptyRow cols={6} msg={data.joiners.length === 0 ? 'No new joinees this cycle.' : 'No matches for your search.'} />}
          </tbody>
        </table>
      </div>
    </div>
  );
}

/** PRK-04 - Employee in Exit Process: last working day within the cycle, with leave to encash / recover and how each is paid. */
export function ExitsTab({ runId, canConfigure }: { runId: string; canConfigure: boolean }) {
  const { data, reload } = useJoinersExits(runId);
  const [search, setSearch] = useState('');
  if (!data) return <div style={{ padding: 24, color: 'var(--txt-mut)' }}>Loading…</div>;
  const needle = search.trim().toLowerCase();
  const rows = data.exits.filter(x => matches(needle, x.employeeName, x.employeeCode));
  return (
    <div>
      <SectionHead title={`Employee in Exit Process (${rows.length})`} />
      <FilterBar search={search} onSearchChange={setSearch} placeholder="Search name or employee number" />
      <div style={panelStyle}>
        <table className="nf-pr-center nf-pr-table" style={{ width: '100%', borderCollapse: 'collapse' }}>
          <thead><tr>{['Employee', 'Last Working Day', 'Units Worked', 'Salary', 'Leave to Encash', 'Leave to Recover', 'Pay Action', 'Comments'].map(h => <th key={h} style={thStyle}>{h}</th>)}</tr></thead>
          <tbody>
            {rows.map(x => (
              <tr key={x.employeeId}>
                {person(x.employeeName, x.employeeCode)}
                <td style={tdStyle}>{fmtDate(x.lastWorkingDay)}</td>
                <td style={tdStyle}>{days(x.unitsWorked)} of {x.cycleDays}</td>
                <td style={tdStyle}>{x.salary == null ? '-' : fmtCurrency(x.salary)}</td>
                <td style={tdStyle}>{x.leaveToEncash != null ? `${Number(x.leaveToEncash)} days` : '-'}</td>
                <td style={{ ...tdStyle, color: (x.leaveToRecover ?? 0) > 0 ? 'var(--risk)' : undefined, fontWeight: (x.leaveToRecover ?? 0) > 0 ? 600 : undefined }}>
                  {x.leaveToRecover != null ? `${Number(x.leaveToRecover)} days` : '-'}
                </td>
                <PayActionCells runId={runId} employeeId={x.employeeId} action={x.payAction} comment={x.comment} canConfigure={canConfigure} onSaved={reload} />
              </tr>
            ))}
            {rows.length === 0 && <EmptyRow cols={8} msg={data.exits.length === 0 ? 'No employees in the exit process this cycle.' : 'No matches for your search.'} />}
          </tbody>
        </table>
      </div>
    </div>
  );
}

/** PRK-04 - Full & Final Settlement: exit cases of the cycle. Only a finalised settlement is added to the run. */
export function FnfSettlementTab({ runId }: { runId: string }) {
  const { data } = useJoinersExits(runId);
  const [search, setSearch] = useState('');
  if (!data) return <div style={{ padding: 24, color: 'var(--txt-mut)' }}>Loading…</div>;
  const needle = search.trim().toLowerCase();
  const rows = data.settlements.filter(s => matches(needle, s.employeeName, s.employeeCode));
  return (
    <div>
      <SectionHead title={`Full & Final Settlement (${rows.length})`} />
      <FilterBar search={search} onSearchChange={setSearch} placeholder="Search name or employee number" />
      <div style={panelStyle}>
        <table className="nf-pr-center nf-pr-table" style={{ width: '100%', borderCollapse: 'collapse' }}>
          <thead><tr>{['Employee', 'Last Working Day', 'Settlement Amount', 'F&F Status'].map(h => <th key={h} style={thStyle}>{h}</th>)}</tr></thead>
          <tbody>
            {rows.map(s => (
              <tr key={s.caseId}>
                {person(s.employeeName, s.employeeCode)}
                <td style={tdStyle}>{fmtDate(s.lastWorkingDay)}</td>
                <td style={tdStyle}>{s.amount == null ? '-' : fmtCurrency(s.amount)}</td>
                <td style={tdStyle}>
                  <StatusBadge status={s.status === 'FINALISED' ? 'COMPLETED' : 'PENDING'} />
                  <div style={{ fontSize: 11.5, color: 'var(--txt-dim)', marginTop: 3 }}>
                    {s.status === 'FINALISED' ? (s.addedToRun ? 'Added to this run' : 'Added at the next Process Payroll') : 'Draft: not added to the run'}
                  </div>
                </td>
              </tr>
            ))}
            {rows.length === 0 && <EmptyRow cols={4} msg={data.settlements.length === 0 ? 'No exit cases in this cycle.' : 'No matches for your search.'} />}
          </tbody>
        </table>
      </div>
      <p style={{ fontSize: 12, color: 'var(--txt-mut)', marginTop: 10 }}>
        A finalised settlement is added as its own payslip lines (leave encashment, gratuity, recoveries and so on). The final month&apos;s salary and its statutory deductions are not repeated: payroll already calculates those.
      </p>
    </div>
  );
}
