# Leave Year-End (YE-01 to YE-09)

Jira: ONEHR-877 to ONEHR-885

> **Where audit entries show in the app:** **Audit History** (Reports & Audit; for a Super Admin, **Audit & Security → My audit activity**). It lists only the **signed-in user's own** actions. So an action you did yourself (an upload, running a job by hand, a settings change) shows there, but something the system did on its own at night (the nightly jobs, the year-end notices) does not show to anyone. For those, use what the steps below say: the "Last run" line, the notifications, or the `audit_log` table in the database.

## Before you start: how leave works in OneHR

Read this once. The tickets below use these words all the time.

- **Leave year**: the 12 months that leave is counted over. By default it is 1 January – 31 December and is shown as **"2026"**. HR can make it start in another month (YE-06). With an April start it runs 1 April – 31 March and is shown as **"FY 2026-27"**. Every balance belongs to one leave year.
- **Paid Leave**: the main leave type. Sick Leave and Casual Leave were merged into it in an earlier release. Other types (Maternity, Comp-off, Unpaid and so on) exist, but these tickets are about Paid Leave.
- **Leave plan**: a set of rules HR assigns to a group of employees (Organization Masters → Leave → **Leave Plans**). For Paid Leave it says:
  - how many days a year the employee gets (the **quota**, e.g. 15)
  - how those days are added: every month, every quarter or all at once
  - whether half days are allowed
  - what happens to unused days at the end of the year: carry them forward, encash them, or let them lapse
- **Credited**: days actually added to the employee's balance so far this year. With monthly crediting and a quota of 15, 1.25 days are added on the 1st of each month, so by 1 December 15 × 12/12 = 15 have been credited.
- **Used**: approved leave already taken out of the balance. **Pending** requests (waiting for approval) are held back from the balance until they are approved or rejected.
- **Carried forward**: unused days brought over from the previous year. They are kept as a separate figure with their own **expiry date**. After that date, whatever is left of them is removed.
- **Available (days left)**: roughly credited + carried forward − used − pending.
- **Leave ledger / credit history**: a per-employee list of every change to a balance, with the date, the number of days and the reason. Employees see theirs on the Leave page; HR sees anyone's.
- **Year-end wizard**: the screen on the **Year-End** tab where HR closes a leave year (Preview → Adjust → Confirm). Nothing happens to unused days until HR confirms it.
- **Nightly jobs**: two automatic tasks the server runs every night: **crediting** at 00:15 and **carried-forward expiry** at 00:30. See YE-07.
- **People used in the test steps:**
  - **Employee A**: an ordinary employee who reports to **Manager M**.
  - **Employee B**: another ordinary employee, used to check that someone without HR access is blocked.
  - **HR Admin** and **Super Admin**: users with leave-configuration access.
- **Where HR's leave screens are:** Organization Masters → **Leave**. The tabs used here are **Leave Plans**, **Balances** and **Year-End**.

---

## YE-01: HR decision on unused 2026 leave (ONEHR-877)

### In plain English

**Why this ticket exists:** On 31 December 2026 most employees will still have some Paid Leave left. The company has to decide what happens to it. There are three choices:
- **Lapse**: the days are lost.
- **Carry forward**: some or all of the days move into 2027.
- **Encash**: the company pays the employee for them.

Until HR decides and records the decision, the year can't be closed properly. The year-end reminders (YE-05) also can't tell employees what will happen to their days.

**What it is supposed to do:** This ticket is mainly a **business decision for HR**, not new software. The app already supports all three choices. HR only has to record the decision in the employees' leave plan before the year ends.

**How it works:**
1. In the leave plan, under Paid Leave, there are two settings:
   - **"Carry unused days into next year"**, with a maximum number of days and how long the carried days stay valid (e.g. 3 months).
   - **"Encash unused days"**, with a maximum number of days.
   - If both are off, unused days lapse.
2. Nothing happens automatically on 1 January. When HR is ready, they open the **year-end wizard** on the Year-End tab.
3. **Preview**: for every employee, the wizard takes the unused days (days left, plus still-valid carried-forward days, minus pending requests) and splits them in this order:
   1. carry forward, up to the carry maximum
   2. encash, up to the encash maximum
   3. the rest lapses
4. **Adjust**: HR can change the carry and encash figures for any employee. Each change is recorded.
5. **Confirm**:
   - The carried days appear in each employee's 2027 balance as **Carried forward**, with an expiry date.
   - Encashments are sent to payroll.
   - Every employee is told their outcome (in-app and by email).
   - A confirmed year-end can be rolled back within 7 days, as long as nothing has been used or paid yet.
6. After the expiry date, the nightly expiry job (YE-07) removes any carried-forward days the employee didn't use.

**Example:** Employee A has 8 unused days on 31 December. The plan says carry at most 5 days, valid for 3 months, and encash at most 2 days. Result:
- 5 days are carried into 2027 and must be used by 31 March 2027.
- 2 days are paid out.
- 1 day lapses.

