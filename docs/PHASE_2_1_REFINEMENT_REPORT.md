# Phase 2.1 refinement: Summary panels, Protocol Rules switch, notification lifecycle and the Notification Center

Worktree `C:\Dev\prism-phase2`, branch `feature/phase2-operations`. Nothing was pushed or merged. `C:\Dev\prism-dashboard` and the
`prism_dash` database were not touched; every database used was a disposable PostgreSQL 18.4 on `127.0.0.1:55432`, the mail host is
unreachable on purpose and `EmailService` is a mock in the browser tests. Read with `PHASE_2_1_REFINEMENT_MIGRATIONS.md` (V13, V14)
and `PHASE_2_1_DEPLOYMENT.md`.

## 1. What changed

### A. Summary panels and the Protocol Rules switch

- **Fixed-height panels.** Needs Attention, Processing and Recent Activity are 320px high, Upcoming, Errors, Processed and Completed
  280px, set by two theme tokens (`--prism-panel-height-primary`, `--prism-panel-height-lower`) and the reusable `.prism-panel` classes;
  no height is set inline. The title stays, the table (and its header row) or the activity feed scrolls inside the card, an empty
  panel keeps its size and shows a short message, and a long activity feed no longer makes the page taller. Panels in one row have the
  same height by construction, at any window width, in the dark theme, and whichever widgets a person has hidden. Row clicks still open
  the quick view. Operational Queues stay removed.
- **Protocol Rules is off.** `prism.features.protocol-rules.enabled` (default `false`, set in `application.properties`) removes the
  menu entry for every role, an ADMIN included, answers the address with the ordinary "page not found" view, and leaves the page itself
  empty if it were built before the guard runs. Nothing else was touched: the services, entities, V7 and every test of the feature are
  in place, and one property brings it back (`ProtocolValidationBrowserTest` runs with it on).

### B. Notification lifecycle

- A notification is now **ACTIVE** (the situation still needs attention) or **RESOLVED** (it no longer does; the record stays, with the
  time and a reason code). **DISMISSED** is a recipient's own state: hiding a notification changes nothing for anyone else, never
  resolves the situation and never stops an escalation. Resolved wins over dismissed.
- A turnaround alert is resolved when its case is Processed, Completed or otherwise leaves processing, when the clock no longer says
  overdue (for example it is paused by a blocking issue) or when the case has a new deadline. The same principle covers the SLA
  alert, a blocking-issue alert (that issue is resolved), a third-party failure (that vendor no longer reports an error), order alerts
  (prepared for BMS, unblocked, cancelled), an incomplete-transfer alert (data arrived), a demographic-mismatch alert and a failed
  protocol validation. Informational notices (task assigned, order claimed ...) are never resolved by this.
- It happens **right after the change commits** (a handler per event, its own transaction), is **repaired on a schedule** if a handler
  was missed (`NotificationReconciliationJob`, every 10 minutes, first run 45 s after start; `prism.notifications.reconcile-enabled=false`
  switches it off) and every job confirms a new alert against the real state after publishing it.
- A condition that starts again after it ended (a case sent back to Processing and overdue again) is published as a **new occurrence**
  (`key`, `key:1`, `key:2` ...); the old one stays resolved and is never reopened.
- Resolving never emails, never deletes and never touches other notifications. An email still waiting to be sent about the ended condition
  is discarded; one already sent stays. The bell and the Notification Center (now **My Notifications**) show only active, undismissed
  notifications; a Status filter shows Resolved (history), Dismissed by me or All.
- **Existing stale alerts:** the first scheduled run resolves them. It examines every active notification of a judged category,
  resolves only those whose condition has ended, logs the two counts, is idempotent and was tested to delete nothing and queue no email.

### C. Automation rules and recipient groups

- A rule is "when this happens, tell these people, this way". The **trigger registry** (`NotificationTrigger`) lists only events the
  application detects; each has the filters that fit it (sites, order type, vendor, how early to warn). There is no free-form
  expression, SQL or code anywhere.
- **One event, one notification.** A rule adds people and emails to the notification the event already raises, through
  `NotificationPublisher` (so deduplication, preferences, the bell, push and lifecycle all apply). Several rules on one event share it;
  nobody is told twice in the app or by email, whatever the number of rules and groups that name them, and a person a rule emails does
  not also get the generic preference email.
