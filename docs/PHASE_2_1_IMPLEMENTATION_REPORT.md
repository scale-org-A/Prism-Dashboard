# Phase 2.1 Implementation Report

Branch `feature/phase2-operations` (worktree `C:\Dev\prism-phase2`), on top of Phase 2 (stages A-H, 821 tests). Six stages, one
local commit each (plus small test-tightening commits). **Nothing is pushed or merged.** Companion documents:
`PHASE_2_1_PLAN.md` (the plan and dependency map), `PHASE_2_1_MIGRATION_REVIEW.md`, `PHASE_2_1_TEST_REPORT.md`,
`PHASE_2_1_DEPLOYMENT.md` (checklist, configuration, manual verification, limitations).

Stage letters here are Phase 2.1 stages and are unrelated to Phase 2's A-H.

---

## 1. How the work was verified, and what that does not prove

Every stage was checked the same way: tests written with the code, targeted runs while working, then the **full** suite
(`mvn clean verify`) against a **disposable PostgreSQL 18 server on 127.0.0.1:55432** with the browser suite enabled
(`PRISM_E2E=true`, headless Microsoft Edge driven by Playwright), then a local commit. Business rules were then attacked with
scripted **mutation checks** (one rule broken at a time; the tests must fail). Numbers and per-stage results are in
`PHASE_2_1_TEST_REPORT.md`.

**What this proves:** the rules behave as specified on PostgreSQL 18 built only from the Flyway scripts, in a real browser, with
the real Spring Security method interceptors, using synthetic data only.

**What it does not prove, and was not done:**

- **No real Keycloak.** Browser tests use a test-only identity provider that issues OIDC principals with the same `ROLE_*` and
  `GROUP_*` authorities the real mapper produces. Check real logins per role (deployment doc, section 9).
- **No real PACS/dcm4chee.** Discovery was exercised against in-process stub archives only.
- **No real SMTP.** `EmailService` is mocked in tests; the outbox, retry and dedupe logic is real, delivery is not.
- **No production-mode build** (`-Pproduction`, Node/frontend bundle) was run.
- **The real `prism_dash` database was never touched.** No migration, test or experiment ran against it. Nothing used the
  dedicated `prism_dash_phase2` database either (no permission was given), and `ddl-auto=update` was never used against an
  operational database.
- No assistive-technology (screen reader) testing, no browser other than Edge, no load or very large (GB) upload test.

## 2. What was implemented

### Stage A: navigation, Summary/Analytics, layout, theme (no migration)
- Three sidebar sections from `layouts/NavigationAccess` (pure, tested): **Operations** (open): Summary, Upcoming, Processing,
  Processed, Completed, Errors. **Management** (collapsed): Notifications, Tasks, Patients, Sites. **Administration** (collapsed):
  Notifications, Users, Analytics, Protocol Rules, Notification Routing, Audit Log, System Health, DICOM Configuration, Study Discovery.
  Items appear only for roles that may use them; an account holding several roles gets the union (ADMIN never implies
  SYSTEM_ADMIN). The section that holds the current page opens automatically.
- Old addresses redirect (`views/LegacyRedirects`): `/overview` and `/operations` to Summary, `/tasks/mine|team|overdue` to the
  Tasks page with the matching scope, `/analytics/sla` to Analytics, `/incoming-studies` to Upcoming. No service was removed
  with its page.
- **Summary** is live work (cards, queue snapshots as a Summary widget, per-user preferences); **Analytics** (`AnalyticsView`,
  administrators) is historical (turnaround and SLA figures).
- Fluid layout classes (`prism-page`, `prism-auto-grid`, `prism-widget-grid`) replace the fixed 1480 px cap: more cards per row
  on wide screens, never wider cards. One dark palette family for shell, surfaces, selection, dialogs and tables; light mode is
  kept and the user's choice survives a reload.

