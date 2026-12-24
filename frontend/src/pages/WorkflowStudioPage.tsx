import { useEffect, useState } from 'react';
import { createPortal } from 'react-dom';
import PageTitleBlock from '../components/PageTitleBlock';
import { Plus, X, ShieldAlert, Workflow, ChevronRight, GitBranch, Pencil, Power, PowerOff, Trash2, Lock } from 'lucide-react';
import './workflowRuleModal.css';
import { useAuthStore } from '../store/authStore';
import { hasPermission } from '../lib/permissions';
import { useCan } from '../lib/access';
import { useToast } from '../context/ToastContext';
import { ActionDock } from '../components/ActionDock';
import { AccessDenied } from '../components/AccessDenied';
import {
  workflowRulesApi, type ApprovalRule, type ApprovalRuleMetadata, type ApprovalRulePreview,
} from '../api/workflowRules';
import {
  EMPTY_LEAVE_RULE, levelsFromForm, levelsSummary, validateLeaveRule, type LeaveRuleFormValues,
} from '../utils/leaveApprovalChain';
import { LeaveRuleLevels, LeaveRuleScope } from './workflow/LeaveRuleFields';
import {
  PAYROLL_NO_APPROVAL_STEP, PAYROLL_RULE_NOTE, defaultExtraStages, defaultRouting, extraStageOptions, firstStage, unmatchedClaimsWarning,
} from '../lib/approvalRuleForm';

const card: React.CSSProperties = { background: 'var(--panel)', border: '1px solid var(--line)', borderRadius: 14, boxShadow: '0 6px 22px rgba(16, 24, 40, .07)', overflow: 'hidden' };
// Percentage widths for every column so headers and cells stay
// aligned and the table fits the card at any browser zoom; only a very narrow card scrolls sideways.
const COL_WIDTHS: (number | string | undefined)[] = ['18%', '10%', '14%', '23%', '9%', '11%', '15%'];
const thS: React.CSSProperties = { padding: '12px 16px', textAlign: 'left', fontSize: 11, fontWeight: 800, color: 'var(--brand)', textTransform: 'uppercase', letterSpacing: '.09em', whiteSpace: 'nowrap', borderBottom: '1px solid color-mix(in srgb, var(--brand) 22%, var(--line))', background: 'color-mix(in srgb, var(--brand) 7%, var(--raised))' };
const tdS: React.CSSProperties = { padding: '14px 16px', fontSize: 13, color: 'var(--txt-mut)', borderBottom: '1px solid var(--line)', verticalAlign: 'middle' };
const inputStyle: React.CSSProperties = { width: '100%', padding: '9px 10px', borderRadius: 6, border: '1px solid var(--line2)', background: 'var(--shell)', color: 'var(--txt)', fontSize: 13, fontFamily: 'inherit', boxSizing: 'border-box' };
const labelStyle: React.CSSProperties = { display: 'block', fontSize: 11, fontWeight: 600, color: 'var(--txt-mut)', marginBottom: 5, textTransform: 'uppercase', letterSpacing: '.04em' };
const btnStyle: React.CSSProperties = { padding: '8px 16px', background: 'var(--raised2)', border: '1px solid var(--line)', borderRadius: 7, color: 'var(--txt)', fontSize: 13, cursor: 'pointer' };
const btnPrimaryStyle: React.CSSProperties = { ...btnStyle, background: 'linear-gradient(135deg, var(--brand), color-mix(in srgb, var(--brand) 70%, #000))', borderColor: 'transparent', boxShadow: '0 6px 14px color-mix(in srgb, var(--brand) 28%, transparent)', borderRadius: 10, color: '#fff', fontWeight: 700 };
const overlayStyle: React.CSSProperties = { position: 'fixed', inset: 0, background: 'rgba(0,0,0,.65)', display: 'flex', alignItems: 'center', justifyContent: 'center', zIndex: 500, padding: '40px 16px' };
const modalStyle: React.CSSProperties = { background: 'var(--panel)', border: '1px solid var(--line)', borderRadius: 12, width: '100%', maxWidth: 560, maxHeight: '90vh', overflowY: 'auto', boxShadow: '0 24px 64px rgba(0,0,0,.55)' };

// ── Pure, testable logic (mirrors ApprovalRuleEvaluationService — kept in sync deliberately;
//    the backend is always the authoritative source of truth, this is only for instant
//    client-side feedback in the Preview panel before a round-trip completes) ──────────────

