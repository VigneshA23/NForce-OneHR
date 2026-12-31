import { useEffect, useState } from 'react';
import { NavLink, Navigate, Route, Routes } from 'react-router-dom';
import { LogOut } from 'lucide-react';
import PageTitleBlock from '../components/PageTitleBlock';
import { useAuthStore } from '../store/authStore';
import { exitApi, type ExitAccess } from '../api/exit';
import MyExitView from './exit/MyExitView';
import TeamExitsView from './exit/TeamExitsView';
import OrgExitsView from './exit/OrgExitsView';
import CaseDetailView from './exit/CaseDetailView';
import { MyClearanceView } from './exit/ClearanceViews';

const tabStyle = (active: boolean): React.CSSProperties => ({
  padding: '8px 14px', fontSize: 13, fontWeight: 600, textDecoration: 'none', borderBottom: `2px solid ${active ? 'var(--accent, #3b82f6)' : 'transparent'}`,
  color: active ? 'var(--txt)' : 'var(--txt-mut)',
});

const VIEW_PATH = { 'my-request': '/exit/my-request', team: '/exit/team', org: '/exit/org' } as const;

/**
 * Exit module shell. One entry in the sidebar; inside, each role sees only its own views:
 * Me → Exit (/exit/my-request), Team → Exits (/exit/team[/:caseId]), Org → Exits (/exit/org[/:caseId]).
 * A URL the caller has no access to lands on their default exit view (the API enforces it as a 403 regardless).
 */
export default function ExitPage() {
  const token = useAuthStore((s) => s.token)!;
  const [access, setAccess] = useState<ExitAccess | null>(null);
  const [hasTasks, setHasTasks] = useState(false);

  useEffect(() => { exitApi.access(token).then(setAccess).catch(() => setAccess({ defaultView: 'my-request', me: true, team: false, org: false })); }, [token]);
  // Owners (manager, IT, Admin, Finance, HR) get a clearance inbox; everyone else never sees the tab.
  useEffect(() => { exitApi.myClearance(token).then((r) => setHasTasks(r.length > 0)).catch(() => setHasTasks(false)); }, [token]);

  if (!access) return <div style={{ color: 'var(--txt-mut)' }}>Loading…</div>;
  const home = VIEW_PATH[access.defaultView];

  return (
    <div style={{ display: 'grid', gap: 16 }}>
      <PageTitleBlock card icon={LogOut}>
        <h1 style={{ fontFamily: 'Inter, sans-serif', fontSize: 20, fontWeight: 700, color: 'var(--txt)', margin: 0 }}>Exit</h1>
        <p style={{ fontSize: 13, color: 'var(--txt-mut)', marginTop: 4 }}>Resignation, approvals, last working day and clearance.</p>
      </PageTitleBlock>
      <div style={{ display: 'flex', gap: 4, borderBottom: '1px solid var(--line2)' }}>
        <NavLink to="/exit/my-request" style={({ isActive }) => tabStyle(isActive)}>Me → Exit</NavLink>
        {access.team && <NavLink to="/exit/team" style={({ isActive }) => tabStyle(isActive)}>Team → Exits</NavLink>}
        {(hasTasks || access.org) && <NavLink to="/exit/clearance" style={({ isActive }) => tabStyle(isActive)}>Clearance tasks</NavLink>}
        {access.org && <NavLink to="/exit/org" style={({ isActive }) => tabStyle(isActive)}>Org → Exits</NavLink>}
      </div>
      <Routes>
        <Route index element={<Navigate to={home} replace />} />
        <Route path="my-request" element={<MyExitView />} />
        <Route path="team" element={access.team ? <TeamExitsView /> : <Navigate to={home} replace />} />
        <Route path="team/:caseId" element={access.team ? <CaseDetailView mode="team" /> : <Navigate to={home} replace />} />
        <Route path="clearance" element={<MyClearanceView />} />
        <Route path="org" element={access.org ? <OrgExitsView /> : <Navigate to={home} replace />} />
        <Route path="org/:caseId" element={access.org ? <CaseDetailView mode="org" /> : <Navigate to={home} replace />} />
        <Route path="*" element={<Navigate to={home} replace />} />
      </Routes>
    </div>
  );
}
