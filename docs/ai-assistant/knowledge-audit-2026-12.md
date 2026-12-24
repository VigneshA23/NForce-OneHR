# Knowledge audit, December 2026

The assistant's knowledge was written around 17 September 2026 and had fallen behind the app. This audit
re-checked every existing statement against the code on branch `aanuj` (commit 312d7e85) and rewrote the
knowledge base from it. Nothing old was assumed correct.

## Result

| | Before | After |
|---|---|---|
| Knowledge units | 70 | 363 |
| Coverage | Attendance, leave and approvals in detail; one overview each for the rest | Step level for every shipped page |
| Evaluation questions | 77, some enforcing old behaviour | 144 |
| Live-data areas | No exit, Comp-Off balance, allocations or probation | All four added, with no pay data |

## What was most wrong

- **Leave** could supposedly not be edited, withdrawn or cancelled. All three exist.
- **Closed HR tickets** could supposedly never be reopened. The owner can, within 7 days.
- **Creating employees** was described as an HR task in Employee Master. It is a four-step wizard in User
  Management, for Super Admins by default.
- **Access** was described as four fixed roles. It is decided by permissions, custom roles and Account Owner limits.
- **The page registry** copied the per-role lists in `nav.config.ts`, which the sidebar no longer uses. The assistant
  refused to open eight pages that Super Admins have, and used a page name ("Organization Masters") that is not in any menu.
- **Payroll** was described with submit, approve and disburse stages that no longer exist, and as available to HR Admins.

## Follow-up: the app bugs were fixed

The bugs listed per area below were fixed on `aanuj` on 24 December 2026 and the knowledge was updated to the
new behaviour. The tables below describe the app as it was at commit 312d7e85. One is fixed only in part: a
payroll rule in Workflow Studio can now be created and activated, but payroll runs have no approval step, so
it does not hold up locking.

Problems noticed while fixing, still open:

- **Payroll:** a salary revision entered between processing and locking is not noticed at lock. Arrears of
  someone who leaves before the next payroll are never paid. PF and ESI are not calculated on arrears. Arrears from
  an override or a cancelled leave include pay components that loss of pay does not reduce.
- **Privacy and approvals:** a colleague's profile response carries probation and exit dates. "Forgot password?"
  replaces the password of any email entered. An approver can approve bank or ID details added after they opened the
  request. An Employee Finances holder can approve their own previous income, a Super Admin can adjust their own
  Comp-Off, and HR with view rights can open their own exit settlement.
- **Exit:** an approved exit with an empty clearance checklist never completes. The calculated last working day is the
  notice period plus one day. A project owner can edit an allocation outside their team by calling the server directly.
- **Overtime:** an unrecorded lunch break counts as extra time, and a day with only web clock-ins gets no calculated overtime.

## How to read the evidence

Everything below comes from reading code. No screen, server or database was used. "By default" means the
permissions seeded by the migrations; a live organisation may have changed them. Each area lists its own path
abbreviations. Line numbers are from 24 December 2026.

## 01. Accounts, employee records, onboarding, probation

Path shorthand: `J/` = `backend/src/main/java/com/nforce/onehr/`, `F/` = `frontend/src/`, `M/` = `backend/src/main/resources/db/migration/`, `K/` = `backend/src/main/resources/ai-knowledge/`.

### Claims checked

| knowledgeId | claim (short) | verdict | evidence | what is true |
|---|---|---|---|---|
| module.people (K/modules/overview.yaml:93-94) | Employees are created in Employee Master | wrong | F/pages/EmployeeMasterPage.tsx:376, :431; M/V225:251-256 | Employee Master has no create button; HR Admin has no create right. Employees are created in User Management > Add User. |
| module.people | Department and designation are maintained in Employee Master | correct | F/pages/EmployeeMasterPage.tsx:207-223 | Also full name, business unit, employment type, work mode. |
| module.people | Location, shift and manager are maintained in Employee Master | wrong | F/pages/EmployeeMasterPage.tsx:265 | Location is locked; manager and role are User Management only; shift is in User Management > Edit or My Team > Employee Assignments. |
| module.administration (K/modules/overview.yaml:106-107) | User Management: inviting users | outdated | F/pages/user-management/CreateEmployeeWizard.tsx:225; J/service/UserManagementService.java:153, :335 | A four-step Create Employee wizard. The welcome email is sent by creation; there is no separate invite or resend. |
| module.administration | Assigning roles, resetting passwords | correct | J/service/UserManagementService.java:775, :1122 | Admin reset sends no email. |
| module.administration | Deactivating or restoring accounts | outdated | J/service/UserManagementService.java:820, :858 | Deactivate/Reactivate and also Delete. Restoring a deleted person needs the Employee Master revert permission. |
| module.administration | User Management belongs to Super Admins | outdated | M/V225:341-347; M/V230 | True by default only. A custom role can hold User Management. |
| module.onboarding (K/modules/overview.yaml:151) | Runs until every item is done, at which point it is complete | wrong | J/service/OnboardingService.java:273-300; F/pages/OnboardingPage.tsx:395 | Someone must choose "Complete onboarding" after all tasks are done, and not for themselves. |
| module.onboarding | Items are grouped into pre-boarding and setup | outdated | J/service/OnboardingService.java:85-90; F/pages/OnboardingPage.tsx | Three groups: pre-boarding, document collection, setup. Nine tasks. |
| module.onboarding | Only once per employee; archived rather than restarted | correct | J/service/OnboardingService.java:71 | |
| module.onboarding | Available to HR Admins | correct, incomplete | K/pages/registry.yaml:350 | Super Admin holds the permission but has no sidebar entry. The page now also contains Probation, which the unit omits. |
| module.profile-notifications (K/modules/overview.yaml:176) | Changing your password signs out other sessions | correct | J/service/AuthService.java:195-215 | The session making the change stays signed in. |
| module.profile-notifications | An administrator changing your account details signs you out | correct, incomplete | J/service/UserManagementService.java:402-584 | Applies to User Management edits. Not to a joining-date change, Employee Master edits or HR personal-detail corrections. |
| foundations, navigation (K/foundations/onehr-overview.yaml:61) | The avatar menu holds My Profile and Sign out | outdated | F/components/Shell.tsx:137-145 | Also User preferences and Change password. |
| foundations, access denied (K/foundations/onehr-overview.yaml:127-129) | User Management is Super Admin only; Employee Master and Onboarding are HR Admin | outdated | M/V225:341-347 | Defaults only; custom roles can hold them. |
| role definitions (K/roles/role-definitions.yaml:32) | HR Admin: Employee Master, Onboarding | correct, incomplete | J/service/ProbationService.java | Add probation, and state that HR Admins cannot create accounts. |
| role definitions | Every Manager, HR Admin and Super Admin also holds the base Employee role | outdated (lead only) | M/V270 | Employee is the default category, not an extra role. Confirm with the roles auditor. |
| data.org.users | Counts by status, role, department; Active = account enabled | correct | F/pages/UserManagementPage.tsx (tiles) | |
| data.org.onboarding (K/data/live-data.yaml:833) | Pending, in progress, completed and overdue checklists | wrong in part | F/pages/OnboardingPage.tsx (tiles) | The tile is "Overdue tasks", which flags missed due dates and is not a checklist state. Deactivated is a further tab. |
| data self profile (K/data/live-data.yaml:43-49) | Own probation end date can be asked | correct | F/pages/profile/ProbationCard.tsx | |
| registry `access` (K/pages/registry.yaml:446) | Invite, roles, reset, deactivate or restore | outdated | as module.administration | Missing the wizard and delete. |
| registry `employees` (K/pages/registry.yaml:348) | Create and edit employees, assignments, shifts, managers | wrong | as module.people | |
| registry `onboarding` (K/pages/registry.yaml:357) | Checklists tracking pre-boarding and setup | outdated | as module.onboarding | Missing documents, the completion step and Probation. |

### App bugs found (since fixed, see Follow-up)

1. Create Employee step 3: Weekly-Off and Attendance Policy "Effective From" display today but the form value is empty, so saving fails until the date is picked again. F/pages/user-management/steps/WorkPolicyStep.tsx:87, :109 with wizardLogic.ts:101-105. The shift date is seeded at CreateEmployeeWizard.tsx:43 and is not affected.
2. Role and Reporting Manager are on step 2 but are only validated on step 3's save. wizardLogic.ts:96-97.
3. The result screen always says compensation is "Not configured yet", even after it was assigned in step 4. CreateEmployeeResult.tsx:104.
4. Edit User and Employee Master: choosing "None" sends no value, so nothing is cleared but success is shown. F/pages/UserManagementPage.tsx:182, :282; F/pages/EmployeeMasterPage.tsx:207-223.
5. Employee Master lists every designation regardless of department (EmployeeMasterPage.tsx:149, :223), so a mismatch is only refused by the server.
6. For an inactive user, Save stays disabled without the confirmation box even for a name-only edit. F/pages/UserManagementPage.tsx:131, :369.
7. Admin Reset Password sends no email; the in-app message cannot be read before signing in. J/service/UserManagementService.java:775-806.
8. No reset clears a lockout and there is no unlock action. The sign-in page also keeps the lock per browser, so another person using that browser is blocked too. F/pages/auth/Login.tsx:31-40.
9. Probation: the extension form says the reason is "shared with the employee" (ProbationCard.tsx:160), but the notification carries only the new date (ProbationService.java, extend) and the history is rendered only in the HR view (ProbationCard.tsx:176).
10. Pending Onboarding includes deactivated employees, while its empty message says "Every active employee". J/repository/EmployeeRepository.java:226; F/pages/OnboardingPage.tsx:714.
11. The "Onboarding started" notification links the employee to /documents, the HR documents page. J/service/OnboardingService.java:98.
12. The delete dialog says it cannot be undone, but an Employee Master revert can restore the person. J/service/UserManagementService.java:858-870, :1066.
13. Edit User saves the joining date as a second request; if that fails, the other changes are already saved. F/pages/UserManagementPage.tsx:169.
14. The 18-year minimum is enforced at creation only. HR's correction only blocks future dates. J/service/ProfileService.java (updatePersonalDetailsByHr).

### Not verified

- Nothing was tested in a running app; all behaviour is from reading code. Email delivery and layout were not checked.
- Session length, Remember me length, ex-employee access period, probation defaults and reminder days are code or seed defaults. The live organisation's values were not looked up.
- Whether any live role can use the Employee Master revert permission, or a custom role holds User Management. V347 gives revert to no role except Super Admin, and the governance fence blocks that by default.
- Whether a custom role with only User Management create can load every dropdown in the wizard; some lookups appear to need Employee Master and Employee Assignments view.
- The wording of penalization-policy errors in the bulk update.
- Whether a deleted employee can always be restored, for example after the email has been reused.

