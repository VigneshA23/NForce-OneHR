import { UserRound, IdCard, Phone, HeartPulse } from 'lucide-react';
import { Field, Section, inputStyle } from '../formPrimitives';
import { GENDERS, MARITAL_STATUSES, digitsOnly } from '../../profile/shared';
import { MINIMUM_WORKING_AGE } from '../../../lib/dateOfBirth';
import { composeFullName, type Step1FieldErrors } from '../wizardLogic';
import type { CreateUserPayload } from '../../../api/employees';

interface BasicInfoStepProps {
  form: CreateUserPayload;
  setForm: React.Dispatch<React.SetStateAction<CreateUserPayload>>;
  nameTouched: boolean;
  setNameTouched: (v: boolean) => void;
  fieldErrors?: Step1FieldErrors;
  todayIso?: string;
  onEmailBlur?: () => void;
}

function FieldError({ message }: { message?: string }) {
  return message ? <div role="alert" style={{ color: 'var(--risk)', fontSize: 11.5, marginTop: 4 }}>{message}</div> : null;
}

export function BasicInfoStep({ form, setForm, nameTouched, setNameTouched, fieldErrors = {}, todayIso, onEmailBlur }: BasicInfoStepProps) {
  // The latest date of birth that is old enough, for the date picker's own limit.
  const youngestDob = todayIso ? `${Number(todayIso.slice(0, 4)) - MINIMUM_WORKING_AGE}${todayIso.slice(4)}` : undefined;
  // While the admin hasn't directly edited Full Name (nameTouched false), it auto-composes from
  // the name parts on every keystroke — see composeFullName's own doc comment. The moment they
  // type into Full Name directly (onChange below), nameTouched flips true and this stops for good.
  function setNamePart(key: 'firstName' | 'middleName' | 'lastName', value: string) {
    setForm(f => {
      const firstName = key === 'firstName' ? value : (f.firstName ?? '');
      const middleName = key === 'middleName' ? value : (f.middleName ?? '');
      const lastName = key === 'lastName' ? value : (f.lastName ?? '');
      return { ...f, [key]: value || undefined, fullName: composeFullName(firstName, middleName, lastName, f.fullName, nameTouched) };
    });
  }

  return (
    <div className="nf-ce-stack">
      <Section icon={UserRound} title="Identity" hint="How the employee's name and company email appear across OneHR.">
      <Field label="First Name"><input style={inputStyle} value={form.firstName ?? ''} onChange={e => setNamePart('firstName', e.target.value)} placeholder="Jane" /></Field>
      <Field label="Middle Name"><input style={inputStyle} value={form.middleName ?? ''} onChange={e => setNamePart('middleName', e.target.value)} placeholder="Optional" /></Field>
      <Field label="Last Name"><input style={inputStyle} value={form.lastName ?? ''} onChange={e => setNamePart('lastName', e.target.value)} placeholder="Smith" /></Field>
      <Field label="Full Name *">
        <input style={inputStyle} value={form.fullName} onChange={e => { setNameTouched(true); setForm(f => ({ ...f, fullName: e.target.value })); }} placeholder="Jane Smith" />
      </Field>
      <Field label="Company Email *" span="full">
        <input type="email" style={inputStyle} value={form.email} onChange={e => setForm(f => ({ ...f, email: e.target.value }))} onBlur={onEmailBlur} placeholder="jane@nforceone.com" /><FieldError message={fieldErrors.email} />
      </Field>
      </Section>
      <Section icon={IdCard} title="Personal details">
      <Field label="Date of Birth"><input type="date" max={youngestDob} style={inputStyle} value={form.dateOfBirth ?? ''} onChange={e => setForm(f => ({ ...f, dateOfBirth: e.target.value || undefined }))} /><FieldError message={fieldErrors.dateOfBirth} /></Field>
      <Field label="Gender">
        <select style={inputStyle} value={form.gender ?? ''} onChange={e => setForm(f => ({ ...f, gender: e.target.value || undefined }))}>
          <option value="">Select Gender</option>
          {GENDERS.map(g => <option key={g} value={g}>{g}</option>)}
        </select>
      </Field>
      <Field label="Marital Status">
        <select style={inputStyle} value={form.maritalStatus ?? ''} onChange={e => setForm(f => ({ ...f, maritalStatus: e.target.value || undefined }))}>
          <option value="">Select Marital Status</option>
          {MARITAL_STATUSES.map(m => <option key={m} value={m}>{m}</option>)}
        </select>
      </Field>
      </Section>
      <Section icon={Phone} title="Contact">
      <Field label="Phone Number"><input style={inputStyle} inputMode="numeric" maxLength={15} value={form.phone ?? ''} onChange={e => setForm(f => ({ ...f, phone: digitsOnly(e.target.value) || undefined }))} placeholder="9876543210" /><FieldError message={fieldErrors.phone} /></Field>
      <Field label="Personal Email"><input type="email" style={inputStyle} value={form.personalEmail ?? ''} onChange={e => setForm(f => ({ ...f, personalEmail: e.target.value || undefined }))} placeholder="jane.personal@example.com" /><FieldError message={fieldErrors.personalEmail} /></Field>
      </Section>
      <Section icon={HeartPulse} title="Emergency contact" hint="Optional, used only if HR needs to reach someone on the employee's behalf.">
      <Field label="Emergency Contact Name"><input style={inputStyle} value={form.emergencyContactName ?? ''} onChange={e => setForm(f => ({ ...f, emergencyContactName: e.target.value || undefined }))} /></Field>
      <Field label="Emergency Contact Phone"><input style={inputStyle} inputMode="numeric" maxLength={15} value={form.emergencyContactPhone ?? ''} onChange={e => setForm(f => ({ ...f, emergencyContactPhone: digitsOnly(e.target.value) || undefined }))} /><FieldError message={fieldErrors.emergencyContactPhone} /></Field>
      <Field label="Emergency Contact Relationship" span="full"><input style={inputStyle} value={form.emergencyContactRelationship ?? ''} onChange={e => setForm(f => ({ ...f, emergencyContactRelationship: e.target.value || undefined }))} placeholder="e.g. Spouse, Parent" /></Field>
      </Section>
    </div>
  );
}
