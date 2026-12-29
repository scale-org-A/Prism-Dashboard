# Deployment and Security Checklist

Everything here is something a person must do or decide on the real deployment. The code cannot do it for you, and
none of it was done to any live system while this work was carried out.

Legend: **[ ]** to do before go-live · **[!]** blocking / security-critical · **[?]** decision needed from the organization.

> **Phase 2 added a role (`SYSTEM_ADMIN`), six migrations (V3 to V8), background jobs that can contact archives and mail
> servers, and a browser push connection. Those steps are in `PHASE_2_DEPLOYMENT.md`; read its section 1 before starting the
> application from the Phase 2 branch against any database that holds real data.**

---

## 0. Do these first

- **[!] Rotate the secrets that were committed to git.** Before this work, `application.properties` contained the
  PostgreSQL password for role `bms` and the Keycloak client secret for `prism-dashboard`. They are removed from the
  file now, but they remain in git history and in every clone. Treat both as compromised: change the PostgreSQL role
  password and regenerate the Keycloak client secret, then supply the new values through the environment (section 1).
  Consider rewriting history or, at minimum, restricting who can read the repository. This was not done automatically
  because rotating credentials changes a live system.
- **[!] The Gmail SMTP app password** is read from `MAIL_PASSWORD` (it was never committed). Confirm it is stored
  only in the environment or a secret manager.
- **[ ]** Take a database backup (section 4) before applying anything below.

## 1. Configuration and secrets

The application refuses to start if `spring.datasource.password` or the Keycloak client secret is empty.

| Setting | Environment variable | Required |
|---|---|---|
| Database password | `PRISM_DB_PASSWORD` | yes |
| Keycloak login client secret | `KEYCLOAK_CLIENT_SECRET` | yes |
| SMTP password | `MAIL_PASSWORD` | for email |
| Keycloak admin service-account secret | `KEYCLOAK_ADMIN_CLIENT_SECRET` | for Manage > Users |
| Database URL / user | `PRISM_DB_URL`, `PRISM_DB_USERNAME` | optional (defaults: local, `bms`) |
| Keycloak issuer / admin base URL | `KEYCLOAK_ISSUER_URI`, `KEYCLOAK_ADMIN_BASE_URL` | optional |
| Public base URL for share links | `PRISM_EXTERNAL_BASE_URL` | **set to the https URL in production** |
| File storage root | `PRISM_FILES_PATH` | set to the encrypted volume |

- **[ ]** Use `SPRING_PROFILES_ACTIVE=production` on servers (secure cookie, `ddl-auto=validate`, Flyway on, SQL logging
  off, no browser launch, forwarded-header handling).
- **[ ]** Never put real values in `application.properties`. For a developer workstation use the git-ignored
  `application-local.properties` (template: `application-local.properties.example`) with `-Dspring.profiles.active=local`.
- **[ ]** On Windows, store service secrets with the service account's own environment or a secret manager, not in
  a world-readable `.bat`.

## 2. Keycloak

### 2.1 Roles and groups the application expects
- Realm roles `ADMIN`, `USER`, `VIEWER` (case-insensitive; mapped to `ROLE_*`), and, since Phase 2, `SYSTEM_ADMIN`
  (a separate role for infrastructure administrators; it does not read patient records and `ADMIN` does not imply it. See
  `PHASE_2_DEPLOYMENT.md` section 2).
- Organization groups `BMS` and `PRISM`, either as groups or as realm roles. The group claim is `groups`;
  the "Full group path" setting may be on or off — a leading `/` is handled.
- **[ ]** Enable the *groups* and *realm roles* claims in the ID token for client `prism-dashboard`.
- Role behaviour is now enforced in the service layer (details in `IMPLEMENTATION_REPORT.md`):
  - `VIEWER` is read-only. `USER` edits workflow data. `ADMIN` additionally overrides workflow, manages users, deletes.
  - `BMS` members may complete cases, record final notes and edit Invoice Sent. `PRISM` + `ADMIN` manage DICOM and notifications.
  - **[!] An account with none of these roles/groups can no longer read patients.** Check every real account has one
    before go-live. An emergency switch, `prism.security.service-role-enforcement=false`, restores the old open
    behaviour but logs a warning at every start; do not leave it off.