export function evaluateConditionLocally(sampleValue: number, operator: string, conditionValue: number): boolean {
  switch (operator) {
    case '>': return sampleValue > conditionValue;
    case '>=': return sampleValue >= conditionValue;
    case '<': return sampleValue < conditionValue;
    case '<=': return sampleValue <= conditionValue;
    case '=': return sampleValue === conditionValue;
    default: return false;
  }
}

export interface RuleFormValues {
  ruleName: string;
  requestType: string;
  conditionField: string;
  operator: string;
  conditionValue: string;
  secondApprovalRoles: string[]; // roles beyond the first stage, e.g. ['HR_ADMIN']
}

export const EMPTY_FORM: RuleFormValues = {
  ruleName: '', requestType: 'EXPENSE', conditionField: 'AMOUNT', operator: '>', conditionValue: '',
  secondApprovalRoles: ['HR_ADMIN'],
};

/** MANAGER is always stage one (HR_ADMIN for a payroll run; structural, not configurable — see backend's own validation)
 *  followed by whichever roles the admin picked for the "second approval" branch. */
// Stages run in this order (see ExpenseService#finalApprove), so they're saved in hierarchy
// order rather than the order the checkboxes happened to be ticked — ticking Super Admin before
// HR Admin must still mean Manager → HR Admin → Super Admin.
const SECOND_APPROVAL_ORDER = ['HR_ADMIN', 'SUPER_ADMIN'];

export function stagesFromForm(values: RuleFormValues): string[] {
  const rank = (r: string) => { const i = SECOND_APPROVAL_ORDER.indexOf(r); return i === -1 ? SECOND_APPROVAL_ORDER.length : i; };
  const first = firstStage(values.requestType);
  return [first, ...values.secondApprovalRoles.filter(r => r !== first && r !== 'MANAGER').sort((a, b) => rank(a) - rank(b))];
}

/** Client-side validation mirroring the backend's ApprovalRuleService#validateCore — backend
 *  remains authoritative (this only gives faster feedback before the round-trip). */
export function validateRuleForm(values: RuleFormValues, metadata: ApprovalRuleMetadata | null): string[] {
  const errors: string[] = [];
  if (!values.ruleName.trim()) errors.push('Rule name is required');
  if (!values.requestType) {
    errors.push('Request type is required');
  } else if (metadata && !metadata.requestTypes.includes(values.requestType)) {
    errors.push(`Unsupported request type: ${values.requestType}`);
  }
  if (!values.conditionField) {
    errors.push('Condition field is required');
  } else if (metadata) {
    const allowed = metadata.conditionFieldsByRequestType[values.requestType] ?? [];
    if (!allowed.includes(values.conditionField)) {
      errors.push(`Invalid condition field '${values.conditionField}' for request type ${values.requestType}`);
    }
  }
  if (!values.operator) {
    errors.push('Operator is required');
  } else if (metadata && !metadata.operators.includes(values.operator)) {
    errors.push(`Invalid operator: ${values.operator}`);
  }
  const trimmedValue = values.conditionValue.trim();
  if (!trimmedValue) {
    errors.push('Condition value is required');
  } else {
    const numeric = Number(trimmedValue);
    if (Number.isNaN(numeric)) errors.push(`Condition value must be a valid number: ${trimmedValue}`);
    else if (numeric < 0) errors.push('Condition value cannot be negative');
  }
  if (values.secondApprovalRoles.some(r => r === 'MANAGER')) {
    errors.push('MANAGER is always included automatically and cannot be selected as a second-approval role');
  } else if (values.requestType === 'PAYROLL_RUN') {
    if (values.secondApprovalRoles.some(r => r !== 'SUPER_ADMIN')) errors.push('A payroll rule can only add Super Admin after HR Admin');
  } else if (values.secondApprovalRoles.length === 0) {
    errors.push('At least one second-approval role (HR Admin or Super Admin) is required');
  }
  return errors;
}

function StatusPill({ active }: { active: boolean }) {
  return <span className={`nf-rep-pill${active ? '' : ' is-off'}`}>{active ? 'Active' : 'Inactive'}</span>;
}

