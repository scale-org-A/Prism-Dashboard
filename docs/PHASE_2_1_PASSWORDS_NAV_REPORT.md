# Phase 2.1 follow-up: Create User warning, temporary passwords, Notifications menu (10192026)

Worktree `C:\Dev\prism-phase2`, branch `feature/phase2-operations`. Local commit only; nothing pushed or merged. `C:\Dev\prism-dashboard`
and `prism_dash` were not touched; no Flyway migration was added or changed (V1-V14 untouched, no schema change was needed).

## 1. Create User: the mail warning is gone, the email box starts unticked

- Removed every notice from the Create User dialog about the realm, Keycloak mail or development SMTP settings (the orange
  "Keycloak has no mail server configured..." and, with it, the realm-verification and development-policy notices that quoted
  configuration property names). The code behind them (reading the realm's mail host and `verifyEmail`, `onboardingAdvice`, the
  `RealmEmailSettings` record) was deleted rather than hidden, so nothing can bring them back by accident.
- "Email the user a link to set their password" is available and **starts unticked**; the line under it says "No email is sent." or,
  when ticked, "Keycloak emails the person a secure link to choose their password."
- Error reporting is unchanged where it matters: if an administrator ticks the box and Keycloak cannot deliver, the result dialog shows
  the **Setup email** step as Failed with "Keycloak could not send the email... The account itself is fine: set a temporary password for
  the person instead, or retry once Keycloak can send mail." The account, role and organization steps stay Done.
- The development switch `prism.keycloak.onboarding.dev-mark-email-verified` and its refusal under the `production` profile are unchanged
  (they never appeared in the UI except through the removed notice).

## 2. Set Temporary Password

**Where.** Administration > Users > a person > **Set Temporary Password** (visible only to system administrators), and an optional
*Temporary password* + *Confirm* pair in **Create User** (also system administrators only). Both go through the same service path to
Keycloak's credential reset (`PUT /admin/realms/{realm}/users/{id}/reset-password`, `{"type":"password","value":...,"temporary":true}`),
so Keycloak requires a new password at the person's next sign-in. **No email is sent** by either.

**Password handling.**
- Password input with Vaadin's show/hide (eye) control and a confirmation field; a mismatch is refused before anything is sent.
- Prism checks only what is cheap and safe: not blank, 8 to 128 characters, not the username. **Keycloak's password policy is
  authoritative**: its refusal (HTTP 400) is shown with Keycloak's reason ("Invalid password: minimum length 12.") unless that text is
  long or echoes the password, in which case a generic sentence is shown.
- The password lives in the Vaadin field and the call only. It is not stored, not audited, not logged (a test captures the log across
  success and every error status), not in the result dialog, not in an exception message, and the fields are emptied after every
  attempt (also when the dialog closes). Existing passwords are never read or shown; nothing in the API returns one.
- Audit: `KEYCLOAK_PASSWORD_SET_TEMPORARY` - "Set a temporary password for '<username>' (change required at next sign-in)" - actor recorded,
  no value. Verified in the unit tests (captured audit text) and in the browser (database rows).
- Feedback: success notification naming the account; every failure is a clear message (policy, validation, authorization, Keycloak
  unreachable, service account not permitted).

**Who.** `AccessPolicy.canSetPasswords` = SYSTEM_ADMIN only (a separate door so it can be widened later; it ignores the emergency lever
like the other SYSTEM_ADMIN rules). The service re-checks and adds:
- a system administrator who is **not** also an ADMIN cannot set the password of an ADMIN account (otherwise they could take one over);
- **no cross-organization credential changes:** PRISM staff and a system administrator in neither organization reach everyone; a system
  administrator who belongs to BMS reaches BMS people only; a person in no organization (or in both) can be reached only by someone
  whose scope is every organization; at creation, a BMS-scoped system administrator cannot create a PRISM account with a password;
- nobody can set a temporary password on their own account.
- At creation everything refusable (not a system administrator, out of scope, unacceptable password) is refused **before** the account
  exists. If Keycloak then refuses the password, the account stays, the **Temporary password** step shows Failed with Keycloak's reason and
  "use Set Temporary Password on its page to try again", and the retry button never has the password (it is not kept).

## 3. Management > Notifications

- The Management menu entry is exactly **Notifications** again (it had become "My Notifications"). Its page heading and tab title remain
  "My Notifications" (the inbox), unchanged routes: `/notifications` for the inbox, `/manage/alerts` for **Administration > Alerts** (rules,
  recipient groups, templates, delivery), `/manage/notifications` still forwards to Alerts, `/manage/notifications/legacy` unchanged.
  Permissions and every notification record are untouched.
- **The "nonfunctional navigation" could not be reproduced.** New browser tests click the entries like a person (open the section,
  click the entry by its text): Management > Notifications opens the inbox and Administration > Alerts opens the workspace, from the
  Summary, Tasks and the inbox itself, for a user, viewer, BMS member, BMS administrator and a system administrator, with an inbox seeded
  with one notification of every category, severity and state (resolved and hidden included), and the bell's "Open my notifications" leads
  to the same page. All pass. I found no defect in the routing, the menu entry, the view, or the production security configuration
  (nothing intercepts `/notifications`). If it still fails for you, I need what you see: the account's roles and groups, whether the URL
  changes, whether an error page or nothing at all appears, and the browser console/server log at the moment of the click.

## 4. Tests

Net change by class (after deleting the tests of the removed warnings): Keycloak service 61 to 71, Admin API client 15 to 18, access policy 8 to 10,
User onboarding browser 16 to 21, navigation click tests 6 to 9. They cover: temporary-password authorization (system administrators only;
an ADMIN, USER and VIEWER refused), validation without echo, no plaintext in the audit text, the result, the log or any message, Keycloak's
policy refusal, the administrator-account gate, self, organization scope both ways (including creation), creation with a password and
its failure modes with no password kept for a retry, the credential-reset request and its 400 handling, the reveal control, the unticked
email box without any mail notice, and clicking both menu entries. A mutation check of the new rules (21 deliberate breakages) was caught
21/21 after two tests were added for the first-pass survivors (the policy door and the "password equals username" rule).

Test-side repairs the full run forced (no application change): option picks in the task and ownership tests now type to narrow the list
(the directory has grown past what a dropdown shows), and two text waits tolerate the accessibility live region repeating an error.

## 5. Decisions and limits

- Local password rule is 8 to 128 characters: a realm with a shorter minimum still gets Prism's 8. Make it configurable if you want it looser.
- A system administrator who is not an ADMIN cannot reset an ADMIN's password (deliberate; neither role implies the other). They can ask an ADMIN who is a system administrator.
- Setting a password is not offered for yourself; use Keycloak's account console.
- Not verified against a real Keycloak 26 (none runs here): the credential-reset call and the 400 policy response were exercised against a stub HTTP server. Keycloak's wording of its policy messages is displayed as it sends it.
- The fields are cleared after every attempt, including a policy refusal, so the administrator retypes; the plaintext does not linger in the page.

## 6. Results

`mvn clean verify` on the scratch PostgreSQL with the whole browser suite: **1,578 tests, 0 failures, 0 errors, 0 skipped** (before this work: 1,555),
of which **192 browser tests** (before: 184), and the 16 PostgreSQL-backed tests all run and pass.