### Stage B: PACS discovery inside Upcoming (V9)
- Discovered studies are matched, de-duplicated by StudyInstanceUID, and a case is **created in Upcoming** when no reliable match
  exists (per-endpoint switch; endpoints themselves stay disabled by default). Ambiguity goes to **Needs matching**.
- Upcoming shows five states (`IntakeState`): manually created awaiting images; images discovered, awaiting verification;
  needs matching; incomplete or problematic study; ready to mark received.
- **A discovered study never moves a case to ACQUIRED.** Staff verify identity, study association and image completeness
  (a written reason is required to accept an unsettled or conflicting study); only then does Mark Received work
  (`CaseRecordService.requireIntakeVerified`). Cases no study refers to behave exactly as before.
- Automatic steps are audited with the SYSTEM actor. The Incoming Studies page was folded into Upcoming; its address redirects.

### Stage C: business calendar, case turnaround, one Tasks page (V10)
- `PrismBusinessCalendar`: America/Chicago, Monday-Friday 08:00-18:00, observed US federal holidays computed by rule
  (`UsFederalHolidays`, including the Saturday-to-Friday and Sunday-to-Monday rules and 31 December), DST-safe.
- **Case turnaround** (ACQUIRED to PROCESSED, 30 operating hours): paused while a blocking case issue is active (recorded as
  `case_blocked_interval` by a Hibernate listener, derived from issue timestamps where no interval exists); overdue only when
  actionable and not blocked; unknown start is never judged. Shown on Summary, the Overdue processing queue and Analytics.
- **Tasks**: one page with scopes Mine / Team / All / Overdue / Completed; Individual and Team tasks; claim and release;
  blocked tasks are labelled and never counted overdue.

### Stage D: patient orders (V11)
- Orders (CD or download links) are placed, followed and completed from **Management > Patients > Patient Details > Orders**.
  There is no separate Orders page. Roles: BMS (or ADMIN) places and completes; Prism staff (or ADMIN) fulfil; the requester or an
  ADMIN cancels. `REQUESTED > IN_PROGRESS > READY_FOR_BMS > COMPLETED`, plus `BLOCKED` and `CANCELLED`, each with a history line.
- **Deadline:** 6 PM Central at the end of the next eligible business day (Mon 10 AM to Tue 6 PM; Thu 4 PM to Fri 6 PM; Fri 3 PM
  to Mon 6 PM; Fri 7 PM and Saturday to Tue 6 PM). Prism's clock stops at READY_FOR_BMS.
- **CD:** destination required to place it; carrier and tracking number required before it goes to BMS.
- **Links:** raw and processed ZIPs uploaded into the existing secure patient-file storage. Streaming with the limit applied to
  received bytes, atomic move, content check by **inspection only** (signature, entry names, entry count, declared size; the
  archive is never extracted), database link in a short locked transaction, stored file deleted if that fails.
- **No public storage URLs.** Downloads use the existing endpoint, which now applies the order's rules and writes an audit line
  without the file name. BMS shares the files of a handed-over order through the existing secure share; cancelling an order
  revokes its shares. Retention removes ZIPs of finished orders (default 30 days, legal hold honoured).
- Tasks: one urgent Prism team task per order and one BMS review task once it is handed over, with fixed references and a unique
  index so retries cannot duplicate them. They are moved only by their order.

### Stage E: notifications and escalation (no migration)
- Order events (created, claimed, blocked, submitted to BMS, completed, cancelled) become generic, de-duplicated notifications.
- `OrderDeadlineJob`: nearing the deadline, overdue, reminders per period, and **escalation to the Prism leads**; never for blocked
  orders; reminders and escalations only while Prism is open.
- `TurnaroundNotificationJob` (processing turnaround exceeded), a **blocking issue resolved** notification, and the study
  notification now says it is **awaiting verification**.
- Existing preferences, routing, acknowledgements, escalation rules and email outbox retry are reused unchanged.