- **Recipients are resolved when the event happens**: a person, everyone with a role, an organization group (PRISM, BMS ...), the
  organization responsible for the case at that moment, the operator assigned to the case, the site's contacts, an outside address or a
  saved group. Only active people who can see patient work are told about cases. Anything that cannot be resolved (an empty group, a person
  no longer known, no operator) is counted on the rule's history and shown in the editor; it is never skipped quietly.
- **Safeguards.** A rule is checked in full before it can be switched on (trigger and filters fit, a reachable audience, a channel, an
  active template whose placeholders have values for the event, no patient template for outside recipients, an escalation with a wait,
  people and the app channel). A half-finished rule can be saved off. A copy is always created off. Switching a rule off, or deleting it,
  cancels the emails it had queued. Two administrators editing one rule cannot overwrite each other.
- **Escalation.** "If nobody acknowledges it in `N` minutes, also tell ..." (5 minutes to 7 days). It waits for an acknowledgment in the
  app, stops if the situation ended, and is claimed with a conditional update so two instances or a restart escalate once.
- **Recipient groups** (name, description, members of any kind except another group) have the same checks; a group that rules use
  cannot be deleted or switched off until they are moved to another group in the same step.

### D. Email templates

- Plain text with `{{placeholders}}` from a registry (`TemplateVariable`): event, site, case status, assigned operator, deadline, issue
  type, order type, vendor, time and a dashboard link; patient name and patient ID exist but are **off by default**
  (`prism.notifications.phi-in-email-enabled`), never allowed in a subject, never filled in for an outside address. A placeholder is
  replaced by text and never evaluated; values are not scanned again; control characters are removed; HTML is refused; nothing outside the
  registry is accepted. The link is the sign-in page address (an outside reader gets only the base address).
- **Preview** uses synthetic data and names the placeholders that would come out blank for the chosen event. **Test email** goes only to
  the signed-in administrator's own address or one listed in `prism.notifications.test-email-addresses`, carries sample data, and is
  audited without the address. A template used by rules cannot be deleted or switched off until its rules are moved.
- Four starter templates (no patient information, a link to sign in) are created once, when no template exists. No rule is created.

### E. Delivery record and the interface

- Every attempt to send an email is recorded (`email_delivery_attempt`: attempt number, time, outcome, exception type only) on top of
  the existing durable outbox, retry with backoff (1, 2, 5, 15, 30, 60, 120, 240 minutes, 8 attempts) and the failed-email notification.
- **Notification Center** (Administration > Notifications) has four sections: Automation rules (search, filters, create/edit/duplicate/
  switch/history/delete), Recipients & groups (groups, and the people who can be notified with their organization, roles and whether
  they can be emailed), Email templates, Delivery (counts, failed and waiting emails, every attempt, retry and cancel). The earlier
  email groups stay one click away ("Earlier email setup") and keep sending as before.

## 2. New or changed entities and services

New tables/entities: `NotificationRuleEntity`, `RecipientGroupEntity`, `RecipientRefEntity`, `NotificationTemplateEntity`,
`RuleHitEntity`, `EmailDeliveryAttemptEntity`. Changed: `NotificationEntity` (state, resolved time and reason), `UserNotificationEntity`
(dismissed time), `EmailOutboxEntity` (rule id), `NotificationRequest` (event facts).

New services (`service/notification/automation`): `NotificationRuleService`, `RecipientGroupService`, `NotificationTemplateService`
(secured, `canManageAutomation`); `AutomationRuleEngine`, `RuleRecipientResolver`, `TemplateRenderer`, `RuleEscalationJob`,
`TurnaroundApproachingJob`, `CaseLifecycleNotifications`, `AutomationDefaults` (internal). Lifecycle (`service/notification/lifecycle`):
`NotificationResolver`, `NotificationReconciler`, `NotificationReconciliationJob`, `NotificationResolutionTriggers` and one condition check
per family (turnaround, SLA, issue, vendor, order, study). Changed: `NotificationPublisher` (rules, cycles), `NotificationQueryService`
(state views, dismiss, restore), `EscalationService` (skips resolved), `OutboxStore` (records attempts), `NotificationTriggers`,
`OrderNotificationTriggers`, `OrderDeadlineJob`, `TurnaroundNotificationJob`, `SlaNotificationJob` (event facts, cycles, confirmation),
`CaseStatusEventListener` (publishes case creation and the time of a move), `AccessPolicy` (`canManageAutomation`).

