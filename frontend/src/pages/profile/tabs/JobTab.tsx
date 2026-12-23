import { useEffect, useState } from 'react';
import { Briefcase, Clock, Network } from 'lucide-react';
import type { LucideIcon } from 'lucide-react';
import { type ProfileData } from '../../../api/profile';
import { hierarchyApi, type PersonCard } from '../../../api/hierarchy';
import { dashboardApi, type DirectReport } from '../../../api/dashboard';
import { SectionHeader, ReadField } from '../shared';
import { PersonCell } from '../../../components/PersonCell';
import { MyAllocationsCard } from './MyAllocationsCard';
import { ProbationCard } from '../ProbationCard';
import { hasPermission } from '../../../lib/permissions';
import { useAuthStore } from '../../../store/authStore';

function Card({ title, badge, icon, children }: { title: string; badge?: string; icon?: LucideIcon; children: React.ReactNode }) {
  return (
    <div className="nf-profile-card" style={{ background: 'var(--panel)', border: '1px solid var(--line)', borderRadius: 10, padding: '20px 24px' }}>
      <SectionHeader title={title} badge={badge} icon={icon} />
      {children}
    </div>
  );
}

export function JobTab({ profile, token }: { profile: ProfileData; token: string }) {
  const [l2Manager, setL2Manager] = useState<PersonCard | null | undefined>(undefined);
  const [directReports, setDirectReports] = useState<DirectReport[]>([]);
  const [reportsLoaded, setReportsLoaded] = useState(false);

  useEffect(() => {
    let cancelled = false;
    hierarchyApi.getContext(token, profile.userId)
      .then(ctx => {
        if (cancelled) return;
        if (!ctx.manager) { setL2Manager(null); return; }
        // Manager of manager: re-fetch context focused on the L1 manager, then read *their*
        // manager off the result (same "re-focus and read .manager again" pattern used elsewhere
        // in the org-hierarchy views).
        return hierarchyApi.getContext(token, ctx.manager.id)
          .then(l1Ctx => { if (!cancelled) setL2Manager(l1Ctx.manager); });
      })
      .catch(() => { if (!cancelled) setL2Manager(null); });
    return () => { cancelled = true; };
  }, [token, profile.userId]);

  const canSeeTeam = hasPermission(useAuthStore(s => s.permissions), 'employees', 'VIEW', 'TEAM');
  useEffect(() => {
    // The direct-reports endpoint needs employees:VIEW:TEAM; without it there is nothing to show.
    if (!canSeeTeam) { setReportsLoaded(true); return; }
    dashboardApi.managerDashboard(token)
      .then(d => setDirectReports(d.directReports))
      .catch(() => {})
      .finally(() => setReportsLoaded(true));
  }, [token, canSeeTeam]);

  return (
    <div style={{ display: 'flex', flexDirection: 'column', gap: 20 }}>
      <Card title="Job Details" icon={Briefcase}>
        <div style={{ display: 'grid', gridTemplateColumns: '1fr 1fr 1fr', gap: 16 }} className="nf-grid-2col-collapse">
          <ReadField label="Employee ID" value={profile.employeeCode} />
          <ReadField label="Job Title / Job Code" value={profile.designationName ? `${profile.designationName}${profile.jobCode ? ` (${profile.jobCode})` : ''}` : profile.jobCode} />
          <ReadField label="Employment Type" value={profile.employmentType?.replace('_', ' ')} />
          <ReadField label="Employment Status" value={profile.active ? 'Active' : 'Inactive'} />
          <ReadField label="Date of Joining" value={profile.joiningDate} />
          <ReadField label="Reporting Manager" value={profile.managerName} />
          <ReadField label="Work Mode" value={profile.workMode} />
        </div>
      </Card>

      {/* Self view: own probation status and dates (read-only; HR manages them from the employee's profile). */}
      <ProbationCard userId={profile.userId} token={token} manage={false}
        fallback={{ status: profile.probationStatus, probationEndDate: profile.probationEndDate, confirmationDate: profile.confirmationDate,
          joiningDate: profile.joiningDate, extensionCount: profile.probationExtensionCount }} />

      <Card title="Employee Time" icon={Clock}>
        <div style={{ display: 'grid', gridTemplateColumns: '1fr 1fr 1fr', gap: 16 }} className="nf-grid-2col-collapse">
          <ReadField label="Shift / Work Schedule" value={profile.shiftName} />
          <ReadField label="Attendance Time Tracking Policy" value={null} />
          <ReadField label="Attendance Penalization Policy" value={profile.attendancePenalizationPolicyName} />
        </div>
      </Card>

      <Card title="Organization" icon={Network}>
        <div style={{ display: 'grid', gridTemplateColumns: '1fr 1fr 1fr', gap: 16 }} className="nf-grid-2col-collapse">
          <ReadField label="Business Unit / Division" value={profile.businessUnitName} />
          <ReadField label="Department" value={profile.departmentName} />
          <ReadField label="Location / Office" value={profile.locationName} />
          <ReadField label="Reports To" value={profile.managerName} />
          <ReadField label="Manager of Manager (L2)" value={l2Manager === undefined ? undefined : l2Manager?.name ?? null} />
          <div style={{ gridColumn: '1/-1' }}>
            <div className="nf-ps-label" style={{ marginBottom: 8 }}>Direct Reports</div>
            {!reportsLoaded ? (
              <div style={{ fontSize: 13, color: 'var(--txt-mut)' }}>Loading…</div>
            ) : directReports.length === 0 ? (
              <div style={{ fontSize: 13, color: 'var(--txt-dim)' }}>No direct reports.</div>
            ) : (
              <div className="nf-ps-people">
                {directReports.map(r => (
                  <div key={r.userId} className="nf-ps-person">
                    <PersonCell userId={r.userId} name={r.fullName} code={r.employeeCode} />
                    {r.designationName && <span className="nf-ps-person-role">{r.designationName}</span>}
                  </div>
                ))}
              </div>
            )}
          </div>
        </div>
      </Card>

      <MyAllocationsCard token={token} />
    </div>
  );
}
