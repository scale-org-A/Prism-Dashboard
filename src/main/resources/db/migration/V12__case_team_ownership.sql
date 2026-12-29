-- V12 (Phase 2.1 post-verification): team and operator ownership of a case.
--
--   * Purely additive and idempotent: columns only, added with defaults or as nullable, so existing rows keep working and an
--     older build is unaffected. No row is read, changed or deleted.
--   * The responsible ORGANIZATION (Prism or BMS) is not stored: it follows from the case workflow status (see OwningTeam).
--   * case_assignment.team: which organization the assigned person was working for when assigned; existing rows become PRISM.
--     An assignment counts only while it matches the organization that owns the case now (readers ignore any other), and when
--     ownership passes to the other organization the row is removed and the hand-over is written to case_assignment_event. A row
--     that predates this migration and sits on a case BMS owns is therefore ignored, then replaced by the next assignment.
--   * case_assignment_event: event_type (ASSIGNED, AUTO_ASSIGNED, RELEASED, TEAM_TRANSFER), from_team and to_team. Rows written
--     before this migration keep these columns empty and read as plain assignments or releases.
--   * Rollback: the columns can be left in place by an older build. To remove them (the team history is lost):
--       ALTER TABLE public.case_assignment DROP COLUMN IF EXISTS team;
--       ALTER TABLE public.case_assignment_event DROP COLUMN IF EXISTS event_type, DROP COLUMN IF EXISTS from_team, DROP COLUMN IF EXISTS to_team;
--       -- then delete the V12 row from flyway_schema_history

ALTER TABLE public.case_assignment
    ADD COLUMN IF NOT EXISTS team character varying(10) NOT NULL DEFAULT 'PRISM';

ALTER TABLE public.case_assignment_event
    ADD COLUMN IF NOT EXISTS event_type character varying(20),
    ADD COLUMN IF NOT EXISTS from_team character varying(10),
    ADD COLUMN IF NOT EXISTS to_team character varying(10);