**What to expect while testing:** Here you only check that the setting can be saved on the plan, and that the YE-05 reminder repeats it. The wizard itself is tested under LV-05 (leave plans document).

### What was built and how to test it

**Built:** no new feature. HR's decision is set on each leave plan (Organization Masters → Leave → **Leave Plans**, Paid Leave → "Carry-forward" and "Encashment at year end"), and applied when HR closes the year in the **year-end wizard** (Year-End tab: Preview → Adjust → Confirm).

| HR decision | How it is set |
|---|---|
| Unused leave lapses | Carry-forward **off** |
| Carry forward up to N days | "Carry unused days into next year" **on**, with a maximum of N days and an expiry. The days move when HR confirms the year-end in the wizard; nothing happens automatically on 1 January. Unused carried-forward days are removed every night after their expiry date. |
| Encash unused leave | "Encash unused days" **on**, with a cap. Applied when HR confirms the year-end (encashment goes to payroll). |

| # | Steps | Expected result |
|---|---|---|
| 1 | As HR Admin, go to **Leave Plans** → open the plan employees are on → **Paid Leave**. Tick "Carry unused days into next year", maximum = 5, expires after 3 months. Save. | Saves without error. The plan shows the carry-forward cap and expiry. |
| 2 | Run YE-05 step 3 after this. | The reminder text quotes this cap and expiry. |

---

## YE-02: Bulk upload of opening balances (ONEHR-878)

### In plain English

**Why this ticket exists:** Sometimes HR has to set the correct Paid Leave balance for a lot of employees at once. For example:
- the company is moving its leave records from an old system or a spreadsheet into OneHR
- the company starts using OneHR in the middle of a year
- many balances turn out to be wrong

Editing employees one at a time is slow and easy to get wrong.

**What it is supposed to do:** Let HR set many employees' Paid Leave balances from one Excel file, safely:
- check every row before anything is saved
- show exactly what will change
- change nothing until HR confirms
- record every change with a reason

**How it works:**
1. HR picks the leave year and clicks **Download template**. The file already lists every active employee with their current figures:
   - **Used**: leave taken; for information only.
   - **Current Credited**: what is in the system now.
   - **Current Carried Forward**: days brought over from last year, as in the system now.
2. HR fills in only what should change:
   - **New Credited** and/or **New Carried Forward**: the figure the balance **should be**. This is the final figure, not "+2" or "−1".
   - **Reason**: why the figure is changing.
   - Rows left blank are not touched.
3. HR uploads the file. Every row is checked:
   - the employee exists
   - the leave type is Paid Leave
   - values are whole or half days
   - New Credited is not lower than what the employee has already used
   - no employee appears twice
   - there is a reason
   - the column headings were not changed

   If even one row fails, **nothing is saved**. Each bad row shows its error, and HR can download an error report, fix the file and upload again.
4. If every row passes, a **preview** shows each row as **Will change** (before → after) or **Unchanged**.
5. HR clicks **Confirm** to apply the changes, or **Discard** to cancel. Each change is written to the employee's leave ledger and to the audit log.

Because the file holds final figures, uploading the same file twice does nothing the second time.

**What to expect while testing:**
- Only HR Admin and Super Admin can see this section.
- After Confirm, the employee sees the new figure on their own Leave page straight away.
- If carry-forward is on, uploading next year's carried-forward figure shows a **warning**, not an error. The wizard will add the carried days on top of the uploaded figure when HR closes the year, so the days could be counted twice.

### What was built and how to test it

**Built:**
- A new **Opening balances** section on the **Balances** tab.
- HR picks a leave year, downloads an Excel template of every active employee × Paid Leave, fills in new figures and uploads it.
- Every row is checked before anything is saved.
- A preview shows each change (before → after). Nothing is saved until HR clicks Confirm.
- Each change is written to the audit log with the old value, new value, reason and who made it.
- Values are absolute, so uploading the same file twice changes nothing the second time.

**Template columns:** Employee Code, Employee Name, Leave Type, Used, Current Credited, **New Credited**, Current Carried Forward, **New Carried Forward**, **Reason**.

**Who can use it:** HR Admin and Super Admin (the existing leave-configuration edit permission).

> Not to be confused with **Bulk adjustment upload** (LV-11) on the same tab. That one adds or removes days. Opening balances sets the absolute figure.

