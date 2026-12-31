import { useEffect, useState } from 'react';
import { createPortal } from 'react-dom';
import { usePaged } from '../components/usePaged';
import { TablePagination } from '../components/TablePagination';
import PageTitleBlock from '../components/PageTitleBlock';
import { Plus, Megaphone, CheckCircle, Clock, Search, X, Users, Info, Paperclip, FileCheck2, ClipboardCheck, CopyPlus, Pencil, Power, PowerOff, Send, Trash2, FileSpreadsheet, Undo2 } from 'lucide-react';
import { RecentChangesButton, useRecordRevert } from '../components/revert/RevertActions';
import { BulkAddPoliciesModal } from './policies/BulkAddPoliciesModal';
import DashTile from '../components/DashTile';
import { KebabMenu } from '../components/KebabMenu';
import { PersonCellById } from '../components/PersonCell';
import './policyAck.css';
import './policyForms.css';
import { ActionDock } from '../components/ActionDock';
import { useAuthStore } from '../store/authStore';
import { announcementState, scheduleChange, toLocalInput, type AnnouncementState } from '../lib/announcementSchedule';
import { useCan } from '../lib/access';
import { useToast } from '../context/ToastContext';
import { TabBar } from '../components/TabBar';
import {
  listAllPolicies, listArchivedPolicies, publishPolicy, editPolicy, publishPolicyVersion, policyVersionHistory,
  deactivatePolicy, reactivatePolicy, deletePolicy,
  listAcknowledgments, listAllAnnouncements, createAnnouncement, publishAnnouncement,
  updateAnnouncement, deactivateAnnouncement, reactivateAnnouncement, deleteAnnouncement,
  resetAcknowledgment, remindEmployee, globalPendingAckCount,
  validateAttachmentFile, fetchPolicyAttachment, uploadPolicyAttachment,
  type Policy, type PolicyAcknowledgment, type Announcement,
} from '../api/policies';

const card: React.CSSProperties = { background: 'var(--panel)', border: '1px solid var(--line)', borderRadius: 14, boxShadow: '0 6px 22px rgba(16, 24, 40, .07)', overflow: 'hidden' };
const thS: React.CSSProperties = { padding: '12px 16px', textAlign: 'left', fontSize: 11, fontWeight: 800, color: 'var(--brand)', textTransform: 'uppercase', letterSpacing: '.09em', whiteSpace: 'nowrap', borderBottom: '1px solid color-mix(in srgb, var(--brand) 22%, var(--line))', background: 'color-mix(in srgb, var(--brand) 7%, var(--raised))' };
const tdS: React.CSSProperties = { padding: '13px 16px', fontSize: 13.5, color: 'var(--txt-mut)', borderBottom: '1px solid var(--line)', verticalAlign: 'middle' };
const inputS: React.CSSProperties = { width: '100%', padding: '8px 10px', background: 'var(--shell)', border: '1px solid var(--line)', borderRadius: 6, color: 'var(--txt)', fontSize: 13, boxSizing: 'border-box' };

const AUDIENCE_OPTIONS = [
  { value: 'EMPLOYEE', label: 'Employee' },
  { value: 'MANAGER', label: 'Manager' },
  { value: 'HR_ADMIN', label: 'HR Admin' },
  { value: 'SUPER_ADMIN', label: 'Super Admin' },
];
const ALL_AUDIENCE = AUDIENCE_OPTIONS.map(o => o.value);

function audienceLabel(raw: string): string {
  if (!raw || raw === 'ALL' || raw === 'All Employees') return 'All';
  const parts = raw.split(',').map(s => s.trim());
  if (parts.length === 4 && ALL_AUDIENCE.every(a => parts.includes(a))) return 'All';
  return parts.map(code => AUDIENCE_OPTIONS.find(o => o.value === code)?.label ?? code).join(', ');
}

function parseAudienceToArr(raw: string): string[] {
  if (!raw || raw === 'ALL' || raw === 'All Employees') return [...ALL_AUDIENCE];
  return raw.split(',').map(s => s.trim()).filter(Boolean);
}

async function openPolicyAttachment(token: string, id: number, showToast: (kind: 'error', msg: string) => void) {
  try {
    const url = await fetchPolicyAttachment(token, id);
    window.open(url, '_blank', 'noopener,noreferrer');
  } catch (e) {
    showToast('error', e instanceof Error ? e.message : 'Failed to open attachment');
  }
}


// ── Multi-select Audience Picker ──────────────────────────

function AudiencePicker({ value, onChange }: { value: string[]; onChange(v: string[]): void }) {
  const allSelected = ALL_AUDIENCE.every(a => value.includes(a));

  function toggle(code: string) {
    onChange(value.includes(code) ? value.filter(v => v !== code) : [...value, code]);
  }

  function toggleAll() {
    onChange(allSelected ? [] : [...ALL_AUDIENCE]);
  }

  return (
    <div className="nf-pf-aud" style={{ display: 'flex', flexDirection: 'column', gap: 8 }}>
      <label style={{ display: 'flex', alignItems: 'center', gap: 8, cursor: 'pointer', fontSize: 13, color: 'var(--txt)', fontWeight: 600 }}>
        <input type="checkbox" checked={allSelected} onChange={toggleAll} style={{ width: 15, height: 15, cursor: 'pointer' }} />
        All (every role)
      </label>
      <div className="nf-grid-2col-collapse" style={{ display: 'grid', gridTemplateColumns: '1fr 1fr', gap: 6, paddingLeft: 4 }}>
        {AUDIENCE_OPTIONS.map(opt => (
          <label key={opt.value} style={{ display: 'flex', alignItems: 'center', gap: 8, cursor: 'pointer', fontSize: 13, color: 'var(--txt)' }}>
            <input type="checkbox" checked={value.includes(opt.value)} onChange={() => toggle(opt.value)} style={{ width: 15, height: 15, cursor: 'pointer' }} />
            {opt.label}
          </label>
        ))}
      </div>
    </div>
  );
}

// ── Shared modal shell ─────────────────────────────────────
// All four policy/announcement modals below (Publish/Edit/PublishVersion/Announce) are the
// same backdrop+panel+form+Cancel/Submit-footer shape wrapped around a different field set and
// submit handler — that shape now lives once here instead of four times.