## 02. Profile, My Team, directory, search, Home

Paths: `BE/` = backend/src/main/java/com/nforce/onehr/, `FE/` = frontend/src/, `RES/` = backend/src/main/resources/.

### Claims checked

| knowledgeId | claim (short) | verdict | evidence path:line | what is true |
|---|---|---|---|---|
| module.dashboard | Home shows announcements relevant to your role | wrong | FE/pages/DashboardPage.tsx (no announcement read; only a quick-action subtitle at 839), 1419-1535 | No Home variant shows announcements. They are in My Documents & Policies > Announcements (FE/pages/DocumentsPage.tsx:245) |
| module.dashboard | "items needing your attention" for all | outdated | FE/pages/DashboardPage.tsx:1179-1184 | Only the employee Home has Action Needed, and it lists the person's own rejected requests only |
| module.dashboard | Kudos is reached from Home | wrong | FE/pages/DashboardPage.tsx (no kudos); FE/pages/MyTeamPage.tsx:3639; FE/pages/DirectoryPage.tsx:104,479 | Sent from My Team, or from the People Directory by holders of the Appreciation permission |
| module.dashboard | HR Admin or Super Admin sees organisation figures | correct | FE/pages/DashboardPage.tsx:2158-2176 | Four separate views; the view is chosen by permissions, so a custom role can get the HR or manager view |
| module.people | Directory lists people with "contact" details, synonym "phone number" | outdated | BE/service/EmployeeService.java:503-527; FE/pages/DirectoryPage.tsx:66-110 | Directory shows work email only. Mobile number is on the full profile |
| module.people | Top-bar search also searches the directory | correct, incomplete | BE/service/search/impl/*.java | It searches Employees, Documents, Helpdesk, Help & Guidance, Announcements, plus pages |
| module.people | My Team = peers and reports, with kudos "visible" | partly wrong | FE/pages/MyTeamPage.tsx:3178, 3530; BE/service/KudosService.java:80-95 | Peers = same reporting manager. Kudos are sent from here, but no page lists sent or received kudos |
| module.people | Org Hierarchy is a navigable tree | correct | FE/pages/HierarchyPage.tsx:391-412, 923-939 | Also exports PNG/PDF (1157-1170); read-only |
| module.profile-notifications | Some fields you maintain, employment record is HR | correct, incomplete | BE/service/ProfileService.java:228-291; BE/service/ProfileChangeRequestService.java:45-52 | Third group missing: bank, national ID and passport changes go to approval |
| module.profile-notifications | Notifications include announcements | wrong | BE/service/AnnouncementService.java (no NotificationService); BE/service/NotificationService.java:32-101 (no announcement type) | Publishing an announcement notifies nobody |
| module.profile-notifications | Badge counts unread | correct | FE/components/Shell.tsx (99+ cap, 30 s poll at 510) | |
| foundation.onehr.navigation | Top bar has a light and dark mode toggle | wrong | FE/components/Shell.tsx:137-145 | Only in User preferences > Appearance (FE/pages/UserPreferencesPage.tsx:188) |
| foundation.onehr.navigation | Search covers two things: pages and people | wrong | FE/components/Shell.tsx:260, 686-750; BE/service/search/impl/ | Six groups, see above |
| foundation.onehr.navigation | Avatar menu holds My Profile and Sign out | outdated | FE/components/Shell.tsx:137-145 | Also User preferences and Change password |
| foundation.onehr.navigation | Sidebar lists modules "available to your role" | outdated | FE/lib/access.ts:44-58, 104-115; RES/permission-catalogue.yml:297-351 | Permission driven, one master list |
| foundation.onehr.what-it-is | Roadmap placeholders visible in the sidebar | wrong | FE/lib/access.ts:112-113 | Disabled and phase 2 items are filtered out |
| foundation.onehr.global-rules | "Nothing you submit takes effect immediately" | wrong | BE/service/ProfileService.java:234-287 | Most profile edits, education, photo and kudos are immediate |
| foundation.onehr.global-rules | Approval Center is the only place decisions are made | wrong | FE/pages/MyTeamPage.tsx:181-225 | My Team > Needs your attention approves and rejects leave, regularization, expense, asset requests |
| role.overview | "the sidebar you see is decided by which role you hold" | wrong | FE/lib/access.ts:104-115 | Decided by permissions |
| role.overview | Employee can see Directory, Hierarchy, My Team | correct | RES/permission-catalogue.yml:297-351 (none listed = open to all) | |
| role.who-approves | Lists approvals; no profile change | incomplete | BE/service/ApprovalCenterService.java:139; FE/pages/ApprovalsPage.tsx:848-861 | Bank/ID change is decided by holders of Sensitive Employee Data approve |
| data.self.profile | Fields the assistant can read | correct | BE/ai/data/PeopleDataProviders.java:75-99 | |
| data.self.profile | "same work details shown on My Profile" | correct | FE/pages/profile/tabs/JobTab.tsx:55-90 | |
| data.people.named-lookup | Only name, code, designation, department, manager for others | correct | BE/ai/data/PeopleDataProviders.java:158-260 | The screen also shows email, location, work mode |
| data.self.notifications | Includes announcements | wrong | as above | |
| data.shared.announcements | Same list as My Documents & Policies | correct | FE/pages/DocumentsPage.tsx:245, 311 | |
| data.shared.directory | Counts only | correct | BE/ai/data/PeopleDataProviders.java:131-155 | |
| data.shared.birthdays | Today and next seven days, same as Home | correct | BE/service/EmployeeService.java:539-551 | |
| data.peers.team | Everyone sharing your manager, you included | correct | BE/repository/EmployeeManagerHistoryRepository.java:78-82 | |
| data.team.members | Same people as Manager Home and My Team | correct | BE/service/DirectReportScopeService.java | |
| data.team.attendance | Present = any check-in today | correct | FE/pages/DashboardPage.tsx:612 | |
| data.team.leave | Own direct reports, approved leave | correct for the provider | BE/ai/data/TeamDataProviders.java:159-188 | |
| data.my-team.effort | Two leaderboards, default 7 days, own reports | correct | BE/service/AttendanceService.java:1121-1125, 1210-1225; FE/pages/MyTeamPage.tsx:893 | Tab label is "Efforts / Punctuality" |
| data.my-team.negligence | Zero breaks not listed; default 7 days | correct | BE/service/AttendanceService.java:1457-1460 | Screen shows only the five lowest under Least Hours Worked |
| data.my-team.assignments | "same information the tab shows, restricted to own reports" | partly wrong | BE/service/EmployeeAssignmentService.java:664-680 | True for the assistant; on screen HR Admin and Super Admin see everyone |
| data.my-team.requests | Same five report types | wrong count, scope | FE/pages/MyTeamPage.tsx:1530-1552; BE/service/ReportsService.java:66-84 | Library has 6 runnable cards (web clock-in twice) and 4 marked Coming soon; on screen HR and Super Admin get the whole organisation |
| data.my-team.overview | WFH today and leave balances of own reports | correct | BE/service/LeaveService.java:262-283 | |
| registry dashboard | "announcements" | wrong | as module.dashboard | |
| registry profile | "personal details, contact information and profile photo" | incomplete | FE/pages/ProfilePage.tsx:236-238 | Six tabs, education, bank/ID with approval |
| registry notifications | history from the bell | correct | FE/pages/NotificationsPage.tsx | |
| registry directory | "contact details" | imprecise | FE/pages/DirectoryPage.tsx:110 | work email |
| registry hierarchy | navigable tree | correct | | |
| registry my-team | Employee, Manager, HR Admin only | outdated | FE/lib/access.ts:104-115 | Super Admin reaches it too (path not in the route catalogue) |
| registry my-team-* comment | "Super Admin has no My Team entry" | outdated | same | nav.config.ts NAV['Super Admin'] lacks it, but the sidebar no longer reads NAV per role |
| registry my-team-penalties | "your direct reports'... cancel a still-pending one" | partly wrong | BE/service/AttendancePenaltyService.java:231-236 | HR Admin and Super Admin see the organisation. Rules belong to 03 |
| registry my-team-assignments | label "Time Assignments", read only | wrong | FE/pages/MyTeamPage.tsx:3553, 1338-1342 | Tab is "Employee Assignments" and can change shift, weekly off, penalization policy, and import CSV |
| registry my-team-efforts | label "Efforts" | outdated label | FE/pages/MyTeamPage.tsx:3549 | "Efforts / Punctuality" |
| registry my-team-reports* | direct reports only | partly wrong | BE/service/ReportsService.java:66-84; BE/service/AttendanceService.java:1034 | Request reports are org-wide for HR/Super Admin; attendance, punctuality and negligence reports are own direct reports |

### App bugs found (since fixed, see Follow-up)

1. Privacy: a colleague's gender is sent to every signed-in user. BE/service/ProfileService.java:122-147 clears date of birth, marital status and the rest but not gender, while the screen treats gender as restricted (FE/pages/EmployeeProfileViewPage.tsx:120). The same response also carries last-4 masks of passport, bank account and national ID that the screen hides.
2. A second bank/ID submission replaces the waiting one entirely, so earlier unapproved changes are lost without a warning (ProfileChangeRequestService.java:66-73).
3. PAN and Account Holder Name skip HR approval, although the account holder name belongs to the bank details (ProfileService.java:276-278). The edit window says "Your changes are saved to your profile" also for fields that need approval (FE/pages/profile/shared.tsx:646).
4. Self-service date of birth accepts a future date; the HR edit refuses it (ProfileService.java:235-236 against 310-312; PrimaryDetailsModal.tsx:81 has no maximum).
5. Publishing an announcement notifies nobody, while User preferences offers an "HR announcements" switch.
6. All six notification switches and Density have no effect (the page says so).
7. Notifications: search and filters work on the loaded page only. Types such as PROFILE_CHANGE_*, GOVERNANCE, REVERT and LEAVE_CANCELLED have no category and fall into General (FE/lib/notificationPriority.ts).
8. My Team > Project Team includes yourself with an Appreciate button, which always fails with "You can't appreciate yourself" (FE/pages/MyTeamPage.tsx:2441; KudosService.java:57).
9. The generic handler replaces the kudos refusal text with "Access denied" (GlobalExceptionHandler.java:124-128), so the useful sentence never reaches the user.
10. Received and sent kudos have endpoints but no screen.
11. My Team > Reports, for HR: request reports cover the organisation while the other three cover direct reports, and every card says "for your direct reports".
12. My Team > Overview for HR: the team is direct reports, but Needs your attention lists the whole organisation, so the count does not match the team.
13. Employee Assignments shows the bulk buttons and import to a view-only role; the server refuses them (FE/pages/MyTeamPage.tsx:1338-1350).
14. Remote Clock-in Requests Summary and Web Clock-ins run the same report (FE/pages/MyTeamPage.tsx:1534, 1545).
15. Job tab: Attendance Time Tracking Policy is hard-coded empty (FE/pages/profile/tabs/JobTab.tsx:76).
16. Assistant provider sorts upcoming birthdays furthest first (PeopleDataProviders.java, UpcomingBirthdays.fetch).

17. The manager Home says "HR assigns them in Employee Master" (FE/pages/DashboardPage.tsx:667), but Employee Master says "Manager and Role are managed by Super Admin only" (FE/pages/EmployeeMasterPage.tsx:265); the manager is set in User Management.
18. An HR Admin or Super Admin with no direct reports cannot reach any My Team tab, although their permissions cover the whole organisation (FE/pages/MyTeamPage.tsx:3303-3307, 3521, 3536).
19. The Super Admin Home still has a quick action called "Org Masters" (FE/pages/DashboardPage.tsx:844); the sidebar entry for the same page is "Organization Structure" (FE/lib/access.ts:88).

### Not verified

- Nothing was run: every statement is from reading code. Role grants are the seeded defaults; the live database may differ.
- "Changing your password signs you out of other sessions" (module.profile-notifications) was not checked.
- Whether each notification type listed in NotificationService is still sent in every flow; the YAML speaks of kinds of messages only.
- Email delivery depends on environment settings. The YAML names which messages have an email path, not that mail arrives.
- Attendance banner button rules on Home (left to attendance), penalty cancel rules (03), skills (08), Employee Master access (01).
- Line numbers were taken from the working copy on 24 Dec 2026, some to the nearest block.

## 03. Attendance, Work From Home, penalties

Paths: S = backend/src/main/java/com/nforce/onehr/service, F = frontend/src.

### Claims checked

| knowledgeId | claim | verdict | evidence | what is true |
|---|---|---|---|---|
| action.attendance.clock-in-out | Several in/out pairs a day are summed | correct | S/AttendanceService.java:577-624 | Merged with web sessions; capped at shift end |
| action.attendance.clock-in-out | Web clock-in needs no approval | correct | S/WebClockInService.java | No approval, but a note is required for the day's first (181) and the manager is notified (203) |
| action.attendance.clock-in-out | Nothing about being refused | outdated | S/AttendanceService.java:375-377 | Check-in is refused off the office network when one is set; Check in as WFH with a reason |
| action.attendance.clock-in-out | NO_SHIFT_ASSIGNED is a daily status | wrong | S/AttendanceService.java:465-486 | It is a flag; the status is still Present |
| action.attendance.regularize | Choose the approver from a list | wrong | F/pages/AttendancePage.tsx:868-1140 | No picker; goes to current manager, HR Admins notified |
| action.attendance.regularize | Limit counts requests even if rejected | wrong | S/RegularizationService.java:201-230 | Rejected requests are not counted (application.yml:186 comment is wrong too) |
| action.attendance.regularize | 7-day window, 3 a month, pending editable | correct | backend/src/main/resources/application.yml:184-188 | Same |
| action.attendance.regularize-approve | Manager approval is final | correct | S/RegularizationService.java | Same |
| action.attendance.regularize-approve | Appears in the Approval Center only | outdated | F/pages/AttendancePage.tsx:6070 | Also decided on the Attendance page |
| action.attendance.wfh | Full day or half day, one date | outdated | S/WfhRequestRules.java:75 | Ranges up to 92 days, per-day modes, limits, blackout, office days |
| action.attendance.wfh | Once decided, final | wrong | S/AttendanceRequestService.java:589-630 | Owner can cancel approved days from today on; HR any |
| action.attendance.overtime | Raised, then approved or rejected | incomplete | S/OvertimeRequestService.java:136-160 | Also policy switch, cap, duplicate rule, HR calculation before pay |
| action.attendance.penalty | Regularize or be cancelled are the only ways out | outdated | S/PenaltyDisputeService.java:88-215 | Also dispute, and leave approved later |
| action.attendance.penalty | Does not expire | correct | S/ExceptionService.java | Same |
| action.attendance.exceptions | Shows no attendance and leave conflicts | wrong | S/ExceptionService.java:54-57,156 | Dashboard shows Late Arrival, Missing Punch, Work Hours Shortage only |
| action.attendance.exceptions | Early departure is never generated | wrong | S/ExceptionService.java:364-378 | Generated, hidden from the dashboard |
| action.attendance.exceptions | Problems can be resolved there | wrong | F/pages/ExceptionDashboardPage.tsx | Read-only |
| action.attendance.exceptions | Audience MANAGER, HR | wrong | F/lib/access.ts | Super Admin reaches it as well |
| action.attendance.my-exceptions | Four types | outdated | S/ExceptionService.java | Also early departure, excess break, leave conflict |
| workflow.approval-center | No other page issues decisions | wrong | F/pages/AttendancePage.tsx (Pending Approvals) | Attendance page decides too; penalty disputes are in My Team |
| workflow.my-requests | To change a pending request, ask for a rejection | wrong | F/pages/MyRequestsPage.tsx:628-676 | WFH and Partial Day can be withdrawn; pending regularization edited; overtime neither |
| workflow.my-requests | Read-only tracker | wrong | F/pages/MyRequestsPage.tsx:401,628 | New Request, Withdraw and Cancel |
| role.who-approves | Manager or HR for regularization, WFH, Partial Day, overtime | correct | S/RegularizationService.java; S/AttendanceRequestService.java | WFH may also be auto-approved |
| module.administration | HR Admins have the same master data surface | wrong | db/migration/V225:183-189 | Shifts, weekly offs, attendance rules and WFH policies are Super Admin only to change |
| data.my-team.assignments, data.team.*, data.self.* attendance | What the assistant reads | correct | ai/data/*DataProviders.java | Dashboard-style status names only; "pending" penalties are in force |
| data.team.penalties, data.org.penalties | "Still-pending penalty" | misleading | S/AttendancePenaltyService.java:271 | Pending Review means already deducted |
| registry attendance (employee) | Lists features | incomplete | F/pages/AttendancePage.tsx:4551-4557 | No My Penalties |
| registry attendance (HR) | Rules, shifts and penalization policy are here | wrong | F/pages/OrgSetupPage.tsx:84 | They are in Organization Structure |
| registry exceptions | Leave conflicts, resolution actions | wrong | S/ExceptionService.java:54-57 | See above |
| registry my-team-penalties / my-team-assignments labels | "Penalties", "Time Assignments" | wrong | F/pages/MyTeamPage.tsx:3548-3557 | "Regularize & Cancel Penalties", "Employee Assignments" |
| registry overtime-management | Description | correct | F/pages/OvertimeManagementPage.tsx | Same |

### App bugs found (since fixed, see Follow-up)

1. Attendance Policy window, Time Tracking Policy tab is hard-coded text (F/components/AttendancePolicyModal.tsx:145-170). It contradicts the real regularization window, WFH rules and web check-in (no approval).
2. HR Admin sees Work From Home policies but every endpoint needs Shifts & Weekly Offs Configure, seeded to Super Admin only (controller/WfhPolicyController.java:36-66; V225:186-189). The UI says "Only HR can change it" (WfhPolicySection.tsx:363).
3. Regularize & Cancel Penalties "Applied" tile and filter are always 0 (F/pages/MyTeamPage.tsx:2692): nothing writes that status. My Penalties calls the same state "Applied", this screen "Pending Review", analytics "In force".
4. The Absent tile and filter are always 0: the backend never stores ABSENT (F/pages/AttendancePage.tsx:1610).
5. HR is not notified when a dispute reaches them (S/PenaltyDisputeService.java:116-168).
6. The approver is not notified of an overtime request; only the optional Notify person is (S/OvertimeRequestService.java:104-107).
7. Worked time is capped at shift end, so calculated working-day overtime tends to be zero, while regularized days are uncapped.
8. HR Admins and Super Admins have no menu route to their own My Requests (F/App.tsx:130-135), so no Withdraw button.
9. The rate rule form cannot set department or shift, though the columns are shown.
10. A No Attendance day in its buffer is not listed in My Penalties (S/MyPenaltyService.java:69-71).
11. The policy window omits Early Going and Excess Break.
12. Days with no record have no Regularize button in the day drawer (F/pages/AttendancePage.tsx:4177-4207).
13. application.yml:186 says every submission counts to the monthly limit; code excludes rejected ones.

### Not verified

- Nothing was run: all findings are from reading code. Live settings may differ from the defaults quoted.
- Whether an incident exempted by a pending regularization is penalized again if that request is later rejected. The YAML says only that a rejected request does not remove an existing penalty.
- The current stored value of the Overtime / Comp-Off switch.
- Some line numbers come from an earlier pass and may have shifted slightly.

## 04. Leave and Comp-Off

Path shorthand: `svc/` = `backend/src/main/java/com/nforce/onehr/service/`, `ctl/` = `.../controller/`, `ent/` = `.../entity/`,
`kb/` = `backend/src/main/resources/ai-knowledge/`, `fe/` = `frontend/src/`. Line numbers are from the working tree on branch aanuj (2026-12-24).

### Claims checked

| knowledgeId | claim (short) | verdict | evidence | what is true |
|---|---|---|---|---|
| action.leave.apply | Open Leave & Holidays, Request Leave | correct | fe/pages/LeavePage.tsx:1042 | Same page for every role; only the menu label differs |
| action.leave.apply | Leave types configured by HR under Organization Masters | wrong | fe/lib/nav.config.ts (organization: HR Admin, masters: Super Admin) | HR Admin: Organization Structure > Leave. Super Admin: Organization Masters > Leave (area 05) |
| action.leave.apply | Only full or half days; half day "locks the end date"; no duration choice | outdated | fe/pages/LeavePage.tsx:735-778; svc/LeaveService.java:627,658 | Also By the hour, Quarter day, and Custom (half-day start/end of a range) |
| action.leave.apply | Start date cannot be before today | wrong | svc/LeaveService.java:583-605 | Allowed within the plan's back-dated window; never before the joining date |
| action.leave.apply | End not before start; no overlaps | correct (incomplete) | svc/LeaveService.java:322,348 | Opposite halves of one day do not clash |
| action.leave.apply | Paid request cannot exceed available balance | outdated | svc/LeaveBalanceService.java:209,308-340; svc/LeaveService.java:1052 | Advance leave may be allowed; a short balance can be raised as two requests |
| action.leave.apply | Unpaid only when no available paid leave | correct | svc/LeaveService.java:952-956; svc/LeaveBalanceService.java:512-524 | Checked per type, never netted; the message names each type |
| action.leave.apply | "Once submitted you cannot change or cancel it yourself" | wrong | fe/pages/LeavePage.tsx:1247-1253; ctl/LeaveController.java:141,207,216 | Edit, Withdraw, Cancel leave, Keep leave exist |
| action.leave.apply | Track it from Requests | correct (incomplete) | fe/pages/LeavePage.tsx:1106 | Leave History on the same page too |
| action.leave.cancel | No cancel or withdraw action; only PENDING/APPROVED/REJECTED; no edit; ask approver to reject | wrong | svc/LeaveCancellationService.java:86,124,183; svc/LeaveService.java:428; fe/pages/LeavePage.tsx:1247-1253,1122-1123 | Withdraw pending; cancel approved leave starting after today, whole or start/end part; take a cancellation back; edit pending |
| action.leave.cancel | Approved leave: neither you nor manager can undo; raise a ticket | wrong | svc/LeaveCancellationService.java:124-181 | Employee requests, manager approves. A ticket is needed only when leave has started or is past |
| action.leave.check-balance | available = credited - used - pending | correct (incomplete) | svc/LeaveBalanceService.java:189-192 | Plus usable carried-forward days; used includes penalty deductions |
| action.leave.check-balance | Credited monthly or all at once only | outdated | svc/LeaveAccrualService.java:67,176-183 | Also quarterly and half-yearly; start or end of period; credits can be paused |
| action.leave.check-balance | Joining month counts in full | outdated | svc/LeaveAccrualService.java:58-60,112-145 | Set per plan (whole month, cut-off day, or calendar days) |
| action.leave.check-balance | All-at-once added on 1 January; year is January to December | outdated | svc/LeaveBalanceService.java:78-91 | Leave year start month is configurable |
| action.leave.check-balance | Carried-forward days are used before this year's | outdated | ent/LeaveType.java:26-27,76 | Default order; organisation can choose the reverse |
| action.leave.check-balance | Advance only up to plan's below-zero days, never over the quota | correct | svc/LeaveBalanceService.java:205-211 | Moved to action.leave.advance |
| action.leave.check-balance | Built-in types Paid Leave and Unpaid Leave | correct (incomplete) | ent/LeaveType.java:21-24 | Comp-Off and Optional Holiday are built in too; which types exist is configuration, so the new text names none as given |
| action.leave.check-balance | Maternity applies to female employees | config, not code | svc/LeaveEligibilityService.java:141-152 | An applies-to rule HR can change; removed |
| action.leave.approve | Approver = current reporting manager or any HR Admin/Super Admin | outdated | svc/LeaveService.java:1721-1740; svc/LeaveApprovalChainService.java:95,153 | Manager needs the approve permission; delegates; multi-level chains |
| action.leave.approve | Super Admin's leave goes to "a specific assigned approver" | wrong | svc/LeaveService.java:1721-1736,1799-1815 | Their reporting manager if able to approve leave, else any other Super Admin; HR Admin cannot |
| action.leave.approve | Balance re-checked on approval; rejecting needs a reason; no own approval | correct | svc/LeaveService.java:1383-1450,1552; svc/LeaveBalanceService.java:491 | Also re-checks rules (not notice), joining date, payroll lock (1408) |
| action.leave.holidays | Own tab, per location, HR Admins maintain | correct (incomplete) | svc/HolidayService.java:156; permission-catalogue.yml:82-85 | Super Admin too; optional holidays exist |
| data.self.holidays | Reads next/upcoming/remaining for own location | correct | ai/data/HolidayDataProviders.java | Does not say which are optional: the provider lists what the calendar returns |
| data.team.leave, data.org.leave | Approved leave today and next two weeks; pending is in Approval Center | correct for scope | svc/LeaveService.java:1322,1345; ctl/LeaveController.java:162-178 | pageId `leave` is misleading: that page shows only the caller's own leave. See section 3 |
| data.approvals.pending | Types listed; no mention of cancellations or Comp-Off | outdated | svc/ApprovalCenterService.java:77-81; fe/pages/ApprovalsPage.tsx:849 | Leave cancellations and Comp-Off leave are in the queue |
| "project team" live unit | Sees teammates' approved leave | correct | svc/LeaveService.java:1364; fe/pages/MyTeamPage.tsx:2301 | |
| team balances live unit | Direct reports' current-year balances | correct | ctl/LeaveController.java:66-69 | |
| role.who-approves (Leave) | as action.leave.approve | outdated / wrong | as above | See section 3 |
| foundation (onehr-overview:93) | Super Admin's own leave is an exception | correct | svc/LeaveService.java:1721 | |
| foundation (onehr-overview:83-90) | Nothing submitted takes effect immediately; decided requests are final | wrong for leave | svc/LeaveService.java:560-575; svc/LeaveCancellationService.java:553 | Optional holidays can need no approval; plans may auto-approve cancellations; approved leave can be cancelled; HR can recall |
| workflow.my-requests | To change a pending request ask the approver to reject it | wrong for leave | fe/pages/LeavePage.tsx:1247-1253 | Edit or withdraw it on Leave & Holidays |
| workflow.my-requests | Read-only tracker | outdated (WFH/Partial Day) | fe/pages/MyRequestsPage.tsx:626-630,881 | Leave rows have no action there; WFH and Partial Day do (attendance area) |
| workflow.approval-center | Eight kinds; "no other page issues them" | wrong | fe/pages/MyTeamPage.tsx:189-204; fe/pages/ApprovalsPage.tsx:849 | My Team's attention list also approves/rejects leave; Comp-Off and Profile change are further filters |
| registry leave (MANAGER) | "plus your direct reports' leave" | wrong | fe/pages/LeavePage.tsx (only own-data calls: 455,905,883) | Own leave and holidays only |
| registry leave (HR/Super Admin) | "leave types, balances, everyone's requests" | wrong | same; fe/pages/leave-config/LeaveConfigSection.tsx | Own leave plus holiday administration |
| registry comp-off-management | Everyone on the page approves, adjusts, sets rules | wrong | ctl/CompOffController.java:33-40; fe/pages/CompOffManagementPage.tsx:38-42 | Managers and HR view only; every change is Super Admin |
| registry workflows | "Currently Expense-only; Leave ... not yet supported" | wrong | fe/pages/WorkflowStudioPage.tsx:145,176-182; svc/LeaveApprovalChainService.java:95 | Leave rules with multiple levels and time limits exist |
| registry approvals | Queue list | outdated | fe/pages/ApprovalsPage.tsx:849 | Add Comp-Off, profile changes, leave cancellations |

### App bugs found (since fixed, see Follow-up)

1. **Comp-Off "Both (employee chooses)" cannot be completed.** `compOffApi.choose` and `requestForDate` (fe/api/compOff.ts:78) are called from no screen. The "Choose OT or Comp-Off" notification (svc/CompOffService.java:219) opens /leave, which has no choice.
2. **Comp-Off credit approval reaches people who cannot act.** The reporting manager is notified (svc/CompOffService.java:341-352) and the setting reads "manager / HR approval" (fe/pages/CompOffManagementPage.tsx, `requireCreditApproval`), but only a Super Admin can list or decide credits (ctl/CompOffController.java:33-40).
3. **My Team attention list mishandles leave cancellations.** The queue item's id is the cancellation's (svc/ApprovalCenterService.java:190-195), yet My Team always calls the ordinary leave approve/reject (fe/pages/MyTeamPage.tsx:191,199), without checking `leaveCancellation`. By reading, the action will fail, and the row looks like a normal leave request. Not run.
4. **"Detect eligible days from attendance" usually fails with the dates it first shows.** The default range starts on the 1st of the month two months back (fe/pages/CompOffManagementPage.tsx, CreditsTab), normally over the 62-day limit (svc/CompOffService.java:86,119).
5. Employees have no screen for Comp-Off credits, expiry dates or history; only the balance in the request form.
6. Optional holiday allowance panel says "per calendar year" (fe/pages/HolidaysPage.tsx:422); it is counted per leave year (svc/OptionalHolidayService.java:245).
7. Comp-Off rules help text says a full-day minimum earns 1 day; the code awards multiples (svc/CompOffService.java:265).
8. The approver is not told when an employee takes back a cancellation (svc/LeaveCancellationService.java:183-195) or edits a single-level pending request.
9. Menu labels "Team Leave & Holidays" and "Leave Administration" open a page with no team or organisation leave.
10. Comp-Off expiry runs from the credit date, and time spent waiting for approval uses it up.
11. Employees with no Comp-Off credit are missing from the adjustment list, so a first credit cannot be added by hand (stated on the screen itself).
12. Leave History shows the original approver under "Approved by" on Cancelled rows (fe/pages/LeavePage.tsx, decision cell).

### Not verified

- Nothing was run; every statement comes from reading code. No database was read, so the live Comp-Off policy, plan limits, approval levels and reminder dates are unknown. Units call them organisation settings and mark defaults as defaults.
- Role grants come from migrations and the catalogue. A role edited in the live system may differ.
- Whether overtime calculation for a day whose Comp-Off choice is still pending behaves sensibly under the "Both" policy (overtime area).
- Email content for year-end notices, and whether email is switched on in each environment.
- The exact list of types counted by the Approval Center live-data summary.
- Penalty amounts after back-dated leave (attendance area): only that they are re-evaluated on approval.

## 05. Leave administration

Paths are shortened. `svc/` = `backend/src/main/java/com/nforce/onehr/service/`, `ctl/` = `.../controller/`,
`ui/` = `frontend/src/`, `kb/` = `backend/src/main/resources/ai-knowledge/`, `mig/` = `backend/src/main/resources/db/migration/`.
`actions/leave.yaml` was rewritten by auditor 04 while this audit ran. Rows marked **(HEAD)** judge the committed text

### Claims checked

| knowledgeId | claim (short) | verdict | evidence | what is true |
|---|---|---|---|---|
| action.leave.apply (HEAD L41) | Leave types are configured by an HR Admin under Organization Masters | outdated | ui/pages/OrgSetupPage.tsx L95-98, L257-265, L1773; ctl/LeaveConfigController L64-88 | HR Admin or Super Admin, on Organization Structure > Leave > Leave Types. Fixed in the rewrite. |
| action.leave.check-balance (HEAD L130) | HR sets one yearly quota per type | outdated | svc/LeavePlanService L1023-1069 | Days are set per leave plan and version, so two employees can have different quotas. Fixed in substance. |
| action.leave.check-balance (HEAD L130-140) | Credited monthly, or all at once on 1 January | outdated | svc/LeaveAccrualService (run, L424); ui/pages/leave-config/LeavePlansArea.tsx | Monthly, quarterly, half-yearly or all at once, at the start or end of the period; the leave year may start in any month. Fixed. |
| action.leave.check-balance (HEAD L139-140) | Mid-year joiner counts the joining month, rounded to half a day | outdated | svc/LeavePlanService L843-873 | Joining and exit month treatment and rounding are plan settings. Fixed (no longer states a rule). |
| action.leave.check-balance (HEAD L150) | Leave year is January to December | outdated | svc/LeaveYearSettingsService; svc/LeaveYearCalendar label() | Default only. Fixed. |
| action.leave.check-balance (HEAD ~L160) | HR sets a carry-forward maximum | outdated | svc/LeavePlanService L1255-1271; svc/LeaveYearEndWizardService L248 | Set per plan as days or percent, optional expiry, optional encashment, and nothing moves until someone confirms the year-end. Not repeated in the rewrite; covered by action.leave-admin.year-end and carry-forward-settings. |
| action.leave.cancel (HEAD L6, L89) | No cancel or withdraw action for leave | wrong | svc/LeaveCancellationService L129-145; ui/components/leave/CancelLeaveDialog.tsx | Pending leave can be withdrawn, approved leave cancelled, and HR can cancel for an employee. Fixed. |
| action.leave.approve (HEAD L194-197) | HR/Super Admin can approve anyone; Super Admin's own leave excepted | correct, incomplete | svc/LeaveApprovalChainService L303, L361; svc/LeaveService L399, L534 | True. Multi-level rules were missing. Fixed. |
| action.leave.holidays (HEAD L233) | HR Admins maintain the holiday list | incomplete | mig V225 L212-220 | HR Admins and Super Admins. Fixed. |
| action.leave.manage-holidays (rewrite) | Steps, rules and allowance for holidays | correct | svc/HolidayService L44-120; svc/OptionalHolidayService L195-219 | Agrees with my units but **duplicates** action.leave-admin.holidays and optional-holidays. Keep one set; see section 3. |
| action.leave.approval-levels (rewrite) | "With levels, each one has a time limit set by your organisation" | partly wrong | svc/ApprovalRuleService L478, L534 | The time limit (SLA) is optional per level. A level without one waits until somebody decides. |
| action.leave.team-view (rewrite L1050-1051) | Balances are under Organization Structure "(Organization Masters for a Super Admin)" | wrong label | ui/lib/access.ts L83, L89-90 | A Super Admin's sidebar also says Organization Structure. |
| module.administration | "Administration is split between two roles" | outdated | ctl/LeaveConfigController; mig V310 L185-190; ui/lib/access.ts L89-105 | Access follows permissions. Both roles have the same organisation page and the same leave configuration. |
| module.administration | Super Admins have Organization Masters, HR Admins Organization Structure | outdated | ui/lib/access.ts L83, L90 | One page; the sidebar always shows Organization Structure. |
| module.administration | Contents: business units ... attendance rules | incomplete | ui/pages/OrgSetupPage.tsx L95-98, L1301-1305 | Omits Leave, Document Types and Penalization Policy. |
| module.administration | Entries are deactivated rather than deleted | correct for leave types | svc/LeaveTypeService L165 | A used leave type cannot be deleted; an unused one can. |
| data.org.structure unit (kb/data/live-data.yaml L764-780) | HR Admins and Super Admins can ask about leave types | correct | same file | - |
| same | HR Admins maintain these on Organization Structure; Super Admins on Organization Masters | outdated | ui/lib/access.ts L83, L90 | Both use Organization Structure; leave types are on its Leave tab. |
| data.org.leave | HR/Super Admin can ask who is on approved leave today and in the next two weeks | correct | ui/pages/DashboardPage.tsx L579, L649 | - |
| data.self.holidays | Holidays are per location | correct | svc/HolidayService L44, L53 | Optional holidays are only the person's own once taken. |
| role definitions (kb/roles/role-definitions.yaml L34-38) | Super Admin has "Organization Masters" and organisation-wide Leave | incomplete | mig V310 L185-190 | Super Admin can also configure leave and holidays. HR Admin's list omits leave configuration. |
| role.who-approves (L61-65) | Leave is approved by the reporting manager or any HR/Super Admin | incomplete | svc/LeaveApprovalChainService L303, L361 | Correct default; Workflow Studio rules can add up to 5 levels. |
| foundation.onehr overview (L33-36) | Administration = User Management, Organization Masters | outdated | ui/lib/nav.config.ts L202, L205 | Organization Structure is in the People group. Workflow Studio is in Administration. |
| foundation.onehr.access-denied (kb/foundations/onehr-overview.yaml L127-129) | Organization Masters is Super Admin only | wrong | mig V225, V310 L185-190; ui/pages/OrgSetupPage.tsx L257-265 | HR Admins open the same page as Organization Structure and can configure leave there. |
| registry leave, HR_ADMIN (L70) | Leave types, balances and everyone's requests are on this page | wrong | ui/pages/LeavePage.tsx (listMine); ui/pages/DashboardPage.tsx L579; ui/pages/ReportsPage.tsx L316-418 | The Leave tab shows the admin's own leave. Only the Holidays tab is administrative. |
| registry leave, SUPER_ADMIN (L59-62) | Label "Leave & Holidays"; view the holiday calendar | wrong | ui/lib/access.ts L71-72; mig V225 L212-220 | The sidebar shows Leave Administration, and Super Admins manage holidays here. |
| registry organization (L387) | Business units ... weekly-off policies | incomplete | ui/pages/OrgSetupPage.tsx L1301-1305, L1773 | Leave configuration and other tabs missing. |
| registry masters (L437) | Same list plus attendance rules | incomplete | same | Same omission. It is also not in anyone's sidebar. |
| registry workflows (L473) | "Currently Expense-only; Leave ... not yet supported" | wrong | svc/ApprovalRuleService L69, L480-540; ui/pages/WorkflowStudioPage.tsx; mig V332 | LEAVE rules with up to 5 levels and SLAs are supported. |

### App bugs found (since fixed, see Follow-up)

2. The optional holiday allowance is described as "per calendar year" on screen but is counted per leave year (HolidaysPage.tsx L422; OptionalHolidayService L159, L213).
3. The plan message "Rules can't take effect before 1 Jan ..." assumes a January leave year (LeavePlanService L528).
4. The Balances hint says monthly-credited staff may apply for the whole year's days in advance (LeaveConfigSection ~L728). It is limited by the plan's "Below zero up to", and the hint names only two crediting patterns.
5. Adding, changing or deleting a holiday writes no audit entry and notifies nobody (HolidayService L44-120), although it changes leave counts.
6. The Leave Configuration "Edit" permission is described as adjusting an individual balance (permission-catalogue.yml L195). In the UI it only covers opening balances; adjusting needs Leave Administration Adjust. The PATCH balance endpoint (LeaveConfigController L275) has no screen but still accepts Edit.
7. The failed-job alert says "Run now under Organization Masters > Leave" (LeaveJobMonitor L69-79). The button is "Run crediting now" and the page is Organization Structure. The expiry job sends the same text, though its button is "Apply expiries now".
8. People who manage holidays do not see the "optional holidays you can take" section (HolidaysPage.tsx L694), so they must request theirs from the leave form.
9. Year-end notices use a bare year ("Your 2026 leave year-end") even when the leave year spans two years.
10. The catalogue describes Workflow Studio as covering expense and payroll only (permission-catalogue.yml), although it covers leave.

### Not verified

- Nothing was run: no database, server, screen or test. Everything here comes from reading code.
- Live settings: actual plans, leave year, fences on Super Admins, Workflow Studio rules, the rollback-days value and the year-end notice settings can differ from the code defaults quoted.
- Whether emails are delivered.
- The HR Revert action for leave (mig V347): only its default permission was checked, not the flow. No unit describes it.
- Comp-off administration, left to its own auditor.
- Line numbers marked "~" are approximate. Other agents were editing knowledge files at the same time, so their line numbers may move.

## 06. Payroll

Path shorthand: `svc/` = backend/src/main/java/com/nforce/onehr/service/, `ctl/` = .../controller/, `ui/` = frontend/src/pages/payroll/,
`kb/` = backend/src/main/resources/ai-knowledge/, `mig/` = backend/src/main/resources/db/migration/,
`cat` = backend/src/main/resources/permission-catalogue.yml.
mig/V275 removed both payroll permissions from HR Admin and no later migration gives them back.

### Claims checked

| knowledgeId | claim (short) | verdict | evidence | what is true |
|---|---|---|---|---|
| registry `payroll-runs` (kb/pages/registry.yaml:112) | "submit, approve and disburse" a run | **wrong** | svc/PayrollRunService.java:224 (open), 263 (process), 425 (lock), 482 (unlock) | A run goes OPEN, PROCESSED, LOCKED. No submit, approval or disburse step. Payment is recorded with Mark as paid after locking. |
| registry `payroll-runs` | "roll back a run or a single employee's payslip" | **outdated** | svc/PayrollRunService.java:482-505, 937-973 | Unlock returns a locked run to Processed (reason needed; blocked when a later month is locked). The single-person action is a recalculation, not a return to an earlier version. |
| registry `payroll-runs` | review Leave Applied / No Attendance, override LOP, ad-hoc items, holds | correct, incomplete | ui/payrollSteps.ts; svc/SalaryHoldService.java:42-108 | Also Leave Debts, joiners and leavers, bonus, arrears, statutory override, pay register, payslip release, payments, cost report. |
| registry `payroll-setup` (:121) | Create structures and assign CTC | **outdated** (incomplete) | ui/PayrollSetupPage.tsx:23-29 | Seven tabs: Salary Components, Salary Structures, Pay Groups, Employee Compensation, Recurring Payments, Filing Details, Payslip Settings. |
| registry `statutory-compliance` (:165) | Version-dated PF, ESI, PT rules by country | correct | svc/StatutoryRuleService.java:46-114; svc/StatutoryDeductionService.java:76-208 | "slab config" is technical wording. |
| registry `payroll-reports` (:174) | Two reports | **outdated** | ui/PayrollReportsPage.tsx:269-271 | Five reports, on screen only, no download. |
| registry `payroll-lop-reversal` (:183) | Raising a request reverses the days "in payroll" | **misleading** | svc/LopReversalService.java:193-219, 222-236 | Needs a second person to decide. Approving or marking processed pays nothing; the amount must be added as an ad-hoc payment. |
| registry, all five pages | roles HR_ADMIN and SUPER_ADMIN | misleading, harmless | see "Who sees Payroll" above | Super Admin only by default. The permission gate keeps navigation safe. |
| registry `overtime-management` (:139) | Check OT included in a payroll run | correct | svc/PayrollRunService.java:1087-1114 | Approved overtime is paid through the run. |
| module.assets-expenses (kb/modules/overview.yaml:41-44) | Always two approval stages, "after which it is marked paid" | **outdated** | svc/ExpenseService.java:253-263, 449-465; svc/PayrollClaimService.java:43-63 | The final stage is skipped when the claim does not require it. Claims are not added to a normal payslip automatically (a leaver's settlement can include them). Mark as Paid is a separate manual step. |
| role unit on approvals (kb/roles/role-definitions.yaml:73-74) | "Two stages", then payroll clearance | partly wrong | same as above | Second stage only where the claim requires it. |
| HR service request unit (kb/workflows/requests-and-approvals.yaml:108) | "Payroll" is a topic | correct | mig/V92:21 | Label shown on screen not checked live. |
| leave units (kb/actions/leave.yaml:369-370, 425-426, 537-538) | Uncovered days settled in payroll; cancelled unpaid leave in a locked month returns as arrears | correct | svc/LeaveDebtService.java:132-232; svc/LeaveCancellationService.java:580-593 | As stated, but see bug 1. |
| leave-admin units (kb/actions/leave-admin.yaml:619-623, 1004-1005) | Mark LOP or Waive, then process again; arrears on cancelled unpaid leave | correct | svc/LeaveDebtService.java:173-232 | As stated. |
| finances units (kb/actions/finances.yaml:204-206, 598-599) | Payslip visible after lock and release; salary changed in Payroll Setup | correct | svc/PayslipService.java:69, 214-217 | As stated. |
| assets-expenses units (kb/actions/assets-expenses.yaml:216, 607) | Claims are not added to payslips | correct | svc/PayrollClaimService.java:43-63 | As stated. |
| kb/data/live-data.yaml, foundations | no payroll claims | n/a | searched for payroll and payslip | Nothing to correct. |

The other actions files are being written by other auditors. Only the payroll statements quoted above were checked, not their other content.

### App bugs found (since fixed, see Follow-up)

Pay can be wrong:
1. **Arrears are lost when a month is processed twice.** The first processing marks arrears APPLIED (svc/PayrollRunService.java:1210). Payslips are rebuilt on the next processing, or on Recalculate for one person, but only PENDING arrears are read (svc/ArrearsService.java:62-64) and nothing sets them back to PENDING.
2. **A No Attendance day marked as LOP after processing is not deducted until payroll is processed again.** Processing again uses the decision, then puts the item back to pending (svc/PayrollRunReviewService.java:70-100), so it has to be decided a second time. Locking does not warn when a decision has not reached the payslip.
3. **LOP reversals and released holds create no arrears**, although the app says so (ui/payrollSteps.ts:16, 53; svc/LopReversalService.java:222-236; svc/SalaryHoldService.java:42-108). The one route that creates LOP arrears, an override on a locked cycle (svc/PayrollLopCalculationService.java:195-214), has its button hidden once the run is locked.
4. **ESI boundary differs.** At exactly the wage ceiling the employee share stops but the employer share applies (svc/StatutoryDeductionService.java:128 `>=` versus 196 `<=`). The employer ESI rate cannot be entered on screen, and revising a rule there drops an existing one (ui/StatutoryRulesTab.tsx:128-131).
5. **Processing takes every employee with compensation, not only the run's pay group** (svc/PayrollRunService.java:288). Matters when there is more than one pay group.
6. **Import Financial Info switches PF and ESI off** when they are left out, although it says anything left out is unchanged (svc/EmployeeFinancialDetailsService.java:142, 146).
7. The bank transfer file silently leaves out people without bank details (svc/PayrollOutcomeService.java).
8. Reprocessing after an unlock loses the released and paid flags.
9. Possibly intended: a mid-cycle raise is paid for the whole month; unpaid leave is counted entirely in the cycle where it starts (svc/PayrollLopCalculationService.java:247-252); a structure's balancing component can go negative without a warning.

Security and audit:
10. With password protection on, the payslip PDF is still unprotected when the employee has no PAN on file (svc/PayslipService.java:224).
11. Recalculate payslip demands a reason, but the reason is not stored.

Misleading screens:
12. The run FAQ says only Leave Applied and No Attendance block locking; Leave Debts does too, and Needs Attention does not list it.
13. The No Attendance text says "Deduct them from a leave balance"; the action only records it for payroll.
14. Old wording: "Rollback This Employee's Payslip", "generate the draft first", "Approved or Disbursed" (ui/CostReportTab.tsx:51; svc/PayrollCostReportService.java:78), and the Payroll Reports FAQ (ui/PayrollReportsPage.tsx:271-272: only one export, no settlement data).
15. Statutory rules show one row per type, so a second country's rule is hidden, and its history is labelled as matching no location (ui/StatutoryRulesTab.tsx:276, 308-317). The missing-rule check ignores employees with no location.
16. A deactivated pay group still appears in selectors (ui/EmployeeCompensationTab.tsx:106), contrary to the FAQ. Cycle days can be edited while a month is open.
17. The permission catalogue's Payroll text is out of date (cat:234-240: "there is no payroll page yet", "Not yet configurable on custom roles"; mig/V346:163 made it configurable).

### Not verified

- Nothing was run: no server, database or browser. Bugs above are from code reading.
- The shared database's real grants, protected-permission settings and salary component names. The YAML says "by default".
- Whether the bank accepts the file's layout. The YAML does not claim it.
- Whether emails are actually delivered.
- Exact labels on Organization Structure > Locations, and the Payroll topic label on the HR request form.

## 07. Finances, assets, expenses

Paths: FE = `frontend/src`, SVC = `backend/src/main/java/com/nforce/onehr/service`, MIG = `backend/src/main/resources/db/migration`,
KB = `backend/src/main/resources/ai-knowledge`. Method: static code reading only (nothing was run except the YAML check).

### Claims checked

| knowledgeId | claim (short) | verdict | evidence | what is true |
|---|---|---|---|---|
| module.assets-expenses | One page covers assets assigned to you and claims you submitted (audience includes MANAGER, HR, ADMIN) | wrong for managers/HR/admins | FE/lib/permissions.ts:153-158; FE/pages/AssetsExpensesPage.tsx:1287-1306; FE/pages/profile/tabs/AssetsTab.tsx:87-90 | Each person gets exactly one view: employee, manager (team, read-only) or HR administration. Managers, HR Admins and Super Admins have no own-items view |
| module.assets-expenses | Asset request PENDING, APPROVED, FULFILLED or REJECTED | outdated | SVC/AssetService.java:117-122, 164, 186, 446; AssetsTab.tsx:213-216 | Also WITHDRAWN, by the employee, only from My Profile > Assets, only while PENDING |
| module.assets-expenses | Two approval stages, manager then final approver | wrong as an absolute | SVC/ApprovalRuleEvaluationService.java (evaluate, legacyDefault); SVC/ExpenseService.java:240-262, 352-387 | Default is two. With an active rule, matching claims follow its stages (can be more than two) and non-matching claims are cleared by the manager alone |
| module.assets-expenses | "after which it is marked paid" | incomplete | ExpenseService.java:449-460; SVC/PayrollClaimService.java:43 | A separate manual step. Cleared claims are not put on a payslip automatically |
| module.assets-expenses | Tracked here, not in Requests | correct | ApprovalCenterService/MyRequests types; AssetsExpensesPage.tsx:136-138 | - |
| module.assets-expenses | "Managers additionally see their direct reports' ... awaiting their decision" | wrong | AssetsExpensesPage.tsx:534-536, 1298 | Managers see only the team view, not "additionally"; it lists all statuses and is read-only. Decisions are in the Approval Center or My Team |
| registry assets (EMPLOYEE, HR_ADMIN, SUPER_ADMIN) | "Company assets assigned to you and expense claims you have submitted..." | wrong for HR_ADMIN and SUPER_ADMIN | AssetsExpensesPage.tsx:781-784, 1290 | They get Asset Inventory, Asset Requests, Expense Categories, Payroll-Ready Claims |
| registry assets (MANAGER) | "Your own assets and expense claims, plus your direct reports'... awaiting your approval" | wrong | AssetsExpensesPage.tsx:534-536, 1289, 1298 | Team only, read-only, all statuses |
| registry myfinances | Three tabs, bank details read-only with Request change, own data for every role | correct | FE/pages/MyFinancesPage.tsx:26-40; SVC/MyFinancesService.java:98 | - |
| registry finances | Roles HR_ADMIN, SUPER_ADMIN; "Super Admin view" | correct, with the permission filter | permission-catalogue.yml:338-339; FinanceAdminController.java:26; MIG V306:17, V275 | By default only Super Admin holds it. Description omits previous income approval, late declaration approval and tax settings |
| registry payroll-runs / payroll-setup | Mentions no expenses | correct (not my area) | FE/pages/payroll/SalaryComponentClaimTab.tsx:8-14 | The payroll step lists cleared claims read-only |
| registry workflows | "Currently Expense-only; Leave ... not yet supported" | wrong | SVC/ApprovalRuleService.java:56-64 | Expense, Payroll Run and Leave rules are supported |
| registry approvals | List of types | outdated | SVC/ApprovalCenterService.java:320; FE/pages/ApprovalsPage.tsx:158 | Profile changes (bank and ID) and Comp-Off are missing |
| registry profile | Personal details, contact information, photo | incomplete | FE/pages/profile/tabs/ProfileTab.tsx:157; AssetsTab.tsx:136-138 | Also Identity & Statutory (bank, PAN) and an Assets tab |
| registry my-team | No expense mention | incomplete | FE/pages/MyTeamPage.tsx:188-204, 284 | Managers can also approve or reject leave, regularization, expense and asset requests there |
| workflow.approval-center | "no other page issues them" | wrong | MyTeamPage.tsx:188-204 | My Team issues approve and reject too |
| workflow.approval-center | "Eight kinds" | outdated | ApprovalsPage.tsx:143-159; ApprovalCenterService.java:320 | Also profile changes (Sensitive Employee Data approvers) and Comp-Off |
| workflow.approval-center | "Expense claims are the one type with two stages" | wrong | ApprovalRuleService.java:56-64; ApprovalsPage.tsx (Level n of m) | Leave can have levels too; expenses can have one, two or more |
| workflow.approval-center | Managers see manager stage only; HR/SA both, tagged | correct | ApprovalCenterService.java:88-113 | A custom-role final approver sees only claims at their stage |
| workflow.my-requests | Assets and expenses are not in Requests | correct | ApprovalCenterService vs My Requests; AssetsExpensesPage.tsx:136-138 | - |
| workflow.my-requests | To change a pending request, ask the approver to reject it | wrong for assets, correct for expenses | AssetService.java:117-122 | A pending asset request can be withdrawn from My Profile > Assets |
| role.who-approves | "Expense claims. Two stages..." | incomplete | as above | One, two or more stages by rule. Final approver must differ from the manager-stage decider (ExpenseService.java:594) |
| role.who-approves | Asset requests: manager for own reports, HR/SA all | correct | AssetService.java:138-186; MIG V242 | One stage |
| role.who-approves | Never decide your own; never decide twice | correct for assets and expenses | ExpenseService.java:660; requireClaimInStatus | A cleared claim can be reverted by a holder of the revert permission |
| role.who-approves | (missing) bank and ID changes | gap | SVC/ProfileChangeRequestService.java:100-145; MIG V296 | Sensitive Employee Data approvers, by default HR Admin and Super Admin |
| role.overview | Super Admin: "Assets" organisation-wide; managers "Everything an Employee has, plus" | second part wrong for assets and expenses | permissions.ts:153-158 | Managers lose the employee self-service view of assets and expenses |
| role.overview | "Finance" role code has no interface | not re-verified here (roles area) | - | Employee Finances is opened by permission, not by the Finance role code |
| foundation.onehr.what-it-is | Module list has no Finance group | outdated | FE/lib/nav.config.ts:52, 211 | Sidebar has a Finance group: My Finances for everyone, Employee Finances for permission holders |
| data.self.assets | Own assigned assets with tag, category, model, condition, acknowledged | correct; "as listed under your assets on Assets & Expenses" wrong for managers/HR/SA | ai/data/AssetDataProviders.java (MyAssetAssignments); permissions.ts:153-158 | Their page does not list own assets |
| data.team.expenses | Reports' claims at any stage, "Team tab" | mostly correct | AssetsExpensesPage.tsx:534-536 | There is no "Team tab": the tab is Team Expense Claims, only in the manager view |
| data.team.assets | "Team tab" | same | same | Tabs are Team Assets and Team Asset Requests |
| data.org.assets | Totals, assigned, available, overdue, awaiting fulfilment | correct, "overdue" misleading | AssetService.java:538-548 (findOverdueAssignments) | Overdue = still assigned to someone no longer active. There is no due date |
| data.* approval counts (live-data ~line 377) | Types listed, "same total as the Approval Center" | incomplete | ApprovalCenterService.java:320; ai/data/ApprovalSummaryProvider.java:98 | Profile change is not in the listed types |
| action.leave.* line 137 | "uncovered days are reviewed in payroll" | not my area | - | - |

There was no existing unit about pay, payslips, tax, bank details or the finance console.

### App bugs found (since fixed, see Follow-up)

1. **Managers, HR Admins and Super Admins cannot submit or see their own expense claims, request or acknowledge an asset, or withdraw a request.** One view per person (permissions.ts:153-158); the Submit Expense and Request Asset forms are used only in the employee view. The backend allows it. Super Admins are also excluded from the asset assignee list (AssetsExpensesPage.tsx:1090).
2. Expense category "Set to 0 to never require a receipt." and the table text "Not required" are the opposite of the behaviour: the check is amount > threshold, so 0 means always (AssetsExpensesPage.tsx:936, 1269; ExpenseService.java:98-103).
3. Category Daily Limit and Second Approval Above are stored and displayed but never enforced (ExpenseService.java:64-65, 78-79 and 685-686 are the only uses).
4. The one-year age limit on expense dates is only in the form; it refers to a backend constant that does not exist (AssetsExpensesPage.tsx:57, 406).
5. An asset returned as damaged is stuck In Repair; no screen action makes it available again. Assets cannot be edited after creation. Retire has no confirmation.
6. Reassigning an asset does not notify the new holder (AssetService.java:317-345), although assigning does (309).
7. PAN and account holder name are saved without approval while bank account, IFSC and IDs need it (ProfileService.java:276-278).
8. Account holder: My Finances shows the employee's full name as Name on Account, not the stored account holder name; PF Number and Branch are always N/A (MyFinancesSummaryCards.tsx:43-65).
9. The finance Audit Log leaves out tax settings changes, declaration approvals, admin-set regimes and unmasked views, although the page says every change is logged (TaxConfigService.java:30-33 against TaxSettingsService.java:68, TaxDeclarationService.java:325, MyTaxProfileService.java:91).
10. The pending tax items notification links to `/finance-admin`, which is not a route (TaxReminderScheduler.java:61; App.tsx:262).
11. A custom role with only the Employee Finances permission can open the page, but bank details and the missing list fail, because they need Payroll permissions (EmployeeFinancialDetailsController.java:29-48).
12. The declaration window card can say "Open from the 1st to the 22nd of each month", with the 22 hard-coded, but nothing enforces it; the cut-off day is configurable and only decides the month an entry counts from (MyTaxPanels.tsx:36; TaxDeclarationService.java:97-112).
13. When proofs are not required, the server accepts uploads after the proof window but the screen hides Upload proof (TaxDeclarationService.java:343; MyTaxPanels.tsx canProve). No tax effect: declared amounts then count without proof.
14. The partners card says employees see no partner tabs until one is added; the tabs are always shown (FinanceAdminPage.tsx:459; MyFinancesPage.tsx:39-40).
15. The comment given when a late declaration is rejected is not shown to the employee; only proof review comments are (TaxDeclarationService.java overview reads review_comment, decideApproval writes approval_comment).
16. Submitting previous income notifies nobody, and approval does not notify the employee.
17. The missing PAN message for Form 130 points to "Identity Information", where the PAN number cannot be entered (TaxFormsService.java:69).
18. The rejection notice at the final stage always says "rejected by HR", also for a Super Admin or custom approver (ExpenseService.java:417-420). Final approvers get no notice of a waiting claim.
19. An approved asset request can never be cancelled or rejected if it is no longer needed.
20. An active amount rule silently removes the second approval from all claims below it (ApprovalRuleEvaluationService.evaluate). By design, but easy to misconfigure; documented in action.expense.amount-rules.

### Not verified

- Nothing was run: all statements come from reading code, not from the running app or the shared database. Current settings (windows, category limits, active rule, role grants changed after migration) are described only as defaults.
- How payroll itself deducts income tax (TDS). The units only describe what the Income Tax page shows and avoid saying that payroll applies the estimate exactly.
- Whether expense and payroll permissions are currently fenced for Super Admins in production. The units say an Account Owner can restrict them.
- Real sign-in lifetime of former employees; the unit only says what they see if they still have a sign-in.
- The exact set of roles behind "Finance", "Leadership" and "Delivery" codes (roles area).

## 08. Exit, allocations, bench, skills and talent

Abbreviations: B = backend/src/main/java/com/nforce/onehr, F = frontend/src, M = backend/src/main/resources/db/migration,
C = backend/src/main/resources/permission-catalogue.yml, K = backend/src/main/resources/ai-knowledge.

### Claims checked

| knowledgeId / entry | claim (short) | verdict | evidence | what is true |
|---|---|---|---|---|
| registry exit (K/pages/registry.yaml:150-156) | resign, track LWD and clearance; managers review; HR approves LWD, initiates, sets notice | correct but incomplete | F/pages/exit/*, B/service/Exit*.java | Also clearance tasks for department owners, exit interview, F&F, letters, dashboard/attrition, former-employee access |
| registry allocations (:389-396) roles | HR_ADMIN only | WRONG | C:327 needs project_allocations:CREATE:TEAM; M/V248:9 grants it to MANAGER; V241 to SUPER_ADMIN | Managers, HR Admin and Super Admin all have the page |
| registry allocations description | allocate employees with % and dates | incomplete | F/pages/ProjectAllocationsPage.tsx:215-216 | Two tabs: Allocate and Projects |
| registry bench (:398-409) roles | MANAGER, HR_ADMIN | WRONG (Super Admin missing) | C:325; V225 bench grants to SUPER_ADMIN; F/lib/access.ts:97-104 (one menu for all, by permission) | Super Admin sees "Bench Management" |
| registry bench "Team Bench" | reason, days, last project of direct reports | correct | F/pages/bench/TeamBenchSection.tsx; BenchStatusController:67 | - |
| registry bench "Bench Management" | overview, filters, export, mark, settings incl. compensation bands | correct | F/pages/BenchPage.tsx:18-23, bench/SettingsSection.tsx:271-280 | Bands are still set here; only their place in the Roles & Permissions tree moved to Talent & Performance (V367) |
| registry bench-opportunities (:411-417) | post / interest / HR assigns, creates allocation, ends bench | correct | B/service/OpportunityService.java:70-190 | - |
| registry my-skills (:419-427) roles | EMPLOYEE, MANAGER only; comment "HR/SA excluded from sidebar" | WRONG / outdated | F/lib/access.ts:97-104; /my-skills not listed in C routes = baseline | Every signed-in user has My Skills in the menu |
| registry my-skills description | "Your skills picked from the managed list with a 1-5 self-rating" | WRONG by merging two features | F/pages/MySkillsPage.tsx renders SkillsCard + SkillRatingsCard + TeamSkillEndorsementsCard; B/service/EmployeeSkillService vs SkillService | Two separate lists: Skills & Expertise (master list + named level, can request new) and Skill ratings (bench taxonomy, 1-5, manager endorses) |
| registry performance (:519-533) | placeholder in sidebar for Employee/Manager | outdated | F/lib/access.ts:102 drops disabled items; App.tsx has no /performance route, `*` goes to Home | Not in the menu, not reachable. No reviews exist |
| registry comment :525 | HR variant is "Organization > Talent & Skills" | WRONG label | F/lib/nav.config.ts:104,202 | "Performance" under People > Organization |
| registry talent-performance (:535-542) | dashboard, search, directory + CSV, settings; entries read-only | correct | F/pages/talent/*.tsx | Note: search returns 20 rows at most; "Not Started" filter finds nobody (see bugs) |
| data.peers.team (K/data/live-data.yaml:338-356) title "Your project team" | peers = same reporting manager | correct content, misleading title | F/pages/profile/tabs/MyAllocationsCard.tsx is the real project data | "Project team" collides with project allocations; the title should say "Your team (same manager)" or add one sentence |
| module.documents-policies synonym "certificates" (K/modules/overview.yaml:58) | certificates belong to documents | misleading | F/pages/profile/tabs/GrowthTab.tsx:369-377 | Professional certificates are on Profile > Skills; only certificate FILES (degrees) go to Documents. Remove the synonym |
| eval emp.nav.performance why | "performance is visible in the sidebar but is a placeholder" | outdated | as above | expectation (navigation none) still right; the reason text is wrong |
| roles/role-definitions, foundations, workflows, actions/* | (no statement about exit, allocations, bench or skills) | nothing to correct | grep | Workflows file does not mention exit or skill requests; both now have their own units |

### App bugs found (since fixed, see Follow-up)

Data loss or wrong result
1. Talent Search returns only the first 20 matches: TalentSearchRequest.java:39-40 defaults page 0/size 20, F SearchTab.tsx sends neither and shows "N matching employees" from that page.
2. Talent Search "Not Started" never matches: SearchTab.tsx option value "Not Started", stored status is "Planned" (EmployeeLearningEntryRequest), TalentSearchService compares raw.
3. Editing a learning entry clears its "skills developed": LearningEntryModal.tsx payload omits skillsDeveloped, service sets it from the request.
4. Assigning an opportunity to someone who would exceed 100% fails with the unrelated "A close-out reason is required..." because allocate() returns no saved id (OpportunityService:165-167, BenchStatusService:134). Rolls back.
5. Capacity total sums ended and future allocations (ProjectAllocationService toCapacityResponse).
6. No way on screen to edit, release or delete an allocation; the endpoint exists.
7. Exits whose clearance finishes after the last working day never become Completed (ExitAccessService:52,66,82-85).

Exit wording and exposure
8. MyExitView:112 treats only APPROVED as approved; at Clearance Completed it promises an immediate withdrawal but the server requires approval.
9. The employee can read the manager's comment, rehire eligibility and (through timeline notes) recovery, dues and net F&F amounts, although dues are deliberately hidden in the task list (F shared.tsx summary/timeline; ExitClearanceService:212; ExitFnfService:184). The full upward management line gets the same case data including personal email, phone and the resignation reason (ExitService:273-280, 899-915).
10. Shortfall days in the case header are one more than in the notice settlement (ExitService:898 vs ExitNoticeService).
11. "Recover" and "Buyout" behave identically.
12. Configured reason codes are never offered; Reason code is free text.
13. "Immediate effect" termination keeps access until 23:59 that day (ExitScheduler:44).
14. F&F and clearance buttons are shown to view-only holders and then refused.
15. /api/exit/org/dashboard has no UI caller (F/api/exit.ts:174 unused).

Smaller
16. Approving a skill request whose name already exists hits the unique constraint (generic conflict) rather than a clear message; also duplicated assertNotOwnRequest calls (SkillRequestService).
17. Requesters are not notified of skill-request decisions; benched employees are not notified of being benched or assigned; allocated employees are not notified.
18. Bench Settings/Overview tabs are offered on bench EDIT, but need CONFIGURE, Compensation Bands and Talent Management rights.
19. Page title "Bench Management" for managers whose menu says "Team Bench".
20. SkillModal request text says "you'll be able to add it ... once approved", but approval adds it automatically.
21. Two unrelated skill lists (skill master vs bench taxonomy) are not linked; SkillsCard matches opportunities by name only.

### Not verified

- Live grants and settings in the shared database (roles, notice days, buckets, checklists may differ from the seeds). Text says "by default" / "set by your organisation".
- Email delivery of exit notifications and letters, and how a former employee actually signs in after leaving.
- Rendered screens (no browser run). Menu grouping can flatten when only one item is in a group.
- Contents of the generated PDF letters.
- Figures produced by F&F for real salary structures; only the rules were read.
- Whether HR can correct the personal email on an exit case: no control was found; letters use the case's address, notifications the employee record's.

## 09. Administration, approvals, help, documents

Paths: BE = backend/src/main/java/com/nforce/onehr, FE = frontend/src, RES = backend/src/main/resources.

### Claims checked

| knowledgeId | claim | verdict | evidence | what is true |
|---|---|---|---|---|
| workflow.approval-center | "no other page issues them" | wrong | FE/pages/MyTeamPage.tsx 185-207; AttendancePage.tsx 7701-7708; ExitController 41-43; CompOffController 33-37 | My Team, Attendance, Exit, Comp-Off Management and Documents & Compliance also decide items |
| workflow.approval-center | "Eight kinds of request" | wrong | ApprovalCenterService 62-153 | Also Comp-Off leave, leave cancellations and bank/ID (profile) changes |
| workflow.approval-center | visibility depends on role | outdated | ApprovalGuards 31-46; permission-catalogue.yml routes | Depends on Approve permission at Team or Organization scope |
| workflow.approval-center | expense has two stages | outdated | ExpenseService 231-465, 543-662 | Default two; an active amount rule can skip or change stages |
| workflow.approval-center | HR Admin sees only assigned help content | correct (by default grants) | HelpContentService 747-785 | HR Admin holds help Approve at Team only |
| workflow.my-requests | sidebar name "Requests" | wrong | access.ts navLabel | "My Requests", or "HR Service Requests" with organisation-wide ticket view |
| workflow.my-requests | read-only, "you cannot act" | wrong | FE/pages/MyRequestsPage.tsx 626-683, 881-889 | Withdraw/Cancel for WFH and Partial Day; leave from the Leave page |
| workflow.my-requests | five types | wrong | MyRequestsPage 687 | Also Comp-Off |
| workflow.my-requests | assets and expenses not listed | correct | MyRequestsController 40-52 | Also not listed: profile changes, exit, tickets |
| workflow.helpdesk-ticket | "You can attach a file" when raising | wrong | FE/pages/HelpDeskPage.tsx raise form | Attach on a reply only (10 MB, AttachmentValidator) |
| workflow.helpdesk-ticket | "cannot be reopened once closed" | wrong | HelpdeskService 53, 314-388 | Owner can reopen within 7 days; goes to OPEN, rating cleared |
| workflow.helpdesk-ticket | number format | correct | HelpdeskService | HR-YYYY-NNNNNN |
| workflow.help-guidance | no audience = visible to everyone | outdated | HelpContentService publish; ReviewPublishModal | At least one audience is mandatory now |
| workflow.help-guidance | lifecycle, revision of published content | correct | HelpContentService 303-316 | - |
| role.overview | four fixed roles decide the sidebar | wrong | access.ts 105-113; RoleAdminService | Permission-driven; custom roles; several roles add up |
| role.overview | base Employee role held by everyone | outdated | permission-catalogue.yml | Employee is a baseline without permissions |
| role.who-approves | manager/HR/SA list | wrong/incomplete | see section 2 | Rewritten per type |
| foundation.onehr.what-it-is | module list | outdated | nav.config.ts 197-211 | Payroll, Finance, Exit, Comp-Off, Overtime, Bench, Skills, Governance and others were missing |
| foundation.onehr.what-it-is / navigation | roadmap placeholders appear in the sidebar | wrong | access.ts visibleNavItems | Placeholders are not shown |
| foundation.onehr.navigation | search covers pages and people | outdated | FE/components/Shell.tsx | Also documents, tickets, help articles, announcements |
| foundation.onehr.global-rules | nothing takes effect immediately | wrong | LeaveCancellationService 556; WfhPolicyDto 50 | Clock-ins, phone edits, auto-approved WFH and cancellations do |
| foundation.onehr.global-rules | a final decision cannot be re-decided | wrong | BE/service/revert/RevertService.java | Recall/Revert exists; by default nobody may use it |
| foundation.onehr.global-rules, module.audit | managers/HR see audit "within scope"; Super Admin sees the full trail | wrong | AuditQueryService 233-256 | Everyone sees only own actions; Super Admin additionally sees all access changes and reversals |
| foundation.onehr.access-denied | page shows "Access denied" | partly wrong | FE/components/AccessDenied.tsx; GlobalExceptionHandler 124-128 | Page says "No access"; "Access denied" is the action error |
| foundation.onehr.access-denied | role-only page list | outdated | permission-catalogue.yml routes | Permission-driven; fences are a further cause for Super Admins |
| module.administration | Super Admin has "Organization Masters", HR "Organization Structure" | wrong | access.ts NAV_SKIPPED | One page, Organization Structure, for both |
| module.documents-policies | every upload goes to HR | wrong | DocumentService upload | Only types marked Needs Verification |
| module.documents-policies | reminder as expiry approaches | partly wrong | DocumentService 485-500 | Created once, when the employee opens the page |
| module.documents-policies, data.self.policies | acknowledgment "cannot be undone" | partly wrong | PolicyService reset; PoliciesPage 595 | Employee cannot; HR can reset, and a new version asks again |
| data.self.notifications | notifications include announcements | wrong | AnnouncementService | Announcements send none |
| data.approvals.pending | type list, "Document Review" | wrong label | ApprovalSummaryProvider; ApprovalsPage | Screen says FAQs & Guides; Comp-Off is counted under Leave; Profile Change unlabelled |
| data.approvals.pending | HR/SA hold the whole organisation's | partly wrong | HelpContentService 747-785 | Permission-based; HR Admin sees only assigned help content |
| data.org.structure | Super Admins use Organization Masters | wrong | access.ts | Organization Structure |
| data.shared.announcements, data.self.tickets, data.org.ai-usage, data.org.documents, data.org.helpdesk | - | correct | BE/ai/data providers | Access is by permission |

### App bugs found (since fixed, see Follow-up)

1. Payroll-run rules cannot be created or previewed in Workflow Studio: the form always starts with a manager stage, which the server refuses (WorkflowStudioPage 69-72, 227, 250; ApprovalRuleService 93-103, 414-427).
2. My Team "Needs your attention" sends a leave cancellation to the ordinary leave approve/reject call (MyTeamPage 188-206; the filter at 3415 does not exclude cancellations; ApprovalsPage 126/146 handles them).
3. Document notifications link to /documents, which gives employees "No access" (DocumentService 282, 295, 380, 491).
4. The document expiry reminder is created once per document and only when the employee opens the page, so later thresholds never fire (DocumentService 485-500).
5. Announcement audience is not enforced: every published announcement is returned to everyone (AnnouncementRepository 14; AnnouncementService 33-37). A stored schedule date is never used. No notification is sent.
6. Editing another author's published help article creates a draft owned by the original author, so the editor cannot see it (HelpContentService 303-316).
7. Audit History's subtitle says "across the organization" but the list holds only the caller's own actions (AuditQueryService 233-256).
8. Replacing a policy attachment logs the new file name as the previous one (PolicyService 180-187).
9. Help desk: ticket statistics have no screen, priority is always Medium, the assign list includes people who cannot be assigned, and rating a closed ticket extends the 7-day reopen window.
10. ApprovalSummaryProvider 46-47: people who approve only assets, help content or profile changes are left out; Profile Change has no label; help content is called "Document Review".
11. Comp-off credit approval is gated on the Roles view permission (CompOffController 33-37), so HR Admins cannot do it.
12. A custom role used as an expense stage cannot open the Approval Center unless it also has an approve permission.
13. Shift rules say "Only a Super Admin can change this setting" although it is a permission.
14. Documents & Compliance has no view of rejected documents.

### Not verified

- Nothing was run. All findings come from reading code; no server, database or browser was used.
- Default grants are read from the catalogue and migrations. A live organisation may have changed them.
- Regularization still has a PARTIALLY APPROVED status and label; current approvals finish in one step, so I treat it as left over from older requests.
- Exact field labels in the location and shift forms were summarised, not copied one by one.
- SystemPromptTemplate lines about peers, averages and used days belong to other areas and were not checked.
