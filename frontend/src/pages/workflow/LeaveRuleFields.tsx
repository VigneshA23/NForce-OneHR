import { Plus, Trash2 } from 'lucide-react';
import type { ApprovalRuleMetadata } from '../../api/workflowRules';
import { LEVEL_TYPE_LABEL, MAX_LEAVE_LEVELS, type LeaveRuleFormValues } from '../../utils/leaveApprovalChain';

const input: React.CSSProperties = { width: '100%', padding: '9px 10px', borderRadius: 6, border: '1px solid var(--line2)', background: 'var(--shell)', color: 'var(--txt)', fontSize: 13, fontFamily: 'inherit', boxSizing: 'border-box' };
const label: React.CSSProperties = { display: 'block', fontSize: 11, fontWeight: 600, color: 'var(--txt-mut)', marginBottom: 5, textTransform: 'uppercase', letterSpacing: '.04em' };
const smallBtn: React.CSSProperties = { padding: '6px 10px', background: 'var(--raised2)', border: '1px solid var(--line)', borderRadius: 7, color: 'var(--txt)', fontSize: 12.5, cursor: 'pointer', display: 'inline-flex', alignItems: 'center', gap: 5 };

type Level = LeaveRuleFormValues['levels'][number];

/** LV-12: "Applies to" for a LEAVE rule — the leave type (or every type) and its priority among leave rules. */
export function LeaveRuleScope({ values, metadata, onChange }: {
  values: LeaveRuleFormValues; metadata: ApprovalRuleMetadata; onChange(v: LeaveRuleFormValues): void;
}) {
  return (
    <>
      <div>
        <label style={label} className="nf-wf-lbl" htmlFor="lr-type">Leave Type</label>
        <select id="lr-type" style={input} value={values.leaveTypeId} onChange={e => onChange({ ...values, leaveTypeId: e.target.value })}>
          <option value="">Any leave type</option>
          {(metadata.leaveTypes ?? []).map(t => <option key={t.value} value={t.value}>{t.label}</option>)}
        </select>
      </div>
      <div>
        <label style={label} className="nf-wf-lbl" htmlFor="lr-priority">Priority</label>
        <input id="lr-priority" style={input} value={values.priority} inputMode="numeric" placeholder="100"
          onChange={e => onChange({ ...values, priority: e.target.value })}
          title="When several active leave rules match a request, the lowest number wins" />
      </div>
    </>
  );
}

/** LV-12: the days condition and the levels (who approves, with an optional SLA) of a LEAVE rule. */
export function LeaveRuleLevels({ values, metadata, onChange }: {
  values: LeaveRuleFormValues; metadata: ApprovalRuleMetadata; onChange(v: LeaveRuleFormValues): void;
}) {
  const levelTypes = metadata.leaveLevelTypes?.length
    ? metadata.leaveLevelTypes
    : Object.entries(LEVEL_TYPE_LABEL).map(([value, l]) => ({ value, label: l }));

  function setLevel(i: number, patch: Partial<Level>) {
    onChange({ ...values, levels: values.levels.map((l, j) => (j === i ? { ...l, ...patch } : l)) });
  }
  function removeLevel(i: number) {
    onChange({ ...values, levels: values.levels.filter((_, j) => j !== i) });
  }
  function addLevel() {
    onChange({ ...values, levels: [...values.levels, { approverType: 'HR', approverUserId: '', slaHours: '' }] });
  }

  return (
    <>
      <div className="nf-wf-if">
        <span className="nf-wf-tag">If</span>
        <span className="nf-wf-field">Days</span>
        <select style={{ ...input, width: 76 }} value={values.operator} aria-label="Operator"
          onChange={e => onChange({ ...values, operator: e.target.value })}>
          {metadata.operators.map(op => <option key={op} value={op}>{op}</option>)}
        </select>
        <input style={{ ...input, width: 100 }} value={values.days} inputMode="decimal" placeholder="5" aria-label="Number of days"
          onChange={e => onChange({ ...values, days: e.target.value })} />
      </div>

      <div style={{ display: 'grid', gap: 8, marginTop: 10 }}>
        {values.levels.map((l, i) => (
          <div key={i} style={{ display: 'grid', gridTemplateColumns: 'auto minmax(0, 1fr) 96px auto', gap: 8, alignItems: 'center' }}>
            <span className="nf-wf-tag then" style={{ whiteSpace: 'nowrap' }}>Level {i + 1}</span>
            <div style={{ display: 'grid', gap: 6, minWidth: 0 }}>
              <select style={input} value={l.approverType} aria-label={`Level ${i + 1} approver`}
                onChange={e => setLevel(i, { approverType: e.target.value as Level['approverType'] })}>
                {levelTypes.map(t => <option key={t.value} value={t.value}>{t.label}</option>)}
              </select>
              {l.approverType === 'USER' && (
                <select style={input} value={l.approverUserId} aria-label={`Level ${i + 1} user`}
                  onChange={e => setLevel(i, { approverUserId: e.target.value })}>
                  <option value="">Choose a person…</option>
                  {(metadata.leaveApprovers ?? []).map(u => <option key={u.value} value={u.value}>{u.label}</option>)}
                </select>
              )}
            </div>
            <input style={input} value={l.slaHours} inputMode="numeric" placeholder="No SLA" aria-label={`Level ${i + 1} SLA in hours`}
              title="Hours before the request moves on to the next level" onChange={e => setLevel(i, { slaHours: e.target.value })} />
            <button type="button" style={smallBtn} aria-label={`Remove level ${i + 1}`} disabled={values.levels.length === 1}
              onClick={() => removeLevel(i)}><Trash2 size={13} /></button>
          </div>
        ))}
        {values.levels.length < MAX_LEAVE_LEVELS && (
          <div><button type="button" style={smallBtn} onClick={addLevel}><Plus size={13} /> Add level</button></div>
        )}
      </div>
      <div className="nf-wf-note">
        SLA is in hours. A level not acted on in time moves the request to the next level, and after the last level to HR.
        A level with nobody to ask (e.g. no skip-level manager) is skipped. Requests that match no leave rule are approved
        by the reporting manager alone.
      </div>
    </>
  );
}