function modalIconFor(title: string) {
  const t = title.toLowerCase();
  if (t.includes('announcement')) return Megaphone;
  if (t.includes('new version')) return CopyPlus;
  if (t.startsWith('edit')) return Pencil;
  return FileCheck2;
}

function modalSubtitleFor(title: string): string {
  const t = title.toLowerCase();
  if (t.includes('announcement')) return t.startsWith('edit') ? 'Update the message employees see.' : 'Broadcast a message to the roles you choose.';
  if (t.includes('new version')) return 'Replace the current version and ask employees to acknowledge again.';
  if (t.startsWith('edit')) return 'Correct the title, description or audience, or attach a document.';
  return 'Publish a company policy for employees to read and acknowledge.';
}

function PolicyFormModal({ title, subtitle, submitLabel, loadingLabel, loading, onSubmit, onClose, children }: {
  title: string;
  subtitle?: string;
  submitLabel: string;
  loadingLabel: string;
  loading: boolean;
  onSubmit(e: React.FormEvent): void;
  onClose(): void;
  children: React.ReactNode;
}) {
  const Icon = modalIconFor(title);
  return createPortal(
    <div className="nf-pf-dlg nf-modal-overlay-in">
      <div className="nf-pf-card nf-modal-panel-in" role="dialog" aria-label={title}>
        <div className="nf-pf-head">
          <span className="nf-pf-ico"><Icon size={20} /></span>
          <div className="nf-pf-titles">
            <div className="nf-pf-title">{title}</div>
            <div className="nf-pf-sub">{modalSubtitleFor(title)}</div>
          </div>
          <button type="button" onClick={onClose} className="nf-pf-x" aria-label="Close"><X size={16} /></button>
        </div>
        <form onSubmit={onSubmit} className="nf-pf-form">
          <div className="nf-pf-body">
            {subtitle && <div className="nf-pf-callout"><Info size={15} /><span>{subtitle}</span></div>}
            {children}
          </div>
          <div className="nf-pf-foot">
            <button type="button" onClick={onClose} disabled={loading}
              style={{ padding: '8px 20px', background: 'var(--shell)', border: '1px solid var(--line)', borderRadius: 6, color: 'var(--txt)', cursor: 'pointer', fontSize: 13 }}>Cancel</button>
            <button type="submit" disabled={loading}
              style={{ padding: '8px 20px', background: '#A01418', border: 'none', borderRadius: 6, color: '#fff', cursor: 'pointer', fontSize: 13, fontWeight: 600 }}>
              {loading ? loadingLabel : submitLabel}
            </button>
          </div>
        </form>
      </div>
    </div>,
    document.body,
  );
}

function FormField({ label, hint, children }: { label: string; hint?: string; children: React.ReactNode }) {
  return (
    <div style={{ marginBottom: 14 }}>
      <label style={{ fontSize: 12, color: 'var(--txt-dim)', display: 'block', marginBottom: 5 }}>
        {label} {hint && <span style={{ fontSize: 11 }}>{hint}</span>}
      </label>
      {children}
    </div>
  );
}

function AudienceField({ value, onChange }: { value: string[]; onChange(v: string[]): void }) {
  return (
    <div style={{ marginBottom: 14 }}>
      <label style={{ fontSize: 12, color: 'var(--txt-dim)', display: 'block', marginBottom: 8 }}>Audience *</label>
      <div style={{ background: 'var(--shell)', border: '1px solid var(--line)', borderRadius: 8, padding: '12px 14px' }}>
        <AudiencePicker value={value} onChange={onChange} />
      </div>
    </div>
  );
}

/** Validate-then-set file logic shared by Publish and Publish New Version — the only two modals
 *  with an attachment field. */
function useAttachmentField() {
  const { showToast } = useToast();
  const [file, setFile] = useState<File | null>(null);
  function onFileChange(e: React.ChangeEvent<HTMLInputElement>) {
    const f = e.target.files?.[0] ?? null;
    if (f) {
      const err = validateAttachmentFile(f);
      if (err) { showToast('error', err); e.target.value = ''; setFile(null); return; }
    }
    setFile(f);
  }
  return { file, onFileChange };
}

function AttachmentField({ file, onFileChange, hint }: {
  file: File | null;
  onFileChange(e: React.ChangeEvent<HTMLInputElement>): void;
  hint: string;
}) {
  return (
    <FormField label="Attachment" hint={`(${hint})`}>
      <input type="file" accept=".pdf,.jpg,.jpeg,.png,.doc,.docx" onChange={onFileChange} style={inputS} />
      {file && <p style={{ margin: '4px 0 0', fontSize: 11, color: 'var(--txt-dim)' }}>{file.name}</p>}
    </FormField>
  );
}

function RequiredAckCheckbox({ id, checked, onChange }: { id: string; checked: boolean; onChange(v: boolean): void }) {
  return (
    <div className="nf-pf-check" style={{ display: 'flex', alignItems: 'center', gap: 8, marginBottom: 20 }}>
      <input type="checkbox" id={id} checked={checked} onChange={e => onChange(e.target.checked)} style={{ width: 16, height: 16, cursor: 'pointer' }} />
      <label htmlFor={id} style={{ fontSize: 13, color: 'var(--txt)', cursor: 'pointer' }}>Required acknowledgment</label>
    </div>
  );
}

// ── Publish Policy Modal ──────────────────────────────────

