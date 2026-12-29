# Phase 2 Implementation Report

Branch `feature/phase2-operations` (worktree `C:\Dev\prism-phase2`), from `feature/dashboard-backlog-completion` at `7a5dbf05`.
Nothing was pushed. Nothing was run against the operational database `prism_dash`, a real Keycloak, a real PACS or a real mail server.

Read this first: **if the Phase 2 branch is run against `prism_dash` with the development default `ddl-auto=update`, Hibernate will
create the V3 to V8 tables itself (not Flyway, and not as the migration scripts define them) at start-up.** Run Phase 2 only against a
scratch database or from a separate checkout until the supervised migration in `PHASE_2_DEPLOYMENT.md` has been done.

## 1. How the work was verified (and what that does not prove)

* A disposable PostgreSQL 18 on `127.0.0.1:55432` (role `scratch`) plus H2 slices. A passing Maven build is a regression signal, not proof
  of correct behaviour, so features were also exercised in a real browser (Playwright, installed Microsoft Edge) against the full
  application. The browser tests sign in through a **test-only identity provider** (`E2eSecurityConfiguration`, refuses to start with the
  `production` profile). Role enforcement, method security and CSRF stay on; only the identity provider is swapped.
* Most new tests were checked by **mutation**: break the production code, confirm a test fails, restore. Surviving mutants were fixed
  by strengthening the test (examples in section 5). Mutation runs used a lock-and-backup script with a restore check.
* Counts below are totals from full runs (backend + PostgreSQL + browser, nothing skipped) taken at the end of each stage.

| After stage | Tests | Notes |
|---|---|---|
| C | 431 | A to C together |
| D | 531 | |
| E | 642 | |
| F | 755 | |
| G | 803 | 34 backend + 14 browser added in G |
| H | 821 | the last full run before the Stage H commit (after the fixes in section 4) |

## 2. What was implemented

### Stage A: foundation (V3)
`SYSTEM_ADMIN` role (separate, not implied by ADMIN, enforced in services; the Users page can assign it only to system administrators);
user directory filled at login (`UserDirectoryService`); `JobRunRecorder` and `scheduled_job_run` for every scheduled job; the browser
harness; Phase 1 acceptance browser tests (section 7).

### Stage B: DICOM discovery and Incoming Studies (V4)
Endpoints (QIDO-RS or C-FIND) that are **disabled until enabled**, polling with a 60 second minimum interval, stabilisation (a study is
only "settled" after it stops changing), matching to cases by configurable rules, series records, an **Incoming Studies** queue, and
**staff-confirmed** linking. Nothing moves a case from UPCOMING to ACQUIRED automatically (`AcquisitionTransitionPolicy` has one
implementation, validated at start-up). Completeness has five honest states; `UNVERIFIED` when the archive reports no instance counts.
Discovery is read-only (GET / C-FIND / C-ECHO); no C-MOVE, C-STORE or deletion on a peer.

### Stage C: work management (V5)
Case ownership (own table, not a column on `case_record`, so stale whole-entity saves cannot overwrite it), tasks with events, links
between tasks and clinical issues, status history for every transition and for vendor status, SLA policies with business calendars and a
calculator with provenance (`RECORDED`, `AUDIT_DERIVED`, `DATE_ONLY`, `UNKNOWN`: nothing back-filled, unknown excluded from averages),
operational queues shown on the Overview (incoming studies today, cases in processing, incoming studies needing review, unmatched
studies, incomplete transfers, studies that failed their protocol check, my tasks, overdue tasks, cases past or approaching their SLA,
third-party processing failures, blocking case issues).

### Stage D: notifications (V6)
Notification model with per-user state, preferences, routing rules, a **durable email outbox** with a dispatcher and retry, escalation
(a record that a rule fired and who else was told), bell with server push and a polling fallback, Notification Center. New notification
subjects and bodies are generic (case number and site only). Legacy group emails now go through the outbox, with patient placeholders
stripped from subjects at enqueue time.

### Stage E: protocol validation (V7)
Rules with requirements, series metadata fetch, an evaluator, results with staff overrides (reason, audited), and issue creation.
A pass means "series detected by pattern with a stated evidence level". It never claims clinical protocol compliance.

### Stage F: system administration (V8)
Health components with latest state and history, incidents with a failure threshold, SYSTEM_ADMIN-only screens. No data or stale data is
`UNKNOWN`, never healthy. Components that contact another system (Keycloak, archives, DICOM peers, mail) are created **disabled**.
Messages are fixed text: no URLs, credentials, response bodies or patient data in stored health results.

