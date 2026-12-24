import { useEffect, useState } from 'react';
import { useToast } from '../../../context/ToastContext';
import { profileSkillsApi, type SkillEntry } from '../../../api/profile';
import { skillMasterApi, proficiencyLevelApi, skillRequestApi, type SkillMasterOption, type ProficiencyLevelOption } from '../../../api/talentMasterData';
import { LevelSelect } from './LevelSelect';
import { EditModal, EditField, SearchableSelectField, FieldLabel, INPUT_STYLE, nameCharsOnly } from '../shared';

export function SkillModal({ token, existing, listed, onClose, onSaved, onRequestSubmitted }: {
  token: string;
  existing: SkillEntry | null;
  /** The employee's current skills. Picking one of these in Add Skill offers to update its level instead. */
  listed?: SkillEntry[];
  onClose: () => void;
  onSaved: (s: SkillEntry) => void;
  /** Called after a "Request new skill" submission succeeds — lets the parent refresh "My Skill
   *  Requests" immediately, since that list isn't covered by onSaved (no SkillEntry is created). */
  onRequestSubmitted?: () => void;
}) {
  const { showToast } = useToast();
  // The entry being edited: `existing`, or one the employee tried to add again and chose to update.
  const [editing, setEditing] = useState<SkillEntry | null>(existing);
  const [skills, setSkills] = useState<SkillMasterOption[]>([]);
  const [levels, setLevels] = useState<ProficiencyLevelOption[]>([]);
  const [loading, setLoading] = useState(true);
  const [skillId, setSkillId] = useState(existing?.skillId ?? '');
  const [levelName, setLevelName] = useState(existing?.proficiencyLevel ?? '');
  const [saving, setSaving] = useState(false);

  // "Can't find my skill" sub-flow — a separate request, not a save of this modal.
  const [requesting, setRequesting] = useState(false);
  const [requestName, setRequestName] = useState('');
  const [requestCategory, setRequestCategory] = useState('');
  const [requestNote, setRequestNote] = useState('');
  const [submittingRequest, setSubmittingRequest] = useState(false);

  useEffect(() => {
    Promise.all([skillMasterApi.listActive(token), proficiencyLevelApi.listActive(token)])
      .then(([s, l]) => {
        setSkills(s);
        setLevels(l);
        if (!levelName && l.length > 0) setLevelName(l[0].name);
      })
      .catch(() => showToast('error', 'Could not load skill/proficiency options'))
      .finally(() => setLoading(false));
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [token]);

  const selectedLevel = levels.find(l => l.name === levelName);
  const alreadyListed = editing || !skillId ? undefined : listed?.find(s => s.skillId === skillId);
  // Editing the same skill has to change its level. Moving the entry to another skill may keep the level.
  const currentLevel = editing && editing.skillId === skillId ? editing.proficiencyLevel : null;
  const hasErrors = !skillId || !selectedLevel || !!alreadyListed || levelName === currentLevel;

  function editListed(entry: SkillEntry) {
    setEditing(entry);
    setLevelName(entry.proficiencyLevel);
  }

  async function handleSave() {
    if (hasErrors) {
      showToast('error', 'Pick a skill and a proficiency level');
      return;
    }
    setSaving(true);
    try {
      const payload = { skillId, proficiencyLevelId: selectedLevel!.id };
      const saved = editing
        ? await profileSkillsApi.update(token, editing.id, payload)
        : await profileSkillsApi.create(token, payload);
      onSaved(saved);
      showToast('success', editing ? 'Skill updated' : 'Skill added');
      onClose();
    } catch (e) {
      showToast('error', e instanceof Error ? e.message : 'Save failed');
    } finally {
      setSaving(false);
    }
  }

  async function handleSubmitRequest() {
    if (!requestName.trim()) {
      showToast('error', 'Skill name is required');
      return;
    }
    setSubmittingRequest(true);
    try {
      await skillRequestApi.submit(token, {
        name: requestName.trim(),
        category: requestCategory.trim() || undefined,
        note: requestNote.trim() || undefined,
      });
      showToast('success', 'Request submitted - HR will review it. Check its status from your Skills tab.');
      onRequestSubmitted?.();
      onClose();
    } catch (e) {
      showToast('error', e instanceof Error ? e.message : 'Could not submit request');
    } finally {
      setSubmittingRequest(false);
    }
  }

  if (requesting) {
    return (
      <EditModal title="Request a New Skill" subtitle="HR reviews your request before the skill is added to the list." onClose={onClose} onSave={handleSubmitRequest} saving={submittingRequest}
        saveDisabled={!requestName.trim()} width={420}>
        <div style={{ display: 'flex', flexDirection: 'column', gap: 14 }}>
          <p style={{ fontSize: 12.5, color: 'var(--txt-mut)', margin: 0 }}>
            Not in the list yet? Ask HR to add it. Once approved it is added to your skills automatically at the lowest level, and you can then set the right level.
          </p>
          <EditField label="Skill Name" value={requestName} onChange={setRequestName} filter={nameCharsOnly} placeholder="e.g. Rust" />
          <EditField label="Category (optional)" value={requestCategory} onChange={setRequestCategory} placeholder="e.g. Programming Language" />
          <div>
            <FieldLabel>Note (optional)</FieldLabel>
            <textarea value={requestNote} onChange={e => setRequestNote(e.target.value)} rows={2}
              placeholder="Why you need it, or where you'd use it" style={{ ...INPUT_STYLE, resize: 'vertical', fontFamily: 'inherit' }} />
          </div>
          <button type="button" onClick={() => setRequesting(false)}
            style={{ background: 'none', border: 'none', color: 'var(--brand)', fontSize: 12.5, fontWeight: 600, cursor: 'pointer', padding: 0, textAlign: 'left' }}>
            ← Back to skill picker
          </button>
        </div>
      </EditModal>
    );
  }

  return (
    <EditModal title={editing ? 'Edit Skill' : 'Add Skill'} onClose={onClose} onSave={handleSave} saving={saving} saveDisabled={hasErrors || loading}>
      <div style={{ display: 'flex', flexDirection: 'column', gap: 14 }}>
        <SearchableSelectField
          label="Skill"
          value={skillId}
          onChange={setSkillId}
          options={skills.map(s => ({ id: s.id, label: s.name, sublabel: s.category ?? undefined }))}
          placeholder={loading ? 'Loading…' : 'Search skills…'}
          disabled={loading}
          noMatchFooter={() => (
            <button type="button" onClick={() => { setRequestName(''); setRequesting(true); }} style={{
              display: 'block', width: '100%', textAlign: 'left', background: 'none', border: 'none',
              padding: '9px 12px', cursor: 'pointer', fontSize: 12.5, fontWeight: 600, color: 'var(--brand)',
            }}>
              + Can't find your skill? Request it
            </button>
          )}
        />
        {alreadyListed ? (
          <div role="status" style={{
            display: 'flex', alignItems: 'center', gap: 12, flexWrap: 'wrap', padding: '10px 12px', borderRadius: 8,
            background: 'color-mix(in srgb, var(--warn) 10%, transparent)', border: '1px solid color-mix(in srgb, var(--warn) 30%, transparent)',
            fontSize: 12.5, color: 'var(--txt)',
          }}>
            <span style={{ flex: '1 1 200px' }}>
              <b>{alreadyListed.skillName}</b> is already in your skills at {alreadyListed.proficiencyLevel} level.
            </span>
            <button type="button" onClick={() => editListed(alreadyListed)} style={{
              padding: '6px 12px', background: 'var(--brand)', border: 'none', borderRadius: 6,
              fontSize: 12, fontWeight: 600, color: '#fff', cursor: 'pointer',
            }}>
              Update level
            </button>
          </div>
        ) : (
          <LevelSelect value={levelName} onChange={setLevelName} options={levels.map(l => l.name)} current={currentLevel} />
        )}
      </div>
    </EditModal>
  );
}
