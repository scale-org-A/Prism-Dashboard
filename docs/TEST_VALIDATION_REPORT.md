# Test and Validation Report

Compiling is not testing. This report separates what was **run and observed**, what was **checked by reading**, and what
was **not checked at all**. All test data is synthetic (obviously fake names, `TEST-n` ids, `example.test` addresses);
no real patient data is used by any test.

## 1. Result

`mvn clean verify` — **BUILD SUCCESS**, 198 tests, 0 failures, 0 errors.

| Run | Command | Tests | Skipped |
|---|---|---|---|
| Fresh checkout, nothing else installed | `mvn clean verify` | 198 | **16** (needs a disposable PostgreSQL) |
| With a disposable PostgreSQL | `PRISM_TEST_PG_ADMIN_URL=jdbc:postgresql://127.0.0.1:55432/postgres PRISM_TEST_PG_USER=scratch mvn clean verify` | 198 | 0 |

The 16 database-dependent tests (migrations, entity/schema agreement, full-application wiring and security chain) skip cleanly unless
`PRISM_TEST_PG_ADMIN_URL` (+ `PRISM_TEST_PG_USER`, optional `PRISM_TEST_PG_PASSWORD`) points at a **scratch** server whose role can create
databases. Each test creates and drops its own database. **Never point it at a database with real data.** The ordinary tests use an in-memory
H2 database and mocks and need nothing.

Baseline before the work: the code did not compile, and the 9 existing tests could not run.

## 2. Tests by area

| Class | Tests | What it proves |
|---|---|---|
| `PatientDeletionIntegrationTest` | 11 | Soft delete rules, share revocation on delete, restore does not revive shares, stale detached copy cannot modify or un-delete, 30-day gate, full permanent delete (rows, files, empty folders, audit survives and omits the name), **filesystem failure after commit is retried**, **database failure rolls back and touches no file**, out-of-root path never deleted, legal hold, non-admins and anonymous rejected |
| `SecureShareServiceTest` | 18 | Failed attempts persist, correct code blocked after too many, lifetime lock after 15, single-use and 10-minute codes, resend cooldown and hourly cap, email failure leaves no code, revoke/expiry/pending-deletion/download-limit, only listed files authorized, token stored hashed, failed link email revokes the share, role checks, audit text has no token/code/address |
| `SecureShareControllerTest` | 9 | Unverified/expired session, content type from extension (not client claim), non-previewable types download-only, out-of-root and missing files, download counted only after the file resolves, revoked share denies a verified session |
| `ShareProtectionTest` | 6 | Rate limiter windows, headers on pages vs. files, per-client and per-link limits |
| `CaseCorrectionIntegrationTest` | 16 | Open/complete/cancel lifecycle, **original completion time never changes**, history and numbering, one open per case, authorization (defaults to admin only), blocking issue rolls back, no bypass through rollback/override/return/edit, permanent deletion removes corrections but keeps audit |
| `DashboardPreferenceServiceTest` | 13 | Defaults, round trip, isolation by Keycloak subject (not login name), no write when unchanged, reset, corrupt/hostile stored data, **concurrent first saves → one row**, no stable id, anonymous rejected |
| `KeycloakUserServiceTest` | 14 | ADMIN-only on every operation, **last-admin protection**, self-lockout protection, only app roles assignable, group ids validated, creation validation (no password), reset rules, audit without secrets, failures do not claim success |
| `RestKeycloakAdminClientTest` | 10 | Real HTTP against a local stub: client credentials, bearer only on admin calls, token cache and refresh, 401 retry, sanitized errors (secret/token/body never in messages), unreachable server, Location→id, read-modify-write enable/disable, supported endpoints |
| `KeycloakAuthorityMapperTest` | 7 | Role/group mapping, `/BMS` normalization, malformed input, login and JWT paths agree |
| `AuthorizationMatrixTest` | 9 | **Real method-security interceptors** for ADMIN, PRISM-admin, USER, VIEWER, BMS-only, role-less and anonymous accounts across 13 actions |
| `ThirdPartyAndWorkflowRulesTest` | 21 | Age-16 rule at the scan date, IMEKA/DuraMap/Neuroreader rules, DuraMap fallback reset, finalization readiness, transitions, timestamps, rollback/override rules, backlog #10; documents the minor/Neuroreader contradiction |
| `CaseRecordServiceTest` | 9 | Pre-existing tests, now compiling |
| `AuditActorTest` | 4 | Audit actor is the signed-in user, never overridden when explicit, `SYSTEM` for background work |
| `IncomingDicomStoreTest` | 8 | UID validation, traversal blocked, unsolicited refused, oversize refused and cleaned, independent concurrent retrievals, release deletes |
| `DicomStoreScpLoopbackTest` | 5 | **A real DICOM association to the real receiver**: announced object accepted; unsolicited, hostile-UID, oversized and replayed objects refused with a failure status and nothing written |
| `DicomRetrieveServiceTest` | 8 | Success sequence (expect → import → mark IMEKA → audit → clean up), invalid ids, pending-deletion and duplicate refusal, archive failure explained, "success" without arrival is a failure, non-PDF never stored, import failure leaves no orphan |
| `PatientFileUploadTest` | 8 | Generated names, content must match extension, size enforced on received bytes, hostile file names, pending-deletion refused, no orphan on database failure |
| `StartupConfigurationCheckTest` | 6 | Refuses to start without secrets, names settings never values, production warnings |
| `MigrationCompatibilityTest` *(needs scratch DB)* | 8 | Fresh V1+V2; **existing install with data baselined at 1 then migrated, rows intact**; idempotent re-run; one open correction enforced by the database; widened check; unique study link; **historical duplicates do not block the migration**; unique preferences |
| `EntitiesMatchMigratedSchemaTest` *(scratch DB)* | 1 | Hibernate `ddl-auto=validate` accepts the schema built only by the migrations |
| `ApplicationContextWiringTest` *(scratch DB)* | 7 | **The whole application starts** (security, JPA on PostgreSQL, Vaadin) with a stub OIDC discovery document; **every `@Route` view's constructor dependencies resolve**; two security filter chains present; through the real chain: share pages need no login and carry CSP/Referrer-Policy/nosniff/X-Frame-Options, **public form posts without a CSRF token get 403**, file endpoints give a plain 403, per-address rate limiting returns 429 |

