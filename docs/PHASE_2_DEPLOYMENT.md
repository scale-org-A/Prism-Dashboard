# Phase 2 deployment and operations

This is the Phase 2 addendum to `DEPLOYMENT_SECURITY_CHECKLIST.md`. Everything here is something a person must do or
decide on the real deployment. None of it was done to any live system while this work was carried out: no operational
database was touched, no archive or mail server was contacted, and Keycloak was not available.

Legend as in the checklist: **[ ]** to do before go-live, **[!]** blocking or security-critical, **[?]** decision needed.

---

## 1. Read this first: the development database

- **[!] Do not run the Phase 2 branch against `prism_dash` until you mean to.** The development profile uses Hibernate
  `ddl-auto=update`. Starting the Phase 2 code against `prism_dash` will create the tables for V3 to V8 *through Hibernate*,
  not through Flyway, and will add columns and indexes without a migration record. That is exactly the situation the
  baseline procedure in the checklist (4.3) exists to avoid. Phase 2 was built and tested in a separate worktree
  (`feature/phase2-operations`) against a scratch PostgreSQL server only.
- If you do want to try it on a copy: restore a backup into a new database, point `PRISM_DB_URL` at that copy, and follow
  section 3 below.
- The running development server that was already started from the original working directory is unaffected by this work.

## 2. Keycloak: the new `SYSTEM_ADMIN` realm role

- **[ ]** Create the realm role `SYSTEM_ADMIN`. It is a **separate** role, not a superset of `ADMIN`:
  - It grants system health, discovery and integration configuration, global SLA policy, protocol rules for every site,
    escalation rules and notification routing.
  - It does **not** read or change patient records. An account that has only `SYSTEM_ADMIN` sees System Health and the
    configuration pages and is told why when it opens a patient screen. Give an infrastructure administrator `USER` as well
    if they also need to see patient work.
  - `ADMIN` does not imply it and cannot grant or revoke it. Only a system administrator may grant, revoke or disable a
    `SYSTEM_ADMIN` account, and the last enabled system administrator and your own account are protected (the same
    protections as the last `ADMIN`).
- **[ ]** Assign it to the few people who administer the infrastructure. **No existing account has it.**
- `prism.keycloak.admin.managed-roles` now defaults to `ADMIN,USER,VIEWER,SYSTEM_ADMIN`. Remove `SYSTEM_ADMIN` from that list
  if you would rather manage it only in the Keycloak console.
- The emergency switch `prism.security.service-role-enforcement=false` does **not** open any `SYSTEM_ADMIN` capability.
  Those capabilities are new, so there is nothing legacy to keep working.
- **Not verified:** all of this was tested with a test-only identity provider that issues OIDC-style principals with these
  roles. A real Keycloak 26 realm was not available. **[ ]** Check a real `SYSTEM_ADMIN` login end to end (the role must
  reach the token through the *realm roles* claim, as for the other roles).

## 3. Database migrations V3 to V8

Flyway is still **disabled** by default and nothing migrates automatically. The Phase 2 scripts are additive and idempotent
and every one carries its own rollback note in its header. They create tables only; they change no existing table and
insert no rows.

| Version | Stage | Creates | Rollback (destructive: take a backup first) |
|---|---|---|---|
| `V3__foundation_user_directory_job_runs.sql` | A | `app_user_directory`, `scheduled_job_run` | drop those tables |
| `V4__dicom_study_discovery.sql` | B | `dicom_discovery_endpoint`, `discovered_study`, `study_matching_rule` | drop those tables |
| `V5__work_management_and_sla.sql` | C | `case_assignment(+_event)`, `case_task(+_event)`, `case_status_event`, `vendor_status_event`, `business_calendar(+_holiday)`, `sla_policy` | drop those tables |
| `V6__notifications.sql` | D | `notification`, `user_notification`, `notification_preference`, `notification_route`, `notification_escalation_rule`, `notification_escalation`, `email_outbox` | drop those tables |
| `V7__protocol_validation.sql` | E | `protocol_rule`, `protocol_requirement`, `study_series`, `protocol_validation` | drop those tables |
| `V8__system_health.sql` | F | `health_component`, `health_check_result` | drop those tables |

An older build of the application keeps working against the migrated schema (it ignores the new tables). Removing them loses
the data they hold (tasks, notifications, queued emails, discovered studies, protocol rules, health history).

What was verified, on a scratch PostgreSQL 18 server (`Phase2MigrationTest`, `MigrationCompatibilityTest`,
`EntitiesMatchMigratedSchemaTest`):
- a fresh database is built by V1 to V8 and a second run changes nothing;
- an installation that has only ever known V1 (baselined at 1) keeps every existing row and gains the Phase 2 tables, empty;
- each Phase 2 script can be run twice without error and without changing the schema;
- the scripts contain no `DROP`, `DELETE`, `UPDATE`, `TRUNCATE`, `RENAME` or `INSERT`;
- the rollback each script documents names exactly the tables that script creates;
- every JPA entity matches the migrated schema.