| # | Steps | Expected result |
|---|---|---|
| 1 | Log in as Employee B. Try to open Organization Masters → Leave → Balances. | The page is not available, and there is no Opening balances section. |
| 2 | As HR Admin, open the Balances tab. Choose leave year **2026** and click **Download template**. | `leave-opening-balances-2026.xlsx` downloads. Sheet "Opening Balances" has one row per active employee for Paid Leave, with Used / Current Credited / Current Carried Forward filled in and the New columns and Reason blank. Sheet "Instructions" explains the columns. |
| 3 | Upload the template without changes. | "No errors". All rows show **Unchanged**. There is nothing to confirm. |
| 4 | Enter **New Credited** for Employee A, leave **Reason** blank, and upload. | That row is marked as an error: a reason is required. **Download error report** appears. Confirm is not available. |
| 5 | In one file, add these errors and upload:<br>a) New Credited lower than Used<br>b) a value of 7.3<br>c) an employee code that doesn't exist<br>d) the same employee and leave type on two rows<br>e) a leave type that isn't paid leave | Each of these rows gets its own error message, and nothing is saved. The downloaded error report (.xlsx) lists Row, Employee Code, Leave Type, New Credited, New Carried Forward, Reason and Errors for each failed row. |
| 6 | Rename any column header in the template and upload. | Error: "The columns don't match the template. Download the template again and fill it in." |
| 7 | Upload a file containing only Employee A, with New Credited = 10 and Reason = "Migration". | "No errors". Employee A's row shows **Will change** with credited before → 10. The button reads **Confirm 1 change(s)**. **Discard** is also shown. |
| 8 | Click **Discard**. | The preview clears, and Employee A's balance is unchanged. |
| 9 | Upload the same file again and click **Confirm**. | A success message appears. Employee A's Paid Leave shows 10 credited, both on the Balances tab and on Employee A's own Leave page. |
| 10 | Upload the same file a second time. | Employee A's row shows **Unchanged**, and nothing is applied again. |
| 11 | As the HR Admin who uploaded, open **Audit History** and find **Leave Balance Adjusted**. Then open Employee A's leave ledger. | One entry: old value → 10, reason "Opening balance upload: Migration", made by HR Admin. The ledger shows the same change with the same reason. |
| 12 | With carry-forward on (YE-01 step 1), choose year **2027**. Set New Carried Forward for one employee, add a reason and upload. | The row is accepted but shows a **warning**: when HR closes 2026 in the year-end wizard, the unused 2026 days carried forward are added on top of this figure. |

---

## YE-03: Leave across New Year charged to each year (ONEHR-879)

### In plain English

**Why this ticket exists:** Each leave year has its own balance. A request from **29 Dec 2026 to 1 Jan 2027** has 3 working days in 2026 and 1 in 2027. If the system charged all 4 days to 2026:
- 2026 would be over-charged and 2027 under-charged.
- An employee with 3 days left in 2026 could be wrongly blocked, even though the request fits in each year.

**What it is supposed to do:** When a request crosses the end of the leave year:
1. Split its days by leave year.
2. Check each part against that year's own balance.
3. Take each part from its own year.
4. Show the split to everyone who looks at the request.

**How it works:**
1. When the employee picks dates, the system counts the working days (weekends and holidays are skipped) and groups them by leave year.
2. Each group is checked against that year's balance. If one year is short, the error names it, for example "Not enough 2026 Paid Leave: 1 day available, 3 requested".
3. On approval, each year's **Used** goes up by its own part. If the request is cancelled, each year gets its own part back.
4. If the next year hasn't started yet, its part comes off that year's **expected** balance (see YE-04).
5. The split is shown as "2026: 3d · 2027: 1d" in the employee's leave history, the manager's approval screen and My Requests.

**Enhancement: half day at the start or end.** QA asked that a multi-day request can start in the afternoon or end at lunchtime. Before this, you had to raise two separate requests.

When the dates cover more than one day, the form offers **Full days** or **Custom**. With **Custom**:
- **Start date**:
  - "First Half" means you are off from the morning, so it is a **whole** day.
  - "Second Half" means you work the morning and are off in the afternoon, so it is a **half** day.
- **End date**:
  - "First Half" means you are off only in the morning, so it is a **half** day.
  - "Second Half" means you are off all day, so it is a **whole** day.
- Days in between are always whole days.
- The total is the working days minus half a day for each half day.

**Example:** Tue 5 – Wed 6 Jan, starting "Second Half" and ending "First Half", is 0.5 + 0.5 = **1 day**. **Custom** only appears if the employee's leave plan allows half days.

**What to expect while testing:**
- The form, the leave history, the approval screen and My Requests all show the same per-year split and the half-day labels.
- Balances go down by exactly those amounts in each year.

### What was built and how to test it

**Built:**
- A request that spans 31 December / 1 January is checked against, and deducted from, each year's own balance.
- When a year doesn't have enough, the error names that year, e.g. "Not enough 2026 Paid Leave: 1 day available, 3 requested."
- Requests show a per-year breakdown, e.g. "2026: 3d · 2027: 1d", in the employee's leave history, the manager's approval detail and My Requests.

Dates used: 29 Dec 2026 is a Tuesday and 1 Jan 2027 is a Friday. If 1 January is a holiday in the test calendar, the 2027 part is 0 days. Adjust the expected numbers accordingly.