UI: `views/manage/NotificationCenterAdminView` and `components/notifications/*`; `DashboardWidget` (panels); `FeatureFlags`,
`ProtocolRulesRouteGuard`; the inbox is now titled **My Notifications**.

## 3. Flyway migrations

- `V13__notification_lifecycle.sql`: `notification.state` (default `ACTIVE`, checked), `resolved_at`, `resolved_reason`,
  `user_notification.dismissed_at`, one partial index.
- `V14__notification_automation.sql`: six tables (`notification_template`, `notification_recipient_group`, `notification_rule`,
  `notification_recipient_ref`, `notification_rule_hit`, `email_delivery_attempt`) and `email_outbox.rule_id`.
- Both are additive and idempotent, V1 to V12 are untouched, rollback is documented in each header and tested for completeness, and
  each was run on disposable databases: fresh, upgraded from the previous version with data (rows unchanged, new objects empty),
  run twice, with the constraints exercised. Details in `PHASE_2_1_REFINEMENT_MIGRATIONS.md`.

## 4. Trigger coverage and limitations

| Rule trigger | Comes from | Filters | Notes |
|---|---|---|---|
| Patient case created | a new case row, by any path | site | |
| Images received | a move into Acquired | site | |
| Case processing started | a move into Processing | site | fires on every entry, including a return from a hold |
| Processing deadline approaching | `TurnaroundApproachingJob` (every 10 min) | site, 1 to 29 operating hours | only for a case whose clock is running: not paused, not overdue, not unknown |
| Processing deadline exceeded | `TurnaroundNotificationJob` (every 10 min) | site | the 30 operating hour turnaround, not the stage SLA policies |
| Case processed / completed | status moves | site | |
| Blocking issue raised | issue created, blocking | site | issues raised by protocol validation have their own notification and do not fire this |
| Blocking issue resolved | issue resolved, blocking | site | |
| Third-party processing failure | a vendor status becomes ERROR | site, vendor | |
| CD / links order created, ready for BMS | order events | site, order type | |
| Order overdue | `OrderDeadlineJob` | site, order type | each reminder period is a new notification, so a rule fires again for each reminder |

Not offered as rule triggers (they keep their built-in routing, set by a system administrator on Notification Routing): incoming study
review, tasks, stage SLA policies, share expiry, system health, email failure, protocol validation.

Limits to know: a rule **adds** recipients; it cannot remove the built-in ones for an event (for example the Prism team still receives
"order created"); sites are matched by name; there is no stand-alone reminder (the escalation is the follow-up, and orders keep their
own reminders); the earlier "patient created / processed / completed / error" group emails still send to their own groups.

## 5. Tests

Final run, on the last commit of the branch, against a disposable PostgreSQL 18.4 (`127.0.0.1:55432`) with the browser suite on:

```
PRISM_TEST_PG_ADMIN_URL=jdbc:postgresql://127.0.0.1:55432/postgres  PRISM_TEST_PG_USER=scratch  PRISM_E2E=true  mvn -B clean verify
Tests run: 1462, Failures: 0, Errors: 0, Skipped: 0      BUILD SUCCESS
```

- **1,462 tests, 0 failures, 0 errors, 0 skipped** (before this work: 1,291). **156 browser tests** (before: 125): headless Edge driven by Playwright
  against the real application, a stub identity provider and a mocked mail service. Tests that need PostgreSQL ran (none skipped); each makes
  and drops its own database. No test, migration or experiment touched `prism_dash`.
- Not run: the TestBench integration profile (`-Pit`, needs a licence), and the production-profile frontend build (no Node in this environment).

New or changed tests by area:

| Area | Tests |
|---|---|
| Summary panels | `SummaryPanelsBrowserTest` 8: 320px and 280px at five window sizes and in the dark theme, aligned tops and bottoms, empty panels keep their size and message, tables fill their card (not clipped, not collapsed), tables and the feed scroll inside (also with the mouse wheel) while the title and header stay, the page does not grow with a long feed, equal lower rows in one and two columns, hiding a widget survives a reload, a row click still opens the quick view |
| Protocol Rules switch | `ProtocolRulesFeatureFlagTest` 6, `NavigationAccessTest` 17 (two new), `ProtocolRulesFlagBrowserTest` 4 (no role sees it, no empty menu section, direct address is "not found", data untouched), `ProtocolValidationBrowserTest` run with the flag on (+1: the entry returns for admins only) |
| Lifecycle | `NotificationLifecycleTest` 18 (turnaround resolved on Processed, Completed and other exits; paused and new-deadline cases; reopen never; reconciliation of stale alerts examines, resolves, deletes and emails nothing and is idempotent; 16 concurrent resolvers resolve each once; blocking issue, order, vendor and missing-data alerts; waiting emails discarded; escalation skips resolved), `NotificationLifecyclePostgresTest` 2, `NotificationLifecycleBrowserTest` 3 (bell and list update through the real persistence chain; dismissal is per person; issue alert and the scheduled repair), `NotificationQueryServiceTest` +5 |
| Automation engine | `AutomationEngineTest` 20 (rules add to one notification, filters, dynamic recipients, groups and duplicates, one email per address across rules, repeated and concurrent events send once, preference email replaced, template fallback, unreachable recipients counted, outside recipients, the rule row keeps its version), `AutomationEnginePhiTest` 1, `AutomationPostgresTest` 2, `RuleEscalationJobTest` 5, `TurnaroundApproachingJobTest` 4, `CaseLifecycleNotificationsTest` 4, `CaseStatusEventListenerTest` +1 |
| Administration services | `NotificationRuleServiceTest` 21, `RecipientGroupServiceTest` 8, `NotificationTemplateServiceTest` 14 (each through the real method-security interceptors: ADMIN in PRISM, SYSTEM_ADMIN, ADMIN outside PRISM, USER, VIEWER and anonymous; validation; audit without addresses; deletion and switch-off safeguards; test emails only to approved addresses), `TemplateRendererTest` 16, `AutomationDefaultsTest` 3 |
| Delivery | `OutboxDispatcherTest` +3 (one record per attempt, failure type only, nothing attempted for a cancelled email) |
| Migrations | `Phase21MigrationTest` +5 (V13 and V14: upgrade with data, defaults, every check and unique key, cascades, columns and tables named, rollback documented), `EntitiesMatchMigratedSchemaTest` |
| Notification Center | `NotificationCenterBrowserTest` 15: guided creation with the review step, an incomplete rule saved off but refused on, edit/copy/switch/delete with confirmation, search and filters, rule history, groups with the in-use safeguard and move-then-delete, the people list, templates with live preview and refused unsafe text, test email only to the administrator, delivery tab with attempts and retry, access by role, the dark theme (surfaces and 4.5:1 contrast), keyboard-only use and focus, and five screen sizes without sideways scroll |

**Mutation checks** (a rule deliberately broken, the named tests must fail; scripted with a lock, a clean-tree requirement and git restore, and the
tree was clean afterwards): 31 caught across the panel layout, the flag, resolution, the bell count, cycles, escalation, deduplication, outside
recipients, HTML refusal, test-email restriction, template and group safeguards, authorization, patient-work filtering, email cancellation, version
conflicts and attempt records. They found two real gaps, both fixed: saving a rule off from the editor was not covered (only the switch), and the panel
test did not check that a table is clipped or that a feed truly scrolls. Three mutants survive and are equivalent: `setAllRowsVisible(false)` on a panel
table and two flex rules in the panel CSS, because the default flex shrink and the inline `min-height: 0` already give the same layout.

