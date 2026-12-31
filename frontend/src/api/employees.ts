import { API_ORIGIN } from './config';
import { highRiskErrorFrom, withHighRiskConfirm } from '../lib/highRisk';
const BASE = `${API_ORIGIN}/api`;

function authHeaders(token: string) {
  return { 'Content-Type': 'application/json', Authorization: `Bearer ${token}` };
}

async function handle<T>(res: Response): Promise<T> {
  let body: { message?: string } = {};
  try { body = await res.json(); } catch { /* non-json */ }
  // 428: picking a role that gains/removes Super Admin or high-risk permissions needs a confirmed reason.
  const highRisk = highRiskErrorFrom(res.status, body);
  if (highRisk) throw highRisk;
  if (!res.ok) throw new Error((body as any).message ?? `Request failed (${res.status})`);
  return body as T;
}

export interface ManagerRef { userId: string; fullName: string; email: string; }

export interface EmployeeRecord {
  /** Project allocation picker only: projects the employee is on now or booked on later. */
  assignedProjectIds?: string[];
  userId: string;
  employeeCode: string;
  fullName: string;
  email: string;
  role: string;
  /** Every role held, by display name (incl. custom roles) — populated by /api/users only. */
  roleNames?: string[];
  /** Role list(s) this person belongs to: assigned roles (minus the baseline Employee), or [Employee] when none. */
  categories?: { code: string; name: string }[];
  /** Reporting-manager candidates only: holds leave:APPROVE:TEAM, i.e. could actually decide their reports' requests. */
  canApproveRequests?: boolean;
  businessUnitId: string | null;
  businessUnitName: string | null;
  departmentId: string | null;
  departmentName: string | null;
  designationId: string | null;
  designationName: string | null;
  locationId: string | null;
  locationName: string | null;
  shiftId: string | null;
  shiftName: string | null;
  employmentType: string;
  workMode: string;
  joiningDate: string;
  active: boolean;
  /** Set by /api/users only, while wrong passwords keep the account from signing in. */
  lockedUntil?: string | null;
  currentManager: ManagerRef | null;
  tempPassword?: string;
}

export interface CreateEmployeePayload {
  fullName: string;
  email: string;
  employeeCode?: string;
  businessUnitId?: string;
  departmentId?: string;
  designationId?: string;
  locationId?: string;
  shiftId?: string;
  // Required whenever shiftId is set (the backend rejects a shiftId with no effectiveFrom, or a
  // past date) — the exact date chosen in the Effective From picker. Today and any future date
  // are valid. Never derived from joiningDate or "next working day" on the backend.
  effectiveFrom?: string;
  employmentType?: string;
  workMode?: string;
  joiningDate: string;
  managerId?: string;
  /** Probation (V355): last day of probation; omitted = the probation policy default. */
  probationEndDate?: string;
  /** True = the employee is not on probation (overrides the policy default). */
  noProbation?: boolean;
  /** Admin-only. IANA zone id, e.g. "Asia/Kolkata"; omit/blank to leave unset (falls back to Location, then the org default). */
  timezone?: string;

  // ONEHR — four-step employee creation wizard, Step 1 (Basic Information). All optional,
  // mirroring CreateUserRequest.java's identical additions on the backend — these map onto the
  // same Employee columns ProfileService/My Profile already read/write. Deliberately NOT derived
  // back into fullName here either; see CreateUserRequest.java's own comment.
  firstName?: string;
  middleName?: string;
  lastName?: string;
  dateOfBirth?: string;
  gender?: string;
  maritalStatus?: string;
  phone?: string;
  personalEmail?: string;
  emergencyContactName?: string;
  emergencyContactPhone?: string;
  emergencyContactRelationship?: string;

  // Step 3 (Work & Policy Configuration) — Weekly-Off and Attendance (Penalisation) Policy. Both
  // optional; an effective date is required whenever the corresponding policy id is chosen (same
  // contract as shiftId/effectiveFrom above), enforced client-side in wizardLogic.ts and
  // independently by the backend.
  weeklyOffPolicyId?: string;
  weeklyOffEffectiveFrom?: string;
  penalisationPolicyId?: string;
  penalisationEffectiveFrom?: string;
}

export interface UpdateEmployeePayload {
  fullName?: string;
  businessUnitId?: string;
  /** True empties the business unit; leaving businessUnitId out only means "unchanged". */
  clearBusinessUnit?: boolean;
  departmentId?: string;
  designationId?: string;
  locationId?: string;
  shiftId?: string;
  employmentType?: string;
  workMode?: string;
  /** Required (true) to change department/designation/employmentType on a deactivated employee. */
  confirmInactiveEdit?: boolean;
  /** Admin-only. null/omit = leave unchanged; "" = clear it; else = set it. */
  timezone?: string;
}

export interface CreateUserPayload extends CreateEmployeePayload {
  role: string;
}

