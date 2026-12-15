# Leave Plans and Leave Flow (LV-01 to LV-15)

Jira: ONEHR-886 to ONEHR-893 (LV-01 to LV-07); LV-08 onwards as listed per section

---

**Test users used below**
- **HR Admin**: has Leave Configuration and leave-approval rights for everyone.
- **Super Admin**: needed for Workflow Studio (LV-12).
- **Manager M**: reporting manager of Employee A.
- **Employee A**: a regular employee at location **L1**, reporting to Manager M.
- **Employee B**: a regular employee with no admin rights.

All leave settings live in **Organization Masters → Leave** (tabs: Leave Types · Leave Plans · Assignment · Balances · Year-End). "The plan editor" means Leave Plans → open a plan.

> Where a step uses "next Tuesday" etc., pick a working day with no holiday at the employee's location.

## Before you start: how leave works in OneHR

Read this once. The tickets below use these words all the time.

- **Leave type**: a kind of leave, e.g. Paid Leave, Unpaid Leave, Maternity, Comp-Off. Since LV-01 the Leave Types tab is only the list of kinds. It holds the name, code, paid or unpaid, and whether the type is counted per year or per occurrence. It has no day counts or rules.
- **Leave plan**: a named set of rules HR gives to a group of employees, e.g. "Default", "Interns". For every leave type in it, the plan says:
  - how many days a year
  - how and when the days are added
  - what the request rules are
  - who it applies to
  - what happens at year end

  Different groups can have different plans.
- **Plan version**: when HR changes a plan, they choose the date the change starts. Before that date the old rules apply; from it, the new ones. Earlier versions are kept as history.
- **Assignment**: which plan an employee is on.
- **Leave year**: the 12 months leave is counted over. By default 1 January – 31 December, shown as "2026". Balances belong to one leave year.
- **Quota / entitlement**: how many days of a type an employee gets for the whole year, e.g. 15.
- **Crediting**: adding those days to the balance over the year, e.g. 1.25 days on the 1st of every month for a quota of 15. A nightly job (00:15) does it. HR can also run it by hand with **Run crediting now**, or try it without saving anything with **Preview**.
- **Balance**: per employee, per type, per year:
  - **credited** (added so far)
  - **used** (approved leave)
  - **pending** (requests waiting for approval, held back)
  - **carried forward** (left over from last year, with an expiry date)
  - **available**: what can still be requested
- **Leave ledger**: the history of every change to a balance (LV-11).
- **Weekly off**: a non-working day of the employee's week, usually Saturday and Sunday. **Holiday**: a company holiday at the employee's location.
- **Loss of pay (LOP)**: days the employee isn't paid for, e.g. absent without leave, or on unpaid leave.
- **Payroll run states**: a month's payroll goes **draft → submitted → approved → disbursed** (paid). Once a run is past draft, changing leave for those dates affects salary that is already settled. That is why some tickets treat those dates specially.
- **Approvals**: the screen where managers and HR approve or reject requests. **My Requests**: where an employee sees their own requests.

---

## LV-01: Leave plans and assignment (ONEHR-886)

### In plain English

**Why this ticket exists:** Before this, leave settings lived on the leave type itself, so every employee got the same thing, e.g. "Paid Leave = 15 days" for everyone. Real companies treat groups differently:
- interns get fewer days
- senior staff get more
- another location or shift may follow different rules

There was no way to set that up.

**What it is supposed to do:**
- Introduce **leave plans**: named sets of leave rules.
- Give HR a way to decide which employee is on which plan, and from when.

**How it works:**
1. **Leave Types** becomes a plain list of the kinds of leave. All the numbers and rules move into plans.
2. **Leave Plans**: each plan lists the leave types it includes and, for each one, the days, crediting, carry-forward, request rules and who it applies to. A type that no plan includes can't be used by anyone.
3. **Versions:** when HR edits a plan, they pick the date the change takes effect.
   - Example: change Interns from 6 to 8 days from 1 January. Until 31 December the 6-day rules apply; from 1 January, the 8-day rules.
   - Saving without changes doesn't create a new version.
4. **Who is on which plan** (Assignment tab). The first of these that applies wins:
   1. **Direct assignment**: HR puts an employee on a plan for a date range. One employee's ranges can't overlap.
   2. **Rule**: e.g. "Department = Sales → Sales plan". It can match on department, location, shift, employment type or grade. If the employee's department changes, they move plans automatically.
   3. **Organization default**: everyone else.
5. A plan called **Default** was created with exactly the settings from before this release. On day one nothing changes for anybody.
6. **Safety rules:**
   - The default plan can't be deactivated or deleted.
   - A plan that has been used can only be deactivated, not deleted. Its employees then fall back to their rule or to the default.

**What to expect while testing:**
- Right after the release, all balances are as before.
- Once someone is moved to another plan, their leave follows that plan from the effective date.
- Employees can't see these HR screens.

### What was built and how to test it

**Built:**
- A new **Leave Plans** tab. A plan bundles leave types with their own days, crediting, carry-forward and "applies to" rules, so different groups can get different entitlements.
- **Leave Types** is now only the catalogue (name, code, paid / unpaid, per year or per occurrence). Everything else is set per type inside a plan. A type no plan includes can't be used by anyone.
- Plan changes are saved as **versions** effective from a chosen date. Saving with no changes creates nothing.
- **Assignment** tab: put an employee on a plan directly (with dates), in bulk, or by rule (department, location, shift, employment type, grade). Anyone not covered gets the **organization default** plan.
- A seeded default plan **"Default"** reproduces the settings from before this release, so nothing changes for anyone until HR changes it.