### 2.2 Service account for user management (least privilege)
Create a **separate** confidential client, e.g. `prism-dashboard-admin`:
- Client authentication **on**, **service accounts enabled**, standard flow and direct grants **off**.
- Grant its service-account user only these `realm-management` client roles: `view-users`, `query-users`,
  `manage-users`, `query-groups`, `view-realm`. **Do not** grant `realm-admin`.
- Put its secret in `KEYCLOAK_ADMIN_CLIENT_SECRET`. The token is cached in server memory only and is never sent to the browser.
- Keycloak's **email** (SMTP) settings must be configured for the realm: password-reset and account-setup links are
  sent by Keycloak. Prism never sees or sets passwords.
- **[?]** Prism can only assign the application roles listed in `prism.keycloak.admin.managed-roles`
  (`ADMIN,USER,VIEWER`). It cannot assign any Keycloak administrative role by design.
- The "last enabled administrator" protection counts users who hold `ADMIN` **directly**. If administrators get the role
  only through a group, the protection is conservative (it may refuse a change that would actually be safe).

### 2.3 Not verified
Keycloak was not installed or running on the development machine, so the Admin API client was tested against a local
stub of its endpoints, not a real Keycloak 26. **[ ]** Do a supervised test against a non-production realm first:
create a user, disable it, assign and remove a role and a group, send a reset email.

### 2.4 Create User: organization, required actions and email (10192026)
- **Organization is required.** Every person is created in exactly one of the Keycloak groups `/PRISM` or `/BMS` (create both in
  the realm first; Create User refuses before making anything if one is missing). Changing it later is a confirmed, audited action
  that removes the old membership before adding the new one. An administrator in BMS can place people only in BMS; PRISM staff and
  system administrators can place people in either. Service accounts are not created here: make them in Keycloak.
- **Why a hand-set password used to hit an email error.** Create User used to store the required actions `UPDATE_PASSWORD` and
  `VERIFY_EMAIL` on every new account whatever the email checkbox said. `VERIFY_EMAIL` makes Keycloak email the person at first
  sign-in, which fails without a mail server. Now no required action is stored unless `prism.keycloak.onboarding.required-actions`
  lists it, and unticking the email option sends nothing.
- **A realm that requires email verification can still ask.** If the realm's *Login > Verify email* is on, Keycloak asks any account
  whose email is not verified, independently of Prism. Prism never changes that realm setting and **never marks an address verified
  in production**. Either configure the realm's mail server, or verify the address in Keycloak. The Create User dialog shows no
  mail or SMTP notices: the "email the user a link" box starts unticked, and only if an administrator ticks it and delivery fails
  does the result say so (the account is fine; set a temporary password instead).
- **Development without SMTP.** Put `prism.keycloak.onboarding.dev-mark-email-verified=true` in the git-ignored
  `application-local.properties`. New accounts are then created with the email already verified, and the audit log says so
  (`KEYCLOAK_DEV_EMAIL_MARKED_VERIFIED`). The application **refuses to start** with this setting under the `production` profile.
- **[ ]** Production: the realm needs a working mail server only if you tick "email the user a link" or the realm requires
  verification. Check Keycloak's own *Realm settings > Email > Test connection*.