| # | Steps | Expected result |
|---|---|---|
| 1 | As Employee A, start a Paid Leave request for **29 Dec 2026 – 1 Jan 2027**. | The form shows the days per year (2026: 3 days, 2027: 1 day) and checks each against that year's balance. |
| 2 | Submit it. Open it in the leave history. | The request shows "2026: 3d · 2027: 1d". |
| 3 | As Manager M, open the request in **Approvals**. | The detail shows the same per-year breakdown. |
| 4 | Approve it. | Employee A's 2026 Used increases by 3. The 2027 expected balance (YE-04 switcher) decreases by 1. |
| 5 | Check **My Requests** for Employee A. | The same breakdown is shown. |
| 6 | Set Employee A's 2026 Paid Leave so that **1 day** is left. Request **29–31 Dec 2026**. | Blocked with **"Not enough 2026 Paid Leave: 1 day available, 3 requested."** |
| 7 | Cancel the approved request from step 4 (cancellation of approved leave was added in LV-08). | 3 days are returned to 2026 and 1 day to the 2027 expected balance. |

### YE-03 enhancement: start or end a multi-day request with a half day

**Built (QA request):**
- When a request covers more than one date, the form offers **Full days** or **Custom**.
- **Custom** shows two choices:
  - **Start date:** "First Half" (the whole day) or "Second Half" (afternoon only)
  - **End date:** "First Half" (morning only) or "Second Half" (the whole day)
- A start date taken as "Second Half" and an end date taken as "First Half" each count as half a day.
- The request shows "starts second half" / "ends first half" in the leave history, Approvals and My Requests.
- Custom is only offered when the employee's leave plan allows half days.

Dates used: Tue 5 – Wed 6 Jan 2027 (working days, no holidays).

| # | Steps | Expected result |
|---|---|---|
| 1 | As Employee A, start a Paid Leave request for a **single date**. | No Full days / Custom choice; the usual half-day option is shown. |
| 2 | Change the dates to **5 – 6 Jan 2027**. | **Full days** (selected) and **Custom** appear. Total: 2 days. |
| 3 | Choose **Custom**. Set Start date = **Second Half**, End date = **First Half**. | Total: **1 day**. |
| 4 | Set Start date = Second Half, End date = **Second Half**. | Total: **1.5 days**. |
| 5 | Submit the request from step 3. Open it in the leave history. | 1 day, with "starts second half, ends first half". Paid Leave goes down by 1, not 2. |
| 6 | As Manager M, open it in **Approvals**; as Employee A, open **My Requests**. | Both show 1 day and "starts second half, ends first half". |
| 7 | As Employee A, edit the request. | It reopens in **Custom** with the same choices. |
| 8 | Request **5 – 8 Jan 2027** starting Second Half and ending First Half (4 working days). | Total: **3 days**. |
| 9 | Request **31 Dec 2026 – 1 Jan 2027**, Start = Second Half, End = First Half (if 1 Jan is a working day). | 0.5 day charged to 2026 and 0.5 day to 2027; the request shows "2026: 0.5d · 2027: 0.5d". |
| 10 | As an employee whose leave plan doesn't allow half days, pick two dates. | No Custom choice. |

---

## YE-04: See the balance of the year you're applying for (ONEHR-880)

### In plain English

**Why this ticket exists:** In November and December people start planning January leave. Before this ticket, two things went wrong:
- The Leave page only showed the current year, so employees couldn't see what they would have in 2027.
- The Apply form checked **every** request against the **current** year's balance. Someone who had used all their 2026 leave was blocked from applying for 5 January 2027, even though that leave comes out of 2027.

**What it is supposed to do:** In the last two months of the leave year:
- employees and managers can see **next year's** balance
- every request is checked against the year its dates fall in

**How it works:**
1. From **1 November** (the last two months of a January leave year), the Leave Balances section shows a **2026 / 2027** switcher.
2. 2027 hasn't started, so there is no real 2027 balance yet. The system shows an **expected** figure instead: what the employee's plan gives for 2027, minus 2027 leave already requested (pending or approved).
3. Carried-forward days are **not** in this figure yet. They are added only when HR closes 2026 in the year-end wizard.
4. Looking at 2027 doesn't create or change anything in the database.
5. Only the current and the next year can be viewed. Asking for any other year gives an error.
6. The Apply form now looks at the year (or years) the chosen dates fall in:
   - A request for January 2027 is checked against 2027.
   - A request for December 2026 is checked against 2026.
   - A request across both is split (YE-03).
7. Managers get the same switcher in **My Team** for their team's balances.
8. Once 2027 actually starts, the real balance takes over and builds up as days are credited (e.g. every month).

**What to expect while testing:** In Nov–Dec the switcher is visible, and 2027 shows "Expected …". An employee with 0 days left in 2026 can still apply for January 2027, but not for December 2026.

### What was built and how to test it

**Built:**
- From 1 November (the last two months of the leave year, see YE-06), the **Leave Balances** section has a **2026 / 2027** switcher.
- 2027 shows an **expected** balance: the year's quota minus leave already requested for 2027. Looking at it does not create anything.
- The Apply form checks the balance of the year (or years) the chosen dates fall in. Before this, December requests for January were wrongly checked against the current year's balance.
- **My Team** has the same switcher for managers.
- The balance service only accepts the current year or the next one.

