# Phase 2.1 refinement migrations (V13, V14)

For the person who approves and runs the database change. Read with `PHASE_2_1_MIGRATION_REVIEW.md` (V9 to V12, same rules) and
`PHASE_2_1_DEPLOYMENT.md` (procedure). Flyway is still **disabled** (`spring.flyway.enabled=false`) and nothing migrates
automatically. **V1 to V12 were not edited.** Nothing here was run against `prism_dash` or any operational database; every statement
was executed only on disposable PostgreSQL 18.4 databases.

## 1. Summary

| Script | Changes | Existing rows | Lock / cost | Reversible |
|---|---|---|---|---|
| `V13__notification_lifecycle.sql` | 3 columns on `notification` (`state` default `'ACTIVE'`, `resolved_at`, `resolved_reason`) and a check on `state`; 1 column on `user_notification` (`dismissed_at`); one partial index | untouched; every notification becomes `ACTIVE` | constant default and nullable columns are metadata-only on PostgreSQL 11+; the check scans `notification` once; one small index build | yes (drop columns, documented) |
| `V14__notification_automation.sql` | 6 new tables (`notification_template`, `notification_recipient_group`, `notification_rule`, `notification_recipient_ref`, `notification_rule_hit`, `email_delivery_attempt`) with their indexes and checks; 1 nullable column on `email_outbox` (`rule_id`) | untouched; the new tables start empty | metadata-only for the column; new tables | yes (documented drops) |

Both scripts are additive and idempotent (`IF NOT EXISTS`, guarded constraints), carry a commented rollback and contain no `DELETE`,
`UPDATE`, `TRUNCATE`, `RENAME`, `INSERT`, `ALTER COLUMN`, `SET NOT NULL` or `DROP`. They were added to the rule tests
(`Phase21MigrationTest`) that enforce this for V9 onward. **A migration resolves nothing and creates no rule, template or group**: all of that
is done by the application (below) with the real state in front of it.

## 2. V13: lifecycle

- `notification.state varchar(10) NOT NULL DEFAULT 'ACTIVE'`, `CHECK (state IN ('ACTIVE','RESOLVED'))`. Dismissal is not a notification
  state (it belongs to a recipient), and the check refuses it (tested).
- `resolved_reason` holds a short code (`CASE_PROCESSED` ...), never free text. `user_notification.dismissed_at` is the recipient's own hide.
- **Backfill.** After the migration every existing notification is `ACTIVE`, including the stale ones the bug left behind. They are
  resolved by `NotificationReconciliationJob` (first run 45 seconds after the application starts, then every 10 minutes), which compares
  each active notification of a judged category with the real case, issue, order, vendor or study and resolves only those whose
  condition has ended. It examines and resolves, logs the two counts, deletes nothing, sends no email, leaves other categories alone
  and is idempotent. To run it at a time you choose, set `prism.notifications.reconcile-enabled=false` before the first start and run
  the job through its bean (`NotificationReconciliationJob.runOnce()`), or review the result on a restored copy first.
- Tested: an installation at V12 with notifications and recipient rows keeps every row and read state, all `ACTIVE`, none dismissed.

## 3. V14: automation

- `notification_rule` (one automation: name, event, optional filters, channels, template id, escalation wait, `last_triggered_at`,
  optimistic `version`; **off by default**), `notification_recipient_ref` (kind and value; owner `RULE`, `ESCALATION` or `GROUP`; the column
  is `ref_value` because `value` is reserved in some databases), `notification_recipient_group`, `notification_template`,
  `notification_rule_hit` (which rule acted on which notification; unique per pair; the short facts of the event as JSON so an
  escalation can fill its message the same way; cascades with the notification), `email_delivery_attempt` (cascades with the email),
  `email_outbox.rule_id`.
- Names of rules, templates and groups are unique ignoring case (unique indexes on `lower(name)`). The rule table checks the warning time
  (1 to 29 hours) and the escalation wait (5 minutes to 7 days). The recipient table checks owner and kind.
- A rule references its template by id with **no foreign key**: the application decides what happens when a template is removed (it refuses
  while rules use it, or moves them), instead of the database failing or cascading.
- **No secrets** are stored (tested). External email addresses are recipient data and live only in `notification_recipient_ref`; the
  audit trail and the logs never contain them.
- **Starter templates** are not inserted by the migration (the rule tests forbid `INSERT` in these scripts). `AutomationDefaults` creates
  four plain-text templates with no patient placeholder the first time the application starts with no template at all.
- Tested: upgrade from V13 with queued and sent emails (unchanged, `rule_id` empty, new tables empty), a fresh build, every check and
  unique rule refusing what it must, cascades, run twice, and the rollback section naming every table and the column.

## 4. Rollback

Each script's header lists its statements. In short: an older build keeps working on the migrated schema (it ignores the new columns and
tables), so roll back only to remove data. V14 first (`DROP TABLE IF EXISTS ...`, `ALTER TABLE public.email_outbox DROP COLUMN IF EXISTS
rule_id`), then V13 (drop the index, the check and the columns); then delete the version rows from `flyway_schema_history`. Rules,
groups, templates, the resolution history and dismissals are lost; queued emails are kept.

## 5. Procedure

As in `PHASE_2_1_DEPLOYMENT.md` section 3 with two more scripts: back up, rehearse on a restored copy, confirm the schema was built or
baselined through V12, run V13 then V14 as the table owner in a quiet period, check `\d notification` lists `state`, `resolved_at`,
`resolved_reason`, `\d user_notification` lists `dismissed_at`, the six new tables exist and are empty, and `flyway_schema_history`
shows V13 and V14 successful. Do not print patient fields while checking. The production profile (`ddl-auto=validate`) refuses to
start if a migration was missed; `EntitiesMatchMigratedSchemaTest` verifies that the entities and the migrated schema agree.