function PublishModal({ policies, onClose, onPublished }: { policies: Policy[]; onClose(): void; onPublished(p: Policy): void }) {
  const token = useAuthStore(s => s.token)!;
  const { showToast } = useToast();
  const [title, setTitle] = useState('');
  const [version, setVersion] = useState('1.0');
  const [description, setDescription] = useState('');
  const [audience, setAudience] = useState<string[]>([...ALL_AUDIENCE]);
  const [required, setRequired] = useState(true);
  const { file, onFileChange } = useAttachmentField();
  const [loading, setLoading] = useState(false);

  useEffect(() => {
    if (!title.trim()) { setVersion('1.0'); return; }
    const match = policies
      .filter(p => p.title.trim().toLowerCase() === title.trim().toLowerCase())
      .sort((a, b) => new Date(b.publishedAt).getTime() - new Date(a.publishedAt).getTime())[0];
    if (match) {
      const major = (parseInt(match.version.split('.')[0] ?? '1', 10) || 1) + 1;
      setVersion(`${major}.0`);
    } else {
      setVersion('1.0');
    }
  }, [title, policies]);

  const isUpdate = policies.some(p => p.title.trim().toLowerCase() === title.trim().toLowerCase());

  async function submit(e: React.FormEvent) {
    e.preventDefault();
    if (audience.length === 0) return showToast('error', 'Select at least one audience');
    setLoading(true);
    try {
      const audienceStr = audience.length === 4 ? 'ALL' : audience.join(',');
      const p = await publishPolicy(token, { title, version, description, audience: audienceStr, required }, file);
      onPublished(p);
      showToast('success', 'Policy published');
      onClose();
    } catch (e) {
      showToast('error', e instanceof Error ? e.message : 'Publish failed');
    } finally {
      setLoading(false);
    }
  }

  return (
    <PolicyFormModal
      title={isUpdate ? 'Publish New Version' : 'Publish New Policy'}
      submitLabel="Publish"
      loadingLabel="Publishing…"
      loading={loading}
      onSubmit={submit}
      onClose={onClose}
    >
      <FormField label="Title *">
        <input style={inputS} value={title} onChange={e => setTitle(e.target.value)} required list="policy-titles-list" />
        <datalist id="policy-titles-list">
          {[...new Set(policies.map(p => p.title))].map(t => <option key={t} value={t} />)}
        </datalist>
        {isUpdate && <p style={{ margin: '4px 0 0', fontSize: 11, color: '#eab308' }}>Existing policy - will publish v{version}, supersede current.</p>}
      </FormField>
      <FormField label="Version" hint="(auto-suggested)">
        <input style={inputS} value={version} onChange={e => setVersion(e.target.value)} required />
      </FormField>
      <FormField label="Description *">
        <textarea style={{ ...inputS, resize: 'vertical' }} rows={5} value={description} onChange={e => setDescription(e.target.value)} required />
      </FormField>
      <AudienceField value={audience} onChange={setAudience} />
      <AttachmentField file={file} onFileChange={onFileChange} hint="optional - Image, PDF, or Word document" />
      <RequiredAckCheckbox id="req" checked={required} onChange={setRequired} />
    </PolicyFormModal>
  );
}

// ── Edit Policy Modal ─────────────────────────────────────

function EditPolicyModal({ policy, onClose, onSaved }: { policy: Policy; onClose(): void; onSaved(p: Policy): void }) {
  const token = useAuthStore(s => s.token)!;
  const { showToast } = useToast();
  const [title, setTitle] = useState(policy.title);
  const [description, setDescription] = useState(policy.description);
  const [audience, setAudience] = useState<string[]>(parseAudienceToArr(policy.audience));
  const { file, onFileChange } = useAttachmentField();
  const [loading, setLoading] = useState(false);

  async function submit(e: React.FormEvent) {
    e.preventDefault();
    if (audience.length === 0) return showToast('error', 'Select at least one audience');
    setLoading(true);
    try {
      const audienceStr = audience.length === 4 ? 'ALL' : audience.join(',');
      let p = await editPolicy(token, policy.id, { title, description, audience: audienceStr });
      // Attach-only endpoint: same version, acknowledgments untouched (unlike Publish New Version).
      if (file) {
        try {
          p = await uploadPolicyAttachment(token, policy.id, file);
        } catch (err) {
          onSaved(p); // the text changes did save — keep the list in sync
          showToast('error', `Changes saved, but the document could not be uploaded (${err instanceof Error ? err.message : 'upload failed'}). Open Edit again to retry.`);
          return;
        }
      }
      onSaved(p);
      showToast('success', 'Policy updated');
      onClose();
    } catch (e) {
      showToast('error', e instanceof Error ? e.message : 'Update failed');
    } finally {
      setLoading(false);
    }
  }

  return (
    <PolicyFormModal
      title={`Edit Policy - v${policy.version}`}
      submitLabel="Save Changes"
      loadingLabel="Saving…"
      loading={loading}
      onSubmit={submit}
      onClose={onClose}
    >
      <FormField label="Title *">
        <input style={inputS} value={title} onChange={e => setTitle(e.target.value)} required />
      </FormField>
      <FormField label="Description *">
        <textarea style={{ ...inputS, resize: 'vertical' }} rows={5} value={description} onChange={e => setDescription(e.target.value)} required />
      </FormField>
      <AudienceField value={audience} onChange={setAudience} />
      <AttachmentField file={file} onFileChange={onFileChange}
        hint={policy.hasAttachment
          ? `optional - replaces the current document${policy.attachmentFileName ? ` (${policy.attachmentFileName})` : ''}; version stays the same`
          : 'optional - Image, PDF, or Word document; version stays the same'} />
    </PolicyFormModal>
  );
}

// ── Publish New Version Modal ─────────────────────────────
// Distinct from EditPolicyModal: this increments the version and forces every affected
// employee to re-acknowledge (previous acknowledgments stay attached to the superseded
// version for audit — see PolicyService#publishNewVersion).

function PublishVersionModal({ policy, onClose, onPublished }: { policy: Policy; onClose(): void; onPublished(p: Policy): void }) {
  const token = useAuthStore(s => s.token)!;
  const { showToast } = useToast();
  const suggestedVersion = `${(parseInt(policy.version.split('.')[0] ?? '1', 10) || 1) + 1}.0`;
  const [version, setVersion] = useState(suggestedVersion);
  const [description, setDescription] = useState(policy.description);
  const [audience, setAudience] = useState<string[]>(parseAudienceToArr(policy.audience));
  const [required, setRequired] = useState(policy.required);
  const { file, onFileChange } = useAttachmentField();
  const [loading, setLoading] = useState(false);

  async function submit(e: React.FormEvent) {
    e.preventDefault();
    if (audience.length === 0) return showToast('error', 'Select at least one audience');
    setLoading(true);
    try {
      const audienceStr = audience.length === 4 ? 'ALL' : audience.join(',');
      const p = await publishPolicyVersion(token, policy.id, { version, description, audience: audienceStr, required }, file);
      onPublished(p);
      showToast('success', 'New version published - employees must re-acknowledge');
      onClose();
    } catch (e) {
      showToast('error', e instanceof Error ? e.message : 'Publish failed');
    } finally {
      setLoading(false);
    }
  }

  return (
    <PolicyFormModal
      title={`Publish New Version - ${policy.title}`}
      subtitle={`Currently v${policy.version}. Publishing a new version supersedes it and requires every affected employee to re-acknowledge.`}
      submitLabel="Publish New Version"
      loadingLabel="Publishing…"
      loading={loading}
      onSubmit={submit}
      onClose={onClose}
    >
      <FormField label="New Version *">
        <input style={inputS} value={version} onChange={e => setVersion(e.target.value)} required />
      </FormField>
      <FormField label="Description *">
        <textarea style={{ ...inputS, resize: 'vertical' }} rows={5} value={description} onChange={e => setDescription(e.target.value)} required />
      </FormField>
      <AudienceField value={audience} onChange={setAudience} />
      <AttachmentField file={file} onFileChange={onFileChange} hint="optional - Image, PDF, or Word document; leave blank to keep the current one" />
      <RequiredAckCheckbox id="reqv" checked={required} onChange={setRequired} />
    </PolicyFormModal>
  );
}