### Stage G: UI/UX redesign (no migration)
Design tokens (`--prism-*`) with light and dark modes (contrast checked in a test), grouped navigation by role, patient workspace
changes, the Overview page, keyboard and screen-reader basics (skip link, focus handling, labelled controls), and read-only presentation
for the VIEWER role. Pages that a role may not use now show "page not found" instead of a raw access-denied error.

### Stage H: validation and documentation
`Phase2MigrationTest` (7), `ServiceAuthorizationCoverageTest` (4), `AuditReadAuthorizationTest` (6); `PHASE_2_DEPLOYMENT.md`; updates to
`DEPLOYMENT_SECURITY_CHECKLIST.md`, `PHASE_2_PLAN.md` and `CLAUDE.md`; this report. The coverage test found real Phase 1 gaps, now
fixed (section 4).

## 3. Feature completion matrix

Legend: **Done** = implemented and tested in the safe environment. **Done, unverified externally** = implemented and tested against stubs
or loopback only; behaviour against the real system is unverified. **Partial** = see note. **Not done** = deliberately not built.

| Item from the brief | Status | Note |
|---|---|---|
| SYSTEM_ADMIN role, backend enforced | Done, unverified externally | Real Keycloak login with this role not tried |
| User directory / assignee picker | Done | |
| Job-run recording | Done | |
| Discovery via QIDO-RS and C-FIND | Done, unverified externally | Tested against an in-process SCP and an HTTP stub; real PACS not tried |
| Stabilisation, completeness states | Done | A stable count is labelled as such, not as proof |
| Matching rules, Incoming Studies queue | Done | Matching thresholds are a policy decision |
| Staff-confirmed transition; no auto UPCOMING to ACQUIRED | Done | Automation not built, by design |
| Case ownership, tasks, issue links | Done | |
| Status history | Done | Recorded from the first run onward; older history only derived from audit rows and labelled so |
| SLA and turnaround | Done | Default targets and calendars are placeholders awaiting a decision |
| Operational queues | Done | |
| Notification model, preferences, routing | Done | Default routing awaiting a decision |
| Durable outbox, retries | Done, unverified externally | Real SMTP not tried |
| Escalation | Done | Rules content awaiting a decision |
| Push bell | Done, unverified externally | Not tried through a real reverse proxy |
| Protocol validation | Done | Rule content is for clinical staff to define |
| Health model and SYSTEM_ADMIN screens | Done, unverified externally | External probes default off |
| Configuration screens for system administrators | Done | |
| Credentials by environment variable | Done | Only the variable name is stored |
| Flyway scripts, additive and idempotent | Done | Proven by `Phase2MigrationTest` on scratch databases; not run on `prism_dash` |
| UI/UX redesign, dark mode, accessibility | Done, partly unverified | Automated checks and Edge only; no screen reader, no other browser |
| Organization isolation | Not done | Not enabled, as instructed |
| Acquisition automation | Not done | Not built, as instructed |
| Automatic pruning of discovered studies and series | Not done | Retention policy decision; only health history is pruned by age |
| Production-mode frontend build check | Not done | Needs Node, not available here |

## 4. Bugs and gaps found along the way

Phase 1 problems found by Phase 2 testing (all fixed unless stated):

* Site name and error message were swapped in the legacy email body template.
* Service-layer authorization gaps found by `ServiceAuthorizationCoverageTest`: audit reads (`getRecentEvents`, `getCaseEvents`),
  correction reads (`findHistory`, `findOpen`, `summarize`), `PatientDeletionService.findDeletionBlocker`, and
  `NotificationService.sendTestNotification` had no `@PreAuthorize`. They were protected only by the pages that called them.
* `CaseRecordDialogFactory` was given a null `SiteService` by the new pages (NullPointerException when opening a patient); the factory
  now has a fallback.

Defects in Phase 2 code found by PostgreSQL or browser tests during development (fixed):

* D: two publishers on one dedupe key escaped with a unique-key violation; `notification_route.min_severity` was NOT NULL while the form
  offered "Any".
* E: concurrent validation of one study failed on a unique key and on a stale row during delete; fixed with a per-study lock, a bulk
  delete and one retry.
* F: the scheduler and a manual recheck could announce one incident twice; fixed with a per-component lock.
* G: registering the theme script through framework file lookup made every page return 500 (now read from the classpath; a failure is
  harmless); error views needed `@AnonymousAllowed`; the skip link reloaded the application; drawer group labels were invisible;
  a SYSTEM_ADMIN-only user was labelled "USER".
