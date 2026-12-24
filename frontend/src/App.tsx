import { BrowserRouter, Navigate, Route, Routes } from 'react-router-dom';
import { useAuthStore } from './store/authStore';
import LandingPage from './pages/LandingPage';
import RoleGuidePage from './pages/RoleGuidePage';
import Login from './pages/auth/Login';
import ForgotPasswordPage from './pages/auth/ForgotPasswordPage';
import ResetPasswordPage from './pages/auth/ResetPasswordPage';
import ChangePasswordPage from './pages/ChangePasswordPage';
import DashboardPage from './pages/DashboardPage';
import OvertimeManagementPage from './pages/OvertimeManagementPage';
import ExitPage from './pages/ExitPage';
import CompOffManagementPage from './pages/CompOffManagementPage';
import AttendancePage from './pages/AttendancePage';
import SuperAdminRegularizationPage from './pages/SuperAdminRegularizationPage';
import OrgSetupPage from './pages/OrgSetupPage';
import TalentPerformancePage from './pages/talent/TalentPerformancePage';
import EmployeeMasterPage from './pages/EmployeeMasterPage';
import ExceptionDashboardPage from './pages/ExceptionDashboardPage';
import UserManagementPage from './pages/UserManagementPage';
import RolesPermissionsPage from './pages/RolesPermissionsPage';
import GovernancePage from './pages/GovernancePage';
import HighRiskConfirmHost from './components/HighRiskConfirmHost';
import ProfilePage from './pages/ProfilePage';
import EmployeeProfileViewPage from './pages/EmployeeProfileViewPage';
import UserPreferencesPage from './pages/UserPreferencesPage';
import NotificationsPage from './pages/NotificationsPage';
import DirectoryPage from './pages/DirectoryPage';
import HierarchyPage from './pages/HierarchyPage';
import LeaveHolidaysPage from './pages/LeaveHolidaysPage';
import MyTeamPage from './pages/MyTeamPage';
import ApprovalsPage from './pages/ApprovalsPage';
import MyRequestsPage from './pages/MyRequestsPage';
import AssetsExpensesPage from './pages/AssetsExpensesPage';
import PayrollRunsPage from './pages/PayrollRunsPage';
import PayrollRunDetailPage from './pages/payroll/PayrollRunDetailPage';
import PayrollRunStepPage from './pages/payroll/PayrollRunStepPage';
import PayRegisterPage from './pages/payroll/PayRegisterPage';
import PayslipsFnfPage from './pages/payroll/PayslipsFnfPage';
import ManagePaymentsPage from './pages/payroll/ManagePaymentsPage';
import PayrollSetupPage from './pages/payroll/PayrollSetupPage';
import StatutoryCompliancePage from './pages/payroll/StatutoryCompliancePage';
import PayrollReportsPage from './pages/payroll/PayrollReportsPage';
import LopReversalPage from './pages/payroll/LopReversalPage';
import MyFinancesPage from './pages/MyFinancesPage';
import FinanceAdminPage from './pages/FinanceAdminPage';
import DocumentsPage from './pages/DocumentsPage';
import DocumentsCompliancePage from './pages/DocumentsCompliancePage';
import PoliciesPage from './pages/PoliciesPage';
import OnboardingPage from './pages/OnboardingPage';
import AuditHistoryPage from './pages/AuditHistoryPage';
import AuditSecurityPage from './pages/AuditSecurityPage';
import HelpDeskPage from './pages/HelpDeskPage';
import HelpDeskAdminPage from './pages/HelpDeskAdminPage';
import WorkflowStudioPage from './pages/WorkflowStudioPage';
import SearchResultsPage from './pages/SearchResultsPage';
import ReportsPage from './pages/ReportsPage';
import ApiUsagePage from './pages/ApiUsagePage';
import ProjectAllocationsPage from './pages/ProjectAllocationsPage';
import TeamCapacityPage from './pages/TeamCapacityPage';
import BenchPage from './pages/BenchPage';
import BenchOpportunitiesPage from './pages/BenchOpportunitiesPage';
import MySkillsPage from './pages/MySkillsPage';
// Role-specific mock/visual-preview page only — not part of the real Leave Management module.
// See the file header in LeavePreviewPage.tsx for details.
import LeavePreviewPage from './pages/leave-preview/LeavePreviewPage';
// Design-review mock only — the My Profile cover-image feature, reusing the real
// ProfileCoverBanner component. See the file header in ProfileCoverPreviewPage.tsx for details.
import ProfileCoverPreviewPage from './pages/profile-cover-preview/ProfileCoverPreviewPage';
// Design-review mock only — Profile Weekly-off/Holiday status badge + Attendance Log W-OFF/HLDY/
// worked-on-non-working-day indicator, reusing the real components. See the file header in
// AttendanceStatusPreviewPage.tsx for details.
import AttendanceStatusPreviewPage from './pages/attendance-status-preview/AttendanceStatusPreviewPage';
// Design-review mock only — Dashboard Hero Male/Female/Non-binary/Fallback variants, reusing the
// real HeroIllustrationArt component. See the file header in HeroGenderPreviewPage.tsx for details.
import HeroGenderPreviewPage from './pages/hero-gender-preview/HeroGenderPreviewPage';
// Design-review mock only — the real AttendancePage in forced mock-data mode. See the route below.
import AttendancePreviewShell from './pages/attendance-ui-preview/AttendancePreviewShell';
// Design-review mock only — Home dashboard tile rows per role. See the route below.
import DashboardPreviewShell from './pages/dashboard-ui-preview/DashboardPreviewShell';
import HierarchyPreviewShell from './pages/hierarchy-ui-preview/HierarchyPreviewShell';
import TilesPreviewShell from './pages/tiles-ui-preview/TilesPreviewShell';

