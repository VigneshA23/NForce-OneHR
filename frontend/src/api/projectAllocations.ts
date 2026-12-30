import { API_ORIGIN } from './config';
import type { EmployeeRecord } from './employees';

function authHeaders(token: string) {
  return { 'Content-Type': 'application/json', Authorization: `Bearer ${token}` };
}

async function handle<T>(res: Response): Promise<T> {
  let body: { message?: string } = {};
  try { body = await res.json(); } catch { /* non-json */ }
  if (!res.ok) throw new Error(body.message ?? `Request failed (${res.status})`);
  return body as T;
}

// ── Types (mirrors backend dto/allocation/*) ───────────────────────────────────

export type ProjectStatus = 'ACTIVE' | 'ON_HOLD' | 'CLOSED';

export const PROJECT_STATUS_LABEL: Record<ProjectStatus, string> = {
  ACTIVE: 'Active',
  ON_HOLD: 'On Hold',
  CLOSED: 'Closed',
};

export interface ProjectRecord {
  id: string;
  code: string;
  name: string;
  startDate: string;
  endDate: string | null;
  ownerEmployeeId: string | null;
  ownerName: string | null;
  departmentId: string | null;
  departmentName: string | null;
  clientId: string | null;
  clientName: string | null;
  status: ProjectStatus;
}

/** US-B01/B02/B03 create + update body. There is no delete — a project is closed by setting status CLOSED. */
export interface ProjectPayload {
  code: string;
  name: string;
  startDate: string;
  endDate: string | null;
  ownerEmployeeId: string | null;
  departmentId: string | null;
  clientId: string | null;
  status: ProjectStatus;
}

/** US-B02: a plain client / cost-center name — no billing data. */
export interface ClientRecord {
  id: string;
  name: string;
}

export interface BulkAllocationPayload {
  employeeIds: string[];
  projectId: string;
  capacityPercent: number;
  startDate: string;
  /** Omit to run to the project's end date, or stay ongoing if it has none. */
  endDate?: string;
  /** US-B06: true = save over-100% rows too instead of returning them as WARNING. */
  confirm?: boolean;
}

export interface AllocationResult {
  employeeId: string;
  /** WARNING = would exceed 100%, not saved; resubmit with confirm=true. */
  status: 'SUCCESS' | 'WARNING' | 'FAILED';
  reason?: string;
}

export interface BulkAllocationResponse {
  results: AllocationResult[];
}

export const projectsApi = {
  list: (token: string): Promise<ProjectRecord[]> =>
    fetch(`${API_ORIGIN}/api/projects`, { headers: authHeaders(token) }).then(handle<ProjectRecord[]>),

  create: (token: string, payload: ProjectPayload): Promise<ProjectRecord> =>
    fetch(`${API_ORIGIN}/api/projects`, { method: 'POST', headers: authHeaders(token), body: JSON.stringify(payload) })
      .then(handle<ProjectRecord>),

  update: (token: string, id: string, payload: ProjectPayload): Promise<ProjectRecord> =>
    fetch(`${API_ORIGIN}/api/projects/${id}`, { method: 'PUT', headers: authHeaders(token), body: JSON.stringify(payload) })
      .then(handle<ProjectRecord>),

  /** Only people the server accepts as project owner (hold projects:VIEW:TEAM). */
  eligibleOwners: (token: string): Promise<{ userId: string; fullName: string }[]> =>
    fetch(`${API_ORIGIN}/api/projects/eligible-owners`, { headers: authHeaders(token) }).then(handle<{ userId: string; fullName: string }[]>),

  listClients: (token: string): Promise<ClientRecord[]> =>
    fetch(`${API_ORIGIN}/api/projects/clients`, { headers: authHeaders(token) }).then(handle<ClientRecord[]>),

  createClient: (token: string, name: string): Promise<ClientRecord> =>
    fetch(`${API_ORIGIN}/api/projects/clients`, { method: 'POST', headers: authHeaders(token), body: JSON.stringify({ name }) })
      .then(handle<ClientRecord>),
};

export interface AllocationSummary {
  projectId: string;
  projectName: string | null;
  capacityPercent: number;
  startDate: string;
  /** Null = ongoing. */
  endDate: string | null;
}

/** US-B05/B13: one employee's currently-active project allocations and total committed capacity. */
export interface EmployeeCapacityResponse {
  employeeId: string;
  employeeName: string;
  departmentId: string | null;
  departmentName: string | null;
  totalCapacityPercent: number;
  allocations: AllocationSummary[];
  onBench: boolean;
}

/** US-B05/B13: one employee's allocations — mirrors dto/allocation/EmployeeCapacityResponse. */
export interface EmployeeCapacity {
  employeeId: string;
  employeeName: string;
  departmentId: string | null;
  departmentName: string | null;
  /** Allocations running today only. */
  totalCapacityPercent: number;
  allocations: {
    id: string; projectId: string; projectName: string | null; capacityPercent: number; startDate: string;
    /** Null = ongoing. */
    endDate: string | null;
    /** Set when released before the planned end. */
    actualEndDate: string | null;
    /** The server lets this viewer edit, release and remove the row. */
    editable: boolean;
  }[];
}

