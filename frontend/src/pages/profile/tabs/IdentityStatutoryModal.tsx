import { useState } from 'react';
import { useToast } from '../../../context/ToastContext';
import { profileApi, type ProfileData, type UpdateProfilePayload } from '../../../api/profile';
import { EditModal, EditField, ReadField } from '../shared';

// National ID, Bank Account Number, Passport Number and IFSC are masked by the backend on read (e.g. "•••• •••• 5591")
// — this modal trusts that masking rather than re-deriving it client-side. Each is edited with a "Replace ..." box:
// only a value actually typed here is sent, and it replaces the stored one once HR approves it.
export function IdentityStatutoryModal({ profile, token, onClose, onSaved }: {
  profile: ProfileData;
  token: string;
  onClose: () => void;
  onSaved: (p: ProfileData) => void;
}) {
  const { showToast } = useToast();
  const [nationalId, setNationalId] = useState('');
  const [passportNumber, setPassportNumber] = useState('');
  const [passportExpiry, setPassportExpiry] = useState(profile.passportExpiry ?? '');
  const [bankAccountNumber, setBankAccountNumber] = useState('');
  const [bankName, setBankName] = useState(profile.bankName ?? '');
  const [bankIfsc, setBankIfsc] = useState('');
  const [panNumber, setPanNumber] = useState('');
  const [accountHolderName, setAccountHolderName] = useState(profile.accountHolderName ?? '');
  const [saving, setSaving] = useState(false);

  async function handleSave() {
    setSaving(true);
    try {
      const payload: UpdateProfilePayload = {
        bankName,
        // A cleared field sends no passportExpiry at all, plus the explicit clear flag — see
        // UpdateProfilePayload's doc comment for why "" / omitted alone isn't enough.
        ...(passportExpiry ? { passportExpiry } : { clearPassportExpiry: true }),
        accountHolderName,
      };
      // Only send if the employee actually typed a new value — otherwise leave the masked value
      // stored server-side untouched instead of overwriting it with an empty string.
      if (nationalId) payload.nationalId = nationalId;
      if (passportNumber) payload.passportNumber = passportNumber;
      if (bankIfsc) payload.bankIfsc = bankIfsc;
      if (bankAccountNumber) payload.bankAccountNumber = bankAccountNumber;
      if (panNumber) payload.panNumber = panNumber;
      const updated = await profileApi.update(token, payload);
      onSaved(updated);
      // Bank and ID changes don't apply on save: HR approves them first, so say so.
      showToast('success', updated.pendingSensitiveChange
        ? 'Sent for HR approval. Your bank and ID changes take effect once approved.'
        : 'Identity & Statutory details updated');
      onClose();
    } catch (e) {
      showToast('error', e instanceof Error ? e.message : 'Save failed');
    } finally {
      setSaving(false);
    }
  }

  return (
    <EditModal title="Edit Identity & Statutory" subtitle="Bank and ID changes go to HR for approval before they take effect. Any other change is saved right away."
      onClose={onClose} onSave={handleSave} saving={saving} width={640}>
      <div style={{ display: 'grid', gridTemplateColumns: '1fr 1fr', gap: 16 }} className="nf-grid-2col-collapse">
        <div>
          <ReadField label="National ID (current)" value={profile.nationalId} />
          <div style={{ marginTop: 8 }}>
            <EditField label="Replace National ID" value={nationalId} onChange={setNationalId} placeholder="Enter new value…" />
          </div>
        </div>
        <div>
          <ReadField label="Bank Account Number (current)" value={profile.bankAccountNumber} />
          <div style={{ marginTop: 8 }}>
            <EditField label="Replace Bank Account Number" value={bankAccountNumber} onChange={setBankAccountNumber} placeholder="Enter new value…" />
          </div>
        </div>
        <div>
          <ReadField label="Passport Number (current)" value={profile.passportNumber} />
          <div style={{ marginTop: 8 }}>
            <EditField label="Replace Passport Number" value={passportNumber} onChange={setPassportNumber} placeholder="Enter new value…" />
          </div>
        </div>
        <EditField label="Passport Expiry" value={passportExpiry} onChange={setPassportExpiry} type="date" />
        <EditField label="Bank Name" value={bankName} onChange={setBankName} placeholder="Bank name" />
        <div>
          <ReadField label="IFSC Code (current)" value={profile.bankIfsc} />
          <div style={{ marginTop: 8 }}>
            <EditField label="Replace IFSC Code" value={bankIfsc} onChange={v => setBankIfsc(v.toUpperCase())} placeholder="Enter new value…" />
          </div>
        </div>
        <div>
          <ReadField label="PAN (current)" value={profile.panNumber} />
          <div style={{ marginTop: 8 }}>
            <EditField label="Replace PAN" value={panNumber} onChange={v => setPanNumber(v.toUpperCase())} placeholder="ABCDE1234F" />
          </div>
        </div>
        <EditField label="Account Holder Name" value={accountHolderName} onChange={setAccountHolderName} placeholder="As per bank records" />
        <div style={{ gridColumn: '1/-1', fontSize: 12, color: 'var(--txt-mut)', marginTop: 4 }}>Statutory information (view only. Only an administrator can change it.)</div>
        <ReadField label="UAN" value={profile.uanNumber} />
        <ReadField label="ESI Number" value={profile.esiNumber} />
        <ReadField label="PF Enabled" value={profile.pfEnabled ? 'Yes' : 'No'} />
        <ReadField label="PF Number" value={profile.pfNumber} />
        <ReadField label="PF Registration Date" value={profile.pfRegistrationDate} />
        <ReadField label="Name as per PF" value={profile.nameAsPerPf} />
        <ReadField label="ESI Enabled" value={profile.esiEnabled ? 'Yes' : 'No'} />
        <ReadField label="Professional Tax Number" value={profile.professionalTaxNumber} />
      </div>
    </EditModal>
  );
}
