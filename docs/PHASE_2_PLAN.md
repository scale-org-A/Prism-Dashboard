# Phase 2 Implementation Plan

Written after reading the four Phase 1 reports **and** the code. Where the reports and code disagreed, the code won.
Branch `feature/phase2-operations` (from `feature/dashboard-backlog-completion` at `7a5dbf05`, which was clean).
Work is done in a separate git worktree so that the developer's running dev server (see "Safety") is never touched.

## 1. Safety rules applied to this work

| Rule | How it is applied |
|---|---|
| Never touch `prism_dash` | All tests use H2 or a disposable PostgreSQL on `127.0.0.1:55432` (role `scratch`). No command in this work connects to `prism_dash`. |
| Dev server on :8081 runs from `C:\Dev\prism-dashboard\target` with devtools and `ddl-auto=update` | Compiling Phase 2 entities there could restart it and create tables in the operational database. Phase 2 is built in the `C:\Dev\prism-phase2` worktree; the original directory stays on the Phase 1 branch. (One `mvn clean verify` of unchanged Phase 1 code was run there before this risk was noticed.) |
| No real DICOM transfers / PACS writes | Discovery is read-only (QIDO-RS GET, C-FIND). It is **disabled by default** (`enabled=false` per endpoint) and tested against a local in-process SCP and an HTTP stub. Nothing deletes or modifies PACS content. |
| No real email | Tests use a mock `JavaMailSender`/`EmailService`; the outbox sends nothing unless SMTP is configured. |
| Flyway stays off for the operational DB | New migrations are `V3..V8`, additive and idempotent, applied only to scratch databases here. Enabling them on `prism_dash` is the operator's supervised step (checklist §4.3). |
| Security checks are not disabled for tests | The browser harness uses an `e2e` profile that swaps only the *identity provider* (Keycloak -> fixed in-memory test users); role enforcement, method security and CSRF stay on. The profile refuses to start together with `production`. |

## 2. What already exists (reuse, do not duplicate)

| Requested | Existing | Plan |
|---|---|---|
| DICOM find/move/link/unlink | `DicomService` (C-FIND per patient), `Dcm4cheMoveClient`, `DicomRetrieveService`, `CaseRecordService.updateDicomLink`, `DicomConfigEntity` (multiple configs) | Keep untouched. New discovery code reads `DicomConfigEntity` for host/AE and links via `updateDicomLink`. |
| Case ownership | `case_record.assigned_to_user` (never read or written by any code) | Not reused: a column on `case_record` would be overwritten by whole-entity saves from stale dialogs (audit F21). Ownership goes in its own table `case_assignment`. |
| Tasks vs issues | `CaseIssueEntity/Service` = clinical blockers | Unchanged semantics. Tasks are a new entity; each may reference one issue and vice-versa. |
| Notifications | `NotificationService` (synchronous template email to `NotificationRecipient` groups), `EmailService`, `EmailTemplate` | Extended: legacy group emails are routed through the new durable outbox; new in-app notification model beside it. |
| Status history | `audit_event` timeline rows with old/new status | Used only as a clearly labelled *derived* fallback for SLA of historical cases; new `case_status_event` records every transition from now on. |
| Roles | `AccessPolicy` + `KeycloakAuthorityMapper` (any realm role -> `ROLE_*`) | `SYSTEM_ADMIN` arrives as `ROLE_SYSTEM_ADMIN` with no mapper change; new `AccessPolicy` methods enforce it in the service layer. |
| Scheduling | `@EnableScheduling`, `FileCleanupService` | One `JobRunRecorder` wraps all scheduled work so the health model can see it. |
| Push | none (`AppShell` has no `@Push`) | Add `@Push`, a per-user broadcaster, and a polling fallback. |
| Theme | `themes/prism-dashboard/styles.css` (459 lines, hard-coded colours), `MainLayout` with inline styles | Replaced by design tokens in Stage G. |

## 3. Design decisions

1. **Own tables, not new `case_record` columns.** Everything per-case that Phase 2 adds (assignment, status events, tasks, validation results) lives in its own table keyed by `case_record_id`, so it cannot be clobbered by the existing whole-entity save path (F21) and `PatientDeletionService` can purge it through one extension point (`CaseRelatedDataPurger`).
2. **User directory.** `app_user_directory` (Keycloak subject, username, display name, email, role/group snapshot, last login) is filled on login. It supplies the assignee picker and notification recipients for non-admin users without needing the Keycloak Admin API, and gives a validity check for "assigned Keycloak user".
3. **Never invent facts.**
   * Discovery completeness has five honest states; `UNVERIFIED` is used whenever the archive did not report instance counts. A stable count is *not* proof of completion and is labelled so. Staff may attest completeness (reason + audit).
   * SLA metrics carry a provenance (`RECORDED`, `AUDIT_DERIVED`, `DATE_ONLY`, `UNKNOWN`). No history is back-filled or fabricated; unknown stays unknown and is excluded from averages.
   * Health: no data = `UNKNOWN`, stale data = `UNKNOWN`, never `HEALTHY`.
   * Protocol validation: a series-description match is reported as *detected by pattern*, with the evidence level shown; `PASS` never claims clinical protocol compliance.