/** Omitted fields stay unchanged. `actualEndDate` releases the employee early. */
export interface AllocationChange {
  capacityPercent?: number;
  endDate?: string;
  actualEndDate?: string;
  /** Resubmit with true to save a change that takes the employee over 100%. */
  confirm?: boolean;
}

/** `id` is null when nothing was saved because of `warning`. */
export interface AllocationChangeResult { id: string | null; warning: string | null }

/** US-B08: one of the caller's own allocations — mirrors dto/allocation/MyAllocationResponse (read-only). */
export type MyAllocationStatus = 'CURRENT' | 'UPCOMING';

export interface MyAllocation {
  id: string;
  /** Null when the project is missing — the UI shows a placeholder. */
  projectName: string | null;
  /** Null when the project has no client tag. */
  clientName: string | null;
  capacityPercent: number;
  startDate: string;
  /** Effective end: the actual end date when released early, else the planned one; null = ongoing. */
  endDate: string | null;
  /** The project's status as shown today (an ACTIVE project past its end date counts as CLOSED). Null if the project row is missing. */
  projectStatus: ProjectStatus | null;
  status: MyAllocationStatus;
}

export const projectAllocationsApi = {
  /** US-B08: the signed-in employee's own current and upcoming allocations. The server resolves who "me" is. */
  mine: (token: string): Promise<MyAllocation[]> =>
    fetch(`${API_ORIGIN}/api/allocations/me`, { headers: authHeaders(token) }).then(handle<MyAllocation[]>),

  /** Employees the caller may allocate (server-scoped: direct reports for Team, everyone for Organization). */
  employees: (token: string): Promise<EmployeeRecord[]> =>
    fetch(`${API_ORIGIN}/api/allocations/employees`, { headers: authHeaders(token) }).then(handle<EmployeeRecord[]>),

  /** US-B05/B13: Manager sees own direct reports only (server-scoped); HR/Super Admin: everyone. Filters AND together. */
  capacity: (token: string, filters: { departmentId?: string; projectId?: string } = {}): Promise<EmployeeCapacity[]> => {
    const qs = new URLSearchParams(Object.entries(filters).filter(([, v]) => v) as [string, string][]).toString();
    return fetch(`${API_ORIGIN}/api/allocations/capacity${qs ? `?${qs}` : ''}`, { headers: authHeaders(token) })
      .then(handle<EmployeeCapacity[]>);
  },

  update: (token: string, id: string, change: AllocationChange): Promise<AllocationChangeResult> =>
    fetch(`${API_ORIGIN}/api/allocations/${id}`, { method: 'PATCH', headers: authHeaders(token), body: JSON.stringify(change) })
      .then(handle<AllocationChangeResult>),

  remove: (token: string, id: string): Promise<unknown> =>
    fetch(`${API_ORIGIN}/api/allocations/${id}`, { method: 'DELETE', headers: authHeaders(token) }).then(handle),

  bulkAllocate: (token: string, payload: BulkAllocationPayload): Promise<BulkAllocationResponse> =>
    fetch(`${API_ORIGIN}/api/allocations/bulk`, { method: 'POST', headers: authHeaders(token), body: JSON.stringify(payload) })
      .then(handle<BulkAllocationResponse>),
};

export const capacityApi = {
  /** Manager's own team (direct reports only); HR Admin/Super Admin see org-wide. */
  list: (token: string, filters?: { departmentId?: string; projectId?: string }): Promise<EmployeeCapacityResponse[]> => {
    const params = new URLSearchParams();
    if (filters?.departmentId) params.set('departmentId', filters.departmentId);
    if (filters?.projectId) params.set('projectId', filters.projectId);
    const qs = params.toString();
    return fetch(`${API_ORIGIN}/api/allocations/capacity${qs ? `?${qs}` : ''}`, { headers: authHeaders(token) })
      .then(handle<EmployeeCapacityResponse[]>);
  },
};

export type UtilizationGranularity = 'WEEK' | 'MONTH';

/** One point in the org utilization time series (mirrors backend dto/allocation/UtilizationReportPoint). */
export interface UtilizationReportPoint {
  periodStart: string;
  periodEnd: string;
  periodLabel: string;
  totalAllocationPercent: number;
  employeeCount: number;
  averageUtilizationPercent: number;
}

export const utilizationApi = {
  /** HR org-wide only — requires project_allocations:VIEW:ALL. */
  report: (token: string, params: { startDate: string; endDate: string; granularity: UtilizationGranularity }): Promise<UtilizationReportPoint[]> => {
    const qs = new URLSearchParams(params).toString();
    return fetch(`${API_ORIGIN}/api/allocations/utilization?${qs}`, { headers: authHeaders(token) })
      .then(handle<UtilizationReportPoint[]>);
  },
};