// Role-switchable mock preview of the redesigned My Team page (?role=manager|hr-admin|super-admin|employee).
// Mock data only — see the file header in my-team/MyTeamPreviewPage.tsx.
import MyTeamPreviewPage from './pages/my-team/MyTeamPreviewPage';
// Design-review mock only (PN-02) - the real payroll Leave Applied Review tab with a disputed-penalty flag.
import PayrollReviewDisputePreview from './pages/payroll/PayrollReviewDisputePreview';
// Design-review mock only (PN-03) - policy early-warning settings + sample notification/email.
import EarlyWarningPreview from './pages/penalization/EarlyWarningPreview';
import EarlyGoingBreakPreview from './pages/penalization/EarlyGoingBreakPreview';
import PenaltyAnalyticsPreview from './pages/my-team/PenaltyAnalyticsPreview';
import WfhPolicyPreview from './pages/wfh/WfhPolicyPreview';
import WfhRangePreview from './pages/wfh/WfhRangePreview';
import WfhRosterPreview from './pages/wfh/WfhRosterPreview';
import WfhBlackoutPreview from './pages/wfh/WfhBlackoutPreview';
import SkillsPreview from './pages/profile/tabs/SkillsPreview';
import WfhCancelPreview from './pages/wfh/WfhCancelPreview';
// Design-review mock only (PN-04) - auto-assignment rules, resolve explanations and history.
import AssignmentRulesPreview from './pages/penalization/AssignmentRulesPreview';
import { hasPermission } from './lib/permissions';
import { Shell } from './components/Shell';
import { ToastProvider } from './context/ToastContext';

function RequireAuth({ children }: { children: React.ReactNode }) {
  const token = useAuthStore((s) => s.token);
  if (!token) return <Navigate to="/login" replace />;
  return <>{children}</>;
}

// /documents is the administrative Documents & Compliance page. The route itself needs
// documents:VIEW:ALL (permission-catalogue.yml, enforced by Shell's route guard), so there is no
// self-service variant here: an employee's own documents live at /my-documents.
function DocumentsRouter() {
  return <DocumentsCompliancePage />;
}