export interface UpdateUserPayload {
  fullName?: string;
  /** Super-Admin-only. Changing this updates the user's login email, force-logs them out, and
   * sends an "email updated" notice to the NEW address (see UserManagementService#updateUser). */
  email?: string;
  role?: string;
  businessUnitId?: string;
  departmentId?: string;
  designationId?: string;
  locationId?: string;
  shiftId?: string;
  /** Required whenever shiftId is an actual change from the employee's current shift (the
   * backend resolves "current" via the authoritative assignment history, never the display
   * cache) — today or any future date; a past date or a missing value is rejected. Never
   * derived from joiningDate or "next working day." */
  shiftEffectiveFrom?: string;
  employmentType?: string;
  workMode?: string;
  managerId?: string;
  /** Fields to empty; leaving an id out only means "unchanged". */
  clear?: ('BUSINESS_UNIT' | 'REPORTING_MANAGER')[];
  /** Sent only when changed; the note is the audited reason. */
  joiningDate?: string;
  joiningDateNote?: string;
  /** Required (true) to change role/manager/department/designation/employmentType on a deactivated user. */
  confirmInactiveEdit?: boolean;
  /** Admin-only (this endpoint is Super-Admin-only). null/omit = leave unchanged; "" = clear it; else = set it. */
  timezone?: string;
}

export interface ResetPasswordResult {
  tempPassword: string;
  message: string;
  /** Where the temporary password was emailed; null when it wasn't (deactivated, or no address on file). */
  emailedTo?: string | null;
}

export interface EmployeeCodePreview { employeeCode: string; }

export const employeesApi = {
  list: (token: string) =>
    fetch(`${BASE}/employees`, { headers: authHeaders(token) }).then(handle<EmployeeRecord[]>),

  create: (payload: CreateEmployeePayload, token: string) =>
    fetch(`${BASE}/employees`, { method: 'POST', headers: authHeaders(token), body: JSON.stringify(payload) }).then(handle<EmployeeRecord>),

  update: (userId: string, payload: UpdateEmployeePayload, token: string) =>
    fetch(`${BASE}/employees/${userId}`, { method: 'PATCH', headers: authHeaders(token), body: JSON.stringify(payload) }).then(handle<EmployeeRecord>),

  potentialManagers: (token: string) =>
    fetch(`${BASE}/employees/potential-managers`, { headers: authHeaders(token) }).then(handle<EmployeeRecord[]>),

  // Read-only preview of the Employee ID the Add Employee/User form should display — does NOT
  // reserve or consume the ID. See EmployeeCodeGenerator#preview on the backend.
  previewNextCode: (token: string) =>
    fetch(`${BASE}/employees/next-code`, { headers: authHeaders(token) }).then(handle<EmployeeCodePreview>),
};

export const usersApi = {
  list: (token: string) =>
    fetch(`${BASE}/users`, { headers: authHeaders(token) }).then(handle<EmployeeRecord[]>),

  emailAvailable: (email: string, token: string) =>
    fetch(`${BASE}/users/email-available?email=${encodeURIComponent(email)}`, { headers: authHeaders(token) }).then(handle<{ available: boolean }>),

  create: (payload: CreateUserPayload, token: string) =>
    withHighRiskConfirm(c => fetch(`${BASE}/users`, { method: 'POST', headers: authHeaders(token),
      body: JSON.stringify({ ...payload, ...c }) }).then(handle<EmployeeRecord>)),

  update: (userId: string, payload: UpdateUserPayload, token: string) =>
    withHighRiskConfirm(c => fetch(`${BASE}/users/${userId}`, { method: 'PATCH', headers: authHeaders(token),
      body: JSON.stringify({ ...payload, ...c }) }).then(handle<EmployeeRecord>)),

  resetPassword: (userId: string, token: string) =>
    fetch(`${BASE}/users/${userId}/reset-password`, { method: 'POST', headers: authHeaders(token) }).then(handle<ResetPasswordResult>),

  /** Ends a wrong-password lockout early; the password stays as it is. */
  unlock: (userId: string, token: string) =>
    fetch(`${BASE}/users/${userId}/unlock`, { method: 'POST', headers: authHeaders(token) }).then(handle<EmployeeRecord>),

  setStatus: (userId: string, active: boolean, token: string) =>
    fetch(`${BASE}/users/${userId}/status`, { method: 'PATCH', headers: authHeaders(token), body: JSON.stringify({ active }) }).then(handle<EmployeeRecord>),

  softDelete: (userId: string, token: string) =>
    fetch(`${BASE}/users/${userId}`, { method: 'DELETE', headers: authHeaders(token) }).then(async (res) => {
      if (!res.ok) {
        let body: { message?: string } = {};
        try { body = await res.json(); } catch { /* non-json */ }
        throw new Error((body as any).message ?? `Request failed (${res.status})`);
      }
    }),
};