* H, found only by reading the log of the final full run (the first final run also failed one test, see below): the Overview card
  "Blocking case issues" threw `LazyInitializationException` on every load, and the queue service logs and swallows queue failures,
  so the card silently never appeared. No earlier test asserted it. Fixed (the provider now loads each issue with its case) and
  covered by `BlockingIssuesQueueIntegrationTest`, which fails with the old code. Lesson: a swallowed exception hides a broken card,
  so queue failures are worth watching in the application log.
* H: `SystemHealthBrowserTest` failed once in the first final run. The test expects exactly one result row after "Check all now",
  but the real health job (first run 45 seconds after start-up) can record a check in between. The test was racing the application,
  not catching a defect. The job's timing is now configurable (`prism.health.scheduler-interval-seconds`,
  `prism.health.scheduler-initial-delay-seconds`) and the browser tests hold it off.

Four older browser tests were changed because they encoded old behaviour: three waited for the raw "Access is denied" page (now the
"page not found" view) and one typed into fields as a viewer (now asserts the fields are read-only and that a tampered browser stores
nothing).

## 5. Mutation checks

Each mutation below was applied, confirmed to turn at least one test red, then reverted: D M10 to M16, E M17 to M26 (with M25, M29),
F M30 to M42, G M43 to M52; plus H: removing `@PreAuthorize` from `SystemHealthService#overview` fails the coverage test, a destructive
statement in a migration fails the additive-only test, and a wrong rollback note fails the rollback test. One weak test (a
"page not reachable" browser check) survived a mutant and was hardened.

## 6. Policy decisions still needed from the business

These were not invented. The code does not decide them.

1. **Minors and Neuroreader (audit F17).** Finalization and Processing require Neuroreader for minors, while the save path resets it.
2. **DuraMap completion (F18).**
3. **Overdue-image rules (#20) and retention (#21).** Including whether discovered studies, series and old health data are ever pruned.
4. Default **SLA targets** and **business calendars** (shipped values are placeholders).
5. **Notification routing defaults**: which roles receive which categories; escalation rules and timings.
6. Who may **close corrections**.
7. Whether **older audit text** may keep patient names (F22).
8. **Matching thresholds** for discovered studies.
9. **Protocol rule content** per site and study type.
10. Whether any **acquisition automation** is ever acceptable.

## 7. Phase 1 completion items (brief section 13)

Verified in a real browser (Edge) with the test identity provider: patient dialog, deletion and restore, correction workflow, dashboard
preferences, secure-share one-time code including lockout, invoice-sent controls.

**Not browser-verified:**

* Sign-in and role mapping against the real Keycloak 26.
* Keycloak Admin user management (the browser tests see the "not configured" state; the client is unit-tested against a stub).
* DICOM receiver protections: covered by loopback tests, not exercised from a browser.

## 8. Known limitations

* Only the newest 1000 settled studies are validated automatically; a series fetch reads at most 1000 series.
* Deleting a protocol rule leaves its open validation issues in place.
* Locks (per study, per component), rate limits and the push broadcaster are in-process: a **single application node** is assumed.
* Overview does not show Recent Activity (it stays on Summary).
* Health history is pruned by age; discovered studies and series are not (see policy decision 3).
* Organization isolation remains a permissive seam, as before.

## 9. Unverified: do not rely on these without supervised testing

* Real **Keycloak 26** sign-in with `SYSTEM_ADMIN`, group mapping, and Admin API user management.
* Real **PACS or archive** behaviour: QIDO-RS, C-FIND, C-ECHO, and whether the archive reports per-series attributes and instance counts.
* Real **SMTP** delivery and mail-server health checks.
* **Push** through a real reverse proxy; TLS; encryption at rest.
* **Production-mode** frontend build and error pages (needs Node).
* **Screen reader** behaviour and browsers other than Edge.
* **Migration of the real `prism_dash`** (follow `PHASE_2_DEPLOYMENT.md`; take a backup first).
* One `mvn clean verify` of the unchanged Phase 1 code was run in the original directory before the dev-server hazard was recognised.
  No Phase 2 code was built there.

## 10. Final test run

`mvn -B clean verify` with a disposable PostgreSQL and `PRISM_E2E=true`: **821 tests, 0 failures, 0 errors, 0 skipped, BUILD SUCCESS**.
Stage H added 18 tests (migration validation 7, service-authorization coverage 4, audit-read authorization 6, blocking-issues queue 1).
The first full run of Stage H had one failure (the health browser test racing the health job, section 4); the run above is the
second. The log of the final run contains no "Queue ... failed" warnings.