**Flaky result to know about:** in one earlier full run `UiRedesignBrowserTest.administrationOffersWhatEachRoleMayUseAndNothingElse` timed out once
(60 s waiting for the System Administrator's menu); it passed on its own, as a class, and in the final run (about 8 s). The cause was not found. Two other
failures seen on the way were mine and are fixed: a browser test class left hundreds of seeded cases behind, which pushed other classes' patients out of
their lists; and a count test read a migration added mid-run.

## 6. Not verified

- **No real mail server.** Delivery, retry and failure handling are tested against a mock and an unreachable host; nothing was sent.
- **No real Keycloak.** Roles, organization groups and the sign-in were tested with a test-only identity provider; `KEYCLOAK_ADMIN` calls
  were not made.
- **No PACS.** Case creation and discovery were exercised with loopback stubs only.
- **Server push through a real proxy** (the bell updating without a reload) works in the browser tests; behind a proxy that blocks
  websockets only the one-minute poll applies.
- **Production-mode frontend build, screen readers and browsers other than Edge** were not tried (labels, focus order, keyboard use and
  contrast were checked in Edge, light and dark).
- **Scale.** The reconciler reads every active notification of a judged category and the cases they name; fine for hundreds, not measured
  for tens of thousands.

## 7. Manual QA checklist

1. Summary: three top panels 320px and aligned, four lower panels 280px; scroll inside a long list; clear an empty panel; click a row.
2. Hide a widget in Customize; the rest keep their size. Dark theme. A phone-width window.
3. Menu: no Protocol Rules for any role; `/manage/protocols` shows "This page does not exist". Set the property to `true`, restart: it returns for ADMIN.
4. Put a case in Processing past 30 operating hours; wait for the alert on the bell; mark the case Processed; the bell count drops and the
   alert is under My Notifications > Resolved.
5. Dismiss a notification; a second account still sees it.
6. Notification Center > Automation rules: create "Case completed, tell me in the app"; review step lists you; switch on; complete a case.
7. Add an email rule with the Generic template; it needs a template; an outside address needs email; read the problem messages.
8. Preview a template; try `{{nope}}`, `<b>`, `{{patientName}}`; send a test email to your own address and to someone else (refused).
9. Create a group, use it in a rule, try to delete it (refused), move and delete it.
10. Switch a rule off, delete a rule; check the Delivery tab shows cancelled emails; retry a failed email.
11. Sign in as a User and as a Viewer: no access; as a System Admin: full access.
12. Keyboard only through the editor; dark theme.

## 8. Local commits

All local, on `feature/phase2-operations`, working tree clean:

```
e19a2308  stage A   fixed-height Summary panels and the Protocol Rules feature flag
c20057c4  stage B   notification lifecycle and stale-alert reconciliation (V13)
bb39d07c  stages C and D   automation rules, recipient groups and email templates (V14), Notification Center
cd3ed0c4  stage E   responsive test, deployment and migration documents, project notes
10cf1937            a rule saved off from the editor is covered like the switch
98e6a6ac            the Summary panel test also checks the table fills its card
a21be2a5            the Summary activity feed test scrolls with the mouse wheel
```

(The documents `PHASE_2_1_REFINEMENT_REPORT.md` and `PHASE_2_1_REFINEMENT_MIGRATIONS.md` and section 12 of `PHASE_2_1_DEPLOYMENT.md` were
committed in `cd3ed0c4`; the test-count section above was filled in after the final run and is part of the last commit.)

## 9. Decisions that need your approval

1. **Rules add to the built-in routes, they do not replace them.** To remove a built-in recipient use Notification Routing (SYSTEM_ADMIN).
2. **Who manages rules:** an ADMIN in the PRISM organization or a SYSTEM_ADMIN (`canManageAutomation`, same people as routing today).
3. **Names:** the administration page is **Notification Center**; the page for each person's own notifications is now **My Notifications**.
4. **A paused clock resolves the turnaround alert**, and if the case is still overdue when the pause ends it is announced again as a new
   occurrence. A case that is blocked and unblocked repeatedly can therefore be announced repeatedly. The alternative is to leave the
   alert active while paused.
5. **Patient information in email stays off** (`prism.notifications.phi-in-email-enabled=false`). Turning it on lets a patient name or ID into the body of an email to people who sign in, never a subject and never an outside address.
6. **Outside recipients** may be added by any administrator who manages rules, with no address allow-list. Consider restricting
   domains if outside addresses are to be used.
7. **The reconciliation runs by itself** every 10 minutes and the first run resolves existing stale alerts. Disable with the property if you want to run it on your schedule.
8. **Earlier event emails** (patient created, processed, completed, error groups) keep sending separately. Decide whether to move them onto rules and retire them.
9. **Test emails:** your own address or `prism.notifications.test-email-addresses`. Leave it empty unless you need shared test mailboxes.
10. **Starter templates** are created when the installation has no template at all. If you delete them all they return at the next start.
11. **"Case processing started"** fires on every move into Processing, including a return from a hold or a rollback.