| # | Steps | Expected result |
|---|---|---|
| 1 | As Employee A, open **Leave**. | A **2026 / 2027** switcher sits next to "Leave Balances", with 2026 selected. |
| 2 | Click **2027**. | Cards show the expected figure (e.g. "Expected 18d in 2027"). A note says 2027 hasn't started, these are expected days less leave already requested, and carried-forward days are added once HR closes 2026. |
| 3 | Switch back to **2026**. | Current-year balances are shown as before. |
| 4 | Make Employee A's 2026 Paid Leave **0 days left**. Apply for **5 Jan 2027**. | **Allowed.** The form shows the 2027 balance, not 2026. |
| 5 | In the same state, apply for **10 Dec 2026**. | Blocked: "Not enough 2026 Paid Leave: 0 days available, 1 requested." |
| 6 | Submit the 5 Jan request. Switch the balance view to 2027. | The 2027 expected balance has dropped by 1. |
| 7 | As Manager M, open **My Team** → leave balances. | A switcher with "Balances 2026" and "Balances 2027". 2027 shows each team member's expected balance. |
| 8 | As Employee A (API), call `GET /api/leave/balances?year=2025`, then `?year=2028`. | Both return 400: "Leave balances can be viewed for 2026 or 2027 only." |
| 9 | (Database, optional) After viewing 2027 for an employee with no 2027 rows, check the `leave_balances` table. | No 2027 rows were created just by viewing. |

---

## YE-05: Year-end reminders and digests (ONEHR-881)

### In plain English

**Why this ticket exists:**
- Employees often forget about unused leave until it is too late and the days are lost.
- Managers want to know who on their team still has a lot of leave, so they can plan for year-end absences.
- At the start of a new year, employees want to know what they have.

**What it is supposed to do:** Send automatic messages, both in the app (notification bell) and by email, on set dates around the end and start of the leave year.

**How it works:**
1. Every day at **09:00 IST** the server checks whether today is one of the set dates. If it is, it sends the messages due that day:
   - **Unused-leave reminder** (1 and 15 December): to every employee with Paid Leave left. It says how many days are left and what will happen to them after 31 December, according to their leave plan (YE-01). For example: "up to 5 days carry into 2027 and must be used by 31 March; the rest lapse".
   - **Manager digest** (1 December): to each manager who has team members with **more than 5** unused days. One message lists those people, with a link to My Team.
   - **New-year summary** (1 January): to every employee. It gives the new year's quota, the days credited so far and any carried-forward days.
2. The server remembers what it has sent for each date. A restart, or the check running twice, never sends the same message again.
3. The dates follow the leave year automatically. With an April leave year (YE-06), the reminders go out in March and the summary on 1 April.

There is **no screen** to change these settings. They are server settings (environment variables), changed by whoever runs the server. That is why most steps below need a local backend where the dates can be set to "today".

**What to expect while testing:**
- The right people get a message in the notification bell (and an email, if email is on).
- Clicking a message opens the Leave page (employees) or My Team (managers).
- Nobody gets the same notice twice for the same date.

### What was built and how to test it

**Built:** a job that runs daily at 09:00 IST and, on configured dates, sends an in-app notification and an email:

| Notice | Default date(s) | Who gets it | Content |
|---|---|---|---|
| Unused-leave reminder | 1 Dec, 15 Dec (1st and 15th of the leave year's last month) | Every employee with unused paid leave | "You have N days of Paid Leave left in 2026…" plus what happens after 31 Dec under the current carry-forward setting (carry up to X, use by date, the rest lapse, or all lapse) |
| Manager digest | 1 Dec (1st of the leave year's last month) | Each manager with team members holding more than 5 unused days | One message listing those members, linking to My Team |
| New-year summary | 1 Jan (first day of the leave year) | Every employee | The new year's quota, credited so far and any carried-forward days |

**Rules:**
- Each kind of notice goes out at most **once per date**, even if the job runs again.
- Each run is recorded as `LEAVE_YEAR_END_NOTICES_SENT` in the `audit_log` table (the job runs on its own, so it is not shown in Audit History; check the notifications or the database).

**Settings (environment variables):**

| Variable | Default |
|---|---|
| `LEAVE_NOTICES_ENABLED` | true |
| `LEAVE_NOTICES_EMAIL` | true |
| `LEAVE_NOTICES_CRON` | `0 0 9 * * *` |
| `LEAVE_NOTICES_REMINDER_DATES` | `AUTO` (= `12-01,12-15` for a January leave year) |
| `LEAVE_NOTICES_MANAGER_DIGEST_DATES` | `AUTO` (= `12-01`) |
| `LEAVE_NOTICES_NEW_YEAR_DATES` | `AUTO` (= `01-01`) |
| `LEAVE_NOTICES_MANAGER_THRESHOLD_DAYS` | `5` |

`AUTO` (added with YE-06) works the dates out from the leave year: with an April start the reminders go out on 1 and 15 March and the new-year summary on 1 April. An explicit value such as `12-01,12-15` still overrides it.

> Steps 2–8 change dates so the job runs today. Do them **only on a local backend with its own database**. Keep email off unless every address in that database is a test inbox.

| # | Steps | Expected result |
|---|---|---|
| 1 | On dev, log in as an employee with unused Paid Leave and open the notification bell. (Database: `select occurred_at, after_state from audit_log where action = 'LEAVE_YEAR_END_NOTICES_SENT'`.) | If dev was running at 09:00 IST on 1 Dec, the 1 Dec reminder is there. The database has an entry for 2026-12-01 with the counts sent. |
| 2 | Local backend: set `LEAVE_NOTICES_REMINDER_DATES` and `LEAVE_NOTICES_MANAGER_DIGEST_DATES` to today (e.g. `12-02`) and `LEAVE_NOTICES_EMAIL=false`. Set `LEAVE_NOTICES_CRON` 2 minutes ahead (e.g. `0 47 14 * * *` for 14:47). Restart. | At that time the notices in steps 3–5 arrive. The database has a new `LEAVE_YEAR_END_NOTICES_SENT` row with the counts. |
| 3 | Log in as Employee A (with unused Paid Leave). Open the notification bell. | A reminder: "You have N days of Paid Leave left in 2026…". The wording matches the Paid Leave carry-forward setting from YE-01. Clicking it opens the Leave page. |
| 4 | Log in as an employee with 0 unused paid days. | No reminder. |
| 5 | Log in as Manager M. | One digest listing team members with more than 5 unused days. Clicking it opens My Team. |
| 6 | Log in as a manager whose team all have 5 or fewer unused days. | No digest. |
| 7 | Restart the backend with the same settings and let the cron time pass again. | **No second set** of notices for the same date. |
| 8 | Set `LEAVE_NOTICES_NEW_YEAR_DATES` to today, restart, and wait for the cron. | Each employee receives a new-year summary (quota, credited so far, carried forward). |
| 9 | (Test inboxes only) Repeat step 2 with `LEAVE_NOTICES_EMAIL=true`. | An email with the same text arrives for each in-app notice. |
| 10 | Set `LEAVE_NOTICES_ENABLED=false`, restart, and let the cron time pass. | Nothing is sent. |

---

## YE-06: Align the leave year with the fiscal year (ONEHR-882)

### In plain English

**Why this ticket exists:** Many companies in India run their finances from April to March. Such a company may want its leave year to run April–March too. Then everything that counts leave "per year" must use 1 April – 31 March instead of 1 January – 31 December.

**What it is supposed to do:**
- Add one company-wide setting, **"Leave year starts in [month]"**, with **January** as the default.
- Make every leave calculation follow that setting.

**How it works:**
1. HR picks the start month on the **Leave year** card on the Year-End tab.
2. With **April** chosen:
   - The leave year runs 1 Apr 2026 – 31 Mar 2027 and is shown as **"FY 2026-27"**.
   - Monthly crediting starts the year in April, so April is month 1 of 12.
   - A request is split between years at **31 March** (YE-03), not 31 December.
   - The next-year switcher (YE-04) appears from **1 February**.
   - Reminders (YE-05) go out in **March**, and the new-year summary on **1 April**.
   - The year-end wizard closes the year on **31 March**.
   - Leave used in payroll and exit settlement follows the same years.
3. With **January** (the default), everything stays exactly as before.
4. **Lock:** the month can't be changed once balances exist for the current leave year. Changing it then would leave the existing 2026 (Jan–Dec) balances not matching the new year. Converting existing balances is separate work.

**What to expect while testing:**
- **On dev**, 2026 balances already exist, so the card shows **January** and is **locked** (read-only, with the reason shown). Everything works as before.
- Changing the month can only be tried on a **fresh local database** with no balances (steps 6–11).

### What was built and how to test it

**Built:**
- A **Leave year** card at the top of Organization Masters → Leave → **Year-End**: "Leave year starts in [month]". The default is **January**, so nothing changes until HR sets another month.
- The card shows the current leave year and its dates, e.g. "2026 (1 Jan 2026 – 31 Dec 2026)".
- Everything that works per year follows it: balances, monthly crediting, carry-forward and year-end, the cross-year split (YE-03), the next-year switcher (YE-04), year-end notices (YE-05), the optional holiday allowance, attendance-penalty deductions, payroll loss-of-pay and payslip balances, and exit leave settlement.
- A leave year is named after the year it starts in. With an April start, April 2026 – March 2027 is shown as **"FY 2026-27"**. With January it stays **"2026"**.
- **Lock:** the month can't be changed once leave balances exist for the current leave year. The card shows why. Converting existing balances to a new leave year is separate work (LV-05), so on any environment with 2026 balances the setting is **read-only**.
- Each change is audited as **Leave Year Start Month Changed** (old month, new month, who). The person who made it sees it in their **Audit History**.
- Users with Leave Configuration **Configure** permission can change it; **View** can only see it.

**Open product question (unchanged):** April or January. January is the default.

| # | Steps | Expected result |
|---|---|---|
| 1 | As HR Admin, open **Year-End**. | The Leave year card shows "Leave year starts in **January**" and the current leave year **2026 (1 Jan 2026 – 31 Dec 2026)**. |
| 2 | On dev (balances exist for 2026), look at the month dropdown. | It is disabled, with a message that balances already exist for the 2026 leave year and changing it needs a guided conversion. There is no Save button. |
| 3 | As Employee B (API), call `PUT /api/leave-config/leave-year` with `{"startMonth":4}`. | 403 Forbidden. |
| 4 | As HR Admin (API), call `PUT /api/leave-config/leave-year` with `{"startMonth":4}` on dev. | 409 with the same lock message. The card still shows January. |
| 5 | Check that nothing else changed: Leave page, My Team, Year-End wizard. | Years still show as **2026 / 2027** and requests still split at 31 December, as before YE-06. |
| | **Steps 6–11: only on a fresh local database with no 2026 leave balances.** | |
| 6 | As HR Admin, set Leave year starts in = **April** and click **Save**. | A success message. The card shows **FY 2026-27 (1 Apr 2026 – 31 Mar 2027)**. In **Audit History**, HR Admin sees **Leave Year Start Month Changed** from 1 to 4. |
| 7 | Reload. As Employee A, open **Leave**. | Balances are labelled **FY 2026-27**. In December there is no next-year switcher; it appears from **1 February** (the last two months of the leave year). |
| 8 | Apply for **30 Mar – 2 Apr 2027**. | The days are split between **FY 2026-27** and **FY 2027-28** at 31 March, not 31 December. A request for 30 Dec – 2 Jan stays in one leave year. |
| 9 | As HR Admin, open Balances → crediting **Preview** for 1 Jan 2027. | The period shown is **Jan 2027**, in leave year FY 2026-27. |
| 10 | Open an employee's credit history. | Months show as calendar months (Apr 2026 … Mar 2027). |
| 11 | Set the month back to **January** before any balances are created. | The card shows **2026 (1 Jan – 31 Dec)** again. |

---

## YE-07: Visibility of the nightly leave jobs (ONEHR-883)

### In plain English

**Why this ticket exists:** Two jobs run every night without anyone watching. If one of them failed for some employees (for example because of bad data), nobody would know:
- Those employees would silently miss their leave credit for the month.
- Or they would keep carried-forward days that should have expired.

HR also had no way to see when a job last ran or what it did. (The original ticket was about an old "balance-year" job that has since been removed, so it was changed to cover these two jobs.)

**What it is supposed to do:**
- Show when each job last ran, who ran it and the result.
- Record every run.
- Warn the Super Admins when any employee failed.
- Let HR run each job by hand.

**What the two jobs do:**
- **Crediting (00:15 every night)**: for each employee, works out which leave credits are due **as of today** under their leave plan and adds any that haven't been added yet. For example, with monthly crediting and a quota of 15, 1.25 days are due on the 1st of each month. A credit is never added twice, so running the job again on the same day adds nothing new. If the plan says so, a credit can be **paused** (held back) when the employee had too much unpaid leave in that period.
- **Carried-forward expiry (00:30 every night)**: carried-forward days have an expiry date (YE-01). After that date, any of those days not used are removed. Days already booked in a pending request dated before the expiry are kept.

**How it works:**
1. Every run, nightly or by hand, records:
   - how many employees were processed
   - how much was done
   - the codes of any employees that failed

   One failing employee doesn't stop the others, and the next run tries the failed ones again.
2. Under the buttons **Run crediting now** (Balances tab) and **Apply expiries now** (Year-End tab), a line shows "Last run: date/time by person · counts · no failures". If anyone failed, it shows "failed for …" in red.
3. If any employee failed, every Super Admin gets a high-priority alert in the notification bell, listing them.
4. A run started by hand also appears in that person's **Audit History**.

**Preview vs Run crediting now** (they sit side by side and are easy to confuse):
- **Preview** with a date is a **dry run**. It shows what crediting on that date would add or pause, for each employee, and saves nothing. It is safe even with a future date.
- **Run crediting now** is **real** and always uses **today's** date. The date box next to it is ignored. It adds every credit that is due by today and not yet added, so balances go up and each credit appears in the employee's credit history. It does the same as the nightly job, just immediately. If the nightly job already ran today, it usually adds nothing ("0 balance(s) credited"). Clicking it twice never credits twice, and it can't credit ahead of time.

**What to expect while testing:** Both buttons show a Last run line. Running a job by hand updates that line, and the run appears in your own Audit History. Ordinary employees can't see any of this.

### What was built and how to test it

**Built:**
- The old balance-year job no longer exists. The two nightly jobs are **crediting** (00:15: adds the leave credits that are due) and **carried-forward expiry** (00:30: removes unused carried-forward days after their expiry date). Carrying days into the next year is not a job: HR does it in the year-end wizard.
- Every run, whether nightly or by hand (**Run crediting now** on the Balances tab, **Apply expiries now** on the Year-End tab), writes one audit entry with its counts and the codes of any employees that failed. In the app this shows as the **Last run** line (below). A run by hand also shows in that person's **Audit History**; nightly runs are only in the `audit_log` table.
  - `LEAVE_ACCRUAL_PROCESSED` for crediting
  - `LEAVE_YEAR_END_PROCESSED` for year-end
- If any employee failed, every **Super Admin** receives a high-priority in-app alert listing them.
- Under each of those buttons: "Last run: date/time by person · counts · no failures" (or the failed employee codes in red).

| # | Steps | Expected result |
|---|---|---|
| 1 | As HR Admin, open the **Balances** tab (Crediting) and the **Year-End** tab. | **Run crediting now** and **Apply expiries now** each have a "Last run: …" line, or "Last run: never." if the job has not run. |
| 2 | On the Balances tab, click **Run crediting now**. | The Last run line updates to now, by HR Admin, with counts and "no failures". |
| 3 | As the same HR Admin, open **Audit History** and find **Leave Accrual Processed**. | A new entry from step 2 with the counts and an empty failed-employees list. (A nightly run is not listed here, because no user ran it.) |
| 4 | Check the crediting Last run line the next morning. | It shows the overnight run "by the nightly job". |
| 5 | As Employee B, call `GET /api/leave-config/jobs`. | 403 Forbidden. |
| 6 | Failure alert. | Hard to trigger manually; covered by the automated test `LeaveJobMonitorTest`. On a real failure: every Super Admin gets a HIGH-priority notification naming the employee codes, and the Last run line shows "failed for …" in red. |

---

## YE-08: Stop creating unused Sick/Casual balance rows (ONEHR-884)

### In plain English

**Why this ticket exists:** In the old setup, creating an employee (or starting a new year) also created **Sick Leave** and **Casual Leave** balance records. They were never used, because all leave was really taken from one Annual balance. They cluttered the balance screens and confused employees.

**What it is supposed to do:** Stop creating those unused records.

**How it works:** An earlier release already fixed this. Sick and Casual Leave were merged into **Paid Leave**, and balances are now created only for leave types that are active and part of the employee's leave plan. Nothing new was built. The test only confirms that the old records no longer appear.

### What was built and how to test it

**Obsolete.** Sick and Casual leave were merged into Paid Leave in an earlier release, so these rows are no longer created.

| # | Steps | Expected result |
|---|---|---|
| 1 | Create a new employee and open their leave balances. | No Sick Leave or Casual Leave balances, only Paid Leave and any other active leave types. |

---

## YE-09: Fix failing backend tests and add CI (ONEHR-885)

### In plain English

**Why this ticket exists:** The backend has thousands of automated tests: small programs that check the code still behaves correctly, and run in a few minutes. Some of them were failing:
- some because they used fixed dates that are now in the past
- some only at certain times of day, or on weekends

When some tests always fail, people stop trusting them, and a real new breakage gets lost in the noise. Nothing ran the tests automatically when someone opened a pull request either.

**What it is supposed to do:**
- Make every backend test pass, at any time of day and on any day of the week.
- Run the tests automatically on every pull request, so broken code can't be merged unnoticed.

**How it works:**
- Tests that used fixed dates now use dates worked out from today.
- The test that failed between midnight and 07:00 IST was fixed.
- A GitHub Actions check called **"Backend tests / mvn test"** now runs the whole suite on every pull request into `dev` and `main`.
- Making that check **required** (so a failure blocks the merge) is a repository setting that an admin has to switch on.

**What to expect while testing:** This ticket is for developers and repository admins, not app users. A tester without repository access can check the "Backend tests" result on any recent pull request, or mark the ticket N/A.

### What was built and how to test it

**Built:**
- All failing backend tests fixed.
- A test that failed every night between 00:00 and 07:00 IST fixed.
- A new GitHub Actions check, **"Backend tests / mvn test"**, on every pull request into `dev` and `main`.

| # | Steps | Expected result |
|---|---|---|
| 1 | In `backend/`, run `mvn -B test`. | BUILD SUCCESS with 0 failures and 0 errors. |
| 2 | Run it again on a weekend, or between 00:00 and 07:00 IST. | Still 0 failures. |
| 3 | Open any pull request into `dev` that changes a file under `backend/`. | The "Backend tests / mvn test" check runs and passes. |
| 4 | Check branch protection for `dev` and `main` (repo admin). | "Backend tests / mvn test" is a **required** check, so a failing run blocks the merge. *(Admin action, if not already done.)* |

---

## Sign-off

| Ticket | Result (Pass / Fail / N/A) | Tester | Date | Notes |
|---|---|---|---|---|
| YE-01 | | | | |
| YE-02 | | | | |
| YE-03 | | | | Includes the half-day start/end enhancement |
| YE-04 | | | | |
| YE-05 | | | | |
| YE-06 | | | | Steps 6–11 need a fresh database |
| YE-07 | | | | |
| YE-08 | | | | |
| YE-09 | | | | |
