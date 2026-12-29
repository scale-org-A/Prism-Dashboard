# Phase 2.1 deployment and operations

Addendum to `DEPLOYMENT_SECURITY_CHECKLIST.md` and `PHASE_2_DEPLOYMENT.md` (read both first; the Phase 2 items still apply).
Everything here is something a **person** must do, decide or verify on the real deployment. None of it was done to any live
system: no operational database was touched, no PACS or mail server was contacted, and Keycloak was not available.

Legend as in the checklist: **[ ]** to do before go-live, **[!]** blocking or security-critical, **[?]** decision needed.

---

## 1. Read this first

- **[!] Do not start this branch against `prism_dash` until you mean to.** The development profile uses Hibernate
  `ddl-auto=update`; it would create the V9-V11 columns and tables itself, with no migration record, and (for the order task
  source) with differently named constraints (see `PHASE_2_1_MIGRATION_REVIEW.md`, 4). Use a restored copy and the procedure in
  section 3. Nothing in Phase 2.1 was ever run against `prism_dash` or `prism_dash_phase2`.
- **[!] Never enable Flyway, baseline or migrate automatically.** `spring.flyway.enabled` stays `false`; a person runs the scripts.
- The production profile uses `ddl-auto=validate`: it refuses to start if the schema does not match the entities, which is what
  you want (it tells you a migration was missed).

## 2. Keycloak and organizations (no new roles)

- No new realm role is introduced. Phase 2.1 relies on existing roles (`ADMIN`, `USER`, `VIEWER`, `SYSTEM_ADMIN`) and on the
  organization **groups `BMS` and `PRISM`** (as realm roles or groups; the mapper accepts both and strips a leading `/`).
- **[ ] Check that every BMS person is in group `BMS` and every Prism person in group `PRISM`.** Orders depend on it:
  BMS (or an ADMIN) places and completes orders; an ADMIN, or a `USER` who is in group `PRISM`, fulfils them. A
  `USER` who is in neither organization cannot fulfil orders; a BMS account without `USER` can place, complete, cancel its own
  and share handed-over orders but cannot edit cases.
- **[?] "Prism lead"** (who is escalated to when an order is overdue) means an administrator who is in group `PRISM`. If your lead is
  someone else, give them `ADMIN` + group `PRISM`, or change who receives the *Patient order escalated to the Prism lead* category
  on the Notification Routing page (SYSTEM_ADMIN). With no such person, every administrator receives it.
- **[ ] Not verified:** the whole role and group mapping was tested with a test-only identity provider. Log in with one real
  account per role (SYSTEM_ADMIN only, ADMIN in PRISM, USER in PRISM, BMS only, VIEWER, an account with nothing) and confirm the
  menu and the Orders tab match section 9.

## 3. Database migrations V9 to V12

Procedure (details and review points in `PHASE_2_1_MIGRATION_REVIEW.md`):

1. **[ ]** Back up. Restore the backup into a **new** database and rehearse there first.
2. **[!]** Confirm the schema was built or baselined through **V8** (not by Hibernate). Phase 2.1's scripts assume the Phase 2 tables
   exist; V11 widens `case_task_source_check`, which `V5` creates.
3. **[ ]** Run as the **table owner**, in a quiet period (V10 and V11 take a short exclusive lock on `case_task`).
4. **[ ]** Confirm: `\d case_task` lists `scope`, `assigned_team` and a `case_task_source_check` that contains `'ORDER'`;
   `patient_order`, `patient_order_event`, `patient_order_file`, `case_blocked_interval` exist and are empty; `flyway_schema_history`
   shows V9, V10, V11, V12 successful. `\d case_assignment` lists `team`; `\d case_assignment_event` lists `event_type`, `from_team`, `to_team`. Do not print patient fields while checking.
5. Rollback statements are in each script's header. An older build keeps working on the migrated schema; roll back only to remove data.

## 4. New configuration