function ConfirmModal({ title, message, confirmLabel, danger, onConfirm, onCancel, busy }: {
  title: string; message: string; confirmLabel: string; danger?: boolean;
  onConfirm: () => void; onCancel: () => void; busy: boolean;
}) {
  return createPortal(
    <div className="nf-wf-dlg" style={overlayStyle}>
      <div className="nf-wf-card" style={{ ...modalStyle, maxWidth: 440 }}>
        <div style={{ padding: 22 }}>
          <h3 style={{ fontSize: 17, fontWeight: 700, fontFamily: 'Inter, sans-serif', color: 'color-mix(in srgb, var(--txt) 88%, var(--panel))', margin: '0 0 8px' }}>{title}</h3>
          <p style={{ fontSize: 13, color: 'var(--txt-mut)', margin: '0 0 20px', lineHeight: 1.5 }}>{message}</p>
          <div style={{ display: 'flex', justifyContent: 'flex-end', gap: 10 }}>
            <button onClick={onCancel} disabled={busy} style={btnStyle}>Cancel</button>
            <button
              onClick={onConfirm}
              disabled={busy}
              style={{ ...btnPrimaryStyle, background: danger ? '#C0392B' : 'var(--brand)', borderColor: danger ? '#C0392B' : 'var(--brand)' }}
            >
              {busy ? 'Working…' : confirmLabel}
            </button>
          </div>
        </div>
      </div>
    </div>,
    document.body
  );
}

/** LV-12: a LEAVE rule is edited through its own fields (leave type, days, levels); the rest of the form is shared. */
const isLeave = (requestType: string) => requestType === 'LEAVE';

