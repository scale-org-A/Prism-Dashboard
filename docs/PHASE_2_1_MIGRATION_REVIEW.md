# Phase 2.1 migration review (V9, V10, V11, V12)

For the person who approves and runs the database change. Read with `PHASE_2_1_DEPLOYMENT.md` (procedure) and the header comment of
each script (purpose, rollback). Flyway is still **disabled** (`spring.flyway.enabled=false`) and nothing migrates
automatically. Nothing here was run against `prism_dash` or any operational database; every statement was executed only on
disposable PostgreSQL 18.4 databases.

## 1. Summary

| Script | Stage | Changes | Existing rows | Lock / cost | Reversible |
|---|---|---|---|---|---|
| `V9__discovery_upcoming_verification.sql` | B | 9 columns on `discovered_study`, 1 column on `dicom_discovery_endpoint`, 1 index | untouched; defaults `false` / `true` | brief lock on two small tables | yes (drop columns, documented) |
| `V10__turnaround_blocked_intervals_task_scope.sql` | C | new `case_blocked_interval` (+2 indexes); 2 columns and a check on `case_task` | untouched; tasks become `INDIVIDUAL` | adding the check scans `case_task` once | yes |
| `V11__patient_orders.sql` | D | new `patient_order`, `patient_order_event`, `patient_order_file` (+indexes); **replaces** `case_task_source_check` by the same check plus `'ORDER'`; one partial unique index on `case_task` | untouched | constraint swap and index build scan `case_task`; short exclusive lock on it | yes (documented; the widened check can stay) |
| `V12__case_team_ownership.sql` | post-verification | 1 column on `case_assignment`, 3 on `case_assignment_event` | untouched; assignments become `PRISM`, old history keeps empty team columns | metadata-only (constant defaults, nullable columns) | yes (drop columns, documented) |