### Stage F: integration, tests, documents
- Browser tests for sidebar, dark/light, responsive sizes, Upcoming verification, Tasks, order creation, fulfilment, BMS
  completion and sharing, and role-restricted pages; migration tests; this documentation set.

## 3. Requirement matrix

| Requirement | Where | Verified by |
|---|---|---|
| Three sections, role-aware items, union of roles | `NavigationAccess`, `MainLayout` | `NavigationAccessTest`, `UiRedesignBrowserTest` |
| Redirects | `LegacyRedirects` | `LegacyRedirectsTest`, `UiRedesignBrowserTest` |
| Summary live / Analytics historical | `SummaryView`, `AnalyticsView`, `AnalyticsService` | `AnalyticsServiceTest`, browser tests |
| Responsive 1366x768, 1920x1080, 2560x1440, 3440x1440 | CSS utilities | `ResponsiveLayoutBrowserTest` |
| One dark palette, light mode kept | `styles.css` tokens | `UnifiedThemeBrowserTest`, `ThemeContrastTest` |
| Summary preferences | `DashboardPreferenceService` | `DashboardPreferenceServiceTest`, browser tests |
| Dedupe by StudyInstanceUID, matching, auto-create, ambiguity | `StudyIngestService`, `StudyCaseFactory` | `StudyAutoCreationTest`, `StudyDiscoveryServiceTest`, `DiscoveryPostgresQueryTest` |
| Never auto-ACQUIRED; verification before Mark Received | `CaseRecordService.requireIntakeVerified` | `IntakeVerificationServiceTest`, `UpcomingDiscoveryBrowserTest` |
| Five Upcoming states | `IntakeStates` | `IntakeStatesTest`, `UpcomingDiscoveryBrowserTest` |
| Business time, holidays, DST | `PrismBusinessCalendar`, `UsFederalHolidays` | `PrismBusinessCalendarTest`, `UsFederalHolidaysTest` |
| Blocking intervals, turnaround, overdue rules | `CaseTurnaround`, `BlockedIntervals`, `CaseIssueBlockListener` | `CaseTurnaroundTest`, `BlockedIntervalsTest`, `CaseIssueBlockListenerTest`, `CaseTurnaroundServiceTest` |
| Task ownership, claim/release, scope | `TaskService` | `TaskClaimTest`, `TurnaroundAndTasksBrowserTest` |
| Order lifecycle, deadlines, CD tracking | `PatientOrderService` | `PatientOrderServiceTest`, `OrdersBrowserTest` |
| ZIP upload and inspection | `OrderFileService`, `OrderZipInspector` | `OrderFileServiceTest`, `OrderZipInspectorTest`, `OrdersBrowserTest` |
| Secure share permissions | `OrderShareAccess`, `SecureShareService` guard | `OrderShareAccessTest`, `SecureShareServiceTest` |
| Retention and deletion of order data | `OrderFileRetention`, `OrderCasePurger` | `OrderFileRetentionTest` |
| Notification dedupe, generic text, routing | `OrderNotificationTriggers`, `NotificationTriggers` | `OrderNotificationTriggersTest`, `NotificationTriggersTest`, `DefaultRoutesTest`, `NotificationPostgresTest` |
| Escalation to the Prism lead, blocked suppression | `OrderDeadlineJob` | `OrderDeadlineJobTest` |
| Role and organization authorization | `AccessPolicy` | `AuthorizationMatrixTest`, `ServiceAuthorizationCoverageTest`, `AdministrationPolicyTest`, order tests |
| Migrations (additive, idempotent, rollback documented, upgrade from earlier version) | V9-V11 | `Phase21MigrationTest`, `Phase2MigrationTest`, `EntitiesMatchMigratedSchemaTest` |

## 4. Decisions to confirm (the specification left room; flagged, not silently chosen)

1. **SYSTEM_ADMIN** reads only audit events that belong to no case; it still reads no patient data. Only an ADMIN may grant,
   revoke or disable ADMIN accounts (mirror of the existing SYSTEM_ADMIN rule).
