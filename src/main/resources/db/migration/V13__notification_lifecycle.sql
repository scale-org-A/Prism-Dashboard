-- V13 (Phase 2.1 refinement, stage B): the lifecycle of a notification and a recipient's own dismissal.
--
--   * Purely additive and idempotent: columns only (plus one check and one index), added with defaults or as nullable, so
--     existing rows keep working and an older build is unaffected. No row is read, changed or deleted.
--   * notification.state: ACTIVE while the condition it reported still needs attention, RESOLVED once it no longer does.
--     Every existing notification is ACTIVE after this migration; the application's reconciliation resolves the ones whose
--     condition has ended (it never deletes anything and never sends email). Resolving keeps the row, so history is preserved.
--   * notification.resolved_at / resolved_reason: when and why (a short code such as CASE_PROCESSED, never free text).
--   * user_notification.dismissed_at: one recipient hid the notification from their own lists. It never changes the
--     notification or anybody else's copy.
--   * Rollback: the columns can be left in place by an older build (it ignores them). To remove them (resolution history
--     and dismissals are lost):
--       DROP INDEX IF EXISTS public.idx_notification_active_case;
--       ALTER TABLE public.notification DROP CONSTRAINT IF EXISTS notification_state_check;
--       ALTER TABLE public.notification DROP COLUMN IF EXISTS state, DROP COLUMN IF EXISTS resolved_at, DROP COLUMN IF EXISTS resolved_reason;
--       ALTER TABLE public.user_notification DROP COLUMN IF EXISTS dismissed_at;
--       -- then delete the V13 row from flyway_schema_history

ALTER TABLE public.notification
    ADD COLUMN IF NOT EXISTS state character varying(10) NOT NULL DEFAULT 'ACTIVE';

ALTER TABLE public.notification
    ADD COLUMN IF NOT EXISTS resolved_at timestamp(6) with time zone;

ALTER TABLE public.notification
    ADD COLUMN IF NOT EXISTS resolved_reason character varying(40);

DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'notification_state_check') THEN
        ALTER TABLE public.notification ADD CONSTRAINT notification_state_check CHECK (state IN ('ACTIVE', 'RESOLVED'));
    END IF;
END $$;

CREATE INDEX IF NOT EXISTS idx_notification_active_case ON public.notification USING btree (case_record_id) WHERE state = 'ACTIVE';

ALTER TABLE public.user_notification
    ADD COLUMN IF NOT EXISTS dismissed_at timestamp(6) with time zone;
