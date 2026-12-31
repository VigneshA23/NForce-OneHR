# Account Owner Governance and HR Revert / Undo

Branch: `aanuj` (commit `a1c8b1ef`, plus fix `18fdf306`)
Database changes: migrations V346, V347, V348, V349

This document explains two features in plain English: what each one is, why it was built, and how to test it step by step.

* **Part 1, Account Owner Governance.** A small group of one or two people (the Account Owners) decides which risky areas Super Admins may use.
* **Part 2, HR Revert / Undo.** Authorised HR users can undo a completed HR action, such as an approved leave, a deleted policy or a rejected document, safely and with a full record.

The two are connected. Undo rights are themselves a risky area, so they sit behind one of the owner's fences (see Part 2, "How it is switched on").

---

## Contents

1. [Part 1: Account Owner Governance](#part-1-account-owner-governance)
   * [Why it was built](#why-it-was-built)
   * [What was built](#what-was-built)
   * [Words used in this document](#words-used-in-this-document)
2. [Part 2: HR Revert / Undo](#part-2-hr-revert--undo)
   * [Why it was built](#why-it-was-built-1)
   * [What was built](#what-was-built-1)
   * [What can be undone, and where](#what-can-be-undone-and-where)
   * [What cannot be undone](#what-cannot-be-undone)
   * [Redo: what can be redone, what cannot, and why](#redo-what-can-be-redone-what-cannot-and-why)
3. [Before you test: setup](#before-you-test-setup)
4. [Test scripts: Governance](#test-scripts-governance)
5. [Test scripts: Revert / Undo](#test-scripts-revert--undo)
6. [Test scripts: safety rules (things that must be refused)](#test-scripts-safety-rules)
7. [Where to see the history](#where-to-see-the-history)
8. [Automated tests](#automated-tests)
9. [Known limitations](#known-limitations)

---

# Part 1: Account Owner Governance

## Why it was built

Before this change, a Super Admin could do everything in the system. Nothing stopped them from:

* changing payroll settings or viewing every payslip,
* changing company policies, leave rules, attendance and penalty rules, or approval workflows,
* giving any of those powers to any role they liked.

The business wanted a level **above** Super Admin: one or two trusted people, the **Account Owners**, who decide how far Super Admins may go in these high-risk areas. They also wanted a clear difference between **using** a power (for example, running payroll) and **handing out** that power to others (putting it on a role). Being allowed to do something should not automatically mean you can give it to anyone else.

## What was built

### 1. Account Owners

* There can be **one or two** Account Owners, never more. The database itself enforces this.
* Being an owner is **not a role**. It cannot be given from Roles & Permissions, and it does not grant any business permission. It only opens the **Account Governance** page.
* **The first owner** can only be created by someone with access to the server, by starting the backend once with:
  ```
  ONEHR_BOOTSTRAP_ACCOUNT_OWNER_EMAIL=<email of an active Super Admin>
  ```
  This only works if **no owner exists yet**, and the person must be an active Super Admin. Remove the setting after the first start. There is no screen or API that lets a Super Admin make themselves an owner.
* After that, an owner can **nominate** a second owner or **remove** one from the Account Governance page. The last owner can never be removed, so the account can't be left with nobody in charge.

### 2. Fences (what Super Admins may use)

A **fence** is a named group of high-risk permissions. For each permission in a fence, the owner decides how far Super Admins may go: **Not allowed**, or allowed up to a scope (Own / Team / All).

Three fences exist:

| Fence | What it covers | Starting setting |
|---|---|---|
| **Payroll** | Payroll runs, payslips and payroll settings | **Open**: Super Admins keep full access until an owner tightens it |
| **Policy configuration** | Company policies (create / edit / delete), leave configuration and adjustments, attendance and shift rules, penalty rules, regularization settings, compensation and overtime policy, approval workflows | **Open** |
| **HR reversals** | All the new "Revert" permissions (Part 2) | **Closed**: Super Admins cannot revert anything |

Because Payroll and Policy configuration start open, **nothing changes for anyone on the day this is deployed**. The owner has to tighten them deliberately.

Key points:

* The fence applies to **any account that holds the Super Admin role**, no matter where the permission came from. A Super Admin can't get around it by also giving themselves a custom "Payroll" role.
* The fence is enforced **on the server, for every request**. Hiding a button is only cosmetic; even a direct API call is refused (HTTP 403).
* Super Admins' existing permission records are **not deleted**. The fence filters them at the moment of use, so removing a fence restores access immediately.
* An owner can **add any other permission** to a fence from the page, or take one out.

### 3. Super Admin exemptions

An owner can let **one specific Super Admin** use one fenced permission beyond the fence default, for example "Priya may use Payroll · View up to All". Exemptions can be revoked.

### 4. Delegations (who may hand out fenced permissions)

To **add or remove a fenced permission on a role**, a person now needs a **delegation** from an owner. Simply holding the permission is not enough.

* A delegation says "this person may put *Payroll · View* on roles, up to scope All".
* It does **not** let them use the permission themselves.
* Nobody can put a fenced permission on **a role they hold themselves**, which blocks self-promotion.
* Promoting someone to Super Admin does **not** need any delegation, because the fence already controls what a Super Admin can do.

### 5. Protection of important accounts

A Super Admin can reset passwords and edit users. Without protection, a Super Admin could take over an owner's account. So **only another owner** can do these things to:

* an Account Owner's account,
* an account that holds an exemption or a delegation.

The protected actions are: change email or roles, reset password, deactivate, and delete. In addition, the last owner can never be deactivated or deleted.

### 6. High-risk change confirmation

Some changes are now treated as **high-risk**:

* touching a "high sensitivity" permission (payroll, user management, roles, sensitive employee data, audit and security, documents, …),
* touching any fenced permission,
* giving or removing the Super Admin role,
* every governance change.

For these, the server refuses to save until the person **confirms and gives a reason of 10–500 characters**. In the app this appears as a pop-up called **"Confirm a high-risk change"**, which lists exactly what is high-risk. The change and the reason are recorded, and **all Account Owners are notified**.

### 7. Governance history

Every governance action, whether it succeeded or was refused, is stored in a history that **cannot be edited or deleted**, even directly in the database. Owners see it on the **History** tab of Account Governance. It is also copied into the normal audit log.

## Words used in this document

| Word | Meaning |
|---|---|
| **Owner** | One of the 1–2 Account Owners |
| **Fence** | A group of high-risk permissions with a limit for Super Admins |
| **Exemption** | One Super Admin allowed past a fence for one permission |
| **Delegation** | Permission to *hand out* a fenced permission on roles (not to use it) |
| **Scope** | How far a permission reaches: Own (yourself), Team (your reports), All (everyone) |
| **Revert** | Undo a completed action and put the record back exactly as it was |
| **Redo** | Re-apply an action that was reverted (allowed once, where safe) |
| **Recall** | For approvals: send a decided request back to Pending so it is decided again |

---

# Part 2: HR Revert / Undo

## Why it was built

HR regularly needs to correct mistakes: a leave approved by error, a regularization approved for the wrong day, a penalty that should not have been applied, an expense approved too early, an employee deactivated by mistake, a document rejected wrongly, a policy deleted by accident.

Before this change, there was usually **no way back**. Some actions overwrote data in place, some hard-deleted it, and others needed manual database fixes. Database fixes are risky, leave no trail, and can break related data such as leave balances, penalties and payroll.

The goal was a **standard, safe, audited "undo"** for HR that:

* puts back **exactly** what the action changed, and nothing else,
* never silently overwrites something that changed afterwards,
* respects payroll (it never edits locked or paid payroll),
* always asks **why**, records **who** did it, and notifies the people affected,
* never erases history: the original action and the undo are both kept,
* is available only to people **explicitly given** the right, not automatically to Super Admins.

## What was built

### 1. New "Revert" permissions

Eight new permissions, one per area:

| Permission | Lets you… |
|---|---|
| `leave:REVERT:ALL` | Cancel an approved leave (balance returned) |
| `approvals:REVERT:ALL` | Recall a decided leave / leave cancellation / WFH / partial-day / overtime / rejected-regularization / asset / bank-and-ID change / FAQ-and-guide request back to Pending |
| `attendance:REVERT:ALL` | Undo an approved regularization (attendance day restored) |
| `penalization:REVERT:ALL` | Waive an applied penalty, or reinstate a cancelled one |
| `expenses:REVERT:ALL` | Undo an expense approval or rejection |
| `employees:REVERT:ALL` | Undo employee detail edits, deactivation or deletion |
| `documents:REVERT:ALL` | Undo a document verification / rejection, withdrawal or replacement |
| `policies:REVERT:ALL` | Undo a policy delete, edit, new version, deactivation or reactivation |

* **No role has them by default.**
* Having Edit or Delete on an area does **not** give Revert.
* Super Admins are blocked from them by the **HR reversals** fence.

### 2. How it is switched on (the intended setup)

1. An **Account Owner** gives a **delegation** for the Revert permissions to an administrator, usually a Super Admin.
2. That administrator creates (or edits) an **HR custom role**, ticks **Revert** on the areas needed, and assigns the role to the HR people who should be able to undo actions.

Until that is done, **nobody can revert anything**. This is intentional.

### 3. Only new actions can be undone

From the moment this release goes live, every action that can be undone saves an exact copy of **what the record looked like before**, at the same instant and in the same database transaction. Actions from **before** go-live have no saved "before" copy, so they show *"Not revertible: no recorded prior state"*.

### 4. How an undo works (same in every area)

1. The HR user opens the record and chooses **Revert…** (or **Recall…** for approvals).
2. A list shows the recorded actions on that record, each with **Revert**, **Redo** (when available) and **History** buttons.
3. Choosing **Revert** opens a **preview**:
   * **What changes:** a table of *Field / Now / Restored to*,
   * any **blockers** (reasons it can't be done right now),
   * notes (for example payroll effects),
   * **who will be notified**,
   * whether it can be **redone** afterwards.
4. The user must type a **reason** (10–500 characters) and confirm.
5. The server checks everything again: permission, reason, "is this your own record?", "has the record changed since you opened the preview?", and payroll locks. Only then does it apply the undo.
6. The people affected get a notification, and the action is written to the audit log.

### 5. Safety rules

* **No self-revert.** You can't undo an action whose subject is **you** (your own leave, your own penalty, your own employee record, …).
* **No overwriting later changes.** If any field the action changed has been changed again since, the undo is **refused** and the conflicting fields are listed. It never partly applies.
* **Stale preview.** If someone else changes the record while your preview is open, you get *"Record changed since you opened it"* and the preview reloads.
* **Payroll is never edited.** If a locked payslip or a submitted payroll run covers the dates, the undo is blocked. Where payroll is already approved or paid, the existing arrears process handles it.
* **Redo only once.** An undone action can be redone at most once, and only where that is safe. After a redo it is final.
* **History is permanent.** The original audit entry is never changed. Every revert and redo is kept in a history table that **cannot be edited or deleted**.

### 6. One behaviour change: deleting a policy now archives it

Deleting a policy used to remove it and all its acknowledgments permanently. It now **archives** the policy instead. It disappears from the normal lists, but the policy and every acknowledgment are kept, so it can be restored. Admins can see deleted policies with the new **"Deleted (archived)"** filter on the Policies page. Policies also now write audit entries for publish, edit, new version, deactivate, reactivate and delete, which they did not before.

## What can be undone, and where

| Area | Action that can be undone | What "Revert" does | Redo? | Where in the app |
|---|---|---|---|---|
| **Leave** | Leave approved | Cancels the leave through the normal cancellation process; balance is returned; payroll is flagged where needed | No | **Leave & Holidays → Leave configuration → employee balances**, the request list (**Revert…**) |
| **Approvals** | Leave decision, leave-cancellation decision, WFH / partial-day decision, overtime decision, regularization rejected, asset request decision, bank / ID change decision, FAQ / guide decision | Sends the request back to **Pending**, so the normal approvers decide again. What the approval did is undone first: an approved leave's balance is returned, an approved cancellation's days are put back on the leave and charged again, an approved bank / ID change is taken off the profile (the bank / ID one also needs `employee_sensitive:APPROVE:ALL`) | No | **Approval Center → "Recall a decision"**. The same list also shows approved regularizations (to holders of `attendance:REVERT:ALL`) and expense decisions (to holders of `expenses:REVERT:ALL`), which are undone by their own rules in the rows below |
| **Attendance** | Regularization approved | Puts the attendance day back exactly as it was before approval (punches are never touched); request status becomes **Reverted**; penalties that the approval removed come back | Yes | **Attendance Administration**, regularization approvals list, and the all-regularizations page (`/attendance/regularization/all`) |
| **Penalties** | Penalty applied / penalty cancelled | Applied → waived (leave given back). Cancelled → reinstated (leave taken again) | Yes | **My Team → Penalties** tab, row menu (**Revert…**) |
| **Expenses** | Manager / final approval or rejection | Sends the claim back to pending at the stage that decided, so it reappears in that approver's queue | Yes, if nobody acted since | **Assets & Expenses → Payroll-Ready Claims** tab, and **Recent changes** |
| **Employee Master** | Details edited / deactivated / deleted | Restores only the changed fields / reactivates / restores the deleted employee | Yes | **Employee Master**, row menu (**Revert…**); deleted people are under **Recent changes** |
| **Documents** | Verified or rejected / withdrawn / replaced with a new version | Back to *Pending verification* / un-withdrawn / previous version becomes current again | Yes | **Documents & Compliance**, row menu (**Revert…**), and **Recent changes** |
| **Policies** | Deleted / edited / new version published / deactivated / reactivated | Restored / old values back / previous version active again / re-activated / de-activated | Yes | **Policies & Announcements**, the **Manage** menu on a row (**Revert…**), the **Deleted (archived)** filter, and **Recent changes** |

Every one of these pages also has a **Recent changes** button (top of the page) for people with the matching Revert permission. It lists that area's recorded actions from the **last 30 days**, including records that no longer appear in the normal list, such as a deleted employee.

## What cannot be undone

These are deliberately **not** revertible in this version. The app says "Not revertible" instead of offering the button:

* any action from **before go-live** (no saved "before" state),
* an expense marked **Paid** (money already left the company); a paid claim also blocks undoing its earlier approval,
* a change to an employee's **joining date**, **role** or **shift**,
* replacing a **policy's attachment file**, or a **leave request's attachment** (old files are not kept),
* redo of a **leave cancellation** or an **approval recall** (the employee re-applies, or the approvers decide again). See [Redo](#redo-what-can-be-redone-what-cannot-and-why) below.

## Redo: what can be redone, what cannot, and why

**Redo** puts back an action that was undone, for example when the undo itself turns out to be the mistake. It is offered only where re-applying the original action is safe without anyone deciding again.

### Rules that apply to every redo

* **Only after an undo.** Redo is offered only on an action that has been reverted.
* **Only once.** After a redo the action is final. It can't be reverted or redone again.
* **Nothing may have changed since the undo.** If the record was changed after it was reverted, the redo is **refused** and the conflicting fields are listed, exactly as for a revert.
* **Same checks as a revert.** The same Revert permission, a reason of 10–500 characters, a fresh preview, no redo on your own record, and the same payroll blocks.
* **The original decider keeps the credit.** A redone decision is still recorded as made by the person who first made it. The person who redid it is recorded in the revert history.

### Can be redone (once)

| Area | Action | What "Redo" does | When the redo is refused |
|---|---|---|---|
| **Attendance** | Regularization approved | Applies the approved check-in / check-out to the day again and re-checks the day for penalties, exactly as the approval did | The day's attendance changed after the undo, another regularization for that date is now pending or approved, or payroll covering the date is approved or paid |
| **Penalties** | Penalty applied | Puts the waived penalty back in force (leave taken again, the rest as Loss of Pay) | Payroll covering the incident date is approved or paid |
| **Penalties** | Penalty cancelled | Cancels the reinstated penalty again (leave given back) | Payroll covering the incident date is approved or paid |
| **Expenses** | Manager / final approval or rejection | Applies the same decision again; the claim moves on to the stage it had reached | Someone has acted on the claim since the undo, or the claim is now **Paid** |
| **Employee Master** | Details edited | Sets the edited fields to the edited values again, with the same checks a normal edit gets (active department / designation, an eligible manager, a free email) | Those fields changed again, or the checks fail |
| **Employee Master** | Deactivated / deleted | Deactivates / deletes the account again | The account changed since |
| **Documents** | Verified or rejected / withdrawn / replaced with a new version | Applies the decision / withdrawal / newer version again | A newer version was uploaded, or a decision was made on it, since the undo |
| **Policies** | Deleted / edited / new version published / deactivated / reactivated | Archives / re-applies the edit / makes the newer version current / deactivates / reactivates again | The policy changed since, or an even newer version now exists |

These actions only change a record's own status and fields, and the before and after values are both saved. Re-applying them can't skip anyone's approval.

### Cannot be redone, and why

| Area | Action | Why there is no redo | What to do instead |
|---|---|---|---|
| **Leave** | Leave approved (reverted = leave cancelled) | The undo goes through the normal cancellation process: the balance is returned, and payroll may have been flagged or arrears raised. Re-approving would charge the balance again without the employee's request or the approval rules being checked again. | The employee applies for the leave again, and it is approved normally. |
| **Approvals** | Every recall to Pending: leave, leave cancellation, WFH / partial day, overtime, rejected regularization, asset request, bank / ID change, FAQ / guide | A recall doesn't decide anything. It sends the request back to its approvers so the approval runs again. A redo would put the old decision back without that approval run, which defeats the point of recalling it. The balance, payroll and penalty checks that run when someone decides would also be skipped. | The approver decides the request again from their **Approval Center** queue. That is the redo, and it goes through every normal check: balance, payroll locks, plan rules and, for a bank / ID change, HR verification. |
| *Any area* | An action that was already **redone** | A redo is final. Allowing another revert would let one action flip back and forth with no end. | Make a new change the normal way, which can itself be reverted. |

**In short:** everything listed under **Approval Center → Recall a decision** with the **Recall to Pending** button has no redo. You re-decide it from the queue instead. Approved regularizations and expense decisions in the same list are undone by their own area's rules, so they *can* be redone once. Once undone they drop out of the Recall list, which shows only decisions still in effect, so redo them from their own page: the regularization approvals list or `/attendance/regularization/all`, and **Assets & Expenses → Recent changes**.

---

# Before you test: setup

You need:

* The backend running from the `aanuj` branch, so migrations V346–V349 are applied.
  > **Warning:** starting this branch against the **shared** database applies V346–V349 to it. Use a local or throwaway database unless the team has agreed to apply them.
* The frontend running.
* These test users (create them first if they don't exist):

| Nickname | Who | Used for |
|---|---|---|
| **Owner** | An active Super Admin who will become the first Account Owner | Governance |
| **SA2** | A second Super Admin (not an owner) | Seeing fences take effect |
| **HR Reverter** | An HR user who will be given Revert rights | Doing undos |
| **Manager** | A manager who approves requests | Creating actions to undo |
| **Employee** | Reports to Manager | Raising requests |
| **Plain user** | Anyone without Revert | Checking the buttons are hidden |

### Step S1: Make the first Account Owner

1. Stop the backend.
2. Start it again with the environment variable `ONEHR_BOOTSTRAP_ACCOUNT_OWNER_EMAIL` set to **Owner's** email.
3. In the backend log you should see a message that the Account Owner was bootstrapped, with a reminder to remove the variable.
4. Stop the backend, **remove** the variable, and start it again normally.
5. Log in as **Owner**. In the sidebar there is now an **Account Governance** item.
6. Log in as **SA2**. There is **no** Account Governance item, and opening `/governance` directly shows *"Account Governance is available to Account Owners only."*

### Step S2: Give a delegation for the Revert permissions

1. As **Owner**, open **Account Governance → Delegations**.
2. Under **Grant a delegation**, pick the person who will build the HR role (Owner themselves, or **SA2**).
3. In **Choose a fenced permission…**, pick **Leave · REVERT**; in **Up to…**, pick **All**; click **Grant**.
4. A dialog asks for a **reason**. Type one (at least 10 characters) and confirm. The toast says *"Delegation granted"*.
5. Repeat for the other seven Revert permissions you want to test: Approvals, Attendance, Penalties (penalization), Expenses, Employee Master (employees), Documents, Policies.

### Step S3: Create the HR Reversals role

1. Log in as the person who received the delegation, and open **Roles & Permissions**.
2. Create a new role, for example **"HR Reversals"**.
3. In the permission grid, tick **Revert** on each area you delegated. The Revert boxes show a red **FENCED** label.
   * Ticking Revert also ticks **View** on that area, because View is required for every other action.
   * Also give the role **View** on Policies and Documents, so the HR Reverter can open those pages.
4. Save. The **"Confirm a high-risk change"** dialog appears, listing the Revert permissions. Enter a reason and click **Confirm change**.
5. Open **User Management**, find **HR Reverter**, and add the **HR Reversals** role to them (keep their existing roles). Confirm the high-risk dialog with a reason.

You are now ready to test.

---

# Test scripts: Governance

Each test lists the steps and **what you should see**. Tick it off if it matches.

### G-1: Only one or two owners

1. As **Owner**, open **Account Governance → Account Owners**.
2. Nominate **SA2**: pick them, click **Nominate**, enter a reason, confirm.
   ✅ SA2 appears as the second owner. SA2 gets a notification.
3. Try to nominate a third person.
   ✅ Refused with a message that there can be at most two owners.
4. Remove **SA2** as owner (with a reason).
   ✅ SA2 is removed and notified.
5. Try to remove **Owner** while they are the only owner.
   ✅ Refused: the last owner can't be removed.

### G-2: A fence stops a Super Admin (Payroll)

1. As **SA2** (not an owner), open the **Payroll** page and confirm it works.
2. As **Owner**, open **Account Governance → Fences**. In the **Payroll** card, set both rows to **Not allowed**. Click **Save changes**, enter a reason, then click **Save fence**.
   ✅ Toast *"Payroll fence saved"*.
3. Go back to **SA2's** browser (no need to log out).
   ✅ Within a moment the Payroll menu item disappears. Refresh if needed. Opening the payroll page directly shows no access.
4. *(Optional, technical)* Call any payroll API with SA2's token.
   ✅ HTTP **403**.
5. As **Owner**, set the Payroll fence back to **All** and save.
   ✅ SA2 gets Payroll back straight away.

### G-3: An exemption for one Super Admin

1. With the Payroll fence set to **Not allowed**, as **Owner** open **Super Admin exemptions**.
2. Grant **SA2** an exemption for **Payroll · VIEW**, up to **All**, with a reason.
   ✅ SA2 can view payroll again. Other Super Admins still cannot.
3. Click **Revoke** on the exemption, with a reason.
   ✅ SA2 loses payroll access again.

### G-4: Holding a permission is not enough to hand it out

1. Make sure **SA2** has **no** delegation for Payroll.
2. As **SA2**, open **Roles & Permissions** and edit any custom role.
   ✅ The Payroll boxes show **FENCED** and can't be ticked. Hovering explains that a delegation is needed.
3. *(Optional, technical)* Send the role update directly through the API with a payroll permission included.
   ✅ HTTP **403**, and a **refused** entry appears in **Account Governance → History**.
4. As **Owner**, give **SA2** a **delegation** for **Payroll · VIEW**.
5. As **SA2**, tick Payroll · View on a custom role that SA2 does **not** hold, and save with the confirmation.
   ✅ Saved.
6. Try the same on a role that **SA2 holds themselves**.
   ✅ Refused: you can't put a fenced permission on your own role.

### G-5: High-risk confirmation

1. As a Super Admin, edit any custom role and add something high-sensitivity, for example **User Management · View**. Save.
   ✅ The **"Confirm a high-risk change"** dialog lists the item and asks for a reason.
2. Enter a reason shorter than 10 characters.
   ✅ You can't confirm.
3. Enter a proper reason and confirm.
   ✅ Saved. Every Account Owner receives a notification about the change.
4. Click **Cancel** on the dialog instead.
   ✅ Nothing is saved.

### G-6: Owner accounts are protected

1. As **SA2** (not an owner), open **User Management** and find **Owner**.
2. Try **Reset password**, **Deactivate**, **Delete**, or changing their roles or email.
   ✅ Each is refused with a message that only an Account Owner can manage this account. (The buttons may still show; the server refuses.)
3. Repeat for a user who holds a delegation or an exemption.
   ✅ Also refused.

### G-7: Governance history

1. As **Owner**, open **Account Governance → History**.
   ✅ Every action from the tests above is listed with who, when, what and the reason. Refused attempts are marked **REFUSED**.
2. Use the **Event type** and **Outcome** filters.
   ✅ The list narrows correctly.

### G-8: HR Admin limits (unchanged, confirm only)

1. Log in as a normal **HR Admin** (without the HR Reversals role).
   ✅ No **User Management**, **Roles & Permissions** or **Account Governance** in the menu, and those pages show no access.
   ✅ **Employee Master** still works as before.

---

# Test scripts: Revert / Undo

Do these as **HR Reverter** unless a step says otherwise. In every test, after reverting, also check:

* ✅ a success toast **"Reverted."** (or **"Redone."**),
* ✅ the operation now shows **Reverted** or **Reverted (redo available)**,
* ✅ **History** on that operation shows the original action and your revert, with your reason,
* ✅ the affected people got a notification.

### R-1: Policies (the easiest place to start)

**Undo a delete**

1. As a Super Admin, open **Policies & Announcements**, publish a new policy (for example "Remote Work Policy"), then delete it. Give a reason if asked.
   ✅ It disappears from the list. (It is archived, not destroyed.)
2. As **HR Reverter**, open **Policies & Announcements**. Change the filter from **Current policies** to **Deleted (archived)**.
   ✅ The deleted policy is listed.
3. Hover **Manage** on its row and click **Revert…**.
   ✅ A window lists **"Policy deleted (archived)"** with **Revert** and **History** buttons.
4. Click **Revert**.
   ✅ The preview shows **What changes**: *Active No → Yes*, *Deleted Yes → No*. It also shows a note that acknowledgments are kept, who will be notified, and *"It can be redone once afterwards."*
5. Click **Revert** without a reason.
   ✅ Refused: a reason of at least 10 characters is required.
6. Type a reason, for example "Deleted by mistake during clean-up", and click **Revert**.
   ✅ "Reverted." toast; the operation now offers **Redo**.
7. Switch the filter back to **Current policies**.
   ✅ The policy is back, with all its earlier acknowledgments.
8. *(Optional)* Click **Redo** with a reason.
   ✅ The policy is archived again. **Redo** is no longer offered after that.

**Undo an edit**

1. As a Super Admin, edit a policy's title or description.
2. As **HR Reverter**, choose **Revert…** on that policy, then **Policy edited**, then **Revert**.
   ✅ The preview shows only the fields that changed. After reverting, the old text is back.

**Undo a new version**

1. As a Super Admin, publish a **new version** of a policy (v1 → v2).
2. As **HR Reverter**, revert **Policy version published**.
   ✅ v1 is active again and v2 is inactive. Both keep their own acknowledgments.
3. Publish a v3 on top and then try to revert the v2 publish.
   ✅ Blocked: a newer version exists.

### R-2: Documents

1. As **Employee**, upload a document (for example an ID document) in their documents page.
2. As HR or a Super Admin, open **Documents & Compliance** and **Reject** it, with a reason.
3. As **HR Reverter**, open **Documents & Compliance**. In the row menu choose **Revert…**, then **Document verified / rejected**, then **Revert**.
   ✅ The preview shows the status going back to *Pending verification* and the rejection reason being cleared. After reverting, the document is pending again.
4. **Withdraw** and **Replace** work the same way. For a replacement, the previous version becomes the current one again.
5. Upload a newer version, then try to revert the older replacement.
   ✅ Blocked: a newer version was uploaded.

### R-3: Employee Master

**Undo an edit**

1. As HR, open **Employee Master** and edit an employee: change their **name**, **department** and **reporting manager**. Save.
2. As **HR Reverter**, choose **Revert…** on that employee, then **Employee details edited**, then **Revert**.
   ✅ The preview shows each changed field by **name** (department name, manager name), not by internal ID. After reverting, all three are back.
3. Make the same edit again. Then change the **name only** once more. Then try to revert the first edit.
   ✅ Blocked, because the name changed again since. Fields changed afterwards are never overwritten.

**Undo a deactivation**

1. Deactivate an employee. Then, as **HR Reverter**, revert **Employee deactivated**.
   ✅ The employee is active again.

**Undo a delete**

1. Delete an employee. They disappear from Employee Master.
2. As **HR Reverter**, click **Recent changes** at the top of **Employee Master**.
   ✅ **Employee deleted** for that person is listed.
3. Revert it.
   ✅ The employee is back. If their old manager is no longer eligible, the preview warns that the manager link won't be restored.
4. *(Optional)* Before reverting, create a new user with the **same email**.
   ✅ Blocked: email already in use.

### R-4: Leave (cancel an approved leave)

1. As **Employee**, apply for 2 days of paid leave. As **Manager**, approve it.
   ✅ The employee's balance goes down by 2.
2. As **HR Reverter**, open **Leave & Holidays → Leave configuration → employee balances** for that employee. In the requests list, click **Revert…** on the approved leave, then **Revert**.
   ✅ The preview explains the leave will be cancelled and the balance returned, and that this can't be redone.
3. Confirm with a reason.
   ✅ The leave shows as cancelled, the balance is back up by 2, and the employee and manager are notified.
4. *(Payroll check)* If a **submitted** payroll run covers those dates, the revert is **blocked** with a message to roll back or approve the payroll run first.

### R-5: Approvals (recall a decision to Pending)

1. As **Employee**, apply for leave (or WFH, partial day or overtime). As **Manager**, approve or reject it.
2. As **HR Reverter**, open **Approval Center** and click **Recall a decision**.
   ✅ A list titled **"Decided in the last 30 days"** opens.
3. Find the request and click **Recall to Pending**, enter a reason and confirm.
   ✅ The request is back to **Pending** and shows up again in **Manager's** Approval Center. If it was an approved leave, the balance was returned first.
4. Log in as a **Plain user** or a manager without the Revert role and open **Approval Center**.
   ✅ No **Recall a decision** button.

### R-6: Attendance (undo an approved regularization)

1. As **Employee**, raise a regularization for a past day (for example "forgot to punch out"). As **Manager**, approve it.
   ✅ The attendance day is corrected.
2. As **HR Reverter**, open **Attendance Administration**, go to the regularization list (or open `/attendance/regularization/all`), and click **Revert…** on the approved request, then **Revert**.
   ✅ The preview shows each attendance field going back (check-in/out times, status, late minutes, …).
3. Confirm.
   ✅ The attendance day is exactly as before the approval, and the request status is **Reverted**. Any late or early penalty that the approval had removed is back. The employee's raw punches are unchanged.
4. Click **Redo** (once).
   ✅ The correction is applied again.
5. If the employee punches again on that day after the approval, try to revert.
   ✅ Blocked: the attendance changed since.

### R-7: Penalties

1. Find (or create through late arrivals) an **applied penalty** for **Employee**.
2. As **HR Reverter**, open **My Team → Penalties**, and in the row menu choose **Revert…**, then **Penalty applied**, then **Revert**.
   ✅ The penalty is waived and the deducted leave is given back.
3. For a **cancelled** penalty, the same steps **reinstate** it.
   ✅ The penalty is active again and the leave is deducted again.
4. If a **locked payslip** covers the penalty date, the revert is **blocked**. The preview points you to LOP Reversal instead.

### R-8: Expenses

1. As **Employee**, submit an expense claim. As **Manager**, approve it. If there's a final stage, approve it there too, so it is ready for payroll.
2. As **HR Reverter**, open **Assets & Expenses → Payroll-Ready Claims** and click **Revert…** on the claim. Choose the decision to undo, then **Revert**.
   ✅ The claim goes back to pending at the stage that made that decision, and appears again in that approver's queue.
3. Mark a claim as **Paid**, then try to revert an earlier decision on it.
   ✅ Blocked: paid claims can't be reverted.

---

# Test scripts: safety rules

These must all be **refused**.

| # | Try this | Expected result |
|---|---|---|
| S-1 | Log in as a **Plain user** (no Revert) and open each page above | No **Revert…**, **Recall…**, **Recent changes** or **Recall a decision** anywhere |
| S-2 | *(Technical)* As the Plain user, call `POST /api/reverts/policies/operations/{id}/revert` directly | HTTP **403** |
| S-3 | Log in as a **Super Admin** (no exemption) and open the same pages | No revert buttons. A direct API call gets **403**, because the HR reversals fence is closed |
| S-4 | Give **HR Reverter** a leave that **they** applied for and that was approved, then try to revert it as them | Refused: you can't revert an action on your own record |
| S-5 | Open a revert preview, then (in another tab) change the same record, then click **Revert** | *"Record changed since you opened it"*; the preview reloads with the new values |
| S-6 | Revert with a reason of fewer than 10 characters | Refused; the dialog shows the minimum |
| S-7 | Redo an operation, then try to redo it again | No second **Redo** button; a direct API call gets **409** |
| S-8 | Revert something that was already reverted | No **Revert** button; a direct API call gets **409** |
| S-9 | Look at an action from **before** the release | *"Not revertible: no recorded prior state"* |
| S-10 | Two HR Reverters click **Revert** on the same operation at the same time | One succeeds; the other is told it was already reverted |

---

# Where to see the history

| What | Where | Who can see it |
|---|---|---|
| History of one record | **History** button in the record's Revert window | Revert holders for that area |
| All reverts, redos and recalls | **Audit** page → **Reversals** tab (filter by area) | Audit & Security viewers and anyone with any Revert permission |
| Governance changes | **Account Governance → History** | Account Owners |
| Audit log entries | Audit & Security (access changes) and audit history; actions named `RECORD_REVERTED`, `RECORD_REDONE`, `ACCOUNT_OWNER_*`, `GOVERNANCE_*`, `POLICY_*` | Audit & Security viewers |

---

# Automated tests

Run these from the project folders:

```bash
# Backend: full suite (about 3,900 tests)
cd backend
mvn test

# Frontend: type check and unit tests
cd frontend
npx tsc -b --force
npx vitest run
```

Results on `aanuj` after merging `origin/dev` (7 Dec 2026):

* Backend: **3,920 tests, 0 failures**.
* Frontend: type check clean, **533 / 533** tests pass.
* Live end-to-end checks against a throwaway database: approvals and leave 36/36, regularization and penalties 29/29, expenses and employees 37/37, policies and documents 76/76, browser UI check 18/18.

Test classes that cover this work, if you want to read or run them individually:

* **Governance:**
  * `AccountOwnerServiceTest`
  * `AccountOwnerBootstrapRunnerTest`
  * `GovernanceFenceEnforcementTest`
  * `GovernanceEndpointsSecurityTest`
  * `DelegationCeilingTest`
  * `GovernanceAdminServiceTest`
  * `HrAdminAccessBoundaryTest`
* **Revert:**
  * `RevertServiceTest` and the handler tests under `backend/src/test/java/com/nforce/onehr/service/revert/`
* **Frontend:**
  * `lib/governance.test.ts`
  * `lib/highRisk.test.ts`
  * `lib/revert.test.ts`

---

# Known limitations

These are known and accepted for this version:

1. **Penalty waive.** Leave given back on a penalty waive goes through the normal "carried-forward first" crediting, not necessarily into the exact leave type it came from.
2. **Leave recall and waived penalties.** When an approved leave is recalled, penalties that the approval had waived stay waived.
3. **Employee revert scope.** Employee revert doesn't cover role, shift or joining date. HR admins aren't on the notification list for it; the employee and the managers are.
4. **Roles editor detail view.** The roles editor's per-permission "where does this come from" view doesn't mark rows as fenced.
5. **User Management buttons.** User Management still **shows** Reset password / Deactivate / Delete on protected accounts. The server refuses them.
6. **Payroll-lock check on penalties.** This check is covered by automated tests only, not live-tested.
7. **Expenses entry points.** Expenses has no HR list of all decided claims. Use the **Payroll-Ready Claims** tab or **Recent changes**.
8. **Approval Center layout.** It uses a **Recall a decision** window rather than a full "Decided" tab.
9. **One application server.** Fence changes reach open browser tabs instantly on a single server. With several servers they apply within about 30 seconds, and the server always re-checks permissions on every request.
10. **Policies page for the HR Reverter.** If the HR Reverter's role has Policies access but not Announcements access, the Policies page shows "Access denied" toasts from the announcements panel. This is existing page behaviour, not part of this feature. Give the role Announcements · View, or ignore it.
