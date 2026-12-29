-- V9 (Phase 2.1, stage B): PACS discovery integrated into Upcoming.
--
--   * Purely additive and idempotent: only ADD COLUMN IF NOT EXISTS. No table is created, no data is read or changed,
--     and every new column has a default, so existing rows and an older build keep working.
--   * discovered_study: what staff verified before a case may be marked received (identity, study association, image
--     completeness), who did it and when; which case was created from the study (one case per study, ever); and a
--     switch that stops a study from creating another case (set when a case was created for it, or when the case it
--     belonged to was permanently deleted, so a deleted patient is never recreated by the next poll).
--   * dicom_discovery_endpoint: whether this archive may create Upcoming cases for studies no case accounts for.
--     Endpoints stay disabled by default; this only matters once a system administrator enables one.
--   * Rollback: the columns can be left in place by an older build. To remove them (verification history is lost):
--       ALTER TABLE public.discovered_study DROP COLUMN IF EXISTS identity_verified, DROP COLUMN IF EXISTS association_verified,
--           DROP COLUMN IF EXISTS completeness_verified, DROP COLUMN IF EXISTS verified_by, DROP COLUMN IF EXISTS verified_at,
--           DROP COLUMN IF EXISTS verification_note, DROP COLUMN IF EXISTS created_case_id, DROP COLUMN IF EXISTS case_created_by,
--           DROP COLUMN IF EXISTS case_auto_create_blocked;
--       ALTER TABLE public.dicom_discovery_endpoint DROP COLUMN IF EXISTS auto_create_cases;
--       -- then delete the V9 row from flyway_schema_history

ALTER TABLE public.discovered_study
    ADD COLUMN IF NOT EXISTS identity_verified boolean NOT NULL DEFAULT false,
    ADD COLUMN IF NOT EXISTS association_verified boolean NOT NULL DEFAULT false,
    ADD COLUMN IF NOT EXISTS completeness_verified boolean NOT NULL DEFAULT false,
    ADD COLUMN IF NOT EXISTS verified_by character varying(255),
    ADD COLUMN IF NOT EXISTS verified_at timestamp(6) with time zone,
    ADD COLUMN IF NOT EXISTS verification_note text,
    ADD COLUMN IF NOT EXISTS created_case_id bigint,
    ADD COLUMN IF NOT EXISTS case_created_by character varying(255),
    ADD COLUMN IF NOT EXISTS case_auto_create_blocked boolean NOT NULL DEFAULT false;

CREATE INDEX IF NOT EXISTS idx_discovered_study_created_case ON public.discovered_study USING btree (created_case_id);

ALTER TABLE public.dicom_discovery_endpoint
    ADD COLUMN IF NOT EXISTS auto_create_cases boolean NOT NULL DEFAULT true;
