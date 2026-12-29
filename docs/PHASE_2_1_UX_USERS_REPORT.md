# Phase 2.1: page headers, Alerts, task alerts, and Create User (10192026)

Worktree `C:\Dev\prism-phase2`, branch `feature/phase2-operations`. Local commits only: nothing pushed or merged.
`C:\Dev\prism-dashboard` and the `prism_dash` database were not touched. No migration was added (V1-V14 are unchanged; nothing
persisted changed shape: the three new resolution reasons are stored as short codes in an existing `varchar(40)` column).

## 1. Result

| | Before | After |
|---|---|---|
| All tests (`mvn clean verify`, scratch PostgreSQL, browser suite on) | 1,462 | **1,555, 0 failures, 0 errors, 0 skipped** |
| of which browser tests (Edge, Playwright) | 156 | **184** |
| PostgreSQL-backed tests (skip without a scratch server) | 16 run | 16 run, all pass |

93 tests are new: 28 browser (`PageHeaderBrowserTest` 6, `AlertsAndInboxBrowserTest` 6, `UserOnboardingBrowserTest` 16), 51 Keycloak
service, client and policy tests (39 + 5 + 7), 9 task-alert synchronization tests, 2 task-event tests and 3 navigation/redirect tests; the
existing navigation and Phase 1/Work Management browser assertions were updated for the new names.
A separate mutation check of the new rules (35 deliberate breakages) was caught 34/35 on the first pass; the survivor (the
SYSTEM_ADMIN-account gate on organization changes) got a test and is now caught.

Commits (oldest first):

| Commit | What |
|---|---|
| `26ad7dcc` | Create User: required organization and role, no email-dependent required actions, step-by-step result |
| `38cbaf69` | One page header on every page |
| `e3ecdb8d` | Alerts rename; a task's deadline alerts end with the task |
| (this report) | Report |

## 2. Why a hand-set password still hit an email error

Investigated end to end. There were two independent causes, and Prism only caused one of them.

1. **Prism (fixed).** `createUser` stored `UPDATE_PASSWORD` and `VERIFY_EMAIL` as required actions on every new account, whatever the
   "email the user a link" box said (an old unit test even asserted it). `VERIFY_EMAIL` makes Keycloak email the person at first
   sign-in, which fails without a working mail server. Nothing email-dependent is stored now unless
   `prism.keycloak.onboarding.required-actions` lists it. `UPDATE_PASSWORD` is not stored by default either, so a password the
   administrator sets in Keycloak works as set.
2. **The realm (not changed, by design).** If the realm's *Login > Verify email* is on, Keycloak asks any account whose email is not
   verified, whatever Prism does. Prism never changes that setting and never marks an address verified in production. The Create User
   dialog now reads the realm's `verifyEmail` and mail host (needs `view-realm`, already in the checklist) and warns **before** Create.
   For development without SMTP: `prism.keycloak.onboarding.dev-mark-email-verified=true` (git-ignored `application-local.properties`)
   creates accounts with the email already verified and says so in the audit log. The application **refuses to start** with it under
   the `production` profile (tested through a real Spring context).

**Not verified against a real Keycloak 26.** None runs here. The Admin API client was exercised against a local HTTP stub and the UI
against an in-memory stand-in (`FakeKeycloakAdminClient`). One assumption: when its mail server is missing, `execute-actions-email`
answers a 5xx. If it answers differently, the setup-email step still shows **Failed** (any failure in that step is reported as the email
step), only the wording differs. Manual QA below covers it.

## 3. What changed, by request

1. **Keycloak onboarding.** `OnboardingPolicy` (required actions, email-link actions, dev flag) as above. The unchecked box sends
   nothing (tested: zero emails, no required action stored, email not marked verified). Account, sign-in requirements, role,
   organization and email are separate steps in an `AccountSetupResult`, each Done / Failed / Not needed / Waiting with an
   administrator-safe message (no secrets, URLs or Keycloak bodies). After the account exists a failing step does not throw: the table
   refreshes immediately and the dialog offers **Retry remaining steps** (`completeSetup`, idempotent, never re-sends an email already
   sent). Everything checkable is checked before the account is made (input, role exists, organization group exists, username free),
   so a mistake leaves nothing behind. Duplicate prevention: an exact-username lookup (not substring), a per-username in-flight lock
   (two simultaneous creates: one wins, the other is refused), the button disables on click, and Keycloak's own 409 still maps to a clear message.
