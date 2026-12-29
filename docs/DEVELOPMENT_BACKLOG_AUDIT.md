# Development Backlog Audit

Audit of the repository before and during the backlog work. It records what was actually found, not what the backlog
text assumed. Nothing here was taken on trust: each finding was confirmed in code, configuration, a test, or a
read-only query (aggregate counts and metadata only, no patient fields).

Branch: `feature/dashboard-backlog-completion` (from `main` at `ad662f30`). Nothing was pushed or merged.

## 1. Baseline as found

| Item | State |
|---|---|
| Working tree | Uncommitted work in `CaseRecordDialog`, `CaseIssueRepository`, `CaseRecordService`, plus an untracked `PatientDeletionService`. Preserved and built on. |
| Compile | **Failed.** `CaseRecordDialog` gained a constructor argument (`PatientDeletionService`) but 8 call sites in 6 views were not updated. |
| Unit tests | 1 test class (9 tests), **did not compile**: it built `CaseRecordService` with 4 arguments, the constructor already took 6. |
| App startup | Would have **failed**: `CaseRecordRepository.deleteByCaseRecord(CaseRecordEntity)` is a derived query on a property that does not exist, which Spring Data rejects at startup. |
| Method security | **Inert.** `@PreAuthorize` appeared on the deletion methods but `@EnableMethodSecurity` was nowhere in the project. |
| Duplicate logic | Permanent deletion existed twice (`CaseRecordService` and the new `PatientDeletionService`) with different behaviour; neither removed files safely. |
| Secrets | `application.properties` held the PostgreSQL password and the Keycloak client secret in clear text, committed to git. |
| Repository hygiene | `node_modules/` (thousands of files), JVM crash logs (`src/hs_err_pid*.log`, `src/replay_pid*.log`) and a file named `elect conname, pg_get_constraintdef(oid)` (a pasted `psql` listing) are tracked. |

### Environment discovered
- **PostgreSQL 18.4** is running locally. `prism_dash` holds **314 case records (2024-10 to 2026-08), 101 audit rows, 12 files, 5 shares**, mostly `COMPLETED`.
  That is operational data, not a synthetic set, so it was never used for tests or schema work. A separate, throwaway PostgreSQL cluster
  (own data directory, loopback port 55432) was created for migration and wiring tests and discarded.
- Role `bms` has no `CREATEDB`. Tables `case_secure_share` and `case_secure_share_file` are owned by `postgres`, not `bms` (see F14).
- **Keycloak is not installed or running** (nothing on 8843, no installation found). Docker's daemon is stopped. No Python/Node.
- Maven 3.9.15, JDK 17 (Corretto). Windows PowerShell blocks unsigned scripts by default.

## 2. Findings

Severity: **Critical** = data exposure, or the product cannot run · **High** = security/integrity weakness · **Medium** · **Low**.
Status: **Fixed** (code + test) · **Mitigated** · **Open** (needs a decision or an action outside the code).

