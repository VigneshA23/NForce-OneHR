# Probation Module — Gap Analysis, Phase 1 Delivery & Backlog

_Date: 2026-12-09 · Trigger: QA observation "no way to set an employee's probation period"_

## 1. What existed before

| Piece | State |
|---|---|
| `employees.probation_end_date`, `employees.confirmation_date` (V196) | Columns existed, **no screen or API ever wrote them** |
| Leave eligibility "Allowed during probation" (LV-06, V324) | Worked, but could never trigger: dates were always empty |
| Exit notice period during probation (`exit_settings.notice_days_probation`) | Same, never triggered |
| Profile → Job tab "Confirmation Date" | Read-only, always "Not set" |

## 2. Competitor research (summary)

| | Keka | greytHR | Darwinbox | Zoho People / BambooHR |
|---|---|---|---|---|
| Default length | Probation policies (duration, max extensions), assigned at onboarding | Default days/months, optionally by employee category; per-employee override in Joining Details | "Confirmation policies" | No native module (custom date field + alerts) |
| Reminders | Feedback form N days before the end date | Confirmation workflow auto-starts near the due date | Custom email notifications | Date-based alerts |
| Outcomes | Confirm / Extend / Terminate, auto-confirm option, bulk end | Confirm / Extend (reason mandatory, cap on extensions), 1–5 reviewer levels | Confirm / Extend | — |
| Letters | Auto-generated outcome letters | Confirmation letter templates | DOCX/HTML letter templates | — |
| Reports | — | "Confirmation due next month" widget, workflow monitor | — | Custom report |

Sources: help.keka.com (probation policy, extend, auto-confirmation and letter articles), greythr.com/help-admin (configure probation period, confirmation workflow), askdarwin.darwinbox.com (confirmation letter), help.zoho.com community, bamboohr custom fields.

## 3. Phase 1: delivered in this change

**Policy** (Onboarding → Probation → *Probation policy*; `probation_settings`, V355)
- On/off switch, default length in months, per-employment-type overrides (Full time / Part time / Contract / Intern; 0 = no probation).
- Reminder lead time (days), maximum number of extensions, auto-confirm when no decision is made.

**Capture at onboarding**: in the Add Employee wizard's Employment step
- A "Probation" section: an "Employee joins on probation" checkbox and an end date pre-filled from the policy (joining date + N months − 1 day). HR can change the date, and "Use policy default" puts it back.
- The backend applies the same default when the wizard sends no date (`ProbationService#applyOnCreate`), on both create endpoints.

**Profile**: Job tab, new Probation card
- Shows: a status pill, probation start and end, confirmation date, extensions, and days remaining or overdue.
- HR (`employees:EDIT:ALL`) can:
  - **Confirm** the employee, with an effective date.
  - **Extend** probation, with a mandatory reason; the policy cap applies.
  - **Change the end date**, put an employee on probation, or remove probation.
- A history timeline records each change: who made it, when, and the note.
- The employee sees their own status, read-only.

**HR list**: Onboarding → Probation tab (`employees:VIEW:ALL`)
- KPI tiles: on probation, ending in 30 days, confirmation pending, confirmed in the last 30 days, no probation on file.
- Filter tabs, search, and a Review button that opens the employee's Job tab.

**Automation**: `ProbationScheduler`, daily at 07:30
- "Probation ending soon" goes to the manager and HR, N days before the end date.
- After the end date passes with no decision: a "confirmation pending" notice, or automatic confirmation from end date + 1 if the policy allows it.
- Each notice is sent once per end date, so an extension re-arms the reminders.

**Other changes**
- Changing the joining date moves a probation end date that still equals the policy default; a date set by hand or extended is left alone.
- Every change is written to the audit log (`PROBATION_*` actions) and `probation_events`. The employee and manager are notified when probation is set, extended or confirmed.
- Statuses: `NOT_APPLICABLE`, `ON_PROBATION`, `EXTENDED`, `OVERDUE` (shown as "Confirmation pending"), `CONFIRMED`. They read the dates exactly as leave eligibility and exit already do.

**Existing employees**: no back-fill. They appear under "No probation on file", and HR sets them one by one from the profile.

## 4. Backlog (Phase 2+)

| # | Story | Priority |
|---|---|---|
| P-01 | Manager probation review form (rating, comments, recommendation: Confirm / Extend / Terminate), triggered by the reminder; HR approves | Must |
| P-02 | Confirmation and extension letters generated from a template into Documents | Must |
| P-03 | Bulk confirm / bulk set probation (CSV import for existing employees) | Should |
| P-04 | "Terminate during probation" outcome that opens an Exit case of type TERMINATION with the probation notice period | Should |
| P-05 | Excel export of the probation list; "Probation ending this month" tile on the HR dashboard | Should |
| P-06 | Employee self-review and milestone reviews (30/60/90 days) | Could |
| P-07 | Multi-level confirmation approval chain (Workflow Studio) | Could |
| P-08 | Probation policy by department / grade / location (beyond employment type) | Could |