2. **Organization at creation.** Fields: username, email, first name, last name, organization (PRISM/BMS radio, no default, no "none"),
   application role (select, no default). The group `/PRISM` or `/BMS` is assigned right after creation. Changing it later is a
   confirmation dialog, audited with before/after (`KEYCLOAK_ORGANIZATION_CHANGED`), refused on a stale view, refused for oneself, and
   removes the old group **before** adding the new one, so a failure leaves no organization (no access), never both. The generic group
   controls no longer list or accept `/PRISM` and `/BMS`. ADMIN, USER, VIEWER and SYSTEM_ADMIN all remain; ADMIN is grantable only by
   an ADMIN and SYSTEM_ADMIN only by a SYSTEM_ADMIN, and the dialog offers only the roles the caller may grant.
3. **Headers.** One component, `components.ui.PageHeader`: a title, optional actions on the right, optional information button. The
   paragraph under the title is gone on every page that had one (Upcoming, Tasks, My Notifications, Alerts, Analytics, System Health,
   SLA Policies, Protocol Rules, Study Discovery). Where the text carried something a reader needs, it is now a tooltip on a small
   information button beside the title (reachable with Tab, announced as "About ...", shows on hover and keyboard focus): Upcoming (a
   study in the archive is not yet verified), My Notifications (no patient details; acknowledging; resolved vs dismissed), Analytics
   (durations are never estimated), Alerts, System Health, SLA Policies, Protocol Rules, Study Discovery. The Tasks scope description is
   helper text on the scope control. Size, spacing and colour are in the theme (`--prism-page-header-gap`); the Audit Log, which had no
   title, has one. Inline help, field descriptions, validation messages, empty states and the "not configured" notice are untouched.
4. **Alerts.** The administration workspace is **Alerts** everywhere a person sees it: menu, heading, browser tab title, tab strip
   label, the email-failure notice, the explanation page for accounts without the right. Its tabs are Automation Rules, Recipients &
   Groups, Email Templates, Delivery. The inbox is **My Notifications** (menu entry renamed too, it was "Notifications"). `/manage/alerts`
   is the address; `/manage/notifications` forwards to it (`LegacyRedirects`, still sign-in only, the page decides who may enter);
   `/manage/notifications/legacy` (Earlier email setup) is unchanged. No rule, template, recipient group or notification row was touched.
5. **Tasks vs notifications.** Still three systems. A real gap was found: nothing ended a task's "approaching its deadline" / "overdue"
   alert when the task was completed (the lifecycle explicitly treated all task notices as non-conditions). `TaskCondition` now judges
   only those two categories: the alert ends when the task is completed, cancelled, deleted or given a new due time (reasons
   `TASK_COMPLETED`, `TASK_CANCELLED`, `TASK_DEADLINE_CHANGED`), after commit via `TaskChanged` and by the scheduled catch-up. "A task was
   assigned to you" is never resolved, a blocked task keeps its alert, an alert whose key is not understood is never closed, other
   tasks' and cases' alerts are untouched, nothing is deleted, and a recipient who hid an alert keeps it hidden while others keep theirs.
6. **Safety.** See section 5.

## 4. Decisions for you

1. **No required action at all by default**, not even `UPDATE_PASSWORD`. A person whose password you set permanently signs in as set;
   set `prism.keycloak.onboarding.required-actions=UPDATE_PASSWORD` if you want a forced change.
2. **Who may place people where.** An administrator in PRISM or a system administrator: either organization. An administrator in BMS only:
   BMS only (otherwise they could create the PRISM administrator their own account may not be). An administrator in neither: no one.
   **Not done:** other operations on a person (roles, enable/disable, password reset) are still not scoped by organization, as before
   (organization isolation is not enforced anywhere in the application).
3. **Every human account needs an organization, including SYSTEM_ADMIN.** If system administrators should have none, say so.
4. **Service accounts.** They are not created by this dialog (a username starting `service-account-` is refused; Keycloak makes those
   itself for clients). I did **not** build a separate authorized exception workflow: it needs a decision on who authorizes it and what an unassigned account may do.
