import type { LeaveApprovalStep } from '../../api/leave';
import { formatDue, stepStatusText, stepTone, stepWho } from '../../utils/leaveApprovalChain';

const TONE_COLOR = { ok: 'var(--ok)', risk: 'var(--risk)', warn: 'var(--warn)', info: 'var(--info)', dim: 'var(--txt-dim)' } as const;

/**
 * LV-12: the levels of a multi-level leave approval — who decides at each, and what happened (approved, by whom
 * and for whom; escalated; skipped and why; waiting, with the SLA due time). Renders nothing for a single-level
 * request.
 */
export function ApprovalSteps({ steps, compact }: { steps: LeaveApprovalStep[] | null | undefined; compact?: boolean }) {
  if (!steps || steps.length === 0) return null;
  return (
    <ol aria-label="Approval levels" style={{ listStyle: 'none', margin: 0, padding: 0, display: 'grid', gap: compact ? 4 : 6 }}>
      {steps.map(s => {
        const color = TONE_COLOR[stepTone(s)];
        return (
          <li key={s.level} style={{ display: 'flex', gap: 8, alignItems: 'baseline', fontSize: compact ? 11.5 : 12.5, minWidth: 0 }}>
            <span style={{ width: 8, height: 8, borderRadius: '50%', background: color, flexShrink: 0, transform: 'translateY(-1px)' }} />
            <span style={{ minWidth: 0, overflowWrap: 'anywhere' }}>
              <b style={{ fontWeight: 600 }}>Level {s.level}: {stepWho(s)}</b>
              {s.approverName && s.approverType !== 'USER' && <span style={{ color: 'var(--txt-dim)' }}> ({s.approverLabel.toLowerCase()})</span>}
              <span style={{ color }}> · {stepStatusText(s)}</span>
              {s.status === 'PENDING' && s.dueAt && <span style={{ color: 'var(--txt-dim)' }}> · due {formatDue(s.dueAt)}</span>}
            </span>
          </li>
        );
      })}
    </ol>
  );
}
