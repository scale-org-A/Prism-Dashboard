# Phase 2.2 implementation report

Branch `feature/phase2-operations`, local only (nothing pushed or merged). Base before this work: `551e2af6` (1,608 tests).
`C:\Dev\prism-dashboard`, the `prism_dash` database and migrations V1-V14 were not touched (`Phase22MigrationTest` pins the SHA-256 of V1-V14).
All testing used a disposable PostgreSQL on `127.0.0.1:55432` (one database per test), a stub archive and fake data; no email was sent, no PACS or
Keycloak was contacted, no credential was written to the repository.

## 1. Commits

| Commit | Content |
| --- | --- |
| `57f97992` | Users: sectioned account dialog; Set Temporary Password always visible (disabled with a reason for non-system administrators) |
| `0afd5418` | Documentation (migrations/severity, legacy audit, intake relay, CLAUDE.md) |
| `9a93461f` | Severity scale, deep links, channel-specific content, legacy retirement, intake relay (code and tests) |
| the commit that adds this report | the report and a test-timing fix (see 5) |

## 2. What was implemented (by request item)

1. **Temporary passwords.** Root cause of "not visible": the button was hidden for everybody except SYSTEM_ADMIN. It is now always shown, disabled with
   the reason otherwise. Keycloak `temporary=true`, no email, password never stored/logged/echoed (existing `KeycloakUserService` path and tests); Create
   User keeps organization and role mandatory and email unchecked; per-step results; retries do not duplicate accounts.
2. **User dialog sections:** profile/organization, roles, status, credentials, actions; sidebar labels unchanged.
3. **Email and in-app content per rule** (V16): reusable in-app templates (create, edit, duplicate, preview, activate), rule overrides, placeholder
   registry with a PHI-free in-app subset, length limits, a Content step in the wizard, defaults for existing rules, delivered text never rewritten.
4. **Legacy admin retired** (audit in `PHASE_2_2_LEGACY_RETIREMENT_AUDIT.md`): menu entry removed, old routes forward to Alerts, routes/escalation and
   earlier-email management moved into Alerts > Delivery, duplicate-email guard, backend and history untouched.
5. **Names/nav:** Management "Notifications" (heading too), Administration "Alerts"; browser tests click the sidebar link, the bell's "View all",
   a direct URL, in light and dark.
6. **Tasks clickable** and 7. **deep links:** one mechanism (`DeepLinks`, `DeepLinkNavigator`, `CaseRecordDialog.focus`) for bell, Notifications and Tasks;
   a click only navigates; deleted or inaccessible targets give a message.
8. **Severity** INFO/NORMAL/HIGH/CRITICAL (V15), see `PHASE_2_2_MIGRATIONS_AND_SEVERITY.md`; test that a new CD/Links order is NORMAL.
9. **BMS_CACHE relay** (V17) and 10. **actionable candidates:** `PHASE_2_2_INTAKE_RELAY.md`.
11. **No regression** of the `551e2af6` UI work (its browser tests are part of the suite and pass).

## 3. Migrations

V15 `notification_severity_deep_links`, V16 `channel_content_templates`, V17 `bms_cache_intake_relay`: additive, idempotent, no data changes, rollback
notes in each file and in `PHASE_2_2_MIGRATIONS_AND_SEVERITY.md`. Apply V15-V17 before the code (a dev database on `ddl-auto=update` does not widen the old
severity check constraint). Flyway stays disabled.

## 4. Test results (exact)

* **Last complete `mvn clean verify`** (scratch PostgreSQL and `PRISM_E2E=true`, ~27 min): **1,739 tests, 0 failures, 1 error, 0 skipped.**
  The one error was `Phase1AcceptanceBrowserTest.anAdministratorCanMarkAPatientForDeletionAndRestoreIt` (see 5).
* The run before it (earlier code state) had 4 failures and 2 errors: three tests that had not been updated for the new work (severity table, security-chain
  count 2 to 3, authorization allowlist for the two machine-called relay methods) and three browser tests that failed under load. After the fixes the
  three test-maintenance failures pass, and the three browser tests passed in the last full run.
* After the one-line timing fix, `Phase1AcceptanceBrowserTest` was re-run on its own: **7/7 pass**. **A third complete run was not made**, so the
  fixed state has not been seen green in one full run. Please run `mvn clean verify` once more before relying on the figure.
* Not run: TestBench integration tests (`-Pit,production`, needs a licence); `MainViewIT` is a known environment failure under a `-Dtest` filter.
* Not verified with real systems: Keycloak (simulated through the existing admin-client tests), dcm4chee/BMS_CACHE (stub archive and simulated sender),
  SMTP (stub). See section 6.

## 5. Defects found and fixed during this work

* The relay controller threw a `NullPointerException` (null unboxing in a ternary) for a report without the optional `instanceCount`; a failure there is
  shown to the sender as a 302 to the login page because the error dispatch falls into the other chain. Fixed; covered by the browser test.
* The Incoming study dialog footer did not wrap: with seven or more actions "Dismiss..." was clipped out of reach. Now wraps.
* `Select` label generators receive `null` for the empty item (an NPE took down the whole Notifications page while it was being built): null-safe.
* Test only: the pending-deletion Restore click is lost if it happens during the grid re-render; the test now waits for the list to settle (this was the
  only failure of the last full run).

## 6. Manual verification needed (real systems)

**Keycloak (non-production realm):** create a user with and without a temporary password (user must be forced to change it at first login; no email
unless ticked); set a temporary password on an existing user as SYSTEM_ADMIN and confirm ADMIN sees the button disabled with the reason; try the
last-admin and self-protection cases; a failure mid-way (for example group assignment) should report the other steps as done.

**DICOM / BMS_CACHE (non-production archive first):** follow section 6 of `PHASE_2_2_INTAKE_RELAY.md`. Establish which mechanism the installed archive
offers (audit logging, export rule/queue, or a bounded receive-time QIDO query), build the agent to post PHI-free events, configure the token digest and
the QIDO-RS endpoint credential on the server, and test: new study, later series, duplicate, other source AE, agent restart mid-batch, relay off/on,
Prism restart, archive unreachable. Confirm the one-study QIDO request returns the attributes Prism asks for.

**Email:** with a test SMTP account, check that a converted earlier-email event and a rule that covers the same people send one message, not two.

## 7. Decisions that need approval

1. The Alerts tab is still labelled "Email Templates" although it now also holds in-app templates (rename to "Templates"?).
2. When several rules match one event and set in-app text, the lowest rule id wins.
3. Default route of `STUDY_RECEIVED` is the Prism group; ORDER_READY_FOR_BMS = NORMAL, ORDER_CANCELLED = INFO, deadline-near = NORMAL.
4. The earlier (Phase 1) event emails, whose default body contains the patient name, keep being sent until an administrator converts or stops each event.
5. The relay's lookup is QIDO-RS only (no C-FIND); the activation time is the first time the relay is switched on.
6. CRITICAL is never a default; only a component marked critical being down is critical. Is that the intended meaning of "confirmed major incident"?
7. The production-side agent is out of scope here and needs an owner and a design review.