| # | Steps | Expected result |
|---|---|---|
| 1 | As HR Admin, open **Leave Plans**. | A plan named **Default** is marked as the default and covers every employee. Employee balances are unchanged from before the release. |
| 2 | Create a plan **"Interns"** with Paid Leave = 6 days, all at once. Save. | The plan is listed with 0 employees. |
| 3 | On **Assignment**, assign Employee A to Interns from the 1st of next month. | Employee A shows Interns as **Allocated**, with the dates. |
| 4 | Assign Employee A to Default for a date range that overlaps step 3. | Refused: assignments for the same employee can't overlap. |
| 5 | Add an assignment rule: Department = (Employee B's department) → Interns. | Employee B shows Interns with source **Rule**. Employees outside that department stay on **Default**. |
| 6 | Change Employee B's department to another one. | Employee B moves back to Default automatically. |
| 7 | In the plan editor for Interns, change Paid Leave to 8 days, effective the 1st of next month. Save. | A second version appears in the plan's history. Today's rules still show 6 days. |
| 8 | Save the plan again without changing anything. | No new version is created. |
| 9 | **Clone** Interns. | A copy with the same rules and no employees. |
| 10 | Try to deactivate or delete **Default**. | Refused: the organization default can't be deactivated or deleted. |
| 11 | Try to delete Interns (it has been assigned). | Refused; it can only be deactivated. After deactivating, its employees fall back to their rule or to Default. |
| 12 | As Employee B, try to open Organization Masters → Leave. | The page is not available. |

---

## LV-02: Request rules per leave type (ONEHR-887)

### In plain English

**Why this ticket exists:** Companies have leave policies such as:
- "at most 3 days at a time"
- "apply at least 5 days ahead for anything longer than 2 days"
- "a medical certificate is needed for sick leave over 2 days"
- "no more than one request a month"

The app couldn't enforce any of these, so managers had to check each one by hand.

**What it is supposed to do:**
- Let HR set such rules for each leave type in each plan.
- Have the app enforce them automatically, when the employee applies and again when the manager approves.

**How it works:**
1. In the plan editor, each leave type has **Request rules**. Every rule is optional; blank means no limit. The Default plan has none, so nothing changes until HR sets them.
2. **Entitlement** says how the balance works:
   - **Fixed days**: the normal case; the request comes out of a yearly number of days.
   - **Unlimited**: paid leave that never reduces a balance.
   - **Earned only**: the employee can only use what HR has credited to them.
3. The other rules cover:
   - the length of a request (minimum and maximum days)
   - how often it can be requested (per month or per year)
   - the longest stretch in a row
   - how much notice is needed
   - whether half days or hours are allowed
   - when a file must be attached, which types and how large
   - which other leave types can't be taken directly before or after it
4. The rules are checked when a request is **submitted**, **edited** and again when it is **approved**, since a rule may have changed in between. The notice rule is not re-checked at approval, because time has passed by then. If a rule is broken, the first one is shown with the leave type and the limit.
5. The Request Leave form shows the chosen type's rules up front. It hides the half-day option when half days aren't allowed and shows a file upload when one is needed.

**What to expect while testing:**
- A request that breaks a rule is refused with a clear message naming the rule.
- A request that follows the rules goes through as before.
- Managers can open the attached file from Approvals.

### What was built and how to test it

**Built:** each leave type in a plan has **Request rules** (plan editor → a type → More). Blank means no limit; the Default plan has none, so nothing changes until HR sets them.

| Rule | Meaning |
|---|---|
| Entitlement | **Fixed days**, **Unlimited** (paid, nothing deducted) or **Earned only** (only what HR credits) |
| Min / max days per request | The request's day count |
| Requests a month / a year | Pending and approved requests of the type in that month / year |
| Max days in a row | Including same-type leave directly before and after, with only weekly offs / holidays between |
| Notice (days), only over N days | The request must be made at least N days ahead (optionally only for longer requests) |
| Half days, by the hour, min hours | Half days can be switched off; hourly leave can be switched on with a minimum |
| Attachment needed over N days, file types, max MB | A file is required for longer requests |
| Can't be taken next to | Leave types that can't end the working day before / start the working day after this one |

- Rules are checked on submit, on edit and again on approval (except notice). The first broken rule is shown with the type and the limit.
- The Request Leave form shows the selected type's rules, hides half day when it isn't allowed, and has a file upload.

| # | Steps | Expected result |
|---|---|---|
| 1 | As HR Admin, set Paid Leave in Employee A's plan: max 3 days per request. As Employee A, request 4 working days. | Refused, naming Paid Leave and the 3-day limit. |
| 2 | Set min 2 days per request. Request 1 day. | Refused with the minimum. |
| 3 | Set 1 request a month. Submit one request this month, then a second in the same month. | The second is refused. A request next month is allowed. |
| 4 | Set notice = 5 days. Request leave starting in 2 days. | Refused: needs 5 days' notice. |
| 5 | Set notice = 5 days, only over 2 days. Request 1 day starting in 2 days. | Allowed (short leave doesn't need notice). |
| 6 | Turn half days **off**. Open Request Leave. | No half-day option for Paid Leave. |
| 7 | Set "Attachment needed over 1 day", file types PDF, max 1 MB. Request 2 days without a file. | Refused: needs an attachment (PDF, max 1 MB). |
| 8 | Attach a .jpg, then a 2 MB PDF. | Each is refused with the reason. A small PDF is accepted. |
| 9 | As Manager M, open the request in **Approvals**. | The file name is shown and the file downloads. |
| 10 | Set Paid Leave "can't be taken next to" Unpaid Leave. As Employee A, take Unpaid Leave on Monday, then Paid Leave on Tuesday. | The Paid Leave request is refused. |
| 11 | Set max 3 days in a row. With approved Paid Leave Mon–Wed, request Thursday. | Refused (4 days in a row). |
| 12 | Change a rule while a request is pending, then approve it as Manager M. | The approval checks the new rule (except notice). |
| 13 | Set Paid Leave to **Unlimited**. Request a long leave. | Allowed; the balance doesn't go down. |

---

## LV-03: Crediting periods, timing and pauses (ONEHR-889)

### In plain English

**Why this ticket exists:** Leave could only be added monthly or all at once, at the start of the period. Companies also want:
- to credit **quarterly** or **half-yearly**
- to credit **after** a period is worked ("you earn it, then you get it")
- to give **no credit** for a period in which the employee was mostly on unpaid leave or loss of pay

**What it is supposed to do:**
- Let HR choose, per leave type in a plan, how often and when days are added, and when a credit is held back.
- Let HR preview a crediting run.
- Show employees when their next credit is coming.

**How it works:**
1. **Frequency**: how the year's quota is cut up.
   - Example: a quota of 12, **Quarterly**, adds 3 days per quarter (Jan–Mar, Apr–Jun, Jul–Sep, Oct–Dec).
   - Half-yearly adds 6 days twice a year.
   - Monthly adds 1 day a month.
   - All at once adds 12 days at the start.
2. **Timing**:
   - **Start of period**: the 3 days for Jan–Mar are added on 1 January.
   - **End of period**: they are added on 1 April, once Jan–Mar has been worked.
3. **Pause**: e.g. "no credit if more than 2 days of unpaid leave".
   - For start-of-period crediting, the check looks at the **previous** period.
   - For end-of-period crediting, it looks at the period **itself**.
   - If the limit is exceeded, that credit is skipped and recorded as **Paused** with the reason. The employee sees this in their credit history.
4. The nightly crediting job (00:15) applies all of this. A credit is never added twice, so running it again, or clicking **Run crediting now**, only adds what is due and missing.
5. **Preview** on the Balances tab shows what a run on any date you choose would do, per employee. It saves **nothing**, so it is safe with future dates. **Run crediting now** is real and always uses today's date.
6. On the Leave page, employees see for each paid type:
   - accrued to date
   - used
   - available
   - "Next credit: N days on <date>"
7. The defaults (start of period, no pause) behave exactly as before.

**What to expect while testing:**
- Use **Preview** with future dates to see the effect of each setting without changing any balance.
- Pausing shows as **Paused**, not as a missing credit.

### What was built and how to test it

**Built:** per leave type in a plan (plan editor → a type → More):
- **Frequency:** Monthly, Quarterly (Jan, Apr, Jul, Oct), Half-yearly (Jan, Jul) or All at once.
- **Timing:** start of the period (as before) or end of the period (the day after it ends).
- **Pause:** no credit for a period with more than N days of loss of pay, or more than N days of approved unpaid leave.
- **Preview** (dry run) on the Balances tab: what a crediting run on any date would post. Nothing is saved.
- Employees see, per paid type: accrued to date, used, available, and the next credit's amount and date.
- The defaults (start of period, no pause) are exactly the old behaviour.

| # | Steps | Expected result |
|---|---|---|
| 1 | As HR Admin, set Paid Leave in a test plan to 12 days, **Quarterly**, start of period. Open Balances → Crediting → **Preview** for 1 Jan next year. | Each employee on that plan shows 3 days for Jan–Mar, credited 1 Jan. |
| 2 | Change timing to **end of period**. Preview again for 1 Jan next year and for 1 Apr next year. | Nothing on 1 Jan; 3 days on 1 Apr (for Jan–Mar). |
| 3 | Change to **Half-yearly**, start. Preview for 1 Jan next year. | 6 days for Jan–Jun. |
| 4 | Set "Pause after unpaid leave over 2 days". Give Employee A 3 days of approved Unpaid Leave in the period the credit depends on. Preview. | Employee A's line shows **Paused** with the reason; others are credited. |
| 5 | Click **Run crediting now** twice. | Credits are posted once only. The run reports how many months were paused. |
| 6 | As Employee A, open **Leave**. | The Paid Leave card shows accrued to date, used, available, and "Next credit: N days on <date>". |
| 7 | Open Employee A's credit history. | A paused month shows as **Paused**. |

---

## LV-04: Proration on joining, exit and plan change (ONEHR-890)

### In plain English

**Why this ticket exists:**
- Someone who joins in October shouldn't get a whole year's leave.
- Someone who leaves in March has earned only part of the year's leave. They may have taken **less** than they earned, so the company pays the rest out. Or they may have taken **more**, so the company recovers it from the final pay.
- Someone who changes plan in the middle of the year should get each plan's leave only for the months they were on it.

Companies count these cases in different ways.

**What it is supposed to do:**
- Let HR choose, per plan, how a part-year entitlement is worked out.
- Work out the leave settlement for anyone who is leaving.

**How it works:**
1. **By whole months**: each month counts as one twelfth of the year's quota.
   - A **cut-off day** decides whether the joining or leaving month counts. With cut-off 15, joining on 16 October means October doesn't count. Leaving before the 15th means the last month doesn't count.
2. **By calendar days**: the joining and leaving months count only for the days actually worked, e.g. 16 of 31 days.
3. **Rounding** of the result: to the nearest half day, down, up, or not at all.
   - Example: 15 days a year, joined 1 October, whole months: 3 months × 1.25 = 3.75, rounded to the nearest half day = **4**.
4. **Exits**: once HR sets an employee's last working day, the system works out what they earned up to that day and compares it with what they used:
   - left over → **to encash** (pay out)
   - over-used → **to recover**

   The result is shown on Leave → **Exits** and on payroll's **Joiners & Exits** list. It is refreshed every night and can be recomputed by hand. Clearing the last working day removes it and restores the year's credits.
5. **Plan change**: each month is credited under the plan the employee was on in that month.

The defaults behave exactly as before this release.

**What to expect while testing:**
- Joiners get a smaller first-year balance, according to the plan's settings.
- Leavers appear on the Exits list with an encash or recover figure, which payroll also sees.

### What was built and how to test it

**Built:**
- Each plan has **Joiners and leavers** settings: by whole months (optionally with a cut-off day) or by calendar days, and rounding (nearest half day, down, up, or none).
- Worked example: 15 days a year, joined 1 October, by whole months → 3 × 1.25 = 3.75 → **4**.
- Defaults reproduce the old behaviour.
- **Exits:** for an employee with a last working day, the year's credits are recomputed up to that day and the result is stored: days to **encash**, or days taken beyond the entitlement to **recover**. Shown on Leave → **Exits** and on payroll's **Joiners & Exits** list. It refreshes nightly and can be recomputed by hand.
- A mid-year plan change is credited month by month (each month follows its plan).

| # | Steps | Expected result |
|---|---|---|
| 1 | In a test plan: Paid Leave 15 days, all at once, by whole months, nearest half day. Create an employee joining **1 October** on that plan. | Their Paid Leave shows **4** days credited. |
| 2 | Set a cut-off day of 15. Create an employee joining **16 October**. | Credited for Nov–Dec only (2.5 days). |
| 3 | Switch the plan to **By calendar days** for a joiner on 16 October. | October counts only the days served (16 of 31). |
| 4 | Set rounding to **down**. | 3.75 becomes 3.5. |
| 5 | On Employee A's record, set a last working day in the coming month. Open Leave → **Exits** → **Recompute**. | Employee A is listed with earned, used, carried and either **to encash** or **to recover**. |
| 6 | Open payroll **Joiners & Exits** for that cycle. | Employee A shows "Leave to encash" or "Leave to recover". |
| 7 | Clear the last working day and recompute. | The exit line disappears and the year's credits are restored. |
| 8 | Move an employee to another plan from the 1st of next month (LV-01). | Months before keep the old plan's credits; later months follow the new plan. |

---

## LV-05: Year-end wizard, carry-forward, lapse and encashment (ONEHR-891)

### In plain English

**Why this ticket exists:** Before this, a nightly job closed the leave year by itself at 00:30 on 1 January. It moved unused days into the new year according to the carry-forward setting. HR had:
- no chance to check or correct anything first
- no way to undo it
- no way to pay out (encash) unused leave

**What it is supposed to do:** Let HR close each leave year themselves, in three steps:
1. see what will happen
2. correct individual employees
3. confirm

On confirmation, unused leave can be carried forward, encashed through payroll, or lapse. A mistake can be undone within a few days.

**How it works:**
1. In the plan, for each paid type, HR sets:
   - **Carry-forward**: a maximum in days and/or a percentage of unused days (the lower one applies), and when the carried days expire (after N months, or on a fixed date).
   - **Encashment**: a maximum in days, and how the amount is calculated: monthly Basic (or Basic + DA) divided by 30 (or 26), per day.
2. **Preview** (Year-End tab): for every active employee, the wizard takes the unused days and splits them in this order:
   1. carry, up to its maximum
   2. encash, up to its maximum
   3. the rest lapses

   It also shows the encashment amount in money.
   - Example: 10 unused days, carry max 5, encash max 3 → carry 5, encash 3, lapse 2.
3. **Adjust**: HR can change carry and encash for any employee. The two can't add up to more than the unused days. Changed lines are marked **Adjusted** and each change is recorded.
4. **Confirm**:
   - The carried days go into next year's balance as **Carried forward**, with their expiry date.
   - Every employee in the run gets a balance for the new year.
   - Each encashment is added to the next payroll draft as a **"Leave Encashment"** payment.
   - Every employee receives a notice of their outcome (in-app and by email).
5. **Rollback**: within 7 days, unless carried days have already been used or an encashment is already in a payroll run past draft.
6. Employees who have left are not in the run. Their exit settlement (LV-04) covers them.
7. After this, the nightly job only:
   - removes carried-forward days after they expire
   - "tops up" the carry-forward if a request that was pending at year end is later rejected, which frees its days

**What to expect while testing:**
- Nothing happens on 1 January by itself.
- The year is closed only when HR clicks Confirm.
- The current year can't be closed until it has ended, so testers close **2025** on a test environment.

### What was built and how to test it

**Built:**
- **Behaviour change:** a leave year is no longer closed automatically. HR closes it on the **Year-End** tab in three steps: **Preview → Adjust → Confirm**. The nightly job now only applies carried-forward expiries and top-ups.
- Per type in a plan: carry-forward cap in days and/or **percent**, expiry after N months **or on a fixed date**, and **encashment** (max days, Basic or Basic + DA, divided by 30 or 26).
- Order: carry up to its cap → encash up to its cap → the rest lapses.
- Confirm writes the carry-forward, creates next year's balance for everyone in the run, queues each encashment for the next payroll draft as a **"Leave Encashment"** payment, and notifies each employee (in the app and by email).
- **Rollback** of the confirmed run within 7 days, unless carried days were already used or an encashment is in a payroll run past draft.
- Leavers are left out (their exit settlement covers them).

> Close **2025** on a test environment (the current year can't be closed until it ends).

| # | Steps | Expected result |
|---|---|---|
| 1 | In a test plan: Paid Leave carry-forward max 5 days, use by 31 March, encash on, max 3 days, Basic ÷ 30. Give Employee A 10 unused 2025 days. | Settings save. |
| 2 | Year-End → **Preview** 2025. | Employee A's line: unused 10 → carry 5, encash 3, lapse 2, with the encashment amount from their Basic. |
| 3 | Set carry-forward max **50%** as well. Preview again. | Carry is the lower of 5 and 50% of 10 (5). |
| 4 | **Adjust** Employee A's line to carry 8, encash 3. | Refused: carry + encash can't exceed 10. Carry 7, encash 1 is accepted and the line is marked **Adjusted**; lapse becomes 2. |
| 5 | **Confirm**. | Employee A's 2026 balance shows 7 carried forward, use by 31 March 2026. Every employee in the run has a 2026 balance. Employee A gets a notice: "7 day(s) carried forward… 1 day(s) encashed… 2 day(s) lapsed." |
| 6 | Generate a payroll draft that includes Employee A. | A **Leave Encashment** payment is added. |
| 7 | **Rollback** the run. | Carried days are removed from 2026 and the encashment is removed from the draft. |
| 8 | Confirm again, use 1 carried day, then try Rollback. | Refused: carried-forward days were already used. |
| 9 | An employee without a salary structure. | Their line says nothing will be paid for the encashment. |
| 10 | An employee whose last working day was in 2025. | Not in the run (counted as a leaver). |

---

## LV-06: Eligibility by marital status, grade, tenure and probation (ONEHR-892)

### In plain English

**Why this ticket exists:** Some leave types are meant only for certain people or only after a while. For example:
- a type only for married employees
- a type only for certain grades
- a type that can be used only after 6 months of service
- a type not available during probation

Before, any employee on the plan could use any type in it.

**What it is supposed to do:** Add these conditions to the "applies to" settings of each type in a plan, and enforce them.

**How it works:**
1. **Who the type is for** (marital status, grade): employees who don't match don't see the type at all. If they try through the API, they get "<type> does not apply to you."
2. **When the type can be used** (minimum months of service, not during probation): the type stays on the form with "available from <date>", and the date picker starts at that date.
   - The check uses the **start date of the leave**, not today. Someone 2 months into a 6-month wait can already apply for leave that starts after the 6 months.
3. **Probation and credits**: a type that isn't allowed during probation earns nothing during probation. After the employee is confirmed, the next crediting run adds all the months that were due, as a catch-up.
4. **Always include / always exclude** lists name specific employees who override the conditions. "Always exclude" beats everything.

**What to expect while testing:**
- Employees who don't qualify either don't see the type, or see when it becomes available.
- Requests that start too early are refused with that date.

### What was built and how to test it

**Built:** each type in a plan (plan editor → a type → More → Applies to) can also be limited by:
- **Marital status** and **grade**: who the type is for. Others don't see it.
- **Minimum service (months)** and **not during probation**: when it can be used. Checked on the leave's **start date**. The type stays on the form with the date it becomes available.
- A type not allowed during probation gets no credits during probation; the first crediting run after confirmation credits all the months due.

| # | Steps | Expected result |
|---|---|---|
| 1 | Limit a test type to marital status **Married**. Log in as an unmarried employee. | The type is not on the apply form. Applying through the API gives "<type> does not apply to you." |
| 2 | Limit it to a grade Employee A doesn't have. | Same as step 1 for Employee A. |
| 3 | Set minimum service 6 months. Log in as an employee who joined 2 months ago. | The type is shown with "available from <date>". The start-date picker begins on that date. |
| 4 | Request leave starting before that date. | Refused with the date it becomes available. |
| 5 | Request leave starting after that date. | Allowed. |
| 6 | Set "not during probation". For an employee on probation until next month, request leave this week. | Refused: "…isn't available during probation: you can take it from <date>." |
| 7 | Check that employee's credits for that type. | No credits during probation. After confirmation and **Run crediting now**, every month due is credited. |
| 8 | Add the employee to "always include". | They can use the type regardless of conditions. "Always exclude" always wins. |

---

## LV-07: Leave across weekly offs and holidays, sandwich rule (ONEHR-893)

### In plain English

**Why this ticket exists:** Two problems:
1. A single request couldn't cover a weekend. Friday–Monday had to be two requests.
2. Some companies use the **sandwich rule**: if you are on leave on both sides of a weekend or holiday (Friday and Monday), the days in between count as leave too. This stops people stretching weekends for free. The app couldn't do this.

**What it is supposed to do:**
- Allow one request across weekly offs and holidays.
- Let HR switch the sandwich rule on per leave type.

**How it works:**
1. **Sandwich off** (the default): only working days are counted. Friday–Monday = **2 days**, and the form lists Saturday and Sunday as not counted.
2. **Sandwich on**: weekly offs and/or holidays **between** two leave days are counted. Friday–Monday = **4 days**, shown as "2 working + 2 sandwiched".
   - HR can apply it to weekly offs, holidays, or both.
   - HR can apply it only when the leave covers at least N working days.
3. **Across separate requests** (optional): Friday as one request and Monday as another still sandwiches the weekend. The weekend days are charged to the **later** request (Monday = 3 days). If the Friday request is later rejected or withdrawn, the Monday request is recounted (back to 1 day).
4. A request made up only of weekly offs or holidays is refused.
5. Maternity leave always counts calendar days.
6. The form shows the day count, and how it is made up, as the dates change.

**What to expect while testing:** With the rule off, the days between are free. With it on, they are counted, exactly as the form's breakdown says.

### What was built and how to test it

**Built:**
- A request can now span weekly offs and holidays (before, Friday–Monday had to be split).
- **Sandwich off (default):** only working days count.
- **Sandwich on** (plan editor → a type → Request rules): weekly offs and/or holidays **between** two leave days count too, optionally only when the leave covers at least N working days. Optionally **across separate requests** (Friday, then Monday): the days between are charged to the later request.
- A range with no working day is refused. Maternity still counts calendar days.
- The form shows the count as it changes, e.g. "4 days: 2 working + 2 sandwiched".

| # | Steps | Expected result |
|---|---|---|
| 1 | Sandwich off. As Employee A, request **Friday – Monday**. | Allowed; **2 days**. The form lists Saturday and Sunday as not counted. |
| 2 | Request **Saturday – Sunday** only. | Refused: the dates are only weekly offs. |
| 3 | Turn sandwich **on** (weekly offs and holidays). Request Friday – Monday. | **4 days: 2 working + 2 sandwiched**. |
| 4 | Set sandwich "only from 3 working days". Request Friday – Monday. | 2 days (only 2 working days). |
| 5 | Set sandwich to **holidays only**. Request across a weekend. | The weekend isn't counted. |
| 6 | Turn on "across separate requests". Request Friday, then (separately) Monday. | The Monday request is 3 days (Saturday, Sunday + Monday). My Requests shows "incl. 2 sandwiched". |
| 7 | Reject the Friday request. | The pending Monday request is recounted to 1 day. |
| 8 | Request Maternity leave across a weekend. | Calendar days, weekends included. |

---

## LV-08: Withdraw pending leave and cancel approved leave

### In plain English

**Why this ticket exists:** Plans change. Before this, an employee had no proper way to take back leave once it was approved, so the days stayed deducted. If unpaid leave was cancelled after salary had already been cut, there was no way to pay the money back.

**What it is supposed to do:** Let leave be undone in a way that fits how far along it is, give the days back, and fix attendance and pay where needed.

**How it works:**
1. **Pending** (not yet approved): the employee clicks **Withdraw**. It is gone at once and the approver is told.
2. **Approved, starts in the future**:
   - The employee **asks to cancel**. The request shows "Cancellation requested", and the leave stays approved until the manager decides.
   - The manager approves or rejects the cancellation in Approvals. A rejection needs a reason.
   - The employee can change their mind with **Keep leave**.
   - If the plan has "Approve leave cancellations automatically" on, the cancellation happens at once and the manager is just told.
3. **Already started or in the past**: only **HR** can cancel it, with a reason, from the Balances tab. Attendance and payroll may already depend on it.
4. **Part of a leave**: cancel all of it, or drop days from the **start** or the **end**. Not from the middle, because that would split one leave into two. Half-day and hourly leave can only be cancelled whole.
5. The cancelled days go back to the balance. For past days, attendance penalties are checked again, because the employee is no longer on leave those days.
6. **Pay**:
   - Cancelled **unpaid** leave whose salary cut is already in an approved or paid payroll run is **paid back as arrears** in the next payroll.
   - If the run is only submitted, the cancellation is flagged for payroll to review.
   - **Paid** leave needs no pay change.

**What to expect while testing:**
- Each state offers the right action: Withdraw, Cancel leave, or nothing for the employee once the leave has started.
- Balances go back up by the cancelled days.
- Managers get notifications at each step.

### What was built and how to test it

**Built:**

| Leave | Who | What happens |
|---|---|---|
| Pending | The employee | **Withdrawn** at once. The approver is told. |
| Approved, starts in the future | The employee | **Asks to cancel**. The manager approves or rejects (with a reason) in Approvals. Until then it shows as "Cancellation requested". The employee can take the request back. |
| Approved, future, plan "Approve leave cancellations automatically" | The employee | Cancelled at once; the manager is told. |
| Approved, already started or past | HR only, with a reason | Cancelled from Leave configuration → Balances → Leave requests. |

- **Partial cancellation:** all days, or days at the start or the end. Half-day and hourly leave are cancelled whole.
- Days are given back to the balance. Past cancelled days have their attendance penalties re-checked.
- **Payroll:** cancelled unpaid leave in an approved / disbursed run is paid back as arrears in the next payroll; in a submitted run it is flagged for review; paid leave needs no pay change.

| # | Steps | Expected result |
|---|---|---|
| 1 | As Employee A, submit leave, then **Withdraw** it. | Status **Withdrawn**. Manager M gets a notification. Balance unchanged. |
| 2 | Get a 4-day future leave approved. Click **Cancel leave**, choose the last 2 days, add a reason. | Status shows "Cancellation requested". The leave is still approved. |
| 3 | As Manager M, open Approvals. | A Leave row tagged **Cancellation**. Approve it. |
| 4 | Check Employee A's leave and balance. | 2 days remain; 2 days are back in the balance. |
| 5 | Ask to cancel again, then click **Keep leave**. | The cancellation request is withdrawn; the leave is unchanged. |
| 6 | Ask to cancel; as Manager M, reject without a reason, then with a reason. | Without a reason: refused. With a reason: rejected and Employee A is told. |
| 7 | Try to cancel middle days only. | Not possible; only from the start or to the end. |
| 8 | Turn on "Approve leave cancellations automatically" in the plan. Cancel a future approved leave. | Cancelled immediately; Manager M is notified. |
| 9 | As Employee A, try to cancel leave that has already started. | Not available to the employee. |
| 10 | As HR Admin, cancel that leave from Balances → Leave requests with a reason. | Cancelled; days returned. |
| 11 | Cancel unpaid leave whose dates are in an approved payroll run. | The cancellation is flagged **Arrears**, and the next payroll pays the loss of pay back. |

---

## LV-09: Back-dated leave

### In plain English

**Why this ticket exists:** People fall ill and apply for leave after they come back. Before, leave could never start before today. Those days stayed marked as absent, often with a no-attendance penalty, and there was no way to fix that through a leave request.

**What it is supposed to do:** Allow leave for past dates, within a limit HR sets per leave type. Clean up attendance when it is approved. Keep payroll safe.

**How it works:**
1. Each type in a plan has **"Back-dated up to (days)"**, e.g. Sick Leave 7. Blank or 0 means no back-dating, as before.
2. The window counts back from the day the request was **first** made. Editing it later doesn't shrink the window.
3. Notice rules (LV-02) don't apply to back-dated leave.
4. If payroll for those dates has already been submitted, approved or paid, only **HR** can approve the leave, because pay may need correcting. The manager sees why they can't approve it.
5. When the leave is approved, attendance penalties for those days are checked again. A no-attendance penalty for a day now covered by leave is reversed.

**What to expect while testing:**
- Past dates inside the window are accepted; older ones are refused with the earliest allowed date.
- Approving removes the attendance penalty.
- Locked payroll dates need HR to approve.

### What was built and how to test it

**Built:**
- Each type in a plan has **"Back-dated up to (days)"**, e.g. Sick 7. Blank or 0 means leave can't start before today, as before.
- Notice rules don't apply to back-dated leave.
- If the dates fall in a payroll run that is already submitted, approved or disbursed, only **HR** can approve it. The manager sees why.
- Approving re-checks attendance penalties for those days, so a no-attendance penalty is reversed.

| # | Steps | Expected result |
|---|---|---|
| 1 | Type with no back-date window. As Employee A, request leave for yesterday. | Refused: "Leave cannot be requested for a date before today." |
| 2 | Set the window to 7 days. Request leave for 5 days ago. | Allowed. |
| 3 | Request leave for 10 days ago. | Refused with the earliest allowed date. |
| 4 | Employee A has a no-attendance penalty on a past day. Request and approve leave for that day. | The penalty is reversed. |
| 5 | Request back-dated leave in a cycle whose payroll run is approved. As Manager M, approve. | Refused: "Payroll for … is already processed, so HR must approve this leave." |
| 6 | As HR Admin, approve it. | Approved. The approval notes the locked payroll cycle. |
| 7 | Edit a pending back-dated request a few days later. | The window still counts from the day it was first applied for. |

---

## LV-10

**In plain English:** nothing was built for this ticket in this delivery, so there is nothing to test. Mark it N/A unless the ticket owner says otherwise.

Not in this delivery: no LV-10 work was built on this branch. Confirm the scope with the ticket owner.

---

## LV-11: Leave ledger and HR credit / debit

### In plain English

**Why this ticket exists:** A balance used to be just a number. When an employee asked "why do I have 7.5 days?", nobody could show how that figure came about. HR also needed a controlled way to add or remove days, e.g. a day credited for working on a holiday, with a record of who did it and why.

**What it is supposed to do:**
- Keep a complete history (a **ledger**) of every change to every paid-leave balance.
- Give HR a safe way to credit or debit days, one employee at a time or from a file.
- Check that the balances and their histories agree.

**How it works:**
1. Every change becomes a ledger entry with the number of days, what caused it, who did it and when. Types of change:
   - **opening** balance, monthly **credit**
   - leave **availed** (taken), **cancelled** leave
   - attendance **penalty**
   - **carry-forward**, **lapse**, **encashment**
   - **manual adjustment**

   The ledger shows a running balance, like a bank statement.
2. Employees see their own ledger on the Leave page. HR sees anyone's from the Balances tab. Both can export it to Excel.
3. **Manual adjustment**:
   - Needs the new **Adjust** permission (HR Admin and Super Admin have it) and a reason.
   - Days are entered in steps of half a day.
   - HR chooses whether it affects this year's days or the carried-forward days.
   - A debit can't take away more than is left.
4. **Bulk adjustment upload**: an Excel file of **+/−** changes, e.g. "+2" or "−1". Every row is checked, and nothing is saved unless the whole file is correct.
   - This is different from YE-02's opening-balance upload, where you enter the final figure instead of a change.
5. **Ledger check**: for each balance, compares the figure with the sum of its ledger entries, and lists any that don't match. A mismatch means someone changed a balance outside the app, e.g. directly in the database.

**What to expect while testing:**
- Every action on leave (approve, cancel, adjust, year-end) leaves a matching ledger entry.
- The running balance agrees with the balance card.
- Ledger check finds no mismatches.

### What was built and how to test it

**Built:**
- Every movement of a paid-leave balance is recorded in a **leave ledger**: opening, credit, availed, cancelled, penalty, carry-forward, lapse, encashment, manual adjustment. Each entry has days, what caused it and who.
- **Employee:** Leave page → **Leave ledger**. **HR:** Leave configuration → Balances → pick an employee → Leave ledger. Both export to Excel.
- **Manual adjustment** (credit or debit) needs the new **Adjust** permission (HR Admin and Super Admin), a reason, days in steps of 0.5, and a bucket (this year / carried forward). A debit can't take more than is left.
- **Bulk adjustment upload:** an Excel template (Employee Code, Leave Type, Year, Days +/-, Bucket, Reason). Every row is checked; nothing is saved until the whole file is clean.
- **Ledger check** lists any balance whose ledger doesn't add up (e.g. changed directly in the database).

| # | Steps | Expected result |
|---|---|---|
| 1 | As Employee A, open **Leave ledger**. | Entries for this year: credits, leave taken, etc., with a running balance. |
| 2 | As HR Admin, credit Employee A **+2** days with reason "Worked on holiday". | Balance up by 2. A ledger entry with the reason and HR Admin's name. |
| 3 | Debit more days than are left. | Refused. |
| 4 | Enter 1.3 days. | Refused (steps of 0.5). |
| 5 | Remove the Adjust permission from a test HR role and try again. | The adjust option isn't available. |
| 6 | Download the bulk template, fill 3 rows (one with a bad employee code), upload. | Errors listed per row; nothing saved. |
| 7 | Fix the file and upload. | All rows applied together; each shows in the ledger. |
| 8 | Approve and then cancel a leave for Employee A. | The ledger shows the availed entry and the cancellation entry. |
| 9 | Open **Ledger check**. | No mismatches. |
| 10 | Export the ledger. | An Excel file with the same entries. |

---

## LV-12: Multi-level leave approval, escalation and delegation

### In plain English

**Why this ticket exists:** Only the reporting manager could approve leave. Companies often want:
- longer leave approved by more people, e.g. "over 3 days: manager, then HR"
- requests that sit with an approver too long to move on to someone else
- an approver who is away to be able to hand approvals to a colleague

**What it is supposed to do:** Support approval chains of up to 5 levels, time limits with escalation, and delegation.

**How it works:**
1. In **Workflow Studio**, a Super Admin creates a **Leave** rule:
   - **when** it applies: the number of days (e.g. more than 3), and optionally one leave type
   - **who** approves at each level, in order: the reporting manager, the manager's manager ("skip-level"), HR, or a named person
   - each level can have an **SLA**: a time limit in hours

   If several rules match, the one with the highest priority is used. If none matches, the reporting manager approves alone, as before.
2. A request moves level by level. The employee sees "Level 2 of 3 · with …".
   - The balance is deducted only when the **last** level approves.
   - A rejection at any level ends the request.
3. **Escalation**: if a level passes its SLA, the request moves to the next level (to HR after the last). It is **never approved automatically**.
4. **Levels that make no sense are skipped**, with the reason shown: no manager exists, the approver is the requester, or the user is inactive. If the same person already approved an earlier level, their later level is approved automatically.
5. HR approving a request acts on the **current** level only; it doesn't skip the chain.
6. **Delegation**: an approver can hand their leave approvals to another approver for up to 180 days (Approvals → **Delegate my leave approvals**), and take them back any time. The delegate sees those requests marked "For <name>".
7. Editing a pending request that is in a chain starts it again from level 1.

**What to expect while testing:**
- Short requests go to the manager only.
- Long ones go through each level in turn.
- Notifications go out at every step.
- Overdue levels show **Escalated**.

### What was built and how to test it

**Built:**
- In **Workflow Studio** (Super Admin, or anyone given its permissions) a rule of type **Leave** can route leave through up to 5 levels: reporting manager, skip-level manager, HR, or a named person. Each level can have an **SLA** in hours.
- A rule matches on the number of days (e.g. more than 5) and optionally one leave type. Several leave rules can be active; the first match by priority wins.
- No matching rule: the reporting manager approves alone, as before.
- A level past its SLA is **escalated** to the next level (HR after the last). Escalation never approves leave by itself.
- A level nobody can take (no manager, the requester themselves, an inactive user) is skipped with the reason. A level whose approver already approved an earlier level is approved automatically.
- **Delegation:** an approver can hand their leave approvals to another approver for up to 180 days (Approvals → **Delegate my leave approvals**), and revoke it any time.
- The employee sees "Level 2 of 3 · with …"; approvers see the levels and SLA due time.

| # | Steps | Expected result |
|---|---|---|
| 1 | As Super Admin, create a Leave rule: Days > 3 → Level 1 reporting manager (SLA 24h), Level 2 HR. Activate. | Saved and active. |
| 2 | As Employee A, request 2 days. | Goes to Manager M only (rule doesn't match). |
| 3 | Request 5 days. | Shows "Level 1 of 2 · with Manager M". |
| 4 | As Manager M, approve. | Moves to Level 2 (HR). Employee A and HR are notified. The leave is not approved yet; the balance hasn't changed. |
| 5 | As HR Admin, approve. | The leave is approved and deducted. |
| 6 | Request 5 days again; as Manager M, reject with a reason. | Rejected at Level 1; Level 2 is closed. |
| 7 | Set Level 1 SLA to 1 hour; leave a request untouched for over an hour. | Level 1 shows **Escalated**; HR now has it. Nobody approved it automatically. |
| 8 | As HR Admin, approve a request still at Level 1. | Only Level 1 is approved; it moves on to Level 2. |
| 9 | Use a rule with a Skip-level manager when the manager has no manager. | That level is skipped with the reason. |
| 10 | As Manager M, delegate leave approvals to Manager N for this week. | Manager N sees Employee A's requests marked "For Manager M" and can approve them. Manager N is notified. |
| 11 | Revoke the delegation. | Manager N no longer sees them. |
| 12 | As Employee B (no approval rights), try to become a delegate. | Not allowed. |
| 13 | Edit a pending chained request. | It starts again from Level 1. |

---

## LV-13: Hourly and quarter-day leave

### In plain English

**Why this ticket exists:** A short absence, such as a 2–3 hour doctor's appointment, used to cost at least half a day of leave.

**What it is supposed to do:** Let employees take leave by the hour, or as a quarter day. The balance goes down by the matching fraction of a day.

**How it works:**
1. HR allows a type to be taken by the hour in the plan's request rules (LV-02), with a minimum number of hours.
2. Hours are turned into days using the employee's **shift length** that day, or 8 hours if they have no shift.
   - Example: 3 hours of a 9-hour shift = **0.33 day**. 3 hours of an 8-hour day = 0.38 day.
3. The request must be at least the minimum hours and shorter than a full shift. For a full shift, take a full day.
4. **Quarter day** = a quarter of the shift, e.g. 2.25 hours of a 9-hour shift.
   - It is offered only where hourly leave is allowed, and only if a quarter of the shift meets the minimum hours.
   - It applies to a single date and can't be combined with a half day.
5. The form, the request, Approvals, My Requests and the balance card show both, e.g. "3 h (0.33 day)". The balance is reduced in days.

**What to expect while testing:** The day figure changes with the employee's shift length, and the balance and ledger go down by exactly that fraction.

### What was built and how to test it

**Built:**
- Where a type allows leave by the hour (LV-02), hours convert to days using the employee's **shift length** that day (8 hours if no shift is assigned). Example: 3 hours of a 9-hour shift = 0.33 day.
- A **Quarter day** option (0.25 day = a quarter of the shift) appears wherever hourly leave is allowed, if a quarter of the shift meets the type's minimum hours.
- The form, the request, Approvals, My Requests and the balance card show both hours and the day equivalent.

| # | Steps | Expected result |
|---|---|---|
| 1 | In Employee A's plan, allow Paid Leave by the hour, minimum 2 hours. Employee A has no shift assigned. Request **3 hours**. | 0.38 day (3 of 8). |
| 2 | Request 1 hour. | Refused: at least 2 hours. |
| 3 | Request 8 hours. | Refused: must be less than the shift. |
| 4 | Assign Employee A a 9-hour shift. Request 3 hours. | 0.33 day. The form shows "= 0.33 day(s)". |
| 5 | Choose **Quarter day**. | 0.25 day = 2.25 hours. |
| 6 | Try a quarter day across two dates, or together with half day. | Not possible / refused. |
| 7 | Set minimum hours to 3 on a 9-hour shift. | No Quarter day option (2.25 h is below 3). |
| 8 | Turn hourly leave off for the type. | No hours or quarter-day options. |
| 9 | As Manager M, open the request in Approvals; as Employee A, open My Requests. | Both show hours and days, e.g. "3 h (0.33 day)". |
| 10 | Approve the quarter day; check the balance and ledger. | 0.25 day deducted. |

---

## LV-14: Optional (restricted) holidays

### In plain English

**Why this ticket exists:** Many companies in India publish a list of **optional (restricted) holidays**, festivals such as Onam, Eid, Christmas or Pongal. Not everyone celebrates the same ones, so each employee may pick a fixed number of them, e.g. 2 a year. The app only had holidays that applied to everyone.

**What it is supposed to do:**
- Let HR mark holidays as optional and set how many each employee may take, per location.
- Let employees pick theirs.
- Treat a picked holiday as a day off only for that employee.

**How it works:**
1. On the **Holidays** page, HR ticks **Optional holiday** when adding or editing a holiday. It shows with an "Optional" badge and a dashed style on the calendar.
2. In the **Optional holiday allowance** panel, HR sets for each location:
   - how many optional holidays each employee may take per year
   - whether a manager must approve them

   A location with no allowance set allows none.
3. Employees use the built-in **Optional Holiday** leave type:
   - On **Request Leave** they pick a holiday from their location's list instead of choosing dates.
   - On the **Holidays** tab they see their optional holidays (available, requested, taken, allowance used, past) and can click **Take**.
4. Requests waiting for approval already count against the allowance.
   - If approval isn't needed, the request is approved at once and the manager is told.
   - It does **not** come out of Paid Leave.
5. For everyone who didn't take it, an optional holiday is a normal **working day** (attendance, penalties, leave day counts). For the employee who took it, it is a day off. It shows on their calendar and on the team calendar as "Optional Holiday · <name>".
6. **Safety rules**:
   - An optional-holiday request can't be edited; withdraw it and pick again.
   - Once someone has booked a holiday, HR can rename it but can't move, delete or make it mandatory until those requests are withdrawn or cancelled.
   - Optional Holiday is not one of the leave types in plans; it is controlled only by the allowance.

**What to expect while testing:**
- Employees see only their own location's optional holidays and can't go over the allowance.
- A taken optional holiday is a day off for them only.

### What was built and how to test it

**Built:**
- On the **Holidays** page HR can tick **Optional holiday** when adding or editing a holiday.
- An **Optional holiday allowance** panel sets, per location, how many optional holidays each employee may take per calendar year, and whether **manager approval** is needed. A location not set up allows none. Requests waiting for approval count against the allowance.
- Employees take one through **Request Leave** with the built-in **Optional Holiday** leave type: they pick from their location's optional holidays instead of dates. The **Holidays** tab lists their optional holidays (available, requested, taken, on weekly off, allowance used, past) with a **Take** button.
- Without approval, it is approved immediately and the manager is notified.
- An optional holiday is a normal working day for everyone else (attendance, penalties, leave day counts). Once taken, it is a day off for that employee and shows on their calendar and on the team calendar as "Optional Holiday · <name>".
- An optional holiday request can't be edited (withdraw and choose again). A booked optional holiday can be renamed, but not moved, made mandatory or deleted until those requests are withdrawn or cancelled.

| # | Steps | Expected result |
|---|---|---|
| 1 | As HR Admin, add 2 optional holidays at L1 in the coming weeks (e.g. "Onam" and "Eid") and 1 normal holiday. | Optional ones show an **Optional** badge in the list and a dashed style on the calendar. |
| 2 | Look at the allowance panel. | L1 shows 0 a year, approval needed. |
| 3 | As Employee A, open Request Leave. | No Optional Holiday type (allowance is 0). |
| 4 | As HR Admin, set L1 to **1 a year, approval needed**. | Saved. |
| 5 | As Employee A, open Holidays. | An "Optional holidays" list with both holidays **Available**, "Up to 1 optional holiday a year". The normal holiday is in the main list; the optional ones are not. |
| 6 | Click **Take** on Onam. | Request Leave opens on Optional Holiday with Onam chosen. Submit. |
| 7 | Check the request. | Pending, "Optional Holiday · Onam", 1 day. Manager M is notified. Paid Leave balance unchanged. |
| 8 | Try to take Eid as well. | Refused: allowance used (pending requests count). Eid shows **Allowance used**. |
| 9 | Try to edit the Onam request. | Not possible ("withdraw it and choose again"). |
| 10 | As HR Admin, try to change Onam's date. Then rename it. | Date change refused (1 employee has asked for it). Rename works. |
| 11 | As Manager M, approve. | Approved. Approvals showed the holiday's name. |
| 12 | Check Employee A's attendance calendar and Manager M's team calendar on that date. | Shown as a holiday / "Optional Holiday · Onam". No absence or penalty for Employee A that day. |
| 13 | Check another employee at L1 on that date. | A normal working day (not a holiday). |
| 14 | As HR Admin, set L1 to 2 a year, **approval not needed**. As Employee A, take Eid. | Approved at once. Manager M gets an "Optional Holiday Taken" notification. |
| 15 | Cancel the Eid leave. | Eid becomes **Available** again. |
| 16 | Request a date that isn't an optional holiday, or one falling on a weekend. | Refused with the reason. |
| 17 | As HR Admin, open the plan editor. | Optional Holiday is not in the list of plan leave types. |

---

## LV-15: Negative balance / advance leave

### In plain English

**Why this ticket exists:** Sometimes an employee needs more leave than their whole year's entitlement, e.g. for an emergency or a wedding. Some companies prefer to **lend** those days rather than force unpaid leave. Before, a request beyond the year's entitlement was simply refused.

**What it is supposed to do:** Let HR allow a paid leave type's balance to go **below zero** up to a set number of days. Later credits then repay the borrowed days.

**How it works:**
1. There are two kinds of "advance":
   - **Already possible before**: with monthly crediting, by June only 7.5 of 15 days have been credited, but the employee can already use the rest of this year's 15. The form says this is "covered by your credits still to come this year".
   - **New**: **"Below zero up to (days)"**, e.g. 2, lets the employee go up to 2 days **beyond the whole year's 15**. The balance then shows a negative number, e.g. −1.5.
2. The default is 0, meaning not allowed, so nothing changes until HR sets it. It can't be set on unpaid, per-occurrence, unlimited or earned-only types, or on Comp-Off or Optional Holiday.
3. Before submitting, the Request Leave form shows the effect, e.g. "You will go −1.5 days into advance leave…", and whether this year's or next year's credits will cover it.
4. New credits repay the negative balance first.
5. **Year end** (LV-05 wizard): a balance still below zero is shown as **Advance carried**. It moves into the next year as days already used, so the next year starts lower. Rollback moves it back.
6. **Leaving the company**: a negative balance becomes "Leave to recover" for payroll (LV-04). For now this is a flag for payroll; the final settlement doesn't yet deduct it automatically.

**What to expect while testing:**
- With the limit at 0, nothing changes.
- With a limit set, employees can go that far below zero and no further.
- The form explains the effect before submitting.
- The negative amount follows the employee into next year or into their exit settlement.

### What was built and how to test it

**Built:**
- Each regular paid type in a plan has **"Below zero up to (days)"** (plan editor → Request rules). 0 (the default) = not allowed, so nothing changes until HR sets it. Not available for unpaid, per-occurrence, unlimited, earned-only, Comp-Off or Optional Holiday.
- This is **on top of** the existing advance (monthly-credited leave can already use the rest of the year's credits early). It lets employees go up to N days beyond the year's whole entitlement.
- The Request Leave form shows the impact, e.g. "You will go -1.5 days into advance leave…", and says whether this year's credits or next year's will cover it.
- Later credits pay the negative balance off first. At **year end** (LV-05 wizard) a balance still below zero is shown as **Advance carried** and moves into the next year as days already used. Rollback puts it back.
- At **exit**, a negative balance is the "Leave to recover" flagged to payroll (LV-04).

| # | Steps | Expected result |
|---|---|---|
| 1 | As HR Admin, leave the limit blank. Use up Employee A's whole year of Paid Leave. Request 1 more day. | Refused: not enough Paid Leave (as before). |
| 2 | Set "Below zero up to" = **2** for Paid Leave. | Saved. The collapsed rule row says "Balance can go up to 2 days below zero (advance leave)". |
| 3 | Try the same on Unpaid Leave. | Refused: only for regular paid leave with days. |
| 4 | As Employee A, open Request Leave for Paid Leave. | The balance line includes "…and 2 below zero". |
| 5 | Request 1.5 days. | The form says "You will go -1.5 days into advance leave, 1.5 days of it beyond this year's entitlement…". Submitting works. |
| 6 | Approve it. Check the balance and ledger. | Balance shows -1.5. The ledger shows the leave taken. |
| 7 | Request 1 more day. | Refused (only 0.5 left of the limit). |
| 8 | On a monthly-credited type, request leave covered by credits still to come this year. | The form says it is "covered by your credits still to come this year". |
| 9 | (Test environment) Give Employee A a 2025 Paid Leave balance 2 days below zero. Year-End → Preview 2025. | Employee A's line shows **Advance carried -2**. |
| 10 | Confirm. | 2025 ends at zero; Employee A's 2026 balance has 2 days already used. The year-end notice says "2 day(s) of advance leave carried into 2026…". The ledger shows the move on both years. |
| 11 | Roll back the run. | The 2 days move back to 2025. |
| 12 | With Employee A's balance below zero, set a last working day and recompute the exit (LV-04). | Leave → Exits and payroll Joiners & Exits show **Leave to recover**. |

> Not yet done: dev's final settlement (F&F) module, not yet merged into this branch, doesn't deduct recovered leave automatically. Today it is a flag for payroll.

---

## Sign-off

| Ticket | Result (Pass / Fail / N/A) | Tester | Date | Notes |
|---|---|---|---|---|
| LV-01 | | | | |
| LV-02 | | | | |
| LV-03 | | | | |
| LV-04 | | | | |
| LV-05 | | | | Close 2025 on a test environment |
| LV-06 | | | | |
| LV-07 | | | | |
| LV-08 | | | | |
| LV-09 | | | | Step 5 needs an approved payroll run |
| LV-10 | N/A | | | Not in this delivery |
| LV-11 | | | | |
| LV-12 | | | | Step 7 needs waiting past an SLA |
| LV-13 | | | | |
| LV-14 | | | | |
| LV-15 | | | | Steps 9–11 close 2025 on a test environment |