## 3. Checks that the tests can fail (mutation checks)

A passing test proves little if it cannot fail. Two safety-critical fixes were deliberately removed to confirm the tests catch them; each was restored:
- Removing `noRollbackFor` from `verifyAccessCode` → exactly the two attempt-limit tests failed (this is the original defect, F5).
- Disabling the last-administrator check → both last-admin tests failed.
Other tests were *not* mutation-checked. The permanent-deletion rollback test does force a real failure mid-transaction (a spy throws) and asserts the file and rows are untouched, but the guarantee was not separately proven by breaking the code.

Bugs found *by* the tests while writing them: psql-only `\unrestrict` lines in the generated V1 baseline (PostgreSQL rejected them); the security
expression failing closed with `IllegalArgumentException` when no authentication exists at all; two assumptions in my own tests (clock sharing,
`f` vs `false`). All fixed.

## 4. Verified by observation outside JUnit
- Backup script run against a throwaway database: archive verified readable, SHA-256 written; **restore into another disposable database succeeded** (14 tables).
- Bash and PowerShell scripts syntax-checked. The encryption check, run without elevation, refused to report and exited non-zero, as designed.
- Read-only aggregate/metadata queries on the development database established facts used in the audit (row counts, constraint definitions, table owners,
  absence of duplicate study UIDs). No data was modified there.

## 5. Not tested — do not assume these work

| Area | Why not | Residual risk |
|---|---|---|
| Any UI rendering or interaction (all dialogs, the Pending Deletion tab, Customize dialog, Users page, share dialogs, correction panel, upload widget) | No browser was run; Vaadin cannot be driven by JUnit here. Compiles, wiring verified, behaviour **not** observed | Layout or interaction defects; `UploadHandler` behaviour with the real client (including that the security context is present in the upload request thread) |
| Unauthenticated redirect for Vaadin routes | MockMvc cannot run Vaadin's own access filter (needs a servlet container) | Verify manually (checklist §11) |
| Real Keycloak 26 | Not installed | Admin API contract differences; token claims actually emitted |
| Real PACS / C-MOVE / C-FIND / C-ECHO | No test endpoint authorized | Only the receiver and the move *result handling* are tested; archive interoperability is not |
| Real SMTP | Not available / not authorized | Message content and delivery |
| TLS, reverse proxy, forwarded headers | No deployment | Config only reviewed |
| Disk/database/file encryption | Needs elevation and a target host | Not verified anywhere; not claimed |
| Windows service / scheduler under load | — | Cleanup scheduler tested directly, not over time |
| Performance and large uploads (100 MB) | Not run | Streaming design should hold; not measured |
| Concurrency across multiple application instances | Single node assumed | In-memory rate limits, last-admin lock |
| Migrations on the real `prism_dash` | Deliberately not touched | Differences between the live schema and V1 (checklist §4.3 step 2) |
| `MainViewIT` (starter TestBench test) | Needs TestBench licence and a browser; belongs to the `it` profile | Unrelated scaffolding |

## 6. Reproducing
```
mvn clean verify                                   # 198 tests, 16 skipped
# optional, against a throwaway PostgreSQL with a role that can CREATE DATABASE:
set PRISM_TEST_PG_ADMIN_URL=jdbc:postgresql://127.0.0.1:55432/postgres
set PRISM_TEST_PG_USER=scratch
mvn clean verify                                   # 198 tests, 0 skipped
```
A scratch PostgreSQL can be created from the installed binaries without touching an existing server:
`initdb -D <empty dir> -U scratch --auth=trust` then `pg_ctl -D <dir> -o "-p 55432 -c listen_addresses=127.0.0.1" start`.
(`--auth=trust` is acceptable only because it listens on loopback and holds no data; delete the directory afterwards.)
