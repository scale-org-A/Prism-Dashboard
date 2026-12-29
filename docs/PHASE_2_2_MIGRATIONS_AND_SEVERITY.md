# Phase 2.2: migrations V15-V17, the severity scale and shared deep links

V1 to V14 were **not touched** (`Phase22MigrationTest` pins their SHA-256 values). V15 to V17 are additive and idempotent; none of them updates,
deletes or rewrites a row, and none of them seeds data. Flyway stays disabled: apply them by hand, as for V3 to V14.

## 1. Migrations

| File | Adds | Rollback (run only if no code that needs the objects is deployed) |
| --- | --- | --- |
| `V15__notification_severity_deep_links.sql` | widens the `severity` check constraints of `notification`, `notification_route` and `notification_escalation_rule` to INFO / NORMAL / HIGH / CRITICAL (the old `WARNING` stays allowed, so old rows and old code still work); adds `notification.order_id` and `notification.issue_id` (nullable) | drop the two columns; put the old check back only after confirming no row holds `NORMAL` or `HIGH` |
| `V16__channel_content_templates.sql` | `notification_template.channel` (EMAIL / IN_APP, default EMAIL); on `notification_rule`: `in_app_template_id`, `email_subject_override`, `email_body_override`, `in_app_title_override` (<= 100), `in_app_message_override` (<= 300) | drop the added columns; in-app templates would then appear as email templates, so delete them first |
| `V17__bms_cache_intake_relay.sql` | `intake_relay_config`, `intake_relay_event`, `intake_relay_arrival`, `intake_relay_arrival_series` (no seed row; the first read creates the switched-off default) | drop the four tables (the relay then stops; studies already ingested stay in `discovered_study`) |

**Order:** apply V15 to V17 **before** the code that uses them. Development with `ddl-auto=update` creates the new columns and tables itself but does
**not** widen an existing check constraint: on a database that already had the Phase 2.1 schema, V15 must be applied before a `NORMAL` or `HIGH`
notification is written (otherwise the insert is refused by the old constraint). Existing installs: baseline stays at 1; nothing here is run
automatically.

## 2. Severity scale

Severity describes the event. Task priority is a different thing and is never mapped onto it. `NotificationSeverity` (INFO < NORMAL < HIGH < CRITICAL);
`DefaultSeverities` is the only place that chooses a level; a stored `WARNING` is read as HIGH (`NotificationSeverityConverter`) and **never rewritten**.

| Level | Meaning | Defaults |
| --- | --- | --- |
| CRITICAL | confirmed major incident | no category by default. A component the administrators marked critical being reported **down** (`DefaultSeverities.forHealth`) |
| HIGH | time-sensitive exception | demographic mismatch, incomplete transfer, task overdue, SLA exceeded, third-party failure, protocol validation failed, secure-share delivery failed, workflow blocker, system health, email delivery failed, order overdue / blocked / escalated, turnaround exceeded |
| NORMAL | routine, actionable | **new CD/Links order**, order ready for BMS, order deadline near, incoming study needs review, **study received (relay)**, task due soon, turnaround approaching, case processed |
| INFO | to know | case/task assigned, share expiring, order claimed / completed / cancelled, workflow unblocked, patient created, images received, processing started, case completed, recoveries |

A regression test (`DefaultSeveritiesTest`) asserts that a new CD/Links order is not critical (it is NORMAL). Badges (`Badges.severity`), icons, the
sort order and the Notifications page filter (`#notification-severity`) use the same four levels.

## 3. Deep links (one mechanism)

`navigation/DeepLinks` (pure mapping from a notification or a task to a `DeepLink`) -> `DeepLinkNavigator` (checks the target exists and the viewer
may see it, then navigates) -> `CaseRecordDialog.focus(tab, orderId, issueId)` (the one patient dialog). The bell, the Notifications page and the Tasks
page all use it. A click only navigates: it never completes a task, resolves an issue or changes a workflow status.

| Source | Target |
| --- | --- |
| CD/Links order | patient dialog, Orders tab, that order selected |
| Issue | patient dialog, Issues tab, that issue focused |
| Case workflow | the section of the patient dialog that matches the status |
| Study received | `/upcoming?study=<id>` (the Incoming study dialog) |
| Anything else / deleted / not allowed | a plain message (and the notification stays readable) |

Tasks: clicking the title opens the target; the **Details** button opens the task dialog.
