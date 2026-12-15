import type { ProbationStatus } from './probation';
import { API_ORIGIN } from './config';
const BASE = `${API_ORIGIN}/api/profile`;

export interface ProfileData {
  userId: string;
  email: string;
  fullName: string;
  role: string;
  photoDataUrl: string | null;
  // My Profile page header background — independent of photoDataUrl (the round avatar). Null
  // means no custom cover has been uploaded, so the page falls back to its existing theme-color
  // banner image.
  coverDataUrl: string | null;
  phone: string | null;
  dateOfBirth: string | null;
  gender: string | null;
  personalEmail: string | null;
  address: string | null;
  emergencyContactName: string | null;
  emergencyContactPhone: string | null;
  workMode: string;
  employeeCode: string;
  departmentName: string | null;
  designationName: string | null;
  locationName: string | null;
  employmentType: string;
  joiningDate: string;
  managerName: string | null;
  managerEmail: string | null;
  active: boolean;
  hasEmployeeRecord: boolean;

  // ESS "My Profile" redesign — self-service editable
  firstName: string | null;
  middleName: string | null;
  lastName: string | null;
  preferredName: string | null;
  bio: string | null;
  maritalStatus: string | null;
  emergencyContactRelationship: string | null;
  permanentAddress: string | null;      // "address" stays Current Address
  passportNumber: string | null;
  passportExpiry: string | null;
  bankAccountNumber: string | null;     // masked, e.g. "•••• •••• 5591"
  bankName: string | null;
  bankIfsc: string | null;
  nationalId: string | null;            // masked
  panNumber: string | null;             // masked
  uanNumber: string | null;             // masked
  esiNumber: string | null;             // masked
  accountHolderName: string | null;
  pfEnabled: boolean;
  pfNumber: string | null;              // masked
  pfRegistrationDate: string | null;
  nameAsPerPf: string | null;
  esiEnabled: boolean;
  professionalTaxNumber: string | null; // masked
  /** True when the viewer lacks employee_sensitive:VIEW, so sensitive fields were masked or removed. */
  sensitiveRestricted?: boolean;
  /** True while this employee's own bank / government-ID edit is waiting for HR approval. */
  pendingSensitiveChange?: boolean;

  // Job tab — read-only, HR-managed
  jobCode: string | null;
  probationEndDate: string | null;
  /** An approved exit is being served (notice period started, last working day set). */
  exitInProgress?: boolean;
  exitLastWorkingDay?: string | null;
  confirmationDate: string | null;
  /** NOT_APPLICABLE | ON_PROBATION | EXTENDED | OVERDUE | CONFIRMED, as of today. */
  probationStatus?: ProbationStatus;
  probationExtensionCount?: number;
  businessUnitName: string | null;
  shiftName: string | null;
  weeklyOffPolicyName: string | null;
  attendancePenalizationPolicyName: string | null;

  // Attendance indicator
  attendanceStatus: 'IN' | 'OUT';
}

export interface UpdateProfilePayload {
  phone?: string;
  dateOfBirth?: string;
  // Omitting dateOfBirth (or sending it as null) is indistinguishable, on the backend, from
  // "this save didn't touch the date" — there's no JSON representation of "empty date" the way
  // there is for an empty string. Set this true (and omit dateOfBirth) to explicitly clear it.
  clearDateOfBirth?: boolean;
  gender?: string;
  personalEmail?: string;
  address?: string;
  emergencyContactName?: string;
  emergencyContactPhone?: string;
  workMode?: string;

  firstName?: string;
  middleName?: string;
  lastName?: string;
  preferredName?: string;
  bio?: string;
  maritalStatus?: string;
  emergencyContactRelationship?: string;
  permanentAddress?: string;
  passportNumber?: string;
  passportExpiry?: string;
  // Same reasoning as clearDateOfBirth above.
  clearPassportExpiry?: boolean;
  bankAccountNumber?: string;
  bankName?: string;
  bankIfsc?: string;
  nationalId?: string;
  panNumber?: string;
  uanNumber?: string;
  esiNumber?: string;
  accountHolderName?: string;
  pfEnabled?: boolean;
  pfNumber?: string;
  pfRegistrationDate?: string;
  nameAsPerPf?: string;
  esiEnabled?: boolean;
  professionalTaxNumber?: string;
}

export interface EducationEntry {
  id: string;
  institutionName: string;
  degree: string;
  fieldOfStudy: string | null;
  startDate: string | null;
  endDate: string | null;
  createdAt: string;
  updatedAt: string;
}

export interface EducationPayload {
  institutionName: string;
  degree: string;
  fieldOfStudy?: string;
  startDate?: string;
  endDate?: string;
}

export interface ProfileTimelineEvent {
  type: string;
  date: string;
  // Full-precision moment behind `date` — use this (not `date`) when ordering events, so
  // same-day changes still sort correctly relative to each other.
  timestamp: string;
  description: string;
}