2. **Notification Routing is SYSTEM_ADMIN only** (ADMIN lost it). Notification recipient/template services and the DICOM
   configuration and connection tests were widened to SYSTEM_ADMIN. An account with only SYSTEM_ADMIN that lands on `/` is
   forwarded to System Health.
3. **Team scope** on the Tasks page means TEAM tasks of the teams you belong to (administrators see all).
4. **Auto-created cases** are linked to their own study (later polls keep them matched) but are *unverified*. Auto-create is
   refused whenever any identifier is shared with an existing case, including one pending deletion. The per-endpoint switch
   defaults to on, but endpoints stay disabled by default.
5. **Order ZIP retention defaults to 30 days after completion or cancellation** (`prism.orders.zip-retention-days`; 0 keeps
   them). The business must confirm the number: it is a data-minimisation choice, not a clinical one. **It is the first automatic
   file deletion in the system** (the main checklist had held back backlog #21 until a retention policy existed); it applies only
   to ZIP copies made for orders, never to ordinary patient files, and honours legal hold.
6. **"Prism lead"** is defined as an administrator in the Prism organization (there is no lead role); if there is none, every
   administrator is used so an escalation is never lost.
7. **Who may cancel an order:** its requester or an ADMIN (not other BMS users, not Prism).
8. **Overdue reminders and escalations wait for Prism to be open;** the first "overdue" notice is immediate even at 6 PM.
9. Order notifications are generic by design: titles and bodies carry no patient data, order number or free text (they appear in
   emails and previews). Routing to organizations (`GROUP:PRISM`, `GROUP:BMS`) is a default an administrator can change on the
   routing page.

## 5. Behaviour changes to existing features (read before deploying)

- **`/patient-files/{id}/download` and `/view` now require a read role for every file** (previously any signed-in account could
  fetch any file id). Files of orders additionally follow the order's rules and are never shown inline. Organization isolation is
  still not enforced for ordinary patient files (existing, documented limitation).
- **`SecureShareService`** create/send/revoke guards accept a narrow extra rule (BMS or an administrator, files of a handed-over
  order of that patient only, own name as creator). ADMIN and USER are unchanged.
- **`TaskService`** refuses to claim, release, assign, edit or change the status of a task generated by an order; the task dialog
  explains this. The generic task deadline job ignores these tasks (order rules announce them, to different people).
- `case_task` accepts source type `ORDER` (V11 widens the check constraint by one value).
- The study notification text changed from "ready to confirm" to "awaiting verification".

## 6. Problems found on the way (and fixed)

- `ServiceAuthorizationCoverageTest` flagged two new public service methods without `@PreAuthorize`: one made package-private, one
  protected.
- Test slices that import `SecureShareService` must now also import `OrderShareAccess` and `AccessPolicy`; without the rule bean the
  widened guard fails closed with `IllegalArgumentException`, not `AccessDeniedException`.
- A reason dialog closed even when the reason was empty (found by a browser test); it now stays open.
- Two sharpened tests where a rule could have survived: the upload size limit (the first test streamed bytes the ZIP check would
  have refused anyway) and escalation delay inside opening hours.
- One browser test raced the address bar after a redirect; it now waits.
- Earlier stages: see `PHASE_2_1_TEST_REPORT.md` (mutation survivors that exposed real gaps: a weak candidate in auto-create, a
  weak assertion in the verification gate, a case already overdue and then blocked).

## 7. Known limitations

See `PHASE_2_1_DEPLOYMENT.md`, section 11. In short: no virus scanning of ZIPs; retention is global, not per site; the Central
calendar and federal holidays are fixed (no company closures); carriers are free text; orders cannot be edited (cancel and
re-place); organization isolation is not enforced; the Upload component caps one file at about 2 GiB; turnaround notifications
scan active cases every ten minutes and were not load tested.

## 8. Final test run

See `PHASE_2_1_TEST_REPORT.md`, section 1.