Not verified: a migration of the real `prism_dash` database (it was never touched). **[ ]** Follow checklist 4.3 on a restored
copy first, as the table owner. One database-ownership caveat from Phase 1 still applies: the `case_secure_share*` tables in
the development database are owned by `postgres`, not by the application role.

## 4. New configuration

All are optional; the defaults are safe. Names are Spring properties (environment variable form: upper case with underscores).

| Property | Default | Meaning |
|---|---|---|
| `prism.discovery.enabled` | `true` | Master switch for the background archive poller. Endpoints themselves start **disabled**. |
| `prism.discovery.tick-seconds` | `30` | How often the poller looks for endpoints that are due. |
| `prism.discovery.transition-mode` | `STAFF_CONFIRMED` | The only supported value. Any other value fails start-up, so automation cannot be switched on by a typo. |
| `prism.notifications.outbox.interval-seconds` | `30` | How often queued emails are sent. |
| `prism.notifications.outbox.batch-size` | `20` | Emails per run. |
| `prism.notifications.outbox.max-attempts` | `8` | Attempts before an email is marked failed (back-off 1, 2, 5, 15, 30, 60, 120, 240 minutes). |
| `prism.notifications.sla-check-seconds` | `600` | How often SLA breaches are looked for. |
| `prism.notifications.share-expiry-warning-hours` | `48` | How long before expiry the creator of a share is warned. |
| `prism.tasks.deadline-check-seconds` | `300` | How often task deadlines are checked. |
| `prism.tasks.due-soon-hours` | `24` | "Due soon" window. |
| `prism.protocol-validation.interval-seconds` | `300` | How often settled studies are judged against protocol rules. |
| `prism.health.check-timeout-seconds` | `20` | Time limit for one health check. |
| `prism.health.retention-days` | `30` | Health history is deleted after this many days. |
| `prism.health.scheduler-interval-seconds` / `prism.health.scheduler-initial-delay-seconds` | `30` / `45` | How often the health job looks for due checks, and the delay after start-up. Leave at the defaults in production. |
| `prism.health.storage.warn-free-mb` | `5120` | File storage is DEGRADED below this much free space. |
| `prism.health.storage.down-free-mb` | `512` | File storage is DOWN below this much free space. |
| `prism.keycloak.admin.managed-roles` | `ADMIN,USER,VIEWER,SYSTEM_ADMIN` | Roles Prism may assign through the Keycloak Admin API. |

Archive credentials are **never stored**. A discovery endpoint holds the *name* of an environment variable that must start
with `PRISM_DISCOVERY_` (for example `PRISM_DISCOVERY_MAIN_ARCHIVE_TOKEN`); the value is read from the server environment at the
moment of each request. **[ ]** Set those variables in the service environment, never in a database or a file in the repository.

## 5. Archive discovery (stage B)

- Discovery only ever **queries** an archive (DICOMweb QIDO-RS, with Study Root C-FIND as a fallback). It sends nothing to an
  archive, never moves an image, and never starts a retrieval.
- **[!]** Endpoints are created disabled. Enabling one makes the server contact that archive every poll interval (minimum 60
  seconds, with back-off to an hour while it fails). Do the first run supervised, against a test archive.
- A discovered study is a *suggestion*. Nothing links a study to a case and no case moves to Acquired until a staff member
  confirms it. Matching thresholds are configurable by a system administrator; the defaults (auto-match 60, review 30) are
  starting points, not policy. **[?]** Decide them with the people who know your identifiers.
- Study metadata (names, birth dates, identifiers) is stored in `discovered_study`. It is patient data: apply the same access
  and encryption rules as for `case_record`. **There is no automatic pruning of discovered studies.** **[?]** Decide a
  retention period for studies that never matched a case.
- Real archives were not contacted. Discovery was tested against a loopback HTTP stub and a loopback DICOM service holding
  synthetic studies. Whether a given archive reports instance counts, sequence names and protocol names per series is
  unknown until you try it: where it does not, results say "unknown", never "passed".

## 6. Notifications and the browser push connection (stage D)

- The notification bell updates over **server push** (WebSocket, falling back to long polling) and also polls once a minute.
  **[ ]** A reverse proxy in front of the application must pass WebSocket upgrades (`Upgrade` and `Connection` headers) and
  must not buffer or time out long-lived connections shorter than a minute or two. If it blocks them the bell still works,
  at the polling rhythm. This was not tested through a real proxy.