4. **Secrets by reference.** Endpoint credentials are stored as the *name of an environment variable*, never as a value.
5. **Staff-confirmed transitions only.** `AcquisitionTransitionPolicy` has one implementation (`STAFF_CONFIRMED`). The configuration value is validated at start-up so future automation cannot be switched on by typo.
6. **SYSTEM_ADMIN is separate, not a super-set.** It does not imply `ADMIN` and does not grant patient-data read. `ADMIN` cannot grant or revoke `SYSTEM_ADMIN`. Global SLA policy, discovery, matching rules, escalation rules, health configuration and credentials-by-reference need it. Site/organisation-scoped SLA policy and protocol rules need `ADMIN` (or `SYSTEM_ADMIN`).
7. **Notification vs task vs escalation** are three tables/concepts: `notification` (+ per-user `user_notification` state), `case_task`, `notification_escalation` (a record that a rule fired and who was additionally notified).
8. **PHI.** Outbox subjects/bodies for new notifications are generic ("Incoming study needs review - Site X"); case numbers only. Legacy template emails keep their body content, but patient placeholders in *subjects* are stripped at enqueue time.

## 4. Stages, deliverables, migrations

| Stage | Content | Migration |
|---|---|---|
| A Foundation | This plan; scratch DB; `app_user_directory`; `scheduled_job_run` + `JobRunRecorder`; `SYSTEM_ADMIN` in `AccessPolicy`/Users page; e2e profile + Playwright harness; Phase 1 browser checks that can be run now | `V3` |
| B Discovery | endpoints, discovered studies/series, matching rules, QIDO + C-FIND clients, stabilisation, matcher, scheduler, Incoming Studies queue, staff-confirmed transition | `V4` |
| C Work management | case assignment, tasks (+events), issue<->task links, status/vendor events, SLA policies + business calendars + calculator + dashboard, operational queues | `V5` |
| D Notifications | notification model, preferences, routing, outbox + dispatcher, escalation, bell + push, Notification Center | `V6` |
| E Protocol validation | rules + requirements, series metadata fetch, evaluator, results/overrides, CaseIssue integration | `V7` |
| F System administration | health model + checks + history, SYSTEM_ADMIN views, configuration screens | `V8` |
| G UI/UX | tokens + dark mode, navigation, patient workspace, overview | none |
| H Validation | integration + browser tests, security regression, migration validation, docs | none |

Each migration is tested three ways: from empty (V1..Vn), from a V1-baselined database with data (existing install path), and
re-run idempotently; `EntitiesMatchMigratedSchemaTest` proves Hibernate `validate` accepts the result.

## 5. Dependencies between stages

`A.directory` -> tasks, notifications, assignment. `A.JobRunRecorder` -> discovery scheduler, outbox, SLA evaluation, health.
`B.discovered_study` -> notifications (new study), protocol validation (series), work queues. `C.status events` -> SLA.
`D.notification` -> every trigger (B, C, E, F). `E` needs B's series metadata and C's CaseIssue link. `F` aggregates signals from B, D.
`G` consumes everything; no earlier stage depends on it.

## 6. Open business decisions that are not resolved by this work

Recorded in the final report: minors/Neuroreader (F17), DuraMap completion (F18), overdue-image rules (#20) and retention (#21),
who may close corrections, whether older audit text may keep patient names, default SLA targets, business-hour calendars,
which roles receive which notification categories, and whether any acquisition automation is ever acceptable.

## 7. Status (stages A to H)

Results, test counts, the feature matrix, deviations and everything unverified are in `PHASE_2_IMPLEMENTATION_REPORT.md`.

| Stage | Commit | Migration |
|---|---|---|
| A Foundation | `93515fa5`, `1eb379cc` | V3 (V4 shipped with B) |
| B Discovery | `16d5c8de` | V4 |
| C Work management | `46de5a89` | V5 |
| D Notifications | `630cd4f9` | V6 |
| E Protocol validation | `45114975` | V7 |
| F System health | `fe0314fd` | V8 |
| G UI/UX | `998b345b` | none |
| H Validation and documentation | the commit that adds this section | none |

Deviations from the plan as written: the migration list in section 1 ends at V8, not V7 (health got its own script);
the **Overview** page replaced the planned Operations page, and Recent Activity stays on Summary; discovery and the external
health probes ship disabled and only run once a system administrator enables them; a rule that is deleted leaves its open
validation issues in place (see the report's limitations).