// /audit shows Audit & Security (which also includes the access-control events: user and role
// administration) to whoever holds audit_security:VIEW:ALL, and the plain Audit History (the
// caller's own activity) to everyone else who may open /audit. The server, not this ternary,
// enforces what each view may contain — see AuditLogController.
function AuditRouter() {
  const permissions = useAuthStore(s => s.permissions);
  return hasPermission(permissions, 'audit_security', 'VIEW', 'ALL')
    ? <AuditSecurityPage />
    : <AuditHistoryPage />;
}

// /requests is "My Requests" (Leave/Regularization/Web Clock-In tracker) for anyone, but the Help
// Desk ticket queue for whoever holds helpdesk:VIEW:ALL — two different data sets behind one URL, so
// the variant is chosen by the permission, not by the role.
function RequestsRouter() {
  const permissions = useAuthStore(s => s.permissions);
  return hasPermission(permissions, 'helpdesk', 'VIEW', 'ALL')
    ? <HelpDeskAdminPage />
    : <MyRequestsPage />;
}

// Unauthenticated → show landing page. Authenticated → redirect to dashboard.
function LandingOrDashboard() {
  const token = useAuthStore((s) => s.token);
  if (token) return <Navigate to="/dashboard" replace />;
  return <LandingPage />;
}

function RequirePasswordChanged({ children }: { children: React.ReactNode }) {
  const token = useAuthStore((s) => s.token);
  const user  = useAuthStore((s) => s.user);
  if (!token) return <Navigate to="/login" replace />;
  if (user?.mustChangePassword) return <Navigate to="/change-password" replace />;
  return <>{children}</>;
}