// ── Create/Edit Announcement Modal ────────────────────────

function AnnounceModal({ initial, onClose, onSaved }: {
  initial?: Announcement;
  onClose(): void;
  onSaved(a: Announcement): void;
}) {
  const token = useAuthStore(s => s.token)!;
  const { showToast } = useToast();
  const [title, setTitle] = useState(initial?.title ?? '');
  const [body, setBody] = useState(initial?.body ?? '');
  const [audience, setAudience] = useState<string[]>(parseAudienceToArr(initial?.audience ?? 'ALL'));
  const [publishNow, setPublishNow] = useState(true);
  const [schedule, setSchedule] = useState(toLocalInput(initial?.scheduledFor));
  const [loading, setLoading] = useState(false);
  const isEdit = !!initial;
  const canSchedule = isEdit ? !initial.published : !publishNow;

  async function submit(e: React.FormEvent) {
    e.preventDefault();
    if (audience.length === 0) return showToast('error', 'Select at least one audience');
    setLoading(true);
    try {
      const audienceStr = audience.length === 4 ? 'ALL' : audience.join(',');
      let a: Announcement;
      if (isEdit) {
        a = await updateAnnouncement(token, initial.id, {
          title, body, audience: audienceStr, ...(canSchedule ? scheduleChange(initial.scheduledFor, schedule) : {}),
        });
      } else {
        a = await createAnnouncement(token, {
          title, body, audience: audienceStr, publishNow,
          scheduledFor: canSchedule && schedule ? new Date(schedule).toISOString() : null,
        });
      }
      onSaved(a);
      showToast('success', isEdit ? 'Announcement updated' : (publishNow ? 'Announcement published' : schedule ? 'Announcement scheduled' : 'Saved as draft'));
      onClose();
    } catch (e) {
      showToast('error', e instanceof Error ? e.message : 'Failed');
    } finally {
      setLoading(false);
    }
  }

  return (
    <PolicyFormModal
      title={isEdit ? 'Edit Announcement' : 'Create Announcement'}
      submitLabel={isEdit ? 'Save Changes' : (publishNow ? 'Publish' : schedule ? 'Schedule' : 'Save Draft')}
      loadingLabel="Saving…"
      loading={loading}
      onSubmit={submit}
      onClose={onClose}
    >
      <FormField label="Title *">
        <input style={inputS} value={title} onChange={e => setTitle(e.target.value)} required />
      </FormField>
      <FormField label="Body *">
        <textarea style={{ ...inputS, resize: 'vertical' }} rows={5} value={body} onChange={e => setBody(e.target.value)} required />
      </FormField>
      <AudienceField value={audience} onChange={setAudience} />
      {!isEdit && (
        <div className="nf-pf-check" style={{ display: 'flex', alignItems: 'center', gap: 8, marginBottom: 20 }}>
          <input type="checkbox" id="now" checked={publishNow} onChange={e => setPublishNow(e.target.checked)} style={{ width: 16, height: 16, cursor: 'pointer' }} />
          <label htmlFor="now" style={{ fontSize: 13, color: 'var(--txt)', cursor: 'pointer' }}>Publish immediately</label>
        </div>
      )}
      {canSchedule && (
        <FormField label="Publish on (optional)">
          <input type="datetime-local" style={inputS} value={schedule} onChange={e => setSchedule(e.target.value)} aria-label="Publish on" />
          <p style={{ fontSize: 12, color: 'var(--txt-dim)', margin: '6px 0 0' }}>
            It is published at this time and the chosen audience is notified. Leave it empty to keep a draft.
          </p>
        </FormField>
      )}
    </PolicyFormModal>
  );
}

// ── Acknowledgment Drawer ─────────────────────────────────