async function handle<T>(res: Response): Promise<T> {
  let body: { message?: string } = {};
  try { body = await res.json(); } catch { /* non-JSON */ }
  if (!res.ok) throw new Error((body as { message?: string }).message ?? 'Request failed');
  return body as T;
}

/** The caller's own values that the profile shows masked, unmasked. Fetched on demand by the eye button; audit-logged server-side. */
export interface OwnSensitiveProfile { bankAccountNumber: string | null; nationalId: string | null; passportNumber: string | null; bankIfsc: string | null; }

export const profileApi = {
  /** Own bank account number, national ID, passport number and IFSC in full (recorded in the audit log). */
  sensitive: (token: string) =>
    fetch(`${BASE}/sensitive`, { headers: { Authorization: `Bearer ${token}` } })
      .then(handle<OwnSensitiveProfile>),

  get: (token: string) =>
    fetch(BASE, { headers: { Authorization: `Bearer ${token}` } })
      .then(handle<ProfileData>),

  update: (token: string, payload: UpdateProfilePayload) =>
    fetch(BASE, {
      method: 'PATCH',
      headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${token}` },
      body: JSON.stringify(payload),
    }).then(handle<ProfileData>),

  /** HR corrects another employee's name, date of birth, gender or marital status (blank / null clears it). */
  updateForEmployee: (token: string, userId: string, payload: {
    firstName: string; middleName: string; lastName: string; dateOfBirth: string | null; gender: string | null; maritalStatus: string | null;
  }) =>
    fetch(`${BASE}/${userId}/personal-details`, {
      method: 'PATCH',
      headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${token}` },
      body: JSON.stringify(payload),
    }).then(handle<ProfileData>),

  uploadPhoto: (token: string, file: File) => {
    const form = new FormData();
    form.append('file', file);
    return fetch(`${BASE}/photo`, {
      method: 'POST',
      headers: { Authorization: `Bearer ${token}` },
      body: form,
    }).then(handle<ProfileData>);
  },

  removePhoto: (token: string) =>
    fetch(`${BASE}/photo`, {
      method: 'DELETE',
      headers: { Authorization: `Bearer ${token}` },
    }).then(handle<ProfileData>),

  uploadCover: (token: string, file: File) => {
    const form = new FormData();
    form.append('file', file);
    return fetch(`${BASE}/cover`, {
      method: 'POST',
      headers: { Authorization: `Bearer ${token}` },
      body: form,
    }).then(handle<ProfileData>);
  },

  removeCover: (token: string) =>
    fetch(`${BASE}/cover`, {
      method: 'DELETE',
      headers: { Authorization: `Bearer ${token}` },
    }).then(handle<ProfileData>),

  setAvatar: (token: string, avatarUrl: string) =>
    fetch(`${BASE}/avatar`, {
      method: 'PUT',
      headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${token}` },
      body: JSON.stringify({ avatarUrl }),
    }).then(handle<ProfileData>),

  getTimeline: (token: string) =>
    fetch(`${BASE}/timeline`, { headers: { Authorization: `Bearer ${token}` } })
      .then(handle<ProfileTimelineEvent[]>),
};

export const profileEducationApi = {
  list: (token: string) =>
    fetch(`${BASE}/education`, { headers: { Authorization: `Bearer ${token}` } })
      .then(handle<EducationEntry[]>),

  create: (token: string, payload: EducationPayload) =>
    fetch(`${BASE}/education`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${token}` },
      body: JSON.stringify(payload),
    }).then(handle<EducationEntry>),

  update: (token: string, id: string, payload: EducationPayload) =>
    fetch(`${BASE}/education/${id}`, {
      method: 'PUT',
      headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${token}` },
      body: JSON.stringify(payload),
    }).then(handle<EducationEntry>),

  remove: (token: string, id: string) =>
    fetch(`${BASE}/education/${id}`, {
      method: 'DELETE',
      headers: { Authorization: `Bearer ${token}` },
    }).then(res => {
      if (!res.ok) throw new Error('Failed to delete education entry');
    }),
};

// Admin-configurable (Organization > Talent & Skills > Settings > Proficiency Levels) as of the
// Skills tab's free-text-to-picker rework — no longer a fixed 4-value union. Display code that
// still wants to special-case the 4 original names (tone/color mappings, etc.) keys off the
// string value directly; a custom-renamed level just falls back to that code's own default.
export type ProficiencyLevel = string;

export interface SkillEntry {
  id: string;
  // Present once this entry has been through the picker (new) or Migration Review (existing free-
  // text rows, once resolved) — null for a not-yet-migrated legacy row. skillName/proficiencyLevel
  // below are always populated either way; see EmployeeSkillResponse's own doc comment.
  skillId: string | null;
  skillName: string;
  proficiencyLevelId: string | null;
  proficiencyLevel: ProficiencyLevel;
  createdAt: string;
  updatedAt: string;
}

export interface SkillPayload {
  skillId: string;
  proficiencyLevelId: string;
}

export const profileSkillsApi = {
  list: (token: string) =>
    fetch(`${BASE}/skills`, { headers: { Authorization: `Bearer ${token}` } })
      .then(handle<SkillEntry[]>),

  create: (token: string, payload: SkillPayload) =>
    fetch(`${BASE}/skills`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${token}` },
      body: JSON.stringify(payload),
    }).then(handle<SkillEntry>),

  update: (token: string, id: string, payload: SkillPayload) =>
    fetch(`${BASE}/skills/${id}`, {
      method: 'PUT',
      headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${token}` },
      body: JSON.stringify(payload),
    }).then(handle<SkillEntry>),

  remove: (token: string, id: string) =>
    fetch(`${BASE}/skills/${id}`, {
      method: 'DELETE',
      headers: { Authorization: `Bearer ${token}` },
    }).then(res => {
      if (!res.ok) throw new Error('Failed to delete skill');
    }),
};

export type LearningType =
  | 'Course' | 'Certification' | 'Self Learning' | 'Workshop'
  | 'Training' | 'Conference' | 'Internal Training' | 'Other';
export const LEARNING_TYPES: LearningType[] = [
  'Course', 'Certification', 'Self Learning', 'Workshop',
  'Training', 'Conference', 'Internal Training', 'Other',
];

export type LearningStatus = 'Planned' | 'In Progress' | 'Completed';
export const LEARNING_STATUSES: LearningStatus[] = ['Planned', 'In Progress', 'Completed'];

export type VerificationStatus = 'Self Reported' | 'Pending Verification' | 'Verified';

export interface LearningEntry {
  id: string;
  title: string;
  description: string | null;
  learningType: LearningType;
  status: LearningStatus;
  provider: string | null;
  startDate: string | null;
  completedDate: string | null;
  skillsDeveloped: string[];
  certificateName: string | null;
  certificateIssueDate: string | null;
  certificateExpiryDate: string | null;
  certificateUrl: string | null;
  verificationStatus: VerificationStatus;
  notes: string | null;
  createdAt: string;
  updatedAt: string;
}

export interface LearningPayload {
  title: string;
  description?: string;
  learningType: LearningType;
  status: LearningStatus;
  provider?: string;
  startDate?: string;
  completedDate?: string;
  skillsDeveloped?: string[];
  certificateName?: string;
  certificateIssueDate?: string;
  certificateExpiryDate?: string;
  certificateUrl?: string;
  notes?: string;
}

export interface CertificateEntry {
  id: string;
  name: string;
  categoryId: string | null;
  categoryName: string | null;
  issuingOrganization: string | null;
  credentialId: string | null;
  credentialUrl: string | null;
  issueDate: string | null;
  expiryDate: string | null;
  createdAt: string;
  updatedAt: string;
}

export interface CertificatePayload {
  name: string;
  categoryId?: string;
  issuingOrganization?: string;
  credentialId?: string;
  credentialUrl?: string;
  issueDate?: string;
  expiryDate?: string;
}

// Standalone certificates — separate from the certificate fields embedded on a Learning entry,
// for certifications earned outside any logged "Learning & Development" item.
export const profileCertificatesApi = {
  list: (token: string) =>
    fetch(`${BASE}/certificates`, { headers: { Authorization: `Bearer ${token}` } })
      .then(handle<CertificateEntry[]>),

  create: (token: string, payload: CertificatePayload) =>
    fetch(`${BASE}/certificates`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${token}` },
      body: JSON.stringify(payload),
    }).then(handle<CertificateEntry>),

  update: (token: string, id: string, payload: CertificatePayload) =>
    fetch(`${BASE}/certificates/${id}`, {
      method: 'PUT',
      headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${token}` },
      body: JSON.stringify(payload),
    }).then(handle<CertificateEntry>),

  remove: (token: string, id: string) =>
    fetch(`${BASE}/certificates/${id}`, {
      method: 'DELETE',
      headers: { Authorization: `Bearer ${token}` },
    }).then(res => {
      if (!res.ok) throw new Error('Failed to delete certificate');
    }),
};

// "Learning & Development" entries — self-service growth tracking (phase 1). Manager/lead
// visibility into this is an explicit later phase, not implemented here.
export const profileLearningApi = {
  list: (token: string) =>
    fetch(`${BASE}/learning`, { headers: { Authorization: `Bearer ${token}` } })
      .then(handle<LearningEntry[]>),

  create: (token: string, payload: LearningPayload) =>
    fetch(`${BASE}/learning`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${token}` },
      body: JSON.stringify(payload),
    }).then(handle<LearningEntry>),

  update: (token: string, id: string, payload: LearningPayload) =>
    fetch(`${BASE}/learning/${id}`, {
      method: 'PUT',
      headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${token}` },
      body: JSON.stringify(payload),
    }).then(handle<LearningEntry>),

  remove: (token: string, id: string) =>
    fetch(`${BASE}/learning/${id}`, {
      method: 'DELETE',
      headers: { Authorization: `Bearer ${token}` },
    }).then(res => {
      if (!res.ok) throw new Error('Failed to delete learning entry');
    }),
};