function RuleFormModal({ initial, metadata, onClose, onSaved }: {
  initial: { id: string; values: RuleFormValues; leave?: LeaveRuleFormValues } | null;
  metadata: ApprovalRuleMetadata;
  onClose: () => void;
  onSaved: () => void;
}) {
  const token = useAuthStore(s => s.token)!;
  const { showToast } = useToast();
  const [values, setValues] = useState<RuleFormValues>(initial?.values ?? EMPTY_FORM);
  const [leave, setLeave] = useState<LeaveRuleFormValues>(initial?.leave ?? EMPTY_LEAVE_RULE);
  const [sampleLeaveTypeId, setSampleLeaveTypeId] = useState('');
  const [saving, setSaving] = useState(false);
  const [errors, setErrors] = useState<string[]>([]);
  const [sampleValue, setSampleValue] = useState(values.conditionValue || '500');
  const [preview, setPreview] = useState<ApprovalRulePreview | null>(null);
  const [previewing, setPreviewing] = useState(false);

  const conditionFields = metadata.conditionFieldsByRequestType[values.requestType] ?? [];
  const secondApprovalOptions = extraStageOptions(values.requestType, metadata.approvalRoles);
  const roleLabel = (role: string) => metadata.approvalRoleLabels?.[role] ?? role.replace('_', ' ');
  const payrollRule = values.requestType === 'PAYROLL_RUN';
  const lowerAmountWarning = unmatchedClaimsWarning(values.requestType, values.operator, values.conditionValue);

  function toggleSecondApprovalRole(role: string) {
    setValues(v => ({
      ...v,
      secondApprovalRoles: v.secondApprovalRoles.includes(role)
        ? v.secondApprovalRoles.filter(r => r !== role)
        : [...v.secondApprovalRoles, role],
    }));
  }

  const leaveRule = isLeave(values.requestType);

  function leavePayload() {
    const levels = levelsFromForm(leave);
    return {
      ruleName: values.ruleName.trim(),
      requestType: 'LEAVE',
      conditionField: 'DAYS',
      operator: leave.operator,
      conditionValue: leave.days.trim(),
      approvalStages: levels.map(l => l.approverType),
      leaveTypeId: leave.leaveTypeId || null,
      priority: leave.priority.trim() ? Number(leave.priority) : null,
      levels,
    };
  }

  function formErrorsNow() {
    return leaveRule ? validateLeaveRule({ ...leave, ruleName: values.ruleName }) : validateRuleForm(values, metadata);
  }

  async function handlePreview() {
    if (leaveRule) {
      const errs = formErrorsNow().filter(e => e !== 'Rule name is required');
      if (errs.length > 0) { setErrors(errs); return; }
      setErrors([]);
      setPreviewing(true);
      try {
        setPreview(await workflowRulesApi.preview({
          ...leavePayload(), ruleName: values.ruleName || '(preview)',
          sampleValue: sampleValue.trim() ? Number(sampleValue) : undefined,
          sampleLeaveTypeId: sampleLeaveTypeId || null,
        }, token));
      } catch (e) {
        showToast('error', e instanceof Error ? e.message : 'Preview failed');
      } finally {
        setPreviewing(false);
      }
      return;
    }
    const formErrors = validateRuleForm(values, metadata);
    if (formErrors.length > 0) { setErrors(formErrors); return; }
    setErrors([]);
    setPreviewing(true);
    try {
      const result = await workflowRulesApi.preview({
        ruleName: values.ruleName || '(preview)',
        requestType: values.requestType,
        conditionField: values.conditionField,
        operator: values.operator,
        conditionValue: values.conditionValue,
        approvalStages: stagesFromForm(values),
        sampleValue: sampleValue.trim() ? Number(sampleValue) : undefined,
      }, token);
      setPreview(result);
    } catch (e) {
      showToast('error', e instanceof Error ? e.message : 'Preview failed');
    } finally {
      setPreviewing(false);
    }
  }

  async function handleSave() {
    const formErrors = formErrorsNow();
    if (formErrors.length > 0) { setErrors(formErrors); return; }
    setErrors([]);
    setSaving(true);
    try {
      const payload = leaveRule ? leavePayload() : {
        ruleName: values.ruleName.trim(),
        requestType: values.requestType,
        conditionField: values.conditionField,
        operator: values.operator,
        conditionValue: values.conditionValue.trim(),
        approvalStages: stagesFromForm(values),
      };
      if (initial) {
        await workflowRulesApi.update(initial.id, payload, token);
        showToast('success', 'Rule updated');
      } else {
        await workflowRulesApi.create(payload, token);
        showToast('success', 'Rule saved as draft - activate it when you\'re ready');
      }
      onSaved();
      onClose();
    } catch (e) {
      showToast('error', e instanceof Error ? e.message : 'Save failed');
    } finally {
      setSaving(false);
    }
  }

  const stepsOf = (labels: string[], cls = '') => labels.map((l, i) => (
    <span key={`${l}-${i}`} style={{ display: 'contents' }}>
      {i > 0 && <span className="arr">→</span>}
      <span className={`step${cls ? ' ' + cls : ''}`}>{l}</span>
    </span>
  ));

  return createPortal(
    <div className="nf-wf-dlg" style={overlayStyle}>
      <div className="nf-wf-card" style={modalStyle}>
        <div className="nf-wf-head">
          <span className="nf-wf-ico"><GitBranch size={20} /></span>
          <div className="nf-wf-titles">
            <div className="nf-wf-title">{initial ? 'Edit Rule' : 'Create Rule'}</div>
            <div className="nf-wf-sub">Choose when this rule applies and who approves.</div>
          </div>
          <button onClick={onClose} className="nf-wf-x" aria-label="Close"><X size={16} /></button>
        </div>

        <div className="nf-wf-body">
          {errors.length > 0 && (
            <div className="nf-wf-err">
              {errors.map((err, i) => (
                <div key={i}>{err}</div>
              ))}
            </div>
          )}

          <section className="nf-wf-sec">
            <div className="nf-wf-sec-hd"><span className="nf-wf-step">1</span><span className="nf-wf-sec-title">Rule</span></div>
            <label style={labelStyle} className="nf-wf-lbl">Rule Name</label>
            <input
              style={inputStyle}
              value={values.ruleName}
              onChange={e => setValues(v => ({ ...v, ruleName: e.target.value }))}
              placeholder="e.g. Second approval above 50000"
            />
          </section>

          <section className="nf-wf-sec">
            <div className="nf-wf-sec-hd"><span className="nf-wf-step">2</span><span className="nf-wf-sec-title">Applies to</span></div>
            <div className="nf-wf-grid">
              <div>
                <label style={labelStyle} className="nf-wf-lbl">Request Type</label>
                <select
                  style={inputStyle}
                  value={values.requestType}
                  onChange={e => setValues(v => ({ ...v, requestType: e.target.value, conditionField: metadata.conditionFieldsByRequestType[e.target.value]?.[0] ?? '', secondApprovalRoles: defaultExtraStages(e.target.value) }))}
                >
                  {metadata.requestTypes.map(t => <option key={t} value={t}>{t}</option>)}
                </select>
              </div>
              {!leaveRule && (
                <div>
                  <label style={labelStyle} className="nf-wf-lbl">Condition Field</label>
                  <select
                    style={inputStyle}
                    value={values.conditionField}
                    onChange={e => setValues(v => ({ ...v, conditionField: e.target.value }))}
                  >
                    {conditionFields.map(f => <option key={f} value={f}>{f}</option>)}
                  </select>
                </div>
              )}
              {leaveRule && <LeaveRuleScope values={leave} metadata={metadata} onChange={setLeave} />}
            </div>
          </section>

          <section className="nf-wf-sec">
            <div className="nf-wf-sec-hd"><span className="nf-wf-step">3</span><span className="nf-wf-sec-title">Condition &amp; approvals</span></div>
            {leaveRule ? <LeaveRuleLevels values={leave} metadata={metadata} onChange={setLeave} /> : <>
            <div className="nf-wf-if">
              <span className="nf-wf-tag">If</span>
              <span className="nf-wf-field">{values.conditionField || 'Field'}</span>
              <select
                style={{ ...inputStyle, width: 76 }}
                value={values.operator}
                onChange={e => setValues(v => ({ ...v, operator: e.target.value }))}
              >
                {metadata.operators.map(op => <option key={op} value={op}>{op}</option>)}
              </select>
              <input
                style={{ ...inputStyle, width: 120 }}
                value={values.conditionValue}
                onChange={e => setValues(v => ({ ...v, conditionValue: e.target.value }))}
                placeholder="500"
                inputMode="decimal"
              />
            </div>

            <div className="nf-wf-then">
              <span className="nf-wf-tag then">Then</span>
              <span className="nf-wf-chip locked" title={`${payrollRule ? 'HR Admin' : 'Manager'} approval always applies - this cannot be turned off`}>
                <Lock size={11} /> {payrollRule ? 'HR Admin' : 'Manager'} Approval (always required)
              </span>
              {secondApprovalOptions.map(role => {
                const checked = values.secondApprovalRoles.includes(role);
                return (
                  <button
                    key={role}
                    type="button"
                    onClick={() => toggleSecondApprovalRole(role)}
                    className={`nf-wf-chip opt${checked ? ' on' : ''}`}
                  >
                    {checked ? '+ ' : ''}{roleLabel(role)} Approval
                  </button>
                );
              })}
            </div>
            <div className="nf-wf-note">
              Applies only when the condition above is TRUE. When FALSE, {payrollRule ? 'HR Admin' : 'Manager'} approval alone is required.
            </div>
            {(lowerAmountWarning || payrollRule) && (
              <div className="nf-wf-note" role="note" style={{ color: 'var(--warn, #b45309)', fontWeight: 600 }}>
                {payrollRule ? PAYROLL_RULE_NOTE : lowerAmountWarning}
              </div>
            )}
            </>}
          </section>

          <section className="nf-wf-sec">
            <div className="nf-wf-sec-hd"><span className="nf-wf-step">4</span><span className="nf-wf-sec-title">Preview</span></div>
            <div className="nf-wf-prev">
              <label style={labelStyle} className="nf-wf-lbl">{leaveRule ? 'Preview with sample days' : payrollRule ? 'Preview with sample total net pay' : 'Preview with sample amount'}</label>
              <input
                style={{ ...inputStyle, width: 120 }}
                value={sampleValue}
                onChange={e => setSampleValue(e.target.value)}
                inputMode="decimal"
              />
              {leaveRule && (
                <select style={{ ...inputStyle, width: 170 }} value={sampleLeaveTypeId} aria-label="Sample leave type"
                  onChange={e => setSampleLeaveTypeId(e.target.value)}>
                  <option value="">The rule&apos;s leave type</option>
                  {(metadata.leaveTypes ?? []).map(t => <option key={t.value} value={t.value}>{t.label}</option>)}
                </select>
              )}
              <button onClick={handlePreview} disabled={previewing} style={btnStyle}>
                {previewing ? 'Evaluating…' : 'Preview Rule'}
              </button>
            </div>
            {preview && (
              <div className="nf-wf-result">
                <div>Condition: <b style={{ fontFamily: 'Inter, sans-serif' }}>{preview.conditionExpression}</b> = <b style={{ color: preview.conditionResult ? '#2FB67C' : '#E4373D' }}>{String(preview.conditionResult).toUpperCase()}</b></div>
                <div className="nf-wf-route"><span className="lbl">Current Routing</span>{stepsOf(preview.currentRouting)}</div>
                <div className="nf-wf-route"><span className="lbl">New Routing</span>{stepsOf(preview.newRouting, 'new')}</div>
              </div>
            )}
          </section>
        </div>

        <div className="nf-wf-foot">
          <button onClick={onClose} disabled={saving} style={btnStyle}>Cancel</button>
          <button onClick={handleSave} disabled={saving} style={btnPrimaryStyle}>
            {saving ? 'Saving…' : initial ? 'Save Changes' : 'Save Draft'}
          </button>
        </div>
      </div>
    </div>,
    document.body
  );
}

