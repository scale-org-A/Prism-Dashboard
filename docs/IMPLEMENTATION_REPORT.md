# Implementation Report

What was built, why it is shaped the way it is, and what is deliberately left alone. Findings that motivated each
change are in `DEVELOPMENT_BACKLOG_AUDIT.md` (referenced as F#). Evidence for each claim is in `TEST_VALIDATION_REPORT.md`.
Operational steps are in `DEPLOYMENT_SECURITY_CHECKLIST.md`.

Eight focused commits on `feature/dashboard-backlog-completion` (113 main and 24 test source files in total): 61 files
added, 39 modified. Nothing was pushed or merged.

## 1. The six architectural decisions

### Decision 1 — Patient deletion (30-day soft delete, then admin-approved permanent deletion)
- **Soft delete** (`CaseRecordService.markForDeletion`): admin-only, mandatory reason, eligibility = now + 30 days, all active
  secure shares revoked immediately (restoring does *not* revive them), audit entry. Pending patients disappear from every
  normal list (`findAll`, the issues query), and every mutation path rejects them — checking the **persisted** state, not just the
  possibly stale in-memory copy.
- **Restore** (`restorePatient`): admin-only, audited.
- **Permanent deletion** (`PatientDeletionService.permanentlyDeletePatient`), one transaction:
  eligibility check (pending, 30 days elapsed, **no legal hold**, optional minimum record age) → queue a
  `file_cleanup_task` row per stored file → audit entry (case id only, no name) → delete shares, issues, corrections,
  file rows and the case. **Files are deleted only after commit**; failures are retried by a scheduler with back-off, and a path outside
  the storage root is rejected and never deleted. Any database failure rolls everything back, including the queue rows, so no file is touched.
- Never touches the PACS. Audit rows survive (no foreign key from `audit_event` to the case).
- **UI**: Manage > Patients has an admin-only "Pending Deletion" tab (requester, date, eligibility countdown, reason, Restore,
  Delete Permanently with a typed `DELETE` confirmation). No general "deletion status" column was reintroduced in the main grid.
  The patient dialog gained Legal Hold / Release Legal Hold and a read-only Save for pending patients.
- Constructor-injection errors in the views are resolved structurally: `CaseRecordDialogFactory` owns the dialog's dependencies
  (one place to add the next one), and `ManagePatientsView` was reduced to the four services it uses.
- Policy documented rather than invented: legal hold and `prism.retention.minimum-record-age-days` (default 0) exist so
  the organization can express retention; the code does not decide a retention period.

### Decision 2 — Organization authorization foundation (no isolation yet)
- `KeycloakAuthorityMapper` is the single translation of token claims to authorities, used by the OIDC login and the JWT converter:
  realm roles → `ROLE_*`; groups → `GROUP_*` with Keycloak's leading slash removed and case normalized (`/BMS` → `GROUP_BMS`; this
  was a latent bug — the previous code produced `GROUP_/BMS` for full-path groups).
- `CurrentUserService` exposes the stable Keycloak subject and the normalized organization groups.
- `OrganizationAccessPolicy` is the seam for later ownership rules; its only implementation allows everything, so **patient visibility is unchanged**.
- Group *membership* is managed in the Users page (Decision 4). Defining groups stays in Keycloak.
- Tests: mapper cases (blank, malformed, nested, case) and agreement between the login and JWT paths.

### Decision 3 — Completed-case corrections
- `case_correction` is its own entity: per-case number, **snapshot of the original completion time**, reason, requester,
  resolution notes, resolver, return state, linked issue. Cycles are closed, never reused.
- Lifecycle: `COMPLETED → REPORT_CORRECTION_REQUIRED → COMPLETED | PROCESSED` (complete) or `→ COMPLETED` (cancel).
  **`completedDate` is never touched**; returning to Processed and completing again keeps the original (the existing
  `markCompleted` already only stamps a null date, now covered by a test).
- Opening needs a reason; closing needs notes; closing to Completed is refused while another blocking issue is open (and the whole step rolls back).
  A blocking `REPORT_CORRECTION` issue surfaces the open correction in the Errors view.
- One open correction per case, enforced by a row lock in the service **and** a partial unique index in the database.
- Generic moves can no longer reopen or edit a completed case: rollback, admin override, return-to-processing and
  `saveEditedCase` refuse (otherwise the new workflow could be bypassed).
- **Policy decision (documented, not invented):** no approval rule exists, so the default is administrators only, configurable
  through `prism.corrections.request-roles` / `resolve-roles`.
