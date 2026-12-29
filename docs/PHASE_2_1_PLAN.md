# Phase 2.1 plan and dependency map

Branch `feature/phase2-operations`, worktree `C:\Dev\prism-phase2`. Baseline: Phase 2 stages A-H, 821 tests. Nothing is pushed or merged.
Nothing in Phase 2.1 touches `prism_dash`, real Keycloak, real PACS or real SMTP. All database tests use the disposable
PostgreSQL on 127.0.0.1:55432.

Stage letters below are Phase 2.1 stages and are unrelated to the Phase 2 stage letters.

## What already exists and is reused (found by inspection)

| Need | Reuse | Missing |
| --- | --- | --- |
| Navigation | `MainLayout` (five groups, a "Manage" parent item), route annotations on each view | three-section layout, role-aware items, redirects |
| Theme | `themes/prism-dashboard/styles.css` design tokens, `ThemeContrastTest`, `ThemeSwitch`, `theme-init.js` | unified palette, fluid width rules |
| Summary / Overview | `SummaryView` (configurable cards, preferences), `OverviewView` + `OperationalQueueService` snapshots | fold Overview cards into Summary, `DASHBOARD_MAX_WIDTH` 1480px cap |
| Analytics | `SlaDashboardView`, `SlaDashboardService`, `TurnaroundCalculator` | an Analytics page (admin only) with the historical measures |
| Discovery | `service/discovery/*` (poller, QIDO/C-FIND, `StudyMatcher`, `StudyStabilizer`, `IncomingStudyService`, `StaffConfirmedTransitionPolicy`), `IncomingStudiesView`, `IncomingStudyDialog` | creating an Upcoming case, a Needs Matching state shown in Upcoming, verification gating Mark Received, audit of automatic steps |
| Business time | `service/sla/BusinessTime` (pure, DST-safe), `CalendarFactory`, calendar/holiday entities | computed US federal holidays with observed dates, the fixed Chicago 8:00-18:00 calendar |
| Turnaround | `CaseStatusEventListener` (every status change is recorded in `case_status_event`), `TurnaroundCalculator` | per-case deadline, blocked intervals, an overdue definition that respects blocking issues |
| Case issues | `CaseIssueEntity` (`status`, `blocking`), `CaseIssueService`, domain event `CaseIssueCreated` | resolve/update events, a Clock for resolve times |
| Tasks | `CaseTaskEntity`, `TaskService` (create/assign/changeStatus, optimistic version), `CaseTaskEventEntity`, `AbstractTaskListView` | claim/unclaim, Individual/Team scope, blocked-by-issue, one unified view |
| Org / roles | `AccessPolicy`, `CurrentUserService.isBms/isPrism`, `KeycloakAuthorityMapper`, `app_user_directory` | order-specific policy methods |
| Files | `PatientFileService`, `UploadedFileValidator`, `FileCleanupService`, `CaseRelatedDataPurger` | ZIP type/signature/limits, order files as `patient_file` rows |
| Share | `SecureShareService` (BMS cannot call it today) | BMS access for order files, audit |
| Notifications | `NotificationPublisher` (dedupe key), `RecipientResolver`, `EscalationService`, `NotificationTriggers`, `DefaultRoutes` | order categories, deadline reminder/overdue jobs, order id on requests |
| Patient dialog | `CaseRecordDialog` tabs, `CaseRecordDialogFactory`, `ReadOnlyGuard` | Orders tab |

## Dependency map

```
A navigation/theme/Summary/Analytics
 |-- B discovery in Upcoming       (needs: Incoming Studies nav item removed, Upcoming page)
 |-- C calendar, turnaround, Tasks (needs: Tasks nav item, Analytics page for turnaround figures)
       |-- D patient orders        (needs: business calendar for the deadline, unified Tasks for order tasks)
             |-- E notifications and escalation (needs: order events, turnaround events, discovery events)
F integration, browser tests, reports (needs: A-E)
```

Migrations (next free version is V9, each additive and idempotent, each with a commented rollback, registered in
`Phase2MigrationTest`): V9 discovery origin and verification (stage B), V10 turnaround, blocked intervals, task scope
(stage C), V11 orders (stage D), V12 notification additions (stage E). Numbers may merge if a stage needs no schema change.

## Decisions taken where the specification leaves room

1. Removing a page from navigation does not remove its service. Old URLs become redirects (`RouteAlias` or a
   `BeforeEnterListener` forward) wherever the target exists.
2. Permissions follow the specification literally and combine when an account holds several roles. Notification Routing
   becomes SYSTEM_ADMIN only (it was ADMIN or SYSTEM_ADMIN); this is flagged in the report. Services keep their own
   `@PreAuthorize`; no service is loosened to make a page work.
3. The existing `SlaPolicy` infrastructure stays. Case turnaround (ACQUIRED to PROCESSED, 30 operating hours) is a separate
   per-case calculation on the new fixed Chicago calendar, so existing policy-based stage SLAs keep working unchanged.
4. A discovered study never moves a case to ACQUIRED. Mark Received on a case with a discovered study requires staff
   verification of identity, association and completeness.
5. Order files are `patient_file` rows on the patient's case, so storage, deletion cleanup and secure share are reused.
6. Notifications for orders and discovery carry no patient identifiers.

## Verification approach

Each stage: write tests with the code, run the targeted tests, run the full suite with PostgreSQL and `PRISM_E2E=true`, and
commit locally. Mutation checks on the new rules follow the saved safe-script procedure. Anything that needs a real
system (Keycloak, dcm4chee, SMTP, a production-mode build) is reported as UNVERIFIED.

## Status (updated at the end of stage F)

| Stage | Commit(s) | Migration | Notes |
| --- | --- | --- | --- |
| A navigation, Summary/Analytics, layout, theme | `5c88d348` | none | |
| B discovery inside Upcoming | `0209e8bd`, `8f467952`, `0454231e` | V9 | two commits only tighten tests found weak by mutation checks |
| C calendar, turnaround, Tasks | `71bfac35`, `a020c7a4` | V10 | second commit pins a rule found by a surviving mutant |
| D patient orders | `46e45596` | V11 | |
| E notifications and escalation | `7ffb1744` | none (V12 was not needed) | |
| F integration, tests, documents | see the last commits of the branch | none | `PHASE_2_1_IMPLEMENTATION_REPORT.md`, `_MIGRATION_REVIEW.md`, `_TEST_REPORT.md`, `_DEPLOYMENT.md` |

The planned V12 ("notification additions") turned out to be unnecessary: the notification `category` column is a plain
`varchar(30)` with no check constraint (`NotificationPostgresTest` proves every category can be stored on PostgreSQL).
Nothing is pushed or merged. Everything unverified against real systems is listed in `PHASE_2_1_IMPLEMENTATION_REPORT.md` (1) and
`PHASE_2_1_DEPLOYMENT.md` (9).