5. **One role at creation** (select); the account dialog still allows several (e.g. ADMIN with SYSTEM_ADMIN).
6. The "email the user a link" box starts **unticked when the realm is known to have no mail server**.
7. Tab labels are now Title Case as you wrote them. The system administrator's **Notification Routing** page keeps its name (it is a
   third thing, the older routing/outbox page); it could be confused with Alerts. Page titles such as "Patient Manager" still differ from their menu entries ("Patients").
8. A reopened task that is still late raises a **new** deadline alert (the old one stays as history); previously nothing would have.

## 5. Safety checks

- Authorization: every new service method is behind `canManageUsers`; `AccessDeniedException` for USER/VIEWER on all of them (unit test); the BMS/PRISM matrix is tested at the service and in a real browser (BMS administrator sees only BMS, cannot move a PRISM person even by sending the request, cannot grant SYSTEM_ADMIN).
- Alerts and My Notifications reach the right people: every reading role has the inbox; only an ADMIN in PRISM and system administrators have Alerts; users, viewers, BMS and a BMS administrator cannot open Alerts by either address.
- SMTP unavailable: tested at the client (5xx classified as email delivery, Keycloak's text never shown), the service (partial result, audit, no "sent" audit) and in the browser.
- Secrets: nothing new is logged or shown; failure messages are fixed text; audit text names the person and the step, never an address, token or Keycloak body.
- Light/dark: `PageHeaderBrowserTest` checks every page in both themes: one header, one title of the right text, 32px/700, 12px under it, contrast of the title against its real background at least 4.5:1, no paragraph under it, no overflow, an information button exactly where intended, and a 390px-wide screen.

## 6. Remaining limitations

- Real Keycloak 26 was not available: see section 2.
- Tooltips need hover or keyboard focus; on a touch-only device the information button shows nothing on tap in every browser we know of. The text is still in the page source for assistive technology (`aria-label` names the button; the tooltip content is announced on focus).
- `NotificationCenterView` / `NotificationCenterAdminView` keep their class names (renaming would only churn history); the class comments say which is which.
- Two older scratch databases (`prism_e2e_*`) in the scratch PostgreSQL were left from earlier runs; harmless.
- Not run: the TestBench integration profile (`-Pit`, needs a licence).

## 7. Manual QA (real Keycloak, non-production realm)

1. Create the groups `/PRISM` and `/BMS`; give the admin service account `manage-users`, `view-users`, `query-users`, `view-realm` (and `query-groups`).
2. Users > + New User, leave organization/role empty, press Create: both fields complain, nothing is created.
3. Create a person (BMS, USER) with the email box **unticked**. Result dialog: Account, Role, Organization Done; Setup email Not needed. In Keycloak: group `/BMS`, role USER, **no required actions**. Set a permanent password in Credentials and sign in as them: no email prompt (realm *Verify email* off).
4. Turn the realm's *Verify email* on with no SMTP: the dialog warns before Create; the new person is asked to verify at sign-in (Keycloak's own behaviour). With `prism.keycloak.onboarding.dev-mark-email-verified=true` in your local properties they are not. Start the app with `SPRING_PROFILES_ACTIVE=production` and that setting: it must refuse to start.
5. Tick the email box with SMTP unavailable: Account/Role/Organization Done, Setup email **Failed** with "The account itself is fine"; the person is in the table.
6. Remove `view-realm` (or break role mapping) and create: the failing step shows Failed, others Done, **Retry remaining steps** completes them after you fix it; confirm there is one account.
7. Open a person > pick the other organization > Change organization: confirm dialog; afterwards Keycloak shows one group only; the Audit Log has `KEYCLOAK_ORGANIZATION_CHANGED`. Sign in as a BMS-only administrator: only BMS is offered.
8. Walk the pages in light and dark: Summary, Upcoming, Processing, Processed, Completed, Errors, Tasks, My Notifications, Alerts, Analytics, Patients, Sites, Users, Audit Log. One title each, nothing under it; hover or Tab to the (i) on Upcoming, My Notifications, Alerts, Analytics.
9. Menu: Management shows **My Notifications**; Administration shows **Alerts**. Open an old bookmark to `/manage/notifications`: it lands on Alerts.
10. Create a task due in the past, let the deadline job run (5 minutes) or wait for the overdue alert in My Notifications, complete the task: the alert leaves the active list and appears under Resolved ("The task was completed"). An unrelated alert is unchanged.