export default function App() {
  return (
    <ToastProvider>
    <HighRiskConfirmHost />
    <BrowserRouter>
      <Routes>
        {/* Public — landing + role guides */}
        <Route path="/" element={<LandingOrDashboard />} />
        <Route path="/role-guide/:role" element={<RoleGuidePage />} />
        <Route path="/login" element={<Login />} />
        <Route path="/forgot-password" element={<ForgotPasswordPage />} />
        <Route path="/reset-password" element={<ResetPasswordPage />} />

        {/* Design-review mock only — self-contained, mock data, no auth, not linked from the
            app nav. Not the real Leave Management screen (that's still /leave below). One
            reusable component, parameterized by role. */}
        <Route path="/leave-preview/employee" element={<LeavePreviewPage role="employee" />} />
        <Route path="/leave-preview/manager" element={<LeavePreviewPage role="manager" />} />
        <Route path="/leave-preview/hr" element={<LeavePreviewPage role="hr" />} />
        <Route path="/leave-preview/super-admin" element={<LeavePreviewPage role="superAdmin" />} />

        {/* Design-review mock only — My Profile cover-image feature, no auth, not linked from
            the app nav. Not the real My Profile page (that's still /profile below). Reuses the
            real ProfileCoverBanner component — see the file's own header for details. */}
        <Route path="/profile-cover-preview" element={<ProfileCoverPreviewPage />} />

        {/* Design-review mock only — Profile Weekly-off/Holiday badge + Attendance Log W-OFF/
            HLDY/worked-on-non-working-day feature, no auth, not linked from the app nav. Reuses
            real components from pages/profile/shared.tsx and pages/AttendancePage.tsx — see the
            file's own header for details. */}
        <Route path="/attendance-status-preview" element={<AttendanceStatusPreviewPage />} />

        {/* Design-review mock only — Dashboard Hero Male/Female/Non-binary/Fallback variants, no
            auth, not linked from the app nav. Reuses the real HeroIllustrationArt component from
            components/HeroIllustration.tsx — see the file's own header for details. */}
        <Route path="/hero-gender-preview" element={<HeroGenderPreviewPage />} />

        {/* Design-review mock only — the REAL AttendancePage rendered with forced mock data (no
            auth, no API calls), inside a minimal frame instead of the authenticated Shell. Not
            linked from the app nav. Add ?tab=calendar for the Calendar tab. */}
        <Route path="/attendance-ui-preview" element={<AttendancePreviewShell />} />

        {/* Design-review mock only — the Home dashboard's tile rows (Quick Actions + stat tiles) for
            each role, built from the real components with invented numbers; no auth, no API calls. */}
        <Route path="/dashboard-ui-preview" element={<DashboardPreviewShell />} />
        {/* Design-review mock only: the Organization Hierarchy summary tiles with invented numbers; no auth, no API calls. */}
        <Route path="/hierarchy-ui-preview" element={<HierarchyPreviewShell />} />
        {/* Design-review mock only: summary tiles of the module pages with invented numbers; no auth, no API calls. */}
        <Route path="/tiles-ui-preview" element={<TilesPreviewShell />} />
        {/* Visual preview of the public landing page that does not redirect a signed-in user to the dashboard. */}
        <Route path="/landing-preview" element={<LandingPage />} />

        {/* Design-review mock only — redesigned My Team page, no auth, no network, not linked from
            the app nav. ?role=manager|hr-admin|super-admin|employee picks the mock dataset only. */}
        <Route path="/my-team-preview" element={<MyTeamPreviewPage />} />
        <Route path="/payroll-review-dispute-preview" element={<PayrollReviewDisputePreview />} />
        <Route path="/early-warning-preview" element={<EarlyWarningPreview />} />
        <Route path="/early-going-break-preview" element={<EarlyGoingBreakPreview />} />
        <Route path="/penalty-analytics-preview" element={<PenaltyAnalyticsPreview />} />
        <Route path="/wfh-policy-preview" element={<WfhPolicyPreview />} />
        <Route path="/wfh-range-preview" element={<WfhRangePreview />} />
        <Route path="/wfh-roster-preview" element={<WfhRosterPreview />} />
        <Route path="/wfh-blackout-preview" element={<WfhBlackoutPreview />} />
        <Route path="/skills-ui-preview" element={<SkillsPreview />} />
        <Route path="/wfh-cancel-preview" element={<WfhCancelPreview />} />
        <Route path="/assignment-rules-preview" element={<AssignmentRulesPreview />} />

        {/* Auth required, password-change gate */}
        <Route
          path="/change-password"
          element={
            <RequireAuth>
              <ChangePasswordPage />
            </RequireAuth>
          }
        />

        {/* Shell layout — all authenticated pages */}
        <Route
          element={
            <RequirePasswordChanged>
              <Shell />
            </RequirePasswordChanged>
          }
        >
          {/* Phase 1 — real pages (per-role Phase 2 items are caught by Shell → ComingInPhase) */}
          <Route path="/dashboard"    element={<DashboardPage />} />
          <Route path="/attendance"   element={<AttendancePage />} />
          <Route path="/attendance/regularization/all" element={<SuperAdminRegularizationPage />} />
          <Route path="/leave"        element={<LeaveHolidaysPage />} />
          <Route path="/my-team"      element={<MyTeamPage />} />
          <Route path="/help"         element={<HelpDeskPage />} />
          <Route path="/approvals"    element={<ApprovalsPage />} />
          <Route path="/requests"     element={<RequestsRouter />} />
          <Route path="/my-requests"  element={<MyRequestsPage />} />
          <Route path="/assets"       element={<AssetsExpensesPage />} />
          <Route path="/payroll-runs" element={<PayrollRunsPage />} />
          <Route path="/payroll-runs/:runId" element={<PayrollRunDetailPage />} />
          <Route path="/payroll-runs/:runId/review" element={<PayRegisterPage />} />
          <Route path="/payroll-runs/:runId/outcome/payslips" element={<PayslipsFnfPage />} />
          <Route path="/payroll-runs/:runId/outcome/payments" element={<ManagePaymentsPage />} />
          <Route path="/payroll-runs/:runId/:stepSlug" element={<PayrollRunStepPage />} />
          <Route path="/payroll-setup" element={<PayrollSetupPage />} />
          <Route path="/statutory-compliance" element={<StatutoryCompliancePage />} />
          <Route path="/payroll-reports" element={<PayrollReportsPage />} />
          <Route path="/payroll-lop-reversal" element={<LopReversalPage />} />
          {/* US-F01: self-service for every role. Tabs live in the URL (/myfinances/pay/payslips ...); the
              Super Admin "Employee Finances" view (US-F15) will be a separate /finances/:userId route. */}
          <Route path="/myfinances/*"  element={<MyFinancesPage />} />
          {/* US-F15: needs finance:CONFIGURE:ALL; nobody else gets a nav entry. */}
          <Route path="/finances" element={<FinanceAdminPage />} />
          {/* Old notifications about pending tax items link here. */}
          <Route path="/finance-admin" element={<Navigate to="/finances?tab=proofs" replace />} />
          <Route path="/finances/:userId" element={<FinanceAdminPage />} />
          <Route path="/my-finances/*" element={<Navigate to="/myfinances/summary" replace />} />
          <Route path="/employees"    element={<EmployeeMasterPage />} />
          {/* Route path must stay in sync with the 'exceptions' nav.config.ts entry — Shell gates rendering by matching nav item, not this route list */}
          <Route path="/overtime-management" element={<OvertimeManagementPage />} />
          <Route path="/comp-off-management" element={<CompOffManagementPage />} />
          <Route path="/exit/*" element={<ExitPage />} />
          <Route path="/exceptions"   element={<ExceptionDashboardPage />} />
          <Route path="/organization" element={<OrgSetupPage />} />
          <Route path="/allocations"  element={<ProjectAllocationsPage />} />
          <Route path="/team-capacity" element={<TeamCapacityPage />} />
          <Route path="/bench"        element={<BenchPage />} />
          <Route path="/bench-opportunities" element={<BenchOpportunitiesPage />} />
          <Route path="/my-skills"    element={<MySkillsPage />} />
          <Route path="/talent-performance" element={<TalentPerformancePage />} />
          <Route path="/access"         element={<UserManagementPage />} />
          <Route path="/roles"          element={<RolesPermissionsPage />} />
          <Route path="/governance"     element={<GovernancePage />} />
          <Route path="/masters"        element={<OrgSetupPage />} />
          <Route path="/profile"        element={<ProfilePage />} />
          <Route path="/profile/:userId" element={<EmployeeProfileViewPage />} />
          <Route path="/user-preferences" element={<UserPreferencesPage />} />
          <Route path="/notifications"  element={<NotificationsPage />} />
          <Route path="/directory"      element={<DirectoryPage />} />
          <Route path="/hierarchy"      element={<HierarchyPage />} />
          <Route path="/documents"      element={<DocumentsRouter />} />
          {/* HR Admin/Super Admin's own "My Documents & Policies" (see nav.config.ts) — distinct
              from /documents, which is their Documents & Compliance admin view. DocumentsPage is
              self-scoped (fetches only the caller's own documents/policies), so it's safe to reuse
              verbatim for these roles too. */}
          <Route path="/my-documents"   element={<DocumentsPage />} />
          <Route path="/policies"       element={<PoliciesPage />} />
          <Route path="/onboarding"     element={<OnboardingPage />} />
          <Route path="/workflows"      element={<WorkflowStudioPage />} />
          <Route path="/audit"          element={<AuditRouter />} />
          <Route path="/search"         element={<SearchResultsPage />} />
          <Route path="/reports"        element={<ReportsPage />} />
          <Route path="/api-usage"      element={<ApiUsagePage />} />
        </Route>

        <Route path="*"  element={<Navigate to="/dashboard" replace />} />
      </Routes>
    </BrowserRouter>
    </ToastProvider>
  );
}