- UI: a Corrections panel in the case dialog (state banner, original completion date, history grid, actions) and a Correction
  column in the Completed list (“Correction in progress”, “Corrected (n)”).

### Decision 4 — Keycloak user management
- `RestKeycloakAdminClient` (Spring `RestClient`, no new dependency): client-credentials service account, token cached in server
  memory only, 3 s connect / 10 s read timeouts, one refresh-and-retry on 401, errors reduced to safe messages (no URLs, bodies, tokens).
  Uses only the Admin REST API.
- `KeycloakUserService` (ADMIN only): search, details, create (no password — Keycloak emails a set-password/verify link),
  enable/disable, grant/revoke roles, add/remove groups, send password-reset email. Rules enforced in the service:
  only the configured application roles can be assigned (never a Keycloak admin role); the last enabled `ADMIN` cannot be disabled
  or demoted; administrators cannot disable or demote themselves; group ids must exist; input validation; every change audited without secrets.
- `ManageUsersView` (`@RolesAllowed("ADMIN")`) re-reads Keycloak after each change, including after a partial failure, so the
  screen never shows a state Keycloak does not hold. Disabled with an explanation if no credentials are configured.
- Least privilege and setup are in the checklist §2.2. **Not run against a real Keycloak** (none available).

### Decision 5 — Persistent dashboard preferences
- `user_dashboard_preference`, keyed by the Keycloak **subject** (not the login name), holding a small versioned JSON document.
- The live Summary page draws seven widgets: the ordering/visibility controls in the old code were never rendered (F15). The model
  therefore covers what exists: visibility of each widget, order of the four lower sections, and one-per-row vs two-per-row.
- `DashboardPreferenceService`: reads are lenient and sanitized (corrupt or hostile stored data falls back to defaults), a save with no change
  performs no write, concurrent first saves converge on one row, reset deletes the row, a session with no stable identity gets
  defaults and cannot save. Preferences are presentation only: nothing in them affects what data a user may see.
- UI: a Customize dialog (visibility, layout, order, reset).

### Decision 6 — Application security and encryption configuration
Implemented: service-layer authorization (`AccessPolicy`); secure file handling (§3); no secrets in tracked config with fail-fast start-up
checks; PHI-safe logging (the remaining `System.out`/`printStackTrace` removed; logs carry exception types, not messages or names); session/cookie
and error-page hardening; production profile; TLS guidance; encryption verification scripts; backup tooling; Flyway migrations.
**Not done by design:** no disk, partition, BitLocker/LUKS, key or infrastructure change was made. The scripts only *report*;
encryption at rest is **not** claimed anywhere and was **not verified** on any machine (the check needs elevation and a target deployment).

## 2. Other sections of the brief

| § | Topic | Result |
|---|---|---|
| 6 | Secure-share hardening | Done — see below |
| 7 | Authorization audit | Done for the service layer and admin routes; CSRF on public posts verified end to end |
| 11 | Workflow validation | Transitions, required metadata, timestamps and overrides covered by regression tests; two evidence-based fixes (stale IMEKA upload time; DuraMap rule on the edit path); no timestamps fabricated |
| 12 | Third-party processing | Characterized and tested; contradictions reported, not "fixed" (F17, F18) |
| 13 | DICOM | Receiver security, retrieval correctness, timeouts, failure messages, duplicate retrieval; see below |
| 14 | Vaadin modernization | The deprecated `Upload`/`MultiFileMemoryBuffer` API replaced; the only other deprecation (dcm4che `readDataset`) fixed. No framework upgrade. |
| 15 | UI refactoring | **Partial**: `CaseRecordDialogFactory`, shared `InvoiceSentDateField`, shared confirm dialog inside the correction panel. The large duplicated blocks in `CaseRecordDialog` (2.8k lines) and `SummaryView` were not restructured: no UI could be rendered to check a refactor. |
| 16 | Audit logging | Covers creation, transitions, overrides, corrections, issues, deletion lifecycle, legal hold, shares (create/revoke/verify/lock/download), Keycloak changes. Actor is now the real user. Open: names in older audit text (F22). |
| 17 | Migrations | Flyway V1/V2, off by default, tested on a disposable PostgreSQL; rollback and baseline procedure documented |
| 18 | Tests | 198 automated tests, see the validation report |

### Secure-share hardening (§6)
- Verification code: single use, 10-minute expiry, 5 wrong attempts per code, 15 over the life of a share (then the share locks),
  60 s resend cooldown, 5 sends per hour. The counters are committed even though an exception is thrown (the original defect, F5).
