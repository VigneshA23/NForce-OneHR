# Permission catalogue and Super Admin recovery

## How permissions are defined

Every permission is `<node>:<ACTION>:<SCOPE>` (for example `leave:APPROVE:TEAM`). Only **leaf nodes** hold grants; Modules and Submodules
only group them, so access to a module never implies access to anything beneath it.

`backend/src/main/resources/permission-catalogue.yml` is the single definition:

* `modules:` the Module > Submodule > Section tree, the actions each leaf supports, the **scope range** per action
  (`OWN < TEAM < ALL`; `TEAM..ALL`, `ALL`, `OWN`) and which nodes are `sensitivity: HIGH`.
* `routes:` the pages that need a permission (any one of `requires`). Pages not listed are baseline self-service,
  open to every signed-in user. The backend serves this at `GET /api/me/access-catalogue`; the sidebar, route guard
  and AI assistant navigation all read it. There is no role-based menu.

Flyway still seeds the database. `PermissionCatalogueParityTest` fails the build if the YAML and the migrations disagree,
if any authority string in the backend is not a known permission at a supported scope, or if a seeded default grant is
outside its range. `MigrationNoExpansionTest` fails if a migration changes any system role's default permissions except
the deliberate ones listed in it. `EveryEndpointGatedTest` fails if an endpoint has neither `@PreAuthorize` nor a reasoned
entry in `backend/src/test/resources/endpoint-gating-allowlist.txt`.

## Adding a permission

1. Add the leaf (or a new parent) to `permission-catalogue.yml` with its actions and scope ranges.
2. Add a migration: insert the `modules` / `permissions` rows, the default grants (as `('ROLE','module','ACTION','SCOPE')`
   tuples so the seed matrix can read them), and the hierarchy / scope-range tuples (copy the format from V278 / V279).
   Take the next free version after the highest of `origin/dev`, your branch and the shared database's
   `flyway_schema_history`. Keep it idempotent (`ON CONFLICT DO NOTHING`, `IF NOT EXISTS`).
3. If the migration changes any system role's defaults, add the deliberate change to `MigrationNoExpansionTest`.
4. Gate the endpoint with `@PreAuthorize("hasAuthority('node:ACTION:SCOPE')")`; use `ApprovalGuards.assertCanDecide`
   for approvals (permission AND reporting-line eligibility, never your own request).

## Super Admin recovery

The application refuses to remove the last active Super Admin. If every Super Admin is nevertheless gone, start the
backend once with `ONEHR_RECOVERY_SUPER_ADMIN_EMAIL=<email of an existing active user>`. Only when no active Super Admin
exists is that user granted the role (audited as `ROLE_SUPER_ADMIN_RECOVERED`). Remove the variable afterwards.
Without the application, the equivalent SQL is: insert `(user_id, role_id)` into `user_roles` for the `SUPER_ADMIN` role
and bump `users.token_version`.

## Account Owners and fences

One or two Account Owners govern what Super Admins may do (V346). Being an owner is not a role and grants no business
permission; it opens Account Governance (`/governance`) only.

* **First owner.** Start the backend once with `ONEHR_BOOTSTRAP_ACCOUNT_OWNER_EMAIL=<email of an active Super Admin>`.
  It only acts when there is no active owner (audited as `ACCOUNT_OWNER_BOOTSTRAPPED`). Remove the variable afterwards.
  Owners nominate or remove the second owner in the app; the last owner can't be removed.
* **Fences** limit what any account holding SUPER_ADMIN may exercise, whatever role supplied the permission. An owner can
  give one Super Admin an exemption, which must be wider than the fence's default. Three fences are seeded: `PAYROLL` and
  `POLICY_CONFIG` start open (nothing changes at deploy) and `HR_REVERSALS` starts closed.
* **Owners define the fences (V366).** An owner can create, rename, re-describe and delete fences. Each fence declares
  the catalogue **areas** it covers (node codes at any level, e.g. `mod.payroll`, `sub.expenses`, `payroll`; none = every
  area) and the **action types** it covers (e.g. `REVERT`; none = any action), but never both "every". Only permissions
  inside that coverage can be put in the fence, and self-service permissions (catalogue maximum `OWN`) are never fenceable.
  Seeded coverage: `PAYROLL` = Payroll & Compensation + Finance, any action; `POLICY_CONFIG` = the policy and
  configuration nodes, Create/Edit/Delete/Configure/Adjust; `HR_REVERSALS` = every area, Revert only.
* **Un-fencing revokes grants.** When a permission leaves a fence (it is taken out, or the fence is deleted), every active
  exemption and delegation on it is revoked and recorded. Deleting `HR_REVERSALS` gives Super Admins Revert, and any
  REVERT permission a later migration adds to that fence by code is then not fenced either.
* **Account Owners are never fenced.** An owner who also holds Super Admin keeps every permission their roles give, and
  stays in approver lookups.
* **Delegation.** A fenced permission can only be added to or removed from a role by an Account Owner, or by someone with
  an owner's delegation grant for it. Holding the permission is not enough. Owners need no delegation, even on a role they
  hold, so exemptions and delegations are never granted to owners.
* Changes touching high-impact or fenced permissions need `confirmHighRisk: true` and a reason (10–500 characters);
  without them the API answers **428** with the items to confirm.

## HR Revert / Undo

`<module>:REVERT:ALL` (leave, approvals, attendance, penalization, expenses, employees, documents, policies) lets HR
revert a recorded operation, and redo it once where that is safe. No role has it by default and Super Admins are fenced
out of it, so nobody can revert until:

1. an Account Owner grants a Super Admin (or another administrator) a **delegation** for the REVERT permissions needed;
2. that person adds them to an HR custom role and assigns the role.

Only operations made after this release are revertible: each is journaled with its exact prior state
(`revertable_operations`) in the same transaction. Every revert and redo is kept in `revert_transactions` (append-only)
and audited as `RECORD_REVERTED` / `RECORD_REDONE`; the original audit row is never changed. Nobody can revert an
operation on their own record. Policy delete now archives the policy (kept with its acknowledgments).

**Approval Center → Recall a decision** lists every decision taken in the Approval Center in the last 30 days. Each
type is listed only to holders of the permission that reverts it:

| Decision | Permission | What the revert does |
| --- | --- | --- |
| Leave, leave cancellation, WFH / partial day, overtime, rejected regularization, asset request, bank / ID change, FAQ / guide | `approvals:REVERT:ALL` | Back to Pending; the approval chain runs again. An approved leave's days, an approved cancellation's days (charged again), an approved bank / ID change (previous details restored) and a partial day's waived penalties are undone first. A bank / ID change also needs `employee_sensitive:APPROVE:ALL`. |
| Approved regularization | `attendance:REVERT:ALL` | The day's attendance goes back to what it was; the request is marked Reverted. |
| Expense claim (either stage) | `expenses:REVERT:ALL` | Back to the stage that decided it; never once the claim is paid. |

Only decisions made after this release are listed (they are journaled when taken). A recall is refused if the record
changed since (e.g. the asset was handed over, the FAQ was published, the details were edited again), when payroll
already covers the dates, or for a Comp-Off leave's cancellation. The pages where these were revertible before keep
working as they did.

## Rolling out the 401 change

Unauthenticated requests now return **401** (previously an empty 403). The frontend treats an empty 403 and a 401 the
same way, so deploy the frontend first or together with the backend. Authorization failures for signed-in users are still
403 with a JSON body.
