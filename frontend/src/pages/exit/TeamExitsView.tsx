import { useEffect, useState } from 'react';
import { useNavigate } from 'react-router-dom';
import { exitApi, type ExitCase } from '../../api/exit';
import { useAuthStore } from '../../store/authStore';
import { useToast } from '../../context/ToastContext';
import { btnGhost, card, effectiveLwd, fmt, labelStyle, StatusBadge, td, th, btn } from './shared';

export function CaseTable({ rows, base }: { rows: ExitCase[]; base: string }) {
  const navigate = useNavigate();
  if (rows.length === 0) return <div style={{ fontSize: 13, color: 'var(--txt-mut)', padding: '12px 0' }}>Nothing here.</div>;
  return (
    <div style={{ overflowX: 'auto' }}>
      <table style={{ width: '100%', borderCollapse: 'collapse' }}>
        <thead>
          <tr><th style={th}>Employee</th><th style={th}>Department</th><th style={th}>Status</th><th style={th}>Resigned on</th><th style={th}>Last working day</th><th style={th} /></tr>
        </thead>
        <tbody>
          {rows.map((c) => (
            <tr key={c.id} style={{ cursor: 'pointer' }} onClick={() => navigate(`${base}/${c.id}`)}>
              <td style={td}>{c.employeeName}{c.employeeCode ? <span style={{ color: 'var(--txt-mut)' }}> · {c.employeeCode}</span> : null}</td>
              <td style={td}>{c.departmentName ?? '—'}</td>
              <td style={td}>
                <StatusBadge status={c.status} immediate={c.immediate} />
                {c.escalated && c.status === 'PENDING_MANAGER' && <span style={{ color: '#E0A93B', fontSize: 11, marginLeft: 6 }}>Escalated</span>}
                {c.withdrawalStatus === 'PENDING_MANAGER' || c.withdrawalStatus === 'PENDING_HR' ? <span style={{ color: '#E0A93B', fontSize: 11, marginLeft: 6 }}>Withdrawal requested</span> : null}
              </td>
              <td style={td}>{fmt(c.resignationDate)}</td>
              <td style={td}>{fmt(effectiveLwd(c))}</td>
              <td style={td}>{c.actions.length > 0 ? <button style={{ ...btn, padding: '4px 10px' }}>Review</button> : <button style={{ ...btnGhost, padding: '4px 10px' }}>View</button>}</td>
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  );
}

/** Team → Exits: pending approvals first, then every exit of the caller's direct and indirect reportees. */
export default function TeamExitsView() {
  const token = useAuthStore((s) => s.token)!;
  const { showToast } = useToast();
  const [rows, setRows] = useState<ExitCase[] | null>(null);

  useEffect(() => {
    exitApi.team(token).then(setRows).catch((e) => showToast('error', e instanceof Error ? e.message : 'Could not load team exits'));
  }, [token, showToast]);

  if (!rows) return <div style={{ color: 'var(--txt-mut)' }}>Loading…</div>;
  const pending = rows.filter((c) => c.actions.some((a) => a === 'MANAGER_DECIDE' || a === 'MANAGER_WITHDRAWAL'));
  const others = rows.filter((c) => !pending.includes(c));

  return (
    <div style={{ display: 'grid', gap: 16 }}>
      <div style={card}>
        <div style={labelStyle}>Pending your approval ({pending.length})</div>
        <CaseTable rows={pending} base="/exit/team" />
      </div>
      <div style={card}>
        <div style={labelStyle}>Your team’s exits ({others.length})</div>
        <CaseTable rows={others} base="/exit/team" />
      </div>
    </div>
  );
}