All optional; the defaults are safe. Spring property names; the environment-variable form is upper case with underscores
(`prism.orders.zip-retention-days` is `PRISM_ORDERS_ZIP_RETENTION_DAYS`).

| Property | Default | Meaning |
|---|---|---|
| `prism.orders.max-zip-size-mb` | `2048` | Largest single ZIP (per file, applied to the bytes actually received). The upload control caps one file at about 2 GiB regardless. |
| `prism.orders.max-zip-entries` | `100000` | Most files inside one ZIP. |
| `prism.orders.max-zip-uncompressed-mb` | `51200` | Largest total declared size inside one ZIP (compression-bomb guard; the ZIP is never extracted). |
| `prism.orders.zip-retention-days` | `30` | Days after an order is completed or cancelled before its ZIPs are removed. `0` keeps them until removed by hand. **[?]** policy decision. |
| `prism.orders.deadline-warning-minutes` | `120` | How long before the Prism deadline the team is warned. |
| `prism.orders.overdue-reminder-minutes` | `240` | Minutes between reminders while an order stays overdue (minimum 15). |
| `prism.orders.escalation-minutes` | `60` | Minutes overdue before the Prism leads are told (only while Prism is open). |
| `prism.orders.deadline-check-seconds` | `300` | How often order deadlines are checked (minimum 30). |
| `prism.notifications.turnaround-check-seconds` | `600` | How often active cases are checked for an exceeded processing turnaround (minimum 60). |
| `prism.orders.retention-check-seconds` | `3600` | How often finished orders are checked for expired ZIPs. |

Phase 2.1 adds **no new environment variable**. The complete list the application reads (all unchanged) is below; secrets are only
ever given through the environment (or a git-ignored `application-local.properties` in development), never in
`application.properties`.