- **Temporary passwords (system administrators only).** Users > a person > *Set Temporary Password*, and an optional field in Create
  User, use Keycloak's credential reset (`PUT /users/{id}/reset-password`, `temporary: true`), so the person must choose a new password at
  next sign-in. Prism never stores, logs or audits the password and never reads an existing one; no email is sent; Keycloak's password
  policy is authoritative (Prism only requires 8 to 128 characters and not the username, and shows Keycloak's refusal). The service
  account needs `manage-users` (already required). A system administrator who is not also an ADMIN cannot set the password of an
  ADMIN account, and one who belongs to BMS only can reach BMS people only (a person in no organization needs a PRISM or organization-less system administrator).
- The result dialog reports account, sign-in requirements, role, organization and email separately. When the account exists but a
  step failed, use **Retry remaining steps** (do not create the person again).

## 3. TLS

Prism does not terminate TLS itself in the supplied configuration. Use a reverse proxy you control.

- **[!]** Serve everything (Vaadin UI, `/share/**`, Keycloak) over HTTPS only. Redirect HTTP to HTTPS.
- Production profile sets `server.forward-headers-strategy=framework` and a `Secure` session cookie. Only enable it
  behind a proxy that sets `X-Forwarded-For/Proto/Host` itself and strips those headers from the client.
- Set `PRISM_EXTERNAL_BASE_URL=https://…`. Secure-share links are built from it; the app logs a warning at startup if it is not https.
- Sample nginx fragment (adapt, test, and keep certificates and keys outside the web root):

```nginx
server {
    listen 443 ssl;
    http2 on;
    server_name prism.example.org;

    ssl_certificate     /etc/ssl/prism/fullchain.pem;
    ssl_certificate_key /etc/ssl/prism/privkey.pem;
    ssl_protocols       TLSv1.2 TLSv1.3;

    add_header Strict-Transport-Security "max-age=31536000" always;
    client_max_body_size 110m;               # uploads are limited to 100 MB

    location / {
        proxy_pass http://127.0.0.1:8081;
        proxy_set_header Host $host;
        proxy_set_header X-Forwarded-For $remote_addr;
        proxy_set_header X-Forwarded-Proto https;
        proxy_set_header X-Forwarded-Host $host;
        proxy_read_timeout 120s;
    }
}
server { listen 80; server_name prism.example.org; return 301 https://$host$request_uri; }
```

- **[ ]** Also require TLS between the app and PostgreSQL if they are on different hosts
  (`jdbc:postgresql://…?sslmode=verify-full`, and `ssl=on` in `postgresql.conf` with a real certificate), and for
  Keycloak (`KEYCLOAK_ISSUER_URI` / `KEYCLOAK_ADMIN_BASE_URL` with `https://`).
- **[ ]** Reverse-proxy access logs record the URL, and a secure-share link's token is part of the URL. Either scrub
  `/share/<token>` in the log format or restrict and rotate those logs. (The app sets `Referrer-Policy: no-referrer`
  so tokens are not leaked to other sites.)
- DICOM (port 11113 by default) is **not encrypted** in this configuration. Keep it on a private network or VPN and
  see section 7.

## 4. Database

### 4.1 Facts about the development database that matter
- `prism_dash` contained 314 case records dated 2024-10 to 2026-08, mostly COMPLETED. Treat it as holding real data.
  No test, migration or schema change in this work was run against it.
- Tables `case_secure_share` and `case_secure_share_file` are owned by role `postgres`, the others by `bms`.
  **[!]** The application (role `bms`) cannot alter those two tables. Hibernate's automatic update therefore cannot add the
  new secure-share columns, and the share feature will fail with "column does not exist" until the owner does one of:
  ```sql
  -- run as postgres (the owner)
  ALTER TABLE public.case_secure_share      OWNER TO bms;
  ALTER TABLE public.case_secure_share_file OWNER TO bms;
  ```
  or applies `V2__corrections_holds_preferences_share_limits.sql` itself.
- The live `case_record_final_outcome_check` still lists old enum names. V2 widens it to the union of old and current names.

### 4.2 Backups (do this before any schema change)
```powershell
$env:PGPASSWORD = Read-Host "DB password"
.\scripts\backup-database.ps1 -OutputDir D:\encrypted\prism-backups        # Windows
PGPASSWORD=... ./scripts/backup-database.sh /mnt/encrypted/prism-backups    # Linux
```
The script dumps in custom format, checks the archive can be read back, and writes a SHA-256. It never writes to the
source database. **[ ]** Prove recovery at least once by restoring into a *disposable* database and comparing row counts
(commands are printed by the script). Backups contain PHI: encrypted volume, restricted permissions, retention schedule.

### 4.3 Migrations (Flyway) — disabled by default
Flyway is on the classpath but `spring.flyway.enabled=false`. Nothing migrates or baselines automatically.
The scripts are in `src/main/resources/db/migration`:

| Version | Purpose |
|---|---|
| `V1__baseline_schema.sql` | The schema as it existed before this work. For **fresh** databases, and as the baseline marker for existing ones. |
| `V2__corrections_holds_preferences_share_limits.sql` | Additive and idempotent: legal hold, share abuse limits, file-cleanup queue, correction cycles, dashboard preferences, widened `final_outcome` check, unique study-link index (only if no duplicates exist). |
| `V3` to `V8` (Phase 2) | Additive and idempotent, tables only, no rows inserted: user directory and job runs (V3), archive discovery (V4), tasks, ownership, status history and SLA (V5), notifications and the email outbox (V6), protocol validation (V7), system health (V8). Details, rollback notes and what was verified: `PHASE_2_DEPLOYMENT.md` section 3. |

**Existing installation (created by the old `ddl-auto=update`)** — never run V1 on it:
1. Backup (4.2). Stop the application.
2. Compare the live schema with V1 (`pg_dump --schema-only`) and investigate differences. V1 was generated from the
   entities; a database that was hand-edited may differ in constraint names or defaults.
3. Baseline at version 1, then migrate, as the **table owner** (or fix ownership first, 4.1):
   ```
   flyway -url=jdbc:postgresql://HOST:5432/prism_dash -user=OWNER -locations=filesystem:src/main/resources/db/migration baseline -baselineVersion=1
   flyway ... migrate
   ```
   (or start the app once with `spring.flyway.enabled=true` and `spring.flyway.baseline-version=1` — still a deliberate, supervised step).
4. Start with `SPRING_PROFILES_ACTIVE=production`; `ddl-auto=validate` will stop the app if an entity does not match the schema.

**Fresh database:** create the database and role, set `spring.flyway.enabled=true`; V1 to V8 run in order.

**Rollback.** The primary rollback is restoring the backup. V2 only adds objects, so an older build of the application
keeps working with the migrated schema (it ignores the new columns and tables). If the new objects must be removed,
that is destructive (correction history, preferences and the cleanup queue would be lost) and must be a conscious,
backed-up decision:
```sql
DROP TABLE IF EXISTS public.case_correction, public.file_cleanup_task, public.user_dashboard_preference;
ALTER TABLE public.case_record DROP COLUMN IF EXISTS legal_hold, DROP COLUMN IF EXISTS legal_hold_reason,
  DROP COLUMN IF EXISTS legal_hold_set_by, DROP COLUMN IF EXISTS legal_hold_set_at;
ALTER TABLE public.case_secure_share DROP COLUMN IF EXISTS access_code_sent_at,
  DROP COLUMN IF EXISTS access_code_window_start, DROP COLUMN IF EXISTS access_code_send_count,
  DROP COLUMN IF EXISTS total_failed_attempts, DROP COLUMN IF EXISTS locked_at;
DROP INDEX IF EXISTS public.uk_case_record_study_instance_uid;
-- then remove the V2 row from flyway_schema_history
```

### 4.4 Database roles
- **[ ]** The application role should not be a superuser or database owner in production. For `validate` it needs only
  DML. Run migrations with a separate owner role.
- **[ ]** Restrict `pg_hba.conf` to the application host; require TLS for remote connections.

## 5. Encryption at rest

Prism does not encrypt data itself. Encryption at rest is a property of the storage it runs on. **Do not state that
encryption at rest is enabled until the checks below pass on the actual deployment.**

Everything that holds PHI must sit on encrypted storage:
- the PostgreSQL data directory (`SHOW data_directory;`) and WAL;
- the patient file storage path (`PRISM_FILES_PATH`, includes `patient-files/` and `incoming-dicom/`);
- database backups (4.2) and any exported dumps.

| Platform | Mechanism | Verify |
|---|---|---|
| Windows Server/Pro | BitLocker on every volume above | `.\scripts\check-encryption-windows.ps1 -Path <paths>` (run elevated; read-only) |
| Linux | LUKS/dm-crypt under the filesystem | `./scripts/check-encryption-linux.sh <paths>` (read-only) |
| Cloud | Provider volume encryption with a customer-managed key | confirm in the provider console/API for each attached volume; the scripts cannot see it |

- **[ ]** Escrow BitLocker recovery keys / LUKS headers in a controlled location, separate from the data.
- **[ ]** Consider PostgreSQL-level protections as defense in depth only; they do not replace volume encryption.
- The scripts only *report*. They never enable, suspend or change encryption, and print no keys. Run on the development machine
  without elevation they exit with a warning and report nothing; **the encryption state of that machine was not verified.**

## 6. File storage

- **[ ]** The service account running Prism is the only account with access to `PRISM_FILES_PATH` (and the backup directory).
- Uploads are stored under generated UUID names; type and content are checked; downloads are served by extension-derived
  type with `nosniff`, inline only for PDF/PNG/JPEG. Files outside the storage root are never served or deleted.
- Permanent deletion queues file removal in the same transaction as the database delete and a scheduler retries failures.
  **[ ]** Monitor the queue: `SELECT status, count(*) FROM file_cleanup_task GROUP BY status;` — any `FAILED` row needs an
  administrator (path rejected, or permissions/locking problem).

## 7. DICOM network

- **[!]** The receiver listens on the *retrieve port* (default 11113) on all interfaces. Firewall it to the archive's address only.
- **[ ]** Set `prism.dicom.listener.accepted-calling-aets` to the AE title(s) the archive uses when it sends. Left empty
  it accepts any calling AE title (it still accepts only objects a retrieval just asked for, with a validated UID and a size limit).
  Verify the exact calling AE title your archive uses before setting it, or retrievals will be refused.
- **[ ]** The archive must know our retrieve AE title as a C-MOVE destination (status `0xA801` otherwise; the UI now says so).
- Real archives were not contacted during this work; DICOM behaviour was tested with a local sender, not your PACS.
  **[ ]** Run a supervised retrieval against a test study.

## 8. Email

- **[ ]** Use an SMTP relay account with minimal rights. Timeouts (10–15 s) are configured. A failed share email now revokes
  the just-created share and tells the user; a failed verification email stores no code.

## 9. Logging and PHI

- Application logs avoid names, patient IDs, file names, tokens, codes and recipient addresses. SQL logging is off by default
  (`PRISM_SHOW_SQL=true` to enable temporarily; it prints statements, not bound values).
- **Audit entries** (database) still contain patient names in the text of some older workflow events
  ("… for Last, First"). **[?]** Decide whether to move to initials + ID everywhere (the newer events already do).
- **[ ]** Restrict who can read application logs and the `audit_event` table; they are PHI-adjacent.

## 10. Retention, legal hold and deletion (policy decisions)

- **[?] Medical-record retention.** The 30-day soft-delete window is not a retention period. To block permanent deletion of
  records younger than a required period set `prism.retention.minimum-record-age-days` (measured from the completion date,
  else processed date, else scan date; records with none of those are treated as too new). Default `0` = no extra rule.
  Backlog #21 (automatic cleanup of old files) was **not** implemented because deleting clinical files automatically needs this policy first.
- **Legal hold** (admin button in the patient dialog) blocks permanent deletion until released; both actions are audited.
- Permanent deletion removes the dashboard record, issues, corrections, shares and local files. It does not touch the PACS.
  Audit rows for the deletion are retained (no foreign key to the case).
- **[?] Two-person approval.** Not enforced: the same administrator can mark and permanently delete. Say if you want it.
- **[?] Corrections.** Default: only administrators can open or close a correction (`prism.corrections.request-roles`,
  `prism.corrections.resolve-roles`). Change to include `USER` if clinical staff should do it.

## 11. Post-deployment verification

Run these as a person, in a browser, against a non-production copy first. None were run in a browser during development:
- [ ] Login via Keycloak; each of ADMIN / USER / VIEWER / BMS-only account sees and can do only what section 2.1 says.
- [ ] Unauthenticated request to a Vaadin route redirects to Keycloak. `/share/<bad token>` renders without login.
- [ ] Create a secure share; receive the email; verify with the code; download; revoke and confirm the old link and an
      already-verified browser session stop working; confirm 5 wrong codes are refused even with the correct one afterwards.
- [ ] Mark a test patient for deletion: gone from normal lists, visible in Manage > Patients > Pending Deletion, shares revoked, restore works.
- [ ] Permanently delete an eligible test patient (set `deletion_eligible_at` in the past in a *test* database): files disappear from disk.
- [ ] Open and close a correction on a completed test case; confirm the original completion date is unchanged and the Completed list shows the badge.
- [ ] Manage > Users against a non-production realm (2.3).
- [ ] Upload one file of each allowed type, one mislabeled file, and one over the size limit.
- [ ] Dashboard > Customize: change, reload, sign in from a second browser, reset.
- [ ] Response headers on `/share/**` and the UI (`curl -I`), cookie flags in the browser dev tools.
- [ ] Encryption checks (section 5), backup and restore drill (4.2), and a look at `file_cleanup_task` (6).

## 12. Known limitations (see the implementation report)

Single-node assumptions: in-memory rate limiting and the last-administrator lock are per application instance.
There is no optimistic locking on cases, so two people saving the same case at once can overwrite each other
(deletion state is protected against this). The Vaadin UI does not set a Content-Security-Policy (Vaadin's runtime
needs inline script/style); the public `/share/**` pages do.
