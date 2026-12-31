import { useState } from 'react';
import { useToast } from '../../context/ToastContext';
import { profileApi, type ProfileData } from '../../api/profile';
import { changedDateOfBirthError } from '../../lib/dateOfBirth';
import { businessTodayIsoDate } from '../../utils/businessDate';
import {
  EditModal, EditField, SelectField, GENDERS, MARITAL_STATUSES, validateName, validateRequiredName, nameCharsOnly,
} from './shared';

const NAME_FILTER_HINT = 'Only letters, spaces, hyphens, apostrophes, and periods are allowed.';

/** The listed option a stored value means (older records may say "MALE"); the value itself if none matches. */
export function asOption(value: string | null | undefined, options: string[]): string {
  const v = (value ?? '').trim();
  return options.find(o => o.toLowerCase() === v.toLowerCase()) ?? v;
}

/**
 * HR correcting an existing employee's basic personal details from their profile (name, date of birth, gender,
 * marital status), so a correction doesn't wait for the employee to make it. The employee is told what changed.
 */
export function HrPersonalDetailsModal({ profile, userId, token, onClose, onSaved }: {
  profile: ProfileData; userId: string; token: string; onClose(): void; onSaved(p: ProfileData): void;
}) {
  const { showToast } = useToast();
  const [firstName, setFirstName] = useState(profile.firstName ?? '');
  const [middleName, setMiddleName] = useState(profile.middleName ?? '');
  const [lastName, setLastName] = useState(profile.lastName ?? '');
  const [dateOfBirth, setDateOfBirth] = useState(profile.dateOfBirth ?? '');
  const [gender, setGender] = useState(asOption(profile.gender, GENDERS));
  const [maritalStatus, setMaritalStatus] = useState(asOption(profile.maritalStatus, MARITAL_STATUSES));
  const [saving, setSaving] = useState(false);

  const errors = {
    firstName: validateRequiredName(firstName, 'First name'),
    middleName: validateName(middleName, 'Middle name'),
    lastName: validateRequiredName(lastName, 'Last name'),
    dateOfBirth: changedDateOfBirthError(dateOfBirth, profile.dateOfBirth, businessTodayIsoDate()),
  };
  const hasErrors = Object.values(errors).some(Boolean);

  async function handleSave() {
    if (hasErrors) { showToast('error', Object.values(errors).find(Boolean)!); return; }
    setSaving(true);
    try {
      const updated = await profileApi.updateForEmployee(token, userId, {
        firstName, middleName, lastName, dateOfBirth: dateOfBirth || null, gender: gender || null, maritalStatus: maritalStatus || null,
      });
      onSaved(updated);
      showToast('success', `${updated.fullName ?? 'Employee'}'s details updated`);
      onClose();
    } catch (e) {
      showToast('error', e instanceof Error ? e.message : 'Save failed');
    } finally {
      setSaving(false);
    }
  }

  return (
    <EditModal title="Edit Primary Details" subtitle="Changes are saved to the employee's profile right away." onClose={onClose} onSave={handleSave} saving={saving} saveDisabled={hasErrors} width={640}>
      <p style={{ margin: '0 0 14px', fontSize: 12.5, color: 'var(--txt-mut)' }}>
        Correcting {profile.fullName ?? 'this employee'}'s record. They'll be told which details HR changed.
      </p>
      <div style={{ display: 'grid', gridTemplateColumns: '1fr 1fr 1fr', gap: 16 }} className="nf-grid-2col-collapse">
        <EditField label="First Name" value={firstName} onChange={setFirstName} filter={nameCharsOnly} filterHint={NAME_FILTER_HINT} error={errors.firstName} />
        <EditField label="Middle Name" value={middleName} onChange={setMiddleName} filter={nameCharsOnly} filterHint={NAME_FILTER_HINT} error={errors.middleName} />
        <EditField label="Last Name" value={lastName} onChange={setLastName} filter={nameCharsOnly} filterHint={NAME_FILTER_HINT} error={errors.lastName} />
        <EditField label="Date of Birth" value={dateOfBirth} onChange={setDateOfBirth} type="date" error={errors.dateOfBirth} />
        <SelectField label="Gender" value={gender} onChange={setGender} options={GENDERS} />
        <SelectField label="Marital Status" value={maritalStatus} onChange={setMaritalStatus} options={MARITAL_STATUSES} />
      </div>
    </EditModal>
  );
}
