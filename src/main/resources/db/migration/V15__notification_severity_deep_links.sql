-- V15 (Phase 2.2, stage 2): the notification severity scale (INFO, NORMAL, HIGH, CRITICAL) and the ids a notification needs to open its target.
--
--   * Additive and idempotent. No row is read, changed or deleted: history written under the old scale keeps its stored text.
--   * Severity: the scale was INFO / WARNING / CRITICAL; it is now INFO / NORMAL / HIGH / CRITICAL (see NotificationSeverity in
--     the application). The two check constraints that listed the old words are widened (each only while it does not yet allow
--     'HIGH') so that they accept BOTH scales: WARNING stays allowed because old rows hold it, and the application reads a stored
--     WARNING as HIGH without rewriting it. Historical severities are deliberately not migrated: a notification that was
--     critical when it was sent stays on record as critical, and the change to the defaults applies to notifications created
--     from now on. Routes and escalation rules that name WARNING are read as HIGH.
--   * notification.order_id and notification.issue_id: the order or issue a notification is about, so that clicking it can open
--     that order or issue instead of guessing from text. Nullable and without a foreign key (the application re-checks that the
--     target still exists and may be seen). Existing notifications keep them empty; the application falls back to the id inside
--     the notification's dedupe key for those.
--   * Rollback: the columns can be left in place by an older build (it ignores them). To remove them, and to restore the old
--     checks (only possible while no row holds NORMAL or HIGH; otherwise leave the widened checks, which an older build tolerates):
--       ALTER TABLE public.notification DROP COLUMN IF EXISTS order_id, DROP COLUMN IF EXISTS issue_id;
--       ALTER TABLE public.notification DROP CONSTRAINT IF EXISTS notification_severity_check;
--       ALTER TABLE public.notification_route DROP CONSTRAINT IF EXISTS notification_route_severity_check;
--       -- then re-add the V6 checks and delete the V15 row from flyway_schema_history

ALTER TABLE public.notification
    ADD COLUMN IF NOT EXISTS order_id bigint;

ALTER TABLE public.notification
    ADD COLUMN IF NOT EXISTS issue_id bigint;

DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'notification_severity_check'
               AND pg_get_constraintdef(oid) NOT LIKE '%''HIGH''%') THEN
        ALTER TABLE public.notification DROP CONSTRAINT notification_severity_check;
        ALTER TABLE public.notification ADD CONSTRAINT notification_severity_check
            CHECK (severity IN ('INFO', 'NORMAL', 'HIGH', 'CRITICAL', 'WARNING'));
    END IF;

    IF EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'notification_route_severity_check'
               AND pg_get_constraintdef(oid) NOT LIKE '%''HIGH''%') THEN
        ALTER TABLE public.notification_route DROP CONSTRAINT notification_route_severity_check;
        ALTER TABLE public.notification_route ADD CONSTRAINT notification_route_severity_check
            CHECK (min_severity IN ('INFO', 'NORMAL', 'HIGH', 'CRITICAL', 'WARNING'));
    END IF;
END $$;