export default function WorkflowStudioPage() {
  const token = useAuthStore(s => s.token)!;
  const permissions = useAuthStore(s => s.permissions);
  const can = useCan();
  const { showToast } = useToast();
  const [rules, setRules] = useState<ApprovalRule[]>([]);
  const [metadata, setMetadata] = useState<ApprovalRuleMetadata | null>(null);
  const [loading, setLoading] = useState(true);
  const [loadError, setLoadError] = useState('');
  const [formTarget, setFormTarget] = useState<{ id: string; values: RuleFormValues; leave?: LeaveRuleFormValues } | 'new' | null>(null);
  const [confirmTarget, setConfirmTarget] = useState<{ rule: ApprovalRule; action: 'activate' | 'deactivate' | 'delete' } | null>(null);
  const [confirmBusy, setConfirmBusy] = useState(false);

  // Defensive, matching backend enforcement — Shell's own route-level check (see its
  // deniedByPermission) already blocks a direct URL visit from reaching this component at all,
  // but this stays as a second line of defense rather than relying solely on that.
  const authorized = hasPermission(permissions, 'approval_rules', 'VIEW', 'ALL');

  function load() {
    setLoading(true);
    setLoadError('');
    Promise.all([workflowRulesApi.listAll(token), workflowRulesApi.metadata(token)])
      .then(([ruleList, meta]) => { setRules(ruleList); setMetadata(meta); })
      .catch(e => setLoadError(e instanceof Error ? e.message : 'Failed to load'))
      .finally(() => setLoading(false));
  }

  useEffect(() => { if (authorized) load(); else setLoading(false); }, [token, authorized]);

  if (!authorized) return <AccessDenied />;

  async function handleConfirm() {
    if (!confirmTarget) return;
    setConfirmBusy(true);
    try {
      if (confirmTarget.action === 'activate') {
        await workflowRulesApi.activate(confirmTarget.rule.id, token);
        showToast('success', `"${confirmTarget.rule.ruleName}" is now active`);
      } else if (confirmTarget.action === 'deactivate') {
        await workflowRulesApi.deactivate(confirmTarget.rule.id, token);
        showToast('success', `"${confirmTarget.rule.ruleName}" deactivated`);
      } else {
        await workflowRulesApi.delete(confirmTarget.rule.id, token);
        showToast('success', `"${confirmTarget.rule.ruleName}" deleted`);
      }
      setConfirmTarget(null);
      load();
    } catch (e) {
      showToast('error', e instanceof Error ? e.message : 'Action failed');
    } finally {
      setConfirmBusy(false);
    }
  }

  function openEdit(rule: ApprovalRule) {
    if (isLeave(rule.requestType)) {
      setFormTarget({
        id: rule.id,
        values: { ...EMPTY_FORM, ruleName: rule.ruleName, requestType: 'LEAVE', conditionField: 'DAYS' },
        leave: {
          ruleName: rule.ruleName,
          leaveTypeId: rule.leaveTypeId ?? '',
          operator: rule.operator,
          days: rule.conditionValue,
          priority: rule.priority != null ? String(rule.priority) : '',
          levels: (rule.levels ?? []).map(l => ({
            approverType: l.approverType, approverUserId: l.approverUserId ?? '', slaHours: l.slaHours != null ? String(l.slaHours) : '',
          })),
        },
      });
      return;
    }
    setFormTarget({
      id: rule.id,
      values: {
        ruleName: rule.ruleName,
        requestType: rule.requestType,
        conditionField: rule.conditionField,
        operator: rule.operator,
        conditionValue: rule.conditionValue,
        secondApprovalRoles: rule.approvalStages.filter(s => s !== firstStage(rule.requestType)),
      },
    });
  }

  return (
    <div>
      <div className="nf-page-hdr" style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'flex-start', gap: 16, marginBottom: 18 }}>
        <PageTitleBlock icon={Workflow}>
          <h1 style={{ fontSize: 20, fontWeight: 700, color: 'var(--txt)', margin: 0, fontFamily: 'Inter, sans-serif' }}>Workflow Studio</h1>
          <p style={{ margin: '4px 0 0', color: 'var(--txt-mut)', fontSize: 13 }}>
            Configure data-driven approval rules - the Approval Center routes new requests according to whichever rule is active.
          </p>
        </PageTitleBlock>
        {metadata && can('approval_rules', 'CREATE') && (
          <button onClick={() => setFormTarget('new')} style={{ ...btnPrimaryStyle, display: 'flex', alignItems: 'center', gap: 6 }}>
            <Plus size={14} /> Create Rule
          </button>
        )}
      </div>

      {/* Approval Center's own routing never goes unconfigured — ApprovalRuleEvaluationService
       * falls back to Manager -> HR Admin (a leave: the manager), unconditionally, whenever a request type has no active
       * rule (see its legacyDefault()). That fallback is otherwise invisible here: this page only
       * ever showed configured rules, never the routing new requests actually get without one. */}
      {metadata && !loading && !loadError && metadata.requestTypes
        .filter(rt => !rules.some(r => r.requestType === rt && r.active))
        .map(rt => (
          <div key={rt} style={{
            display: 'flex', alignItems: 'flex-start', gap: 10, padding: '11px 16px', marginBottom: 14,
            borderRadius: 14, background: 'linear-gradient(90deg, color-mix(in srgb, var(--info) 14%, var(--panel)), color-mix(in srgb, var(--info) 4%, var(--panel)))', border: '1px solid color-mix(in srgb, var(--info) 32%, transparent)',
          }}>
            <ShieldAlert size={16} style={{ color: 'var(--info)', flexShrink: 0, marginTop: 1 }} />
            <span style={{ fontSize: 12.5, color: 'var(--txt)', lineHeight: 1.5 }}>
              {isLeave(rt)
                ? <>No active rule for <b>LEAVE</b> – leave requests are approved by the <b>reporting manager</b> alone until a leave rule is activated.</>
                : rt === 'PAYROLL_RUN'
                  ? <>No active rule for <b>PAYROLL_RUN</b>. {PAYROLL_NO_APPROVAL_STEP}</>
                  : <>No active rule for <b>{rt}</b> – new {rt.toLowerCase()} requests default to <b>{defaultRouting(rt)}</b> approval until a rule is activated.</>}
            </span>
          </div>
        ))}

      <div style={card}>
        <div style={{ overflowX: 'auto' }}>
          <table className="nf-rep-table" style={{ width: '100%', borderCollapse: 'collapse', tableLayout: 'fixed', minWidth: 560 }}>
            <colgroup>{COL_WIDTHS.map((w, i) => <col key={i} style={w ? { width: w } : undefined} />)}</colgroup>
            <thead>
              <tr>
                {['Rule', 'Request Type', 'Condition', 'Approval Stages', 'Status', 'Updated', ''].map(h => (
                  // "Rule" header is inset by the row icon (38px) + gap (12px) so it sits directly over the rule names.
                  <th key={h} style={h === 'Rule' ? { ...thS, paddingLeft: 16 + 38 + 12 } : thS}>{h}</th>
                ))}
              </tr>
            </thead>
            <tbody>
              {loading ? (
                <tr><td colSpan={7} style={{ ...tdS, textAlign: 'center', padding: 40 }}>Loading…</td></tr>
              ) : loadError ? (
                <tr><td colSpan={7} style={{ ...tdS, textAlign: 'center', padding: 40 }}>
                  <span style={{ color: '#E4373D' }}>Couldn't load workflow rules ({loadError}).</span>{' '}
                  <button onClick={load} style={{ color: 'var(--info)', background: 'none', border: 'none', textDecoration: 'underline', cursor: 'pointer', fontSize: 13, padding: 0 }}>Retry</button>
                </td></tr>
              ) : rules.length === 0 ? (
                <tr><td colSpan={7} style={{ ...tdS, textAlign: 'center', padding: 40 }}>No rules configured yet. Create one to start routing requests dynamically.</td></tr>
              ) : rules.map(rule => (
                <tr key={rule.id}>
                  <td style={tdS}>
                    <div style={{ display: 'flex', alignItems: 'center', gap: 12 }}>
                      <span className="nf-opp-ico"><GitBranch size={17} /></span>
                      <span style={{ color: 'var(--txt-mut)', fontWeight: 600, fontSize: 13, minWidth: 0, overflowWrap: 'anywhere' }}>{rule.ruleName}</span>
                    </div>
                  </td>
                  <td style={tdS}><span className="nf-aud-chip">{rule.requestType}</span></td>
                  <td style={tdS}>
                    <span className="nf-rep-code" style={{ whiteSpace: 'nowrap', color: 'var(--txt-mut)', fontWeight: 500 }}>{rule.conditionField} {rule.operator} {rule.conditionValue}</span>
                    {isLeave(rule.requestType) && (
                      <div style={{ fontSize: 11.5, color: 'var(--txt-dim)', marginTop: 4 }}>
                        {rule.leaveTypeName ?? 'Any leave type'} · priority {rule.priority ?? 100}
                      </div>
                    )}
                  </td>
                  <td style={tdS}>
                    <div className="nf-stage-flow" title={isLeave(rule.requestType) ? levelsSummary(rule.levels) : undefined}>
                      {(isLeave(rule.requestType)
                        ? levelsSummary(rule.levels).split(' → ')
                        : rule.approvalStages).map((st, i) => (
                        <span key={`${st}-${i}`} className="nf-stage-step">
                          {i > 0 && <ChevronRight size={11} className="nf-stage-arrow" />}
                          <span className="nf-stage-pill">{st}</span>
                        </span>
                      ))}
                    </div>
                  </td>
                  <td style={tdS}><StatusPill active={rule.active} /></td>
                  <td style={{ ...tdS, color: 'var(--txt-mut)', fontWeight: 500, whiteSpace: 'nowrap', overflow: 'hidden', textOverflow: 'ellipsis' }} title={rule.updatedByName ?? rule.createdByName}>{rule.updatedByName ?? rule.createdByName}</td>
                  <td className="nf-dock-cell" style={tdS}>
                    <ActionDock items={[
                      ...(can('approval_rules', 'EDIT') ? [{ label: 'Edit', icon: Pencil, onClick: () => openEdit(rule) }] : []),
                      ...(rule.active
                        ? (can('approval_rules', 'EDIT') ? [{ label: 'Deactivate', icon: PowerOff, onClick: () => setConfirmTarget({ rule, action: 'deactivate' as const }) }] : [])
                        : [
                            ...(can('approval_rules', 'EDIT') ? [{ label: 'Activate', icon: Power, onClick: () => setConfirmTarget({ rule, action: 'activate' as const }) }] : []),
                            ...(can('approval_rules', 'DELETE') ? [{ label: 'Delete', icon: Trash2, onClick: () => setConfirmTarget({ rule, action: 'delete' as const }), danger: true }] : []),
                          ]),
                    ]} />
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      </div>

      {formTarget && metadata && (
        <RuleFormModal
          initial={formTarget === 'new' ? null : formTarget}
          metadata={metadata}
          onClose={() => setFormTarget(null)}
          onSaved={load}
        />
      )}

      {confirmTarget && (
        <ConfirmModal
          title={
            confirmTarget.action === 'activate' ? 'Activate this rule?'
              : confirmTarget.action === 'deactivate' ? 'Deactivate this rule?'
                : 'Delete this rule?'
          }
          message={
            confirmTarget.action === 'activate'
              ? (isLeave(confirmTarget.rule.requestType)
                ? `"${confirmTarget.rule.ruleName}" will route new matching leave requests immediately. Other active leave rules stay active; when several match, the lowest priority wins. Requests already in flight are not affected.`
                : confirmTarget.rule.requestType === 'PAYROLL_RUN'
                  ? `Any other active payroll rule will be automatically deactivated. ${PAYROLL_RULE_NOTE}`
                  : `"${confirmTarget.rule.ruleName}" will start governing new ${confirmTarget.rule.requestType} requests immediately. ${unmatchedClaimsWarning(confirmTarget.rule.requestType, confirmTarget.rule.operator, confirmTarget.rule.conditionValue) ?? ''} Any other active rule for ${confirmTarget.rule.requestType} will be automatically deactivated. Requests already in flight are not affected.`)
              : confirmTarget.action === 'deactivate'
                ? (isLeave(confirmTarget.rule.requestType)
                  ? 'New leave requests this rule would have routed go to the next matching leave rule, or to the reporting manager alone. Requests already in flight are not affected.'
                  : confirmTarget.rule.requestType === 'PAYROLL_RUN'
                    ? 'The rule stays in the list and can be activated again.'
                  : `New ${confirmTarget.rule.requestType} requests will fall back to the default routing (both Manager and HR approval required) until another rule is activated. Requests already in flight are not affected.`)
                : 'This cannot be undone. Only inactive rules can be deleted.'
          }
          confirmLabel={confirmTarget.action === 'activate' ? 'Activate' : confirmTarget.action === 'deactivate' ? 'Deactivate' : 'Delete'}
          danger={confirmTarget.action === 'delete'}
          busy={confirmBusy}
          onConfirm={handleConfirm}
          onCancel={() => setConfirmTarget(null)}
        />
      )}
    </div>
  );
}