Stage E needed no schema change. V12 came later (case ownership, see 8). Every script is additive and idempotent, carries a commented rollback, and
contains no `DELETE`, `UPDATE`, `TRUNCATE`, `RENAME`, `INSERT`, `ALTER COLUMN` or `SET NOT NULL`. **These are the first Phase 2
scripts that change existing tables** (Phase 2's V3-V8 only created tables). V11 is the only script that contains `DROP
CONSTRAINT`; see 4.

## 2. V9: discovery in Upcoming

- `discovered_study`: `identity_verified`, `association_verified`, `completeness_verified` (boolean, `NOT NULL DEFAULT false`),
  `verified_by`, `verified_at`, `verification_note`, `created_case_id` (+ index), `case_created_by`, `case_auto_create_blocked`
  (`NOT NULL DEFAULT false`). `ADD COLUMN ... DEFAULT <constant>` is a metadata-only change on PostgreSQL 11+ (no table rewrite).
- `dicom_discovery_endpoint.auto_create_cases boolean NOT NULL DEFAULT true`. **Review point:** existing endpoints get `true`.
  This only matters once a system administrator enables an endpoint (endpoints are created disabled and nothing enables them);
  decide per endpoint on the Study Discovery page. See deployment doc, section 5.
- A migration verifies nothing: every existing study stays unverified (tested).

## 3. V10: turnaround and task scope

- `case_blocked_interval(case_record_id, issue_id, started_at, ended_at)`. A partial unique index allows **one open interval per
  issue**. No foreign keys: an interval is a record of what happened and is removed with the patient by the permanent-deletion
  purger. A migration records **no** history it did not see (tested: the table is empty after migrating a database that already
  held tasks); blocked time from before the migration is derived from issue timestamps when the turnaround is calculated.
- `case_task.scope varchar(10) NOT NULL DEFAULT 'INDIVIDUAL'`, `assigned_team varchar(100)`, and `case_task_scope_check` added
  only if absent (guarded `DO` block). Existing tasks keep every field and become individual tasks (tested).

## 4. V11: orders (read this one carefully)

- Three new tables, no foreign keys to `case_record` (they are removed with the patient by `OrderCasePurger`). Check constraints
  restrict `order_type` (`CD`, `LINKS`), `status` (six values) and file `kind` (`RAW`, `PROCESSED`); tested.
- **The constraint swap.** `case_task.source_type` is restricted by `case_task_source_check`. V11 replaces it by the same list
  plus `'ORDER'`. The swap runs **only if** the constraint exists and does not already allow `'ORDER'`; it is a `DROP CONSTRAINT`
  followed in the same block by an `ADD CONSTRAINT` (one transaction). Every value allowed before is still allowed (tested for all
  seven, and a value outside the list is still refused). Re-running does nothing. Rolling back needs no action: the widened check
  only permits one more value.
- **Locking.** `ADD CONSTRAINT ... CHECK` validates existing rows and `CREATE UNIQUE INDEX` builds over `case_task`, both under a
  short exclusive lock on that table. `case_task` is small; run it in a quiet period anyway.
- `uk_case_task_order_ref`: a unique index on `case_task(source_ref)` **only where `source_type = 'ORDER'`**. It is what makes a
  retried order step unable to create a second fulfilment or review task. Other sources may share references (tested).
- **Known edge.** The swap looks for the constraint by its name. On a database whose `case_task` was created by **Hibernate**
  (`ddl-auto=update`, the development default) instead of by `V5`, a differently named check may exist and V11 would find nothing
  to widen; orders would then fail when their task is created. This is the situation the baseline procedure in
  `DEPLOYMENT_SECURITY_CHECKLIST.md` (4.3) exists to prevent: build or baseline the schema from V1-V8 first. A database built from
  the scripts (as in every test) is correct.

## 5. Evidence (all on disposable PostgreSQL 18.4)

- `Phase21MigrationTest` (14 tests): a fresh migration has the columns with safe defaults; a Phase 2 database (version 8) keeps
  every discovery row, tasks and settings and gains the defaults; a V10-state database keeps every task (all seven source types)
  and gains empty order tables; the widened check keeps all earlier values and adds `ORDER`; only one task per order reference;
  the order tables refuse values outside their lifecycle; only one open blocked interval per issue; **each script can be run twice
  without changing any column, default or index**; scripts contain no forbidden statement (V11 may contain exactly one guarded
  `DROP CONSTRAINT`, asserted to sit inside the guard); the documented rollback names every column and table a script adds and says
  to remove its history row; every script states that it is additive and idempotent.
- `Phase2MigrationTest` (version-independent): V1 baseline to latest, second run no change, baselined-at-1 installation keeps rows.
- `EntitiesMatchMigratedSchemaTest`: Hibernate `validate` against the migrated schema passes for every entity, including the three
  order entities and the new columns.
- `MigrationCompatibilityTest` (earlier phases, still green with V1-V11 present): an installation baselined at 1 keeps every row; V2
  is idempotent after Hibernate updates; the earlier widened-check pattern (`final_outcome`) is the model V11's swap follows.
- `NotificationPostgresTest.everyNotificationCategoryCanBePublishedRoutedAndStoredOnPostgres`: the `category` column
  (`varchar(30)`, no check) stores every category, including the order and turnaround ones.

## 6. What to check before running it for real

1. A **restored backup copy** first, as the table owner (the `case_secure_share*` tables in the development database are owned by
   `postgres`; V9-V11 do not touch them, but a mixed-owner database fails confusingly otherwise).
2. The database was built or baselined through **V8** (no Hibernate-created Phase 2 tables).
3. After running: `\d case_task` shows `case_task_source_check` containing `'ORDER'` and the `scope`/`assigned_team` columns;
   `\d patient_order` exists; `select count(*) from patient_order` is 0; `flyway_schema_history` has V9, V10 and V11 successful.
4. Take a fresh backup **before** go-live and keep the rollback statements from the script headers to hand.
5. Roll back only with the application stopped (an older build ignores the new tables and columns, so a rollback is only needed
   to reclaim space or to remove orders and verification history, which are lost).

## 7. Not verified

The migration of the real `prism_dash` database; behaviour under production load or with a very large `case_task` table;
a database whose tables are owned by different roles; the Hibernate-created-schema edge in section 4.

## 8. V12: case ownership (added after verification)

- `case_assignment.team varchar(10) NOT NULL DEFAULT 'PRISM'`: the organization the assigned person worked for. `case_assignment_event`
  gains `event_type`, `from_team`, `to_team` (all nullable). The script is columns only: no `UPDATE`, no backfill, no constraint.
- **Review point:** existing assignments (Phase 2 owners) become `PRISM`. An assignment counts only while its team owns the case now
  (`OwningTeam.forStatus`), so a row that sits on a case BMS already owns is ignored by every reader and replaced by the next
  assignment; nothing is deleted by the migration. A fresh Phase 2 install has no such rows.
- The responsible organization itself is not stored. Nothing about the workflow status changed.
- Evidence: `Phase21MigrationTest` (V11 to V12 upgrade keeps the assignment and its history, defaults, re-run is a no-op, rollback names
  every column), `EntitiesMatchMigratedSchemaTest` (Hibernate `validate` against a database built from the migrations only).