function AckDrawer({ policy, onClose, onReset }: { policy: Policy; onClose(): void; onReset(): void }) {
  const token = useAuthStore(s => s.token)!;
  const can = useCan();
  const { showToast } = useToast();
  const [versions, setVersions] = useState<Policy[]>([policy]);
  const [selected, setSelected] = useState<Policy>(policy);
  const [acks, setAcks] = useState<PolicyAcknowledgment[]>([]);
  const [search, setSearch] = useState('');
  const [loading, setLoading] = useState(true);
  const [actionLoading, setActionLoading] = useState<string | null>(null);

  useEffect(() => {
    policyVersionHistory(token, policy.id).then(setVersions).catch(() => {});
  }, [policy.id, token]);

  useEffect(() => {
    setLoading(true);
    listAcknowledgments(token, selected.id)
      .then(setAcks)
      .catch(e => showToast('error', e instanceof Error ? e.message : 'Load failed'))
      .finally(() => setLoading(false));
  }, [selected.id, token]);

  async function doReset(userId: string) {
    setActionLoading(userId);
    try {
      await resetAcknowledgment(token, selected.id, userId);
      setAcks(prev => prev.map(a => a.employeeUserId === userId ? { ...a, acknowledgedAt: null, pending: true } : a));
      onReset();
      showToast('success', 'Acknowledgment reset');
    } catch (e) {
      showToast('error', e instanceof Error ? e.message : 'Reset failed');
    } finally {
      setActionLoading(null);
    }
  }

  async function doRemind(userId: string) {
    setActionLoading(userId + '_r');
    try {
      await remindEmployee(token, selected.id, userId);
      showToast('success', 'Reminder sent');
    } catch (e) {
      showToast('error', e instanceof Error ? e.message : 'Remind failed');
    } finally {
      setActionLoading(null);
    }
  }

  const acknowledged = acks.filter(a => !a.pending).length;
  const total = acks.length;
  const q = search.trim().toLowerCase();
  const filtered = q ? acks.filter(a => (a.employeeName ?? '').toLowerCase().includes(q)) : acks;

  const pending = total - acknowledged;
  const rate = total > 0 ? Math.round(acknowledged / total * 100) : 0;

  return createPortal(
    <div className="nf-ack-dlg nf-modal-overlay-in" onClick={onClose}>
      <div className="nf-ack-card nf-modal-panel-in" role="dialog" aria-label="Acknowledgments" onClick={e => e.stopPropagation()}>
        <div className="nf-ack-head">
          <span className="nf-ack-ico"><ClipboardCheck size={20} /></span>
          <div className="nf-ack-titles">
            <div className="nf-ack-title">{selected.title}</div>
            <div className="nf-ack-sub">Version {selected.version} · who has acknowledged this policy</div>
          </div>
          <button onClick={onClose} className="nf-ack-x" aria-label="Close"><X size={16} /></button>
        </div>
        {!loading && (
          <div className="nf-ack-stats">
            <div className="nf-ack-stat is-ok"><b>{acknowledged}</b><span>Acknowledged</span></div>
            <div className="nf-ack-stat is-warn"><b>{pending}</b><span>Pending</span></div>
            <div className="nf-ack-stat nf-ack-rate">
              <div className="nf-ack-rate-top"><span>Read rate</span><b>{rate}%</b></div>
              <div className="nf-ack-bar"><i style={{ width: `${rate}%` }} /></div>
              <div className="nf-ack-rate-sub"><Users size={12} />{acknowledged} of {total} employees</div>
            </div>
          </div>
        )}
        {versions.length > 1 && (
          <div className="nf-ack-versions">
            {versions.map(v => (
              <button key={v.id} onClick={() => setSelected(v)} className={`nf-ack-ver${v.id === selected.id ? ' is-on' : ''}`}>
                v{v.version}{v.active ? ' · Current' : ''}
              </button>
            ))}
          </div>
        )}
        <div className="nf-ack-search">
          <Search size={14} />
          <input value={search} onChange={e => setSearch(e.target.value)} placeholder="Search by name…" aria-label="Search by name" />
        </div>
        <div className="nf-ack-scroll">
          {loading ? <p className="nf-ack-empty">Loading…</p> : (
            <table className="nf-ack-table">
              <thead>
                <tr>
                  <th style={thS}>Employee</th>
                  <th style={thS}>Status</th>
                  <th style={thS}>Date</th>
                  <th style={thS}></th>
                </tr>
              </thead>
              <tbody>
                {filtered.length === 0 ? (
                  <tr><td colSpan={4} className="nf-ack-empty">No results.</td></tr>
                ) : filtered.map(a => (
                  <tr key={a.id}>
                    <td style={tdS}>
                      <PersonCellById userId={a.employeeUserId} name={a.employeeName ?? `${a.employeeUserId.slice(0, 8)}…`} />
                    </td>
                    <td style={tdS}>
                      {a.pending
                        ? <span className="nf-ack-pill is-warn"><Clock size={12} />Pending</span>
                        : <span className="nf-ack-pill is-ok"><CheckCircle size={12} />Acknowledged</span>}
                    </td>
                    <td style={tdS}>{a.acknowledgedAt ? new Date(a.acknowledgedAt).toLocaleDateString() : '-'}</td>
                    <td style={{ ...tdS, width: 48 }}>
                      {can('policies', 'EDIT') && <KebabMenu items={[
                        ...(!a.pending ? [{ label: 'Reset Acknowledgment', onClick: () => doReset(a.employeeUserId) }] : []),
                        { label: actionLoading === a.employeeUserId + '_r' ? 'Sending…' : 'Send Reminder', onClick: () => doRemind(a.employeeUserId) },
                      ]} />}
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          )}
        </div>
      </div>
    </div>,
    document.body,
  );
}

// ── Main Page ─────────────────────────────────────────────

/** The three summary tiles: same tile as the Home dashboard (components/DashTile). Display only. */
export function PolicyStatTiles({ activePolicies, pendingAck, announcements }: { activePolicies: number; pendingAck: number; announcements: number }) {
  return (
    <div className="nf-policy-kpi" style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(200px, 1fr))', gap: 14, marginBottom: 24 }}>
      <DashTile icon={<FileCheck2 size={20} />} accent="var(--ok)" label="Active Policies" value={String(activePolicies)} />
      <DashTile icon={<Clock size={20} />} accent="var(--warn)" label="Pending Acknowledgments" value={String(pendingAck)} />
      <DashTile icon={<Megaphone size={20} />} accent="var(--info)" label="Total Announcements" value={String(announcements)} />
    </div>
  );
}

export default function PoliciesPage() {
  const token = useAuthStore(s => s.token)!;
  const can = useCan();
  const { showToast } = useToast();
  const [tab, setTab] = useState<'policies' | 'announcements'>('policies');
  const [policies, setPolicies] = useState<Policy[]>([]);
  const [announcements, setAnnouncements] = useState<Announcement[]>([]);
  const [pendingAckTotal, setPendingAckTotal] = useState(0);
  const [loading, setLoading] = useState(true);
  const [showPublish, setShowPublish] = useState(false);
  const [showBulkAdd, setShowBulkAdd] = useState(false);
  const [showAnnounce, setShowAnnounce] = useState(false);
  const [editPolicyTarget, setEditPolicyTarget] = useState<Policy | null>(null);
  const [publishVersionTarget, setPublishVersionTarget] = useState<Policy | null>(null);
  const [editAnnouncement, setEditAnnouncement] = useState<Announcement | null>(null);
  const [ackPolicy, setAckPolicy] = useState<Policy | null>(null);
  const [publishingAnn, setPublishingAnn] = useState<number | null>(null);
  const [policySearch, setPolicySearch] = useState('');
  const [policyFilter, setPolicyFilter] = useState<'all' | 'required' | 'optional'>('all');
  const [policyAudienceFilter, setPolicyAudienceFilter] = useState('');
  const [annSearch, setAnnSearch] = useState('');
  const [annStatusFilter, setAnnStatusFilter] = useState<'all' | AnnouncementState>('all');
  const [annAudienceFilter, setAnnAudienceFilter] = useState('');
  // D7: delete archives. "Deleted" lists archived policies (read-only; HR Revert can restore them).
  const [policyView, setPolicyView] = useState<'current' | 'archived'>('current');
  const [archived, setArchived] = useState<Policy[] | null>(null);

  useEffect(() => {
    setLoading(true);
    Promise.all([listAllPolicies(token), listAllAnnouncements(token), globalPendingAckCount(token)])
      .then(([p, a, count]) => { setPolicies(p); setAnnouncements(a); setPendingAckTotal(count); })
      .catch(e => showToast('error', e instanceof Error ? e.message : 'Load failed'))
      .finally(() => setLoading(false));
  }, [token]);

  function reloadPolicies() {
    listAllPolicies(token).then(setPolicies).catch(e => showToast('error', e instanceof Error ? e.message : 'Load failed'));
    if (policyView === 'archived') listArchivedPolicies(token).then(setArchived).catch(() => setArchived([]));
    refreshPendingAckTotal();
  }

  useEffect(() => {
    if (policyView !== 'archived') return;
    setArchived(null);
    listArchivedPolicies(token).then(setArchived).catch(e => { setArchived([]); showToast('error', e instanceof Error ? e.message : 'Load failed'); });
  }, [policyView, token]);

  function refreshPendingAckTotal() {
    globalPendingAckCount(token)
      .then(setPendingAckTotal)
      .catch(e => showToast('error', e instanceof Error ? e.message : 'Load failed'));
  }

  async function doPublishAnn(id: number) {
    setPublishingAnn(id);
    try {
      const updated = await publishAnnouncement(token, id);
      setAnnouncements(prev => prev.map(a => a.id === id ? updated : a));
      showToast('success', 'Announcement published');
    } catch (e) {
      showToast('error', e instanceof Error ? e.message : 'Failed');
    } finally {
      setPublishingAnn(null);
    }
  }

  async function doDeactivatePolicy(id: number) {
    try {
      const updated = await deactivatePolicy(token, id);
      setPolicies(prev => prev.map(p => p.id === id ? updated : p));
      showToast('success', 'Policy deactivated');
    } catch (e) {
      showToast('error', e instanceof Error ? e.message : 'Failed');
    }
  }

  async function doReactivatePolicy(id: number) {
    try {
      const updated = await reactivatePolicy(token, id);
      setPolicies(prev => prev.map(p => p.id === id ? updated : p));
      showToast('success', 'Policy reactivated');
    } catch (e) {
      showToast('error', e instanceof Error ? e.message : 'Failed');
    }
  }

  async function doDeletePolicy(id: number) {
    try {
      await deletePolicy(token, id);
      setPolicies(prev => prev.filter(p => p.id !== id));
      showToast('success', 'Policy deleted');
    } catch (e) {
      showToast('error', e instanceof Error ? e.message : 'Delete failed');
    }
  }

  async function doDeactivateAnn(id: number) {
    try {
      const updated = await deactivateAnnouncement(token, id);
      setAnnouncements(prev => prev.map(a => a.id === id ? updated : a));
      showToast('success', 'Announcement deactivated');
    } catch (e) {
      showToast('error', e instanceof Error ? e.message : 'Failed');
    }
  }

  async function doReactivateAnn(id: number) {
    try {
      const updated = await reactivateAnnouncement(token, id);
      setAnnouncements(prev => prev.map(a => a.id === id ? updated : a));
      showToast('success', 'Announcement reactivated');
    } catch (e) {
      showToast('error', e instanceof Error ? e.message : 'Failed');
    }
  }

  async function doDeleteAnn(id: number) {
    try {
      await deleteAnnouncement(token, id);
      setAnnouncements(prev => prev.filter(a => a.id !== id));
      showToast('success', 'Announcement deleted');
    } catch (e) {
      showToast('error', e instanceof Error ? e.message : 'Delete failed');
    }
  }

  const activePolicies = policies.filter(p => p.active).length;
  const uniqueAudiences = [...new Set(announcements.map(a => a.audience))];

  const pq = policySearch.trim().toLowerCase();
  const policyRows = policyView === 'archived' ? (archived ?? []) : policies;
  const filteredPolicies = policyRows.filter(p => {
    if (policyFilter === 'required' && !p.required) return false;
    if (policyFilter === 'optional' && p.required) return false;
    if (policyAudienceFilter) {
      const aud = parseAudienceToArr(p.audience);
      if (!aud.includes(policyAudienceFilter)) return false;
    }
    if (pq && !p.title.toLowerCase().includes(pq) && !p.audience.toLowerCase().includes(pq)) return false;
    return true;
  });

  const aq = annSearch.trim().toLowerCase();
  const filteredAnn = announcements.filter(a => {
    if (annStatusFilter !== 'all' && announcementState(a) !== annStatusFilter) return false;
    if (annAudienceFilter && !parseAudienceToArr(a.audience).includes(annAudienceFilter)) return false;
    if (aq && !a.title.toLowerCase().includes(aq)) return false;
    return true;
  });
  const polPaged = usePaged(filteredPolicies, [policySearch, policyFilter, policyAudienceFilter, policyView]);
  const policyRevert = useRecordRevert('policies', 'POLICY', polPaged.pageRows.map(p => String(p.id)), reloadPolicies);
  const annPaged = usePaged(filteredAnn, [annSearch, annStatusFilter, annAudienceFilter]);

  if (loading) return <p style={{ color: 'var(--txt-dim)', padding: 20 }}>Loading…</p>;

  return (
    <div>
      <div className="nf-policy-header nf-page-hdr" style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: 22 }}>
        <PageTitleBlock icon={Megaphone}>
          <h1 style={{ fontSize: 22, fontWeight: 800, margin: 0, color: 'var(--txt)', fontFamily: 'Inter, sans-serif' }}>Policies & Announcements</h1>
          <p style={{ color: 'var(--txt-dim)', fontSize: 13, marginTop: 4 }}>Publish company policies and broadcast announcements.</p>
        </PageTitleBlock>
        <div className="nf-policy-actions" style={{ display: 'flex', gap: 10, flexWrap: 'wrap', justifyContent: 'flex-end' }}>
          <RecentChangesButton module="policies" title="Recent policy changes" onChanged={reloadPolicies} />
          {can('announcements', 'CREATE') && <button onClick={() => setShowAnnounce(true)}
            style={{ display: 'flex', alignItems: 'center', gap: 7, padding: '9px 18px', background: 'var(--panel)', border: '1px solid var(--line2)', borderRadius: 10, color: 'var(--txt)', cursor: 'pointer', fontSize: 13, fontWeight: 700 }}>
            <Megaphone size={14} /> New Announcement
          </button>}
          {can('policies', 'CREATE') && <button onClick={() => setShowBulkAdd(true)}
            style={{ display: 'flex', alignItems: 'center', gap: 7, padding: '9px 18px', background: 'var(--panel)', border: '1px solid color-mix(in srgb, var(--brand) 40%, var(--line2))', borderRadius: 10, color: 'var(--brand)', cursor: 'pointer', fontSize: 13, fontWeight: 700 }}>
            <FileSpreadsheet size={14} /> Bulk Add Policies
          </button>}
          {can('policies', 'CREATE') && <button onClick={() => setShowPublish(true)}
            style={{ display: 'flex', alignItems: 'center', gap: 7, padding: '9px 18px', background: 'linear-gradient(135deg, var(--brand), color-mix(in srgb, var(--brand) 70%, #000))', boxShadow: '0 6px 14px color-mix(in srgb, var(--brand) 30%, transparent)', border: 'none', borderRadius: 10, color: '#fff', cursor: 'pointer', fontSize: 13, fontWeight: 700 }}>
            <Plus size={14} /> New Policy
          </button>}
        </div>
      </div>

      {/* KPI tiles */}
      <PolicyStatTiles activePolicies={activePolicies} pendingAck={pendingAckTotal} announcements={announcements.length} />

      <TabBar
        className="nf-pilltabs"
        ariaLabel="Policies and announcements"
        style={{ marginBottom: 18 }}
        active={tab}
        onChange={setTab}
        tabs={[
          { key: 'policies', label: 'Policies', count: policies.length },
          { key: 'announcements', label: 'Announcements', count: announcements.length },
        ]}
      />

      {/* ── Policies ── */}
      {tab === 'policies' && (
        <>
          <div className="nf-filterbar">
            <label className="nf-filter-search">
              <Search size={15} />
              <input value={policySearch} onChange={e => setPolicySearch(e.target.value)} placeholder="Search policies…" />
            </label>
            <select className="nf-filter-select" value={policyFilter} onChange={e => setPolicyFilter(e.target.value as any)}>
              <option value="all">All types</option>
              <option value="required">Required</option>
              <option value="optional">Optional</option>
            </select>
            <select className="nf-filter-select" value={policyAudienceFilter} onChange={e => setPolicyAudienceFilter(e.target.value)}>
              <option value="">All audiences</option>
              {AUDIENCE_OPTIONS.map(o => <option key={o.value} value={o.value}>{o.label}</option>)}
            </select>
            <select className="nf-filter-select" aria-label="Current or deleted policies" value={policyView} onChange={e => setPolicyView(e.target.value as 'current' | 'archived')}>
              <option value="current">Current policies</option>
              <option value="archived">Deleted (archived)</option>
            </select>
          </div>
          <div style={card}>
            <div className="nf-doc-table-scroll">
              <table style={{ width: '100%', borderCollapse: 'collapse' }}>
                <thead>
                  <tr>
                    <th style={thS}>Title</th>
                    <th style={thS}>Version</th>
                    <th style={thS}>Audience</th>
                    <th style={thS}>Published</th>
                    <th style={thS}>Status</th>
                    <th style={thS}>Actions</th>
                    <th style={thS}></th>
                  </tr>
                </thead>
                <tbody>
                  {filteredPolicies.length === 0 ? (
                    <tr><td colSpan={7} style={{ ...tdS, textAlign: 'center', padding: 28 }}>
                      {policyView === 'archived' && archived === null ? 'Loading…'
                        : pq || policyFilter !== 'all' || policyAudienceFilter ? 'No policies match the filter.'
                        : policyView === 'archived' ? 'No deleted policies.' : 'No policies yet.'}
                    </td></tr>
                  ) : polPaged.pageRows.map(p => (
                    <tr key={p.id}>
                      <td style={{ ...tdS, fontWeight: 700, color: 'var(--txt)' }}>
                        {p.title}
                        {p.required && <span className="nf-req-tag">Required</span>}
                        {p.hasAttachment && (
                          <button onClick={() => openPolicyAttachment(token, p.id, showToast)} title={p.attachmentFileName ?? 'Attachment'}
                            style={{ marginLeft: 8, background: 'none', border: 'none', cursor: 'pointer', color: 'var(--txt-dim)', display: 'inline-flex', verticalAlign: 'middle' }}>
                            <Paperclip size={13} />
                          </button>
                        )}
                      </td>
                      <td style={tdS}><span className="nf-rep-code">v{p.version}</span></td>
                      <td style={tdS}><span className="nf-aud-chip">{audienceLabel(p.audience)}</span></td>
                      <td style={{ ...tdS, color: 'var(--txt)', whiteSpace: 'nowrap' }}>{new Date(p.publishedAt).toLocaleDateString()}</td>
                      <td style={tdS}>
                        <span className={`nf-rep-pill${p.active ? '' : ' is-off'}`}>{policyView === 'archived' ? 'Deleted' : p.active ? 'Active' : 'Inactive'}</span>
                      </td>
                      <td style={tdS}>
                        {p.required && (
                          <button type="button" className="nf-row-view" onClick={() => setAckPolicy(p)}>
                            <ClipboardCheck size={14} />View Acknowledgments
                          </button>
                        )}
                      </td>
                      <td className="nf-dock-cell" style={tdS}>
                        <ActionDock items={[
                          ...(policyView === 'current' && can('policies', 'EDIT') ? [
                            { label: 'Edit', icon: Pencil, onClick: () => setEditPolicyTarget(p) },
                            { label: 'Publish New Version', icon: CopyPlus, onClick: () => setPublishVersionTarget(p) },
                            ...(p.active ? [{ label: 'Deactivate', icon: PowerOff, onClick: () => doDeactivatePolicy(p.id) }] : [{ label: 'Reactivate', icon: Power, onClick: () => doReactivatePolicy(p.id) }]),
                          ] : []),
                          ...(policyView === 'current' && can('policies', 'DELETE') ? [{ label: 'Delete', icon: Trash2, onClick: () => doDeletePolicy(p.id), danger: true }] : []),
                          ...(policyRevert.has(String(p.id)) ? [{ label: 'Revert…', icon: Undo2, onClick: () => policyRevert.open(String(p.id), `${p.title} (v${p.version})`) }] : []),
                        ]} />
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
            <TablePagination {...polPaged.pagerProps} noun="policies" />
          </div>
          {policyRevert.modal}
        </>
      )}

      {/* ── Announcements ── */}
      {tab === 'announcements' && (
        <>
          <div className="nf-filterbar">
            <label className="nf-filter-search">
              <Search size={15} />
              <input value={annSearch} onChange={e => setAnnSearch(e.target.value)} placeholder="Search announcements…" />
            </label>
            <select className="nf-filter-select" value={annStatusFilter} onChange={e => setAnnStatusFilter(e.target.value as any)}>
              <option value="all">All statuses</option>
              <option value="published">Published</option>
              <option value="scheduled">Scheduled</option>
              <option value="draft">Draft</option>
            </select>
            {uniqueAudiences.length > 1 && (
              <select className="nf-filter-select" value={annAudienceFilter} onChange={e => setAnnAudienceFilter(e.target.value)}>
                <option value="">All audiences</option>
                {AUDIENCE_OPTIONS.map(o => <option key={o.value} value={o.value}>{o.label}</option>)}
              </select>
            )}
          </div>
          <div style={card}>
            <div className="nf-doc-table-scroll">
              <table style={{ width: '100%', borderCollapse: 'collapse' }}>
                <thead>
                  <tr>
                    <th style={thS}>Title</th>
                    <th style={thS}>Audience</th>
                    <th style={thS}>Created</th>
                    <th style={thS}>Published</th>
                    <th style={thS}>Visible</th>
                    <th style={thS}></th>
                  </tr>
                </thead>
                <tbody>
                  {filteredAnn.length === 0 ? (
                    <tr><td colSpan={6} style={{ ...tdS, textAlign: 'center', padding: 28 }}>
                      {aq || annStatusFilter !== 'all' || annAudienceFilter ? 'No announcements match the filter.' : 'No announcements yet.'}
                    </td></tr>
                  ) : annPaged.pageRows.map(a => (
                    <tr key={a.id}>
                      <td style={{ ...tdS, fontWeight: 600, color: 'var(--txt)', maxWidth: 220 }}>
                        <div style={{ overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>{a.title}</div>
                      </td>
                      <td style={tdS}><span className="nf-aud-chip">{audienceLabel(a.audience)}</span></td>
                      <td style={{ ...tdS, color: 'var(--txt)', whiteSpace: 'nowrap' }}>{new Date(a.createdAt).toLocaleDateString()}</td>
                      <td style={tdS}>
                        {a.publishedAt
                          ? <span className="nf-rep-pill">{new Date(a.publishedAt).toLocaleDateString()}</span>
                          : announcementState(a) === 'scheduled'
                            ? <span className="nf-rep-pill is-warn">Scheduled for {new Date(a.scheduledFor!).toLocaleString([], { dateStyle: 'medium', timeStyle: 'short' })}</span>
                            : <span className="nf-rep-pill is-warn">Draft</span>}
                      </td>
                      <td style={tdS}>
                        <span className={`nf-rep-pill${a.active ? '' : ' is-off'}`}>{a.active ? 'Visible' : 'Hidden'}</span>
                      </td>
                      <td className="nf-dock-cell" style={tdS}>
                        <ActionDock items={[
                          ...(can('announcements', 'EDIT') ? [
                            ...(!a.published ? [{ label: publishingAnn === a.id ? 'Publishing…' : 'Publish Now', icon: Send, onClick: () => doPublishAnn(a.id) }] : []),
                            { label: 'Edit', icon: Pencil, onClick: () => setEditAnnouncement(a) },
                            ...(a.active ? [{ label: 'Deactivate', icon: PowerOff, onClick: () => doDeactivateAnn(a.id) }] : [{ label: 'Reactivate', icon: Power, onClick: () => doReactivateAnn(a.id) }]),
                          ] : []),
                          ...(can('announcements', 'DELETE') ? [{ label: 'Delete', icon: Trash2, onClick: () => doDeleteAnn(a.id), danger: true }] : []),
                        ]} />
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
            <TablePagination {...annPaged.pagerProps} noun="announcements" />
          </div>
        </>
      )}

      {showPublish && (
        <PublishModal
          policies={policies}
          onClose={() => setShowPublish(false)}
          onPublished={p => { setPolicies(prev => [p, ...prev.map(old => old.title === p.title ? { ...old, active: false } : old)]); refreshPendingAckTotal(); }}
        />
      )}
      {showBulkAdd && (
        <BulkAddPoliciesModal
          token={token}
          onClose={() => setShowBulkAdd(false)}
          onImported={() => {
            listAllPolicies(token).then(setPolicies).catch(e => showToast('error', e instanceof Error ? e.message : 'Load failed'));
            refreshPendingAckTotal();
          }}
        />
      )}
      {showAnnounce && (
        <AnnounceModal
          onClose={() => setShowAnnounce(false)}
          onSaved={a => setAnnouncements(prev => [a, ...prev])}
        />
      )}
      {editPolicyTarget && (
        <EditPolicyModal
          policy={editPolicyTarget}
          onClose={() => setEditPolicyTarget(null)}
          onSaved={updated => { setPolicies(prev => prev.map(p => p.id === updated.id ? updated : p)); setEditPolicyTarget(null); }}
        />
      )}
      {publishVersionTarget && (
        <PublishVersionModal
          policy={publishVersionTarget}
          onClose={() => setPublishVersionTarget(null)}
          onPublished={p => {
            setPolicies(prev => [p, ...prev.map(old => old.id === publishVersionTarget.id ? { ...old, active: false } : old)]);
            refreshPendingAckTotal();
          }}
        />
      )}
      {editAnnouncement && (
        <AnnounceModal
          initial={editAnnouncement}
          onClose={() => setEditAnnouncement(null)}
          onSaved={updated => { setAnnouncements(prev => prev.map(a => a.id === updated.id ? updated : a)); setEditAnnouncement(null); }}
        />
      )}
      {ackPolicy && <AckDrawer policy={ackPolicy} onClose={() => setAckPolicy(null)} onReset={refreshPendingAckTotal} />}
    </div>
  );
}