- Every request re-validates the share, so revoking, locking, expiry, an exhausted download budget, or the patient entering pending
  deletion take effect immediately — including for browsers that already verified. Downloads are counted under a row lock.
- File-level authorization: a file is served only if it is a member of *that* share; type from extension; inline only for PDF/PNG/JPEG;
  `nosniff`, `no-store`; paths confined to the storage root; missing files and denials produce a plain 403.
- `ShareProtectionFilter`: strict CSP/Referrer-Policy/Permissions-Policy/X-Frame-Options on pages, frame-denial on files, per-client and per-link
  rate limits (429 with Retry-After). CSRF protection on the public POSTs is verified.
- Email failure: a verification email that cannot be sent stores no code; a share-link email that cannot be sent revokes the new share and says so.
- Staff: list and revoke shares in the Files section; create/revoke/list need ADMIN or USER; audit events contain no tokens, codes or addresses.

### DICOM (§13)
- Receiver: accepts only an object a retrieval has announced, with a validated SOP UID, a size cap and atomic write; unsolicited, hostile and oversized
  objects get a failure status and write nothing; optional calling-AE allow-list; echo capability added; clean shutdown.
- Retrieval: serialized; waits for its own UID; success requires the object to arrive and be a real PDF; the received DICOM (it carries demographics)
  is deleted; pending-deletion patients and duplicate retrievals are refused; failures carry an explanation (for example "archive does not recognise the AE title");
  timeouts on every association (connect 10 s, response 30 s, between-message 120 s).
- Study linking (#18, #22) already blocked duplicates and warned on demographic mismatch; a database guard was added.
- Not done: automatic retry of a failed retrieval (the user can retry; duplicates are refused safely).

## 3. Architectural components added or changed

New packages/areas: `keycloak/` (client, service, models), `config/` (`AccessPolicy`, `CorrectionPolicy`, `KeycloakAuthorityMapper`, `ShareProtectionFilter`,
`FixedWindowRateLimiter`, `StartupConfigurationCheck`, `VaadinErrorHandlerConfig`, `AppConfig` with the shared `Clock`).

New entities/tables: `CaseCorrectionEntity`, `FileCleanupTaskEntity`, `UserDashboardPreferenceEntity`. New columns: `case_record` legal hold (4), `case_secure_share` abuse limits (5).

New services: `PatientDeletionService` (rewritten), `FileCleanupService`, `CaseCorrectionService`, `DashboardPreferenceService`, `KeycloakUserService`,
`IncomingDicomStore`, `Dcm4cheMoveClient`, `UploadedFileValidator`. Rewritten: `SecureShareService`, `SecureShareController`, `DicomStoreScpService`, `DicomRetrieveService`.

UI: `CaseRecordDialogFactory`, `CorrectionPanel`, `InvoiceSentDateField`, `ManageUsersView`, Pending Deletion tab, Customize dialog, share management dialog.

## 4. Database migrations added
`V1__baseline_schema.sql` (pre-existing schema) and `V2__corrections_holds_preferences_share_limits.sql` (additive, idempotent).
Flyway is **disabled by default** and never baselines automatically. Procedure, ownership caveat and rollback: checklist §4.

## 5. Security controls (summary)
Service-layer RBAC · persisted-state guards on pending deletion and completed cases · row-locked single open correction · secrets out of config + fail-fast ·
share brute-force/replay/rate controls · content-type and path confinement · DICOM receiver allow-listing and traversal defense · least-privilege Keycloak client ·
last-admin and self-lockout protection · PHI-safe logging and sanitized error pages · secure cookie/forwarded-header profile · verified backups.

## 6. Decisions and actions that remain with you
1. Rotate the exposed database and Keycloak secrets (checklist §0).
2. Fix ownership of `case_secure_share*` or run V2 as the owner (F14).
3. Baseline/migrate deliberately (checklist §4.3).
4. Minors and Neuroreader (F17); DuraMap completion (F18).
5. Retention period and whether automatic cleanup (#21) should exist; two-person approval for permanent deletion.
6. Who may open/close corrections; whether older audit text may keep patient names.
7. Overdue-image notification rules (#20); UI items #4, #5, #7.
8. Repository hygiene (F19).

## 7. Limitations (honest list)
Unverified in a browser or against real Keycloak/PACS/SMTP. Rate limiting and the last-admin lock are per-instance. No optimistic locking for general case edits.
`rollbackWorkflowStatus` leaves later-stage timestamps (for example `processedDate`) in place; they are rewritten when the case is finalized again.
Admin override to COMPLETED leaves `completedDate` empty (no timestamp is invented). The `MainViewIT` starter test is not run (needs TestBench and a browser).