| # | Finding | Sev. | Status |
|---|---|---|---|
| F1 | Build broken at 8 call sites; tests uncompilable. | Critical | Fixed (dialog factory; tests updated) |
| F2 | Invalid derived query `CaseRecordRepository.deleteByCaseRecord` would stop the app starting. | Critical | Fixed |
| F3 | `@PreAuthorize` not enforced (no `@EnableMethodSecurity`). Admin-only deletion was unprotected below the UI. | Critical | Fixed; tested through the real interceptors |
| F4 | **`VIEWER` was not enforced anywhere** (`canEdit()` existed and was never called). Any authenticated account could change patient data via the service layer. | High | Fixed (`AccessPolicy`, service-layer rules, 9-case matrix test) |
| F5 | **Secure-share code attempts were not counted.** `verifyAccessCode` is `@Transactional` and throws a `RuntimeException`, so Spring rolled back the failed-attempt increment: unlimited guesses of the 6-digit code. Requesting a new code also reset the counter. | Critical | Fixed (`noRollbackFor`, single-use codes, resend cooldown/cap, 15-failure lock). Verified by removing the fix and watching exactly the two attempt tests fail. |
| F6 | Share downloads trusted the client-supplied content type and could render any stored type inline (stored-XSS risk on the app's origin). | High | Fixed (type from extension, inline only PDF/PNG/JPEG, `nosniff`, root confinement) |
| F7 | Shares: no revoke UI, no rate limiting, stayed usable for a patient pending deletion, email failure left an undelivered active share, no audit. | High | Fixed |
| F8 | **DICOM receiver wrote the network-supplied SOP Instance UID as a file name** (path traversal) and accepted objects from anyone at any time. | Critical | Fixed (UID validation, announced-object allow-list, size limit, atomic write). Verified with a real DICOM association. |
| F9 | Retrieval used a global "last received file": under concurrency, or after a silent failure, it could attach another patient's (or a previous) report. | Critical | Fixed (per-UID wait, serialized, PDF check, received file deleted) |
| F10 | Retrieval audit call had event type and message swapped; most transitions were audited as actor `"SYSTEM"`. | Medium | Fixed (actor resolved from the signed-in user) |
| F11 | Uploads buffered whole files in heap (up to 100 MB × 10 per user), trusted the declared size, and never checked content against the extension. Used deprecated Vaadin APIs. | High | Fixed (`UploadHandler` streaming, limits on received bytes, signature check, no orphan files) |
| F12 | Secrets in `application.properties` and in git history. | Critical | File cleaned; **rotation is yours to do** (checklist §0) |
| F13 | No migrations; Hibernate `ddl-auto=update` is the only schema management. The live database also has a stale enum check (`final_outcome`) that does not match the current enum. | High | Flyway added (off by default), V1/V2 written and tested, check widened |
| F14 | `case_secure_share*` owned by `postgres`: the app role cannot add the new share columns. | High | **Open: DBA action** (checklist §4.1) |
| F15 | Summary page: the ordering/visibility controls in the code were never rendered; dialog callbacks refreshed an invisible container, so the visible dashboard did not update after saving a patient. | Medium | Fixed (callbacks; real preferences model) |
| F16 | IMEKA "uploaded" timestamp stayed after the status moved away from UPLOADED. | Low | Fixed |
| F17 | **Minors and Neuroreader contradict each other** in the code: finalization and the Processing screens require Neuroreader for minors; the edit/save path and "images received" reset it to `NOT_SENT` for minors; the Summary page shows only DuraMap. | Medium | **Open: business decision.** Characterization test documents current behaviour. |
| F18 | Backlog #14 asks for a DuraMap completion status; the code states the opposite rule ("DuraMap is finished once sent; only NOT_SENT/SENT/ERROR"). | Low | **Open: business decision.** Not changed. |
| F19 | Repo hygiene items in §1 plus leftover starter `MainViewIT`. | Low | **Open** (recommend `git rm --cached` for `node_modules`, crash logs, and the stray file; not done to avoid a huge unreviewable diff) |
| F20 | Audit, DICOM and Notification pages were guarded only by a check inside the view constructor. | Medium | Fixed (`@RolesAllowed("ADMIN")` + service-layer rules) |
| F21 | No optimistic locking on `case_record`: two people saving the same case can overwrite each other; a stale dialog could silently un-delete a patient. | Medium | Mitigated for deletion state (persisted state is re-checked on every mutation); **general lost-update risk remains** |
| F22 | Audit text of older events includes patient names. | Medium | **Open: policy decision** (newer events use initials + ID) |
| F23 | `ddl-auto=update` is still the development default; production profile uses `validate`. | Medium | Mitigated |
| F24 | The Vaadin UI sets no Content-Security-Policy (Vaadin's runtime needs inline script/style). `/share/**` pages have a strict one. | Low | Documented |
| F25 | Share tokens are in the URL path, so proxy/access logs contain them. | Medium | Mitigated (`Referrer-Policy: no-referrer`); proxy log scrubbing is a deployment task |

## 3. Backlog issues (`github-issues.json`) versus the code

| # | Title | Status found | Now |
|---|---|---|---|
| 22 | Study linking data validation | Already implemented: a comparison dialog warns on mismatch and never overwrites automatically. | Unchanged; verified by reading the flow |
| 21 | Patient file retention policy | Missing. | **Foundation only**: minimum-record-age gate, legal hold, soft delete + durable file cleanup. Automatic deletion not built (needs the retention policy, checklist §10). |
| 20 | Missing-image notification workflow | Partial: error notifications exist; no overdue-image detection. | **Not implemented** (needs rules: how many days, who to notify). |
| 19 | Reopen completed cases | Missing (only a generic rollback). | **Done** as the correction workflow (Decision 3). Generic moves can no longer reopen a completed case. |
| 18 | Prevent duplicate study UID linking | Service-level check existed; no database guard. | Unique index added to V2 (created only if no duplicates exist; none do today). |
| 17 | Consolidate Invoice Sent | One field/service, several copies of the control. | One shared `InvoiceSentDateField` for the two lists; the two dialog fields still save through the same service method. |
| 16 | Upload messaging | Messaging already lists allowed types and the size limit. | Resolved; upload modernized |
| 15 | Internal processing error tracking | Issue system has `INTERNAL_PROCESSING` source. | Unchanged |
| 14 | Completion status for Neuroreader/DuraMap | Neuroreader `COMPLETED` existed in service and grid but was missing from the dialog's options. DuraMap rule conflicts (F18). | Neuroreader fixed; DuraMap **decision needed** |
| 13 | Administrative user management | Missing. | **Done** (Decision 4) |
| 12 | Workflow rollback | Implemented. | Hardened (cannot start from COMPLETED) |
| 11 | "Processing Started" message | Message said "Processing started." | Text matched |
| 10 | Error submission fails for processing cases | Old restriction already gone from `markCaseAsError`. | Regression test added |
| 9 | Live-update dialog after retrieve | Files refreshed, results list stayed open. | Results list closes on success |
| 8 | ANDI age 16+ | Already implemented (`< 16` at scan). | Regression tests added |
| 7 | Hover behaviour on grids | UI/CSS. | **Not done** (cannot verify visually) |
| 5 | Clean up dialog UI | UI redesign. | **Not done** (out of scope per the brief) |
| 4 | Cancelling the date dialog leaves the status changed | UI behaviour. | **Not done** (cannot verify visually) |

## 4. What was not assessed

Real PACS, real Keycloak, real SMTP, browsers (no UI was rendered or clicked), TLS termination, the production host, and
disk encryption (the check scripts need elevation and a deployment to point at). See `TEST_VALIDATION_REPORT.md`.
