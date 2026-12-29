# Retiring the earlier notification and email administration pages (Phase 2.2)

Administration > **Alerts** is now the one workspace for automation rules, recipients, email and in-app content and delivery. Two older pages were
removed from the menu and their addresses now forward to Alerts. This is the audit that was done **before** anything was removed, and what became of
every function.

## 1. What existed

| Page | Address | Who | What it did |
| --- | --- | --- | --- |
| *Earlier email setup* (Phase 1) | `/manage/notifications/legacy` | ADMIN, SYSTEM_ADMIN | Recipient lists (TO/CC addresses) per event (`PATIENT_CREATED`, `CASE_FINALIZED`, `CASE_COMPLETED`, `CASE_ERROR`) in `notification_recipient`, and an optional template per event in `email_template`. Not in the menu (reached from a button on the Alerts header). |
| *Notification Routing* (Phase 2 stage D) | `/manage/notification-routing`, menu entry for SYSTEM_ADMIN | SYSTEM_ADMIN | Three tabs: routes (`notification_route`), escalation rules (`notification_escalation_rule`), and the email queue (`email_outbox`). |

## 2. What depends on the stored configuration (the backend, which is NOT removed)

| Mechanism | Triggered by | Reads | Delivers through |
| --- | --- | --- | --- |
| Earlier event emails (`NotificationService.notifyCaseFinalized/Completed/Error`, `notifyPatientCreated`) | `CaseRecordService` on those four moments (synchronously) | `notification_recipient` (enabled rows), `email_template` | the durable outbox (`EmailOutboxService`), then `OutboxDispatcher` and SMTP |
| Routes | `NotificationPublisher` for every notification | `notification_route`, then `DefaultRoutes` | the bell and the Notifications page (and email for people who asked) |
| Legacy escalation rules | `EscalationService` | `notification_escalation_rule` | the bell, optionally email |
| Automation rules (Phase 2.1) | `NotificationPublisher` (adds recipients to the same notification) and `CaseLifecycleNotifications` | `notification_rule`, `notification_recipient_ref`, templates | the bell and the durable outbox |

None of these tables or services was changed or deleted. **Email delivery, the outbox, retries and the dispatcher are untouched**, so currently working
delivery keeps working through the change.

## 3. The one real conflict, and how it is handled

Three of the four earlier events are announced by automation rules as well: *patient created* ↔ trigger **Patient case created**, *patient processed*
(`CASE_FINALIZED`) ↔ **Case processed**, *case completed* ↔ **Case completed**. Someone named in both would receive **two emails for one event** (one from each
mechanism, with different wording; the earlier one carries the patient's name in its default body). `CASE_ERROR` has no counterpart yet.

`LegacyEmailCoverage` + `NotificationService.sendToGroup` prevent it, at the moment the earlier email is queued: an address is left out of the earlier email
only when **an automation rule that is ON, emails, and accepts this event (its site filter, if any, matches) names it** directly, through a person, a role, an
organization or a saved group. Recipient kinds that depend on the case (the case operator, the responsible organization, site contacts) cannot be resolved
without the case and never count as covering anybody: when in doubt the earlier email is still sent, because sending twice is better than sending to nobody.
Everyone else on the earlier list gets exactly what they always got. (Consequence to know: a list with only a CC address and no TO address was never sent; if
every TO address is covered, the CC-only remainder is not sent either, as before.) Tests: `LegacyEmailTest`.

## 4. Where each function went

| Old function | Now |
| --- | --- |
| Earlier recipient lists, per event | Alerts > Delivery > **Earlier email setup**: how many people each event reaches, whether a rule now covers it. **Make a rule** converts an event into an automation rule (same people: directory users as people, others as outside addresses; email only; the starter template without patient information), created **switched off**; the earlier emails are untouched until that rule is switched on. **Stop these emails** switches an event's recipients off (rows and addresses stay on file), audited. Addresses are never displayed. Editing an individual address or the earlier per-event template is no longer offered: make a rule instead. |
| Routes (who receives what by default) | Alerts > Delivery > **Built-in routing and escalation**: the same grid, *Add route*, *Remove* and the built-in defaults, the same service and checks (`canManageRouting`). |
| Legacy escalation rules | the same section; system administrators only, as before. (An automation rule also has its own escalation.) |
| Email queue (status, retry, discard) | Alerts > Delivery (already there: the delivery panel with attempts). The duplicate tab was dropped. |
| Menu entry *Notification Routing*; button *Earlier email setup* | removed. |
| `/manage/notifications/legacy`, `/manage/notification-routing` | forward to `/manage/alerts` (`LegacyRedirects`), so bookmarks and emailed links keep working. Access is unchanged: the target page decides. |

## 5. Not migrated automatically, on purpose

No configuration is converted, deleted or switched off by a migration or at start-up: V15 to V17 do not touch the earlier tables. An administrator decides, event
by event, with *Make a rule* and *Stop these emails*. Existing notifications, delivery attempts, rule hits and the audit trail are untouched, and no stored
notification text is rewritten.

## 6. Residual items for a decision

* The earlier default email bodies contain the patient name (the subject is sanitized). They keep being sent until an event is converted or stopped.
  Converting replaces them with the PHI-free starter template.
* `EmailTemplateService.save`, `NotificationRecipientService` and `NotificationService.sendTestNotification` no longer have a screen. They are kept because
  the earlier emails still read the data; they can be removed in a later clean-up once every event has been converted.
* `CASE_ERROR` emails cannot be converted yet (no automation trigger for it).