| Environment variable | Required? | Default | Used for |
|---|---|---|---|
| `PRISM_DB_PASSWORD` | **yes** (startup fails without it) | none | database password |
| `KEYCLOAK_CLIENT_SECRET` | **yes** (startup fails without it) | none | OIDC login |
| `MAIL_PASSWORD` | yes for email | none | SMTP password (notifications, secure-share emails) |
| `KEYCLOAK_ADMIN_CLIENT_SECRET` | for Manage > Users | none | Keycloak Admin API service account |
| `PRISM_DB_URL` / `PRISM_DB_USERNAME` | set both in production | `jdbc:postgresql://localhost:5432/prism_dash` / `bms` | database connection |
| `KEYCLOAK_ISSUER_URI` | set in production | `http://localhost:8843/realms/prism` | OIDC issuer |
| `KEYCLOAK_ADMIN_BASE_URL` / `KEYCLOAK_ADMIN_CLIENT_ID` | for Manage > Users | `http://localhost:8843` / `prism-dashboard-admin` | Keycloak Admin API |
| `PRISM_FILES_PATH` | **set in production** | `C:/Dev/prism-dashboard-data` | patient files **and order ZIPs** (`patient-files/<case id>/`); size it (section 6) |
| `PRISM_EXTERNAL_BASE_URL` | set in production | `http://localhost:8081` | links in emailed secure shares and notifications |
| `PRISM_COOKIE_SECURE` | set `true` behind HTTPS | `false` | secure session cookie |
| `PRISM_SHOW_SQL` | no | `false` | SQL logging (never in production: it can show data) |
| `SPRING_PROFILES_ACTIVE` | `production` in production | dev defaults | selects `ddl-auto=validate` and the production settings |
| `PRISM_DISCOVERY_<NAME>` | per archive that needs a token | none | the **value** named by a discovery endpoint (the database stores only the variable's name) |

Any property in the table above can be set through the environment too (`prism.orders.zip-retention-days` becomes
`PRISM_ORDERS_ZIP_RETENTION_DAYS`). Also relevant, unchanged: `prism.files.cleanup-interval-ms` drives the removal queue that
deletes stored files.

## 5. Archive discovery and automatic case creation (stage B)

- **[?] Decide per archive** whether it may create Upcoming cases (`Auto-create cases` on the Study Discovery page, SYSTEM_ADMIN).
  Migration sets it **on** for existing endpoints, but endpoints are **disabled until a system administrator enables them**; nothing
  in Phase 2.1 enables one. Review the switch before enabling.
- An auto-created case takes its patient details from the DICOM header. That is patient data entering the system without a person
  typing it: confirm this is acceptable for each archive. The case is **Upcoming only**, never received, until staff verify it.
- Staff must verify identity, study association and image completeness before Mark Received; the reason field is required to accept
  an unsettled or conflicting study. Check this matches your intake procedure.
- **[ ] Not verified:** any real archive. Test first against a non-production archive (section 9).

## 6. Orders in operation (stage D)

- **Who does what:** BMS places an order from the patient's **Orders** tab (Management, Patients, the patient). Prism sees one urgent
  team task, claims the order, prepares it (a CD: carrier and tracking number; links: one raw and one processed ZIP), and sends it to
  BMS. BMS completes it (and for links shares the files). The deadline shown is 6 PM Central at the end of the next business day.
- **Storage sizing [ ]:** a ZIP can be up to 2 GiB and up to three per kind per order. Size `prism.files.storage-path` for that, and
  watch the System Health storage check. Files are kept for `zip-retention-days` after the order finishes.
- **[ ] Reverse proxy / servlet limits:** make sure the proxy in front of the app accepts uploads of the size you allow (for
  example `client_max_body_size` for nginx) and has an idle timeout long enough for a multi-GB upload. This was not tested with
  real large files.
- **Retention and legal hold:** the retention job removes the ZIPs (and revokes their shares) for orders finished more than
  `zip-retention-days` ago, **except** for a patient under legal hold (looked at again every hour). Permanent deletion of a patient
  removes their orders and files through the existing deletion service.
- **Cleanup queue [ ]:** stored files are deleted through the existing `file_cleanup_task` queue (retried automatically). There is no
  screen for it: monitor `SELECT status, count(*) FROM file_cleanup_task GROUP BY status;` as the main checklist (6) already says; a
  `FAILED` row needs a person to fix permissions or a locked volume and re-queue it.
- **[?] This is the first automatic deletion of files in the system.** The main checklist records that automatic clean-up of old
  files (backlog #21) was held back until a retention policy existed. Phase 2.1 implements one **only for the ZIP copies made for
  orders** (default 30 days after the order finishes), because the order requirements asked for a retention policy. Ordinary
  patient files are never removed automatically. Confirm the number, or set `prism.orders.zip-retention-days=0` until you have.
- **Shares:** BMS shares only handed-over order files; each share is emailed with the link and a separate verification code, expires,
  and is audited. Cancelling an order revokes its shares. SMTP must work (section 9).
- **Audit events added** (no file names, no free text, no patient fields): `ORDER_CREATED`, `ORDER_CLAIMED`, `ORDER_RELEASED`,
  `ORDER_BLOCKED`, `ORDER_UNBLOCKED`, `ORDER_SHIPMENT`, `ORDER_READY`, `ORDER_COMPLETED`, `ORDER_CANCELLED`, `ORDER_FILE_ADDED`,
  `ORDER_FILE_REMOVED`, `ORDER_FILE_DOWNLOADED`, `ORDER_FILES_REMOVED` (the last as `SYSTEM`).

## 7. Notifications (stage E)

- New categories appear automatically in each person's preferences and on the routing page: *Patient order created / claimed / nearing
  its deadline / overdue / blocked / ready for BMS / completed / cancelled / escalated to the Prism lead*, *Processing turnaround
  exceeded*, *Blocking issue resolved*. Defaults: created, deadline, overdue and completed go to group PRISM; ready and claimed to
  group BMS; blocked and cancelled to both; escalation only to the leads the job names; turnaround and unblocked to the case owner
  and administrators. **[?]** Review them on the Notification Routing page before go-live.
- Texts are generic and carry no patient data; the title and body never name an order or a person.
- Reminders and escalations are sent only while Prism is open (Mon-Fri 8:00-18:00 Central). A deadline missed at 6 PM is announced
  at once; the lead hears at the next opening.
- A blocked order is never reminded about or escalated.
- Email goes through the existing outbox with retry (`prism.notifications.outbox.*`); in-app notifications and acknowledgements are
  unchanged. CRITICAL notifications always appear in-app whatever a person's preference.

## 8. Behaviour changes that may surprise people

- **File downloads need a read role.** `/patient-files/{id}/download` and `/view` now refuse an account with no application role (or
  only SYSTEM_ADMIN). Files of orders also follow the order's state (Prism and administrators while it is being prepared, BMS
  afterwards) and are never shown inline. Ordinary patient files are otherwise unchanged and still have no organization isolation.
- **Order tasks** are worked from the order, not from the Tasks page (the page shows them and says where to go).
- The menu changed (three sections); old addresses redirect. `Notification Routing` is SYSTEM_ADMIN only; an account with only
  SYSTEM_ADMIN lands on System Health.
- The study notification now reads "awaiting verification".

## 9. Manual verification to do as a person (not done during development)

Use a **non-production** environment and synthetic patients. Tick each item.

1. **[ ] Real Keycloak.** One account per role (section 2): menu items, Orders tab (Add order for BMS/ADMIN only; Claim for
   Prism/ADMIN only), Tasks, Analytics (ADMIN only), System Health (SYSTEM_ADMIN only), direct URLs to pages you must not see.
2. **[ ] Real archive (test).** Enable one discovery endpoint with auto-create on: a new study creates exactly one Upcoming case; a
   second poll adds none; a study matching an existing case attaches instead; an ambiguous one lands in Needs matching; nothing is
   ever marked received without verification.
3. **[ ] Real SMTP (test mailbox).** Place and hand over a links order; confirm the notification email contains no patient data;
   create a share and confirm the link and the separate code arrive; revoke and confirm the link stops working.
4. **[ ] Large upload.** Upload a raw and a processed ZIP near your real size through your real proxy; interrupt one upload and
   confirm no partial file remains in the storage folder; try a renamed non-ZIP and a ZIP with a `..` entry name (both must be
   refused).
5. **[ ] Deadline.** Place orders at Mon 10 AM, Thu 4 PM, Fri 3 PM, Fri 7 PM and on a Saturday and compare the displayed deadline
   with: Tue 6 PM, Fri 6 PM, Mon 6 PM, Tue 6 PM, Tue 6 PM (Central). Repeat across a daylight-saving change and on an observed
   federal holiday.
6. **[ ] Escalation.** Let a test order pass its deadline during opening hours: overdue notice at once, escalation to the lead after
   the delay; block it and confirm the reminders stop; unblock and confirm they resume.
7. **[ ] Retention.** Set `prism.orders.zip-retention-days=1` on a test system, finish an order, and confirm the files, shares and
   cleanup queue entries disappear after a day; place the patient under legal hold and confirm they stay.
8. **[ ] Production-mode build.** `mvn -Pproduction clean package`, then start with `SPRING_PROFILES_ACTIVE=production` and repeat
   items 1 and 3 (the frontend bundle was never built during development).
9. **[ ] Browsers and accessibility.** The tests used headless Edge only. Check the menu, Orders tab and dialogs in the browsers
   your staff use, in dark and light mode, at your real screen sizes, and with keyboard-only navigation and a screen reader.

## 10. Rollback

Application: deploy the previous build. It runs on the migrated schema (it ignores the new tables and columns) except that orders
placed under Phase 2.1 are invisible to it. Database: see `PHASE_2_1_MIGRATION_REVIEW.md`, 6; destructive, take a backup first.
Stored ZIPs of orders are ordinary files under `patient-files/`; they are removed by retention or, if you roll back, by hand.

## 11. Known limitations

- **No virus or content scanning of ZIPs.** Only the signature and the list of entries are checked; encrypted archives pass; the
  recipient receives the archive unchanged. If policy requires scanning, add it before the file is linked.
- **Retention is global** (one number), not per site or per recipient, and has no screen; it is a property.
- **The calendar is fixed:** Central time, Mon-Fri 8-18, federal holidays by rule. Company closures, per-site hours and other
  time zones are not modelled (the existing editable calendars are not used for orders or turnaround).
- **Carriers and tracking numbers are free text;** there is no carrier lookup.
- **Orders cannot be edited** after they are placed (cancel and place again). A cancelled order cannot be reopened.
- **No organization isolation** (existing): a Prism user can see every patient's orders, as they can see every patient.
- **One upload limit in the browser:** the Upload control cannot take a single file above about 2 GiB.
- **Scans:** the turnaround job reads every active case in processing every ten minutes (the same approach the Overdue queue uses); it
  was not load tested.
- **Two application instances:** notification de-duplication relies on a unique key and was unit tested, but two nodes running the
  deadline job at once were not tested.
- **Known contradiction from Phase 1, unchanged:** finalization and Processing screens require Neuroreader for minors while the save
  path resets it (audit finding F17). Do not "fix" it without a business decision.
- Browser tests used synthetic data and a stub identity provider and archive; see section 9 for what only a person can check.

## 12. Refinement release (V13, V14, notification lifecycle, Notification Center)

Applies to the commits listed in `PHASE_2_1_REFINEMENT_REPORT.md`. Everything above still applies.

- **[!] Two more migrations.** Run V13 and V14 with the same care as V9 to V12 (`PHASE_2_1_REFINEMENT_MIGRATIONS.md`): back up,
  rehearse on a restored copy, run as the table owner, check the columns and the six empty tables. The production profile refuses to
  start until they are applied.
- **First start after the upgrade:** about 45 seconds after the application starts, `NotificationReconciliationJob` resolves the
  notifications whose situation has already ended (this is what clears the stale "processing turnaround exceeded" alerts). It deletes
  nothing and sends no email; it logs `Notification reconciliation: N active notifications examined, M resolved`. Also, if no email
  template exists, four starter templates (no patient information) are created.
- **Nothing sends until a rule is switched on.** No rule is created for you. Notification Center (Administration > Notifications) is
  for an ADMIN in the PRISM organization or a SYSTEM_ADMIN.
- **[ ] Set `PRISM_EXTERNAL_BASE_URL`** (it was already advised): the dashboard link in rule emails is built from it.
- **[ ] Send a test email** from a template (your own address) to prove SMTP works before relying on an email rule. Retry and failure
  handling are tested against a mock only.

| Property | Default | Meaning |
|---|---|---|
| `prism.features.protocol-rules.enabled` | `false` | Shows Protocol Rules (menu and page). Off: nobody, an ADMIN included, can reach it. |
| `prism.notifications.reconcile-enabled` | `true` | Runs the scheduled reconciliation of notifications whose situation has ended. |
| `prism.notifications.reconcile-seconds` | `600` | How often it runs (minimum 60). |
| `prism.notifications.turnaround-approaching-seconds` | `600` | How often cases are checked for the "deadline approaching" warning (minimum 60). Does nothing unless a rule asks for it. |
| `prism.notifications.phi-in-email-enabled` | `false` | Lets the patient name and ID placeholders be used in email bodies for people who sign in. Never in a subject, never for outside addresses. **[?]** leave off unless policy allows. |
| `prism.notifications.test-email-addresses` | empty | Extra addresses a template test email may go to (besides the administrator's own). |

Not verified here: a real SMTP server, real Keycloak groups for `PRISM` and `BMS` (rules address people by those groups), and behaviour
with tens of thousands of notifications. See the report, section 6.