- Notifications carry generic text and ids only, never patient names. Emails are queued in `email_outbox` and sent by a job.
  The outbox holds recipient **addresses**: **[ ]** restrict that table like other PHI-adjacent data. Email bodies state that
  they contain no patient information.
- Legacy group emails (case completed, error reported) now go through the same outbox, so an SMTP outage no longer loses them or
  slows a request. Their subjects have patient placeholders stripped; their bodies are unchanged and go only to the configured
  notification groups.
- Who receives which notification starts from built-in defaults (for example all `ADMIN` and `USER` accounts receive incoming
  study notices; `SYSTEM_ADMIN` receives health notices). **[?]** These are starting points for the organization to change on
  Manage > Notification Routing; they are not policy.
- Escalation rules (system administrators only) tell additional people when a warning or critical notification is still
  unacknowledged after a delay, once per notification and rule.
- **Not verified:** a real SMTP server and real mail delivery. The outbox, retry and failure paths were tested with a mock mail
  sender.

## 7. Protocol validation (stage E)

- A rule lists the series a kind of study must contain, matched by case-insensitive wildcard (`*`, `?`; never a regular
  expression). **A pass means the required series were detected by name or attribute. It does not verify acquisition
  parameters or image content**, and the screen says so. The evidence level (names only, or acquisition attributes) is shown
  with every result.
- Exam type is taken from the study description, because cases carry none of their own.
- Only **settled** studies are validated (stable, or attested complete by staff). The background job asks an archive for at
  most 20 studies per run, backs off after errors, and considers only the newest 1,000 settled studies; staff can use
  *Check now* for an older one. **A system with no enabled rule never asks an archive anything.**
- A failing study that staff confirmed for a case raises one blocking case issue. Only that issue is ever resolved
  automatically; an issue a person created is never touched. Deleting a rule leaves any issue it raised open for staff to resolve.
- Rules for a single site: `ADMIN`. Rules for every site: `SYSTEM_ADMIN`. **[?]** No rules exist after install; the clinical
  protocol definitions are yours to write.
- Series descriptions are stored (`study_series`) and can identify a protocol. Treat the table like the rest of the study data.

## 8. System health (stage F)

- Visible to `SYSTEM_ADMIN` only, enforced in the service as well as the page. Even `ADMIN` is refused, because health reveals
  infrastructure detail.
- Local checks (database, application memory, file storage, email queue, scheduled jobs) are monitored from the start.
  **Checks that contact another system (Keycloak, archives, DICOM peers C-ECHO, the mail server) start switched off** and are
  checked only after a system administrator enables them on the page. The mail check logs in but sends nothing; the file-storage
  check writes nothing.
- Missing information is shown as **Unknown**, never as healthy: a component never checked, not monitored, or whose last result is
  older than three check intervals. A group is never healthier than its worst monitored part, and a component's criticality
  (critical, important, optional) limits how far its problem spreads.
- People are told after a configurable number of failed checks in a row (default 2), again if it gets worse, and once on recovery.
- **Not verified:** checks against a real Keycloak, PACS or mail server.

## 9. Interface notes (stage G)

- The colour theme is stored in the browser's local storage (per viewer). A small script applies it before the first paint. If it
  cannot be loaded the pages start in the default theme; the application does not depend on it.
- Someone who can read but not change patient work (a `VIEWER`, or an account with only an organization) is no longer offered controls
  that would be refused. This is a courtesy: every change is still checked in the service layer.
- A page an account may not open looks the same as one that does not exist. No exception text, stack trace or list of routes is shown.
  Server-side `/error` pages already hide messages and stack traces (`server.error.include-*=never`).
- **Not verified:** the *production* frontend build and production-mode error pages (this needs the Node toolchain, which was not
  available), a screen reader, and browsers other than Edge.

## 10. Verification to do as a person (not done during development)

Against a non-production copy, in this order:

- [ ] Migrations on a restored copy of `prism_dash` (section 3), then start with `SPRING_PROFILES_ACTIVE=production`.
- [ ] A real `SYSTEM_ADMIN` login; confirm an `ADMIN`-only account is refused System Health and Study Discovery.
- [ ] Enable one test archive endpoint with a test credential variable; run *Test connection* and watch one poll cycle; confirm
      the study appears in Incoming Studies and that **nothing** moves to Acquired until you confirm it.
- [ ] Add one protocol rule for a test site; check a settled test study; accept a failing one with a reason; confirm the audit entry.
- [ ] Notification bell over your real proxy: publish a test notification and watch it arrive without a reload.
- [ ] Enable the mail health check; confirm a failed login produces a health notification after the configured number of failures.
- [ ] Production-mode build and the friendly error pages (section 9).
- [ ] Check `email_outbox`, `discovered_study` and `study_series` are covered by your access, backup and encryption arrangements.
