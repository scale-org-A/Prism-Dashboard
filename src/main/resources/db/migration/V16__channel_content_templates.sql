-- V16 (Phase 2.2, stage 3): separate content for each delivery channel. A notification rule can say what its EMAIL says (a subject and a
-- message) and, independently, what its IN-APP notification says (a short title and a short message), from reusable templates or from
-- words written on the rule itself.
--
--   * Additive and idempotent: columns only (plus one check). No row is read, changed or deleted: every existing template stays an
--     email template (the new column defaults to 'EMAIL'), every existing rule keeps the template it names and has no in-app
--     template and no override, which means exactly what it meant before (the email uses its template; the in-app notification keeps
--     the text the event itself carries). Notifications that were already delivered keep the text they were delivered with: a
--     template is read when a notification is created, never afterwards.
--   * notification_template.channel: EMAIL or IN_APP. For an in-app template the existing subject column holds the title and the body
--     column the message (the application enforces the shorter limits: title 100, message 300 characters; the columns are not narrowed).
--   * notification_rule.in_app_template_id: the in-app template a rule uses. No foreign key, like template_id: the application decides
--     what happens to rules when a template is removed (it refuses, or moves them to another template of the same channel).
--   * notification_rule.email_subject_override / email_body_override / in_app_title_override / in_app_message_override: optional words
--     written on the rule, used instead of the template's for that rule only. Null means "use the template".
--   * Rollback: the columns can be left in place by an older build (it ignores them). To remove them (rule-specific wording and the
--     in-app templates are lost; in-app templates would then be read as email templates, so delete them first):
--       DELETE FROM public.notification_template WHERE channel = 'IN_APP';
--       ALTER TABLE public.notification_template DROP CONSTRAINT IF EXISTS notification_template_channel_check;
--       ALTER TABLE public.notification_template DROP COLUMN IF EXISTS channel;
--       ALTER TABLE public.notification_rule DROP COLUMN IF EXISTS in_app_template_id, DROP COLUMN IF EXISTS email_subject_override,
--         DROP COLUMN IF EXISTS email_body_override, DROP COLUMN IF EXISTS in_app_title_override, DROP COLUMN IF EXISTS in_app_message_override;
--       -- then delete the V16 row from flyway_schema_history

ALTER TABLE public.notification_template
    ADD COLUMN IF NOT EXISTS channel character varying(10) NOT NULL DEFAULT 'EMAIL';

DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'notification_template_channel_check') THEN
        ALTER TABLE public.notification_template ADD CONSTRAINT notification_template_channel_check CHECK (channel IN ('EMAIL', 'IN_APP'));
    END IF;
END $$;

ALTER TABLE public.notification_rule
    ADD COLUMN IF NOT EXISTS in_app_template_id bigint;

ALTER TABLE public.notification_rule
    ADD COLUMN IF NOT EXISTS email_subject_override character varying(200);

ALTER TABLE public.notification_rule
    ADD COLUMN IF NOT EXISTS email_body_override text;

ALTER TABLE public.notification_rule
    ADD COLUMN IF NOT EXISTS in_app_title_override character varying(100);

ALTER TABLE public.notification_rule
    ADD COLUMN IF NOT EXISTS in_app_message_override character varying(300);
