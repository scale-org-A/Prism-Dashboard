package com.bms.processing.db;

import com.bms.processing.support.ScratchPostgres;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The Phase 2.2 migrations (V15 onward) on a DISPOSABLE PostgreSQL. The same rules as the Phase 2.1 ones: they only add (the one exception
 * is a guarded WIDENING of a check, which keeps every value the old check allowed), they can be run again without effect, an installation
 * that already holds data keeps every row, and the rollback each one documents names what it adds. Skipped without
 * {@code PRISM_TEST_PG_ADMIN_URL}; never point this at a database with real data.
 */
@EnabledIfEnvironmentVariable(named = "PRISM_TEST_PG_ADMIN_URL", matches = ".+")
class Phase22MigrationTest {

    /** Add each Phase 2.2 script here as it is written. */
    private static final String[] PHASE_2_2 = {"V15__notification_severity_deep_links.sql", "V16__channel_content_templates.sql"};

    /** The scripts that replace a check constraint (only to widen it); see the widening tests below. */
    private static final Set<String> WIDENING_SCRIPTS = Set.of("V15__notification_severity_deep_links.sql");

    private static final Pattern ADD_COLUMN = Pattern.compile("ADD COLUMN IF NOT EXISTS ([a-z_]+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern CREATE_TABLE = Pattern.compile("CREATE TABLE IF NOT EXISTS (?:public\\.)?([a-z_]+)", Pattern.CASE_INSENSITIVE);

    private final List<String> created = new ArrayList<>();

    @AfterEach
    void dropDatabases() {
        created.forEach(ScratchPostgres::drop);
    }

    // ------------------------------------------------------------ helpers

    private static String script(String name) throws IOException {
        try (InputStream in = Phase22MigrationTest.class.getClassLoader().getResourceAsStream("db/migration/" + name)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static String code(String sql) {
        return sql.lines().filter(l -> !l.trim().startsWith("--")).reduce("", (a, b) -> a + "\n" + b);
    }

    private static void run(String db, String sql) throws SQLException {
        try (Connection c = DriverManager.getConnection(ScratchPostgres.url(db), ScratchPostgres.USER, ScratchPostgres.PASSWORD);
             Statement s = c.createStatement()) {
            s.execute(sql);
        }
    }

    private static String one(String db, String sql) throws SQLException {
        try (Connection c = DriverManager.getConnection(ScratchPostgres.url(db), ScratchPostgres.USER, ScratchPostgres.PASSWORD);
             Statement s = c.createStatement(); ResultSet r = s.executeQuery(sql)) {
            r.next();

            return r.getString(1);
        }
    }

    private static Flyway flyway(String db, String target) {
        var config = Flyway.configure().dataSource(ScratchPostgres.url(db), ScratchPostgres.USER, ScratchPostgres.PASSWORD)
                .locations("classpath:db/migration");

        return target == null ? config.load() : config.target(target).load();
    }

    private static Set<String> addedColumns(String file) throws IOException {
        Set<String> names = new TreeSet<>();
        Matcher m = ADD_COLUMN.matcher(code(script(file)));

        while (m.find()) {
            names.add(m.group(1).toLowerCase());
        }

        return names;
    }

    // ------------------------------------------------------------ V15: the severity scale and the ids of a target

    @Test
    void anInstallationAtV14KeepsEveryNotificationExactlyAsStoredAndAcceptsBothScales() throws Exception {
        String db = ScratchPostgres.create("prism_p22sv_");
        created.add(db);

        flyway(db, "14").migrate(); // the database as Phase 2.1 left it

        run(db, """
                INSERT INTO notification (id, category, severity, title, dedupe_key, created_at)
                VALUES (1, 'TURNAROUND_EXCEEDED', 'WARNING', 'Synthetic', 'TURNAROUND:7:100', now()),
                       (2, 'ORDER_CREATED', 'CRITICAL', 'Synthetic order', 'ORDER:5:CREATED', now()),
                       (3, 'CASE_COMPLETED', 'INFO', 'Synthetic done', 'DONE:1', now());
                INSERT INTO notification_route (category, target_type, target_value, min_severity) VALUES ('SLA_EXCEEDED', 'ROLE', 'ADMIN', 'WARNING');
                """);

        String before = one(db, "select string_agg(id || severity || dedupe_key, ',' order by id) from notification");

        flyway(db, null).migrate();

        assertEquals(before, one(db, "select string_agg(id || severity || dedupe_key, ',' order by id) from notification"), "no stored severity is rewritten");
        assertEquals("WARNING", one(db, "select min_severity from notification_route"), "a route keeps what it said; the application reads WARNING as HIGH");
        assertEquals("3", one(db, "select count(*) from notification"));
        assertEquals("0", one(db, "select count(*) from notification where order_id is not null or issue_id is not null"), "existing notifications have no target ids yet");
        assertEquals("YES", one(db, "select is_nullable from information_schema.columns where table_name = 'notification' and column_name = 'order_id'"));
        assertEquals("YES", one(db, "select is_nullable from information_schema.columns where table_name = 'notification' and column_name = 'issue_id'"));
    }

    @Test
    void theWidenedChecksAcceptTheNewScaleAndTheOldWarningButNothingElse() throws Exception {
        String db = ScratchPostgres.createMigrated("prism_p22ck_");
        created.add(db);

        String insert = "INSERT INTO notification (category, severity, title, created_at) VALUES ('SYSTEM_HEALTH', '%s', 't', now())";

        for (String severity : List.of("INFO", "NORMAL", "HIGH", "CRITICAL", "WARNING")) {
            run(db, String.format(insert, severity));
        }

        assertThrows(SQLException.class, () -> run(db, String.format(insert, "URGENT")));
        assertThrows(SQLException.class, () -> run(db, String.format(insert, "high")), "the check is case sensitive, like the application");

        String route = "INSERT INTO notification_route (category, target_type, min_severity) VALUES ('SYSTEM_HEALTH', 'ROLE', '%s')";

        for (String severity : List.of("INFO", "NORMAL", "HIGH", "CRITICAL", "WARNING")) {
            run(db, String.format(route, severity));
        }

        assertThrows(SQLException.class, () -> run(db, String.format(route, "URGENT")));
    }

    @Test
    void theWideningRunsOnlyWhileTheCheckIsStillTheOldOneAndNeverTouchesAnythingElse() throws Exception {
        String sql = code(script("V15__notification_severity_deep_links.sql"));
        String upper = sql.toUpperCase();

        assertEquals(2, upper.split("DROP CONSTRAINT", -1).length - 1, "exactly the two severity checks are replaced");
        assertTrue(sql.contains("notification_severity_check") && sql.contains("notification_route_severity_check"));
        assertEquals(2, sql.split("NOT LIKE '%''HIGH''%'", -1).length - 1, "each replacement runs only while HIGH is not allowed yet");

        for (String kept : List.of("'INFO'", "'WARNING'", "'CRITICAL'")) {
            assertTrue(sql.contains(kept), "the new checks keep " + kept);
        }

        assertFalse(upper.contains("UPDATE ") || upper.contains("DELETE FROM") || upper.contains("TRUNCATE") || upper.contains("DROP TABLE") || upper.contains("DROP COLUMN"));
    }

    @Test
    void v15AddsExactlyTheTwoDocumentedColumns() throws Exception {
        assertEquals(Set.of("order_id", "issue_id"), addedColumns("V15__notification_severity_deep_links.sql"));
    }

    // ------------------------------------------------------------ V16: separate content for each channel

    @Test
    void anInstallationAtV15KeepsItsTemplatesAndRulesAndEveryTemplateStaysAnEmailTemplate() throws Exception {
        String db = ScratchPostgres.create("prism_p22ch_");
        created.add(db);

        flyway(db, "15").migrate(); // the database as the severity stage left it

        run(db, """
                INSERT INTO notification_template (id, name, subject, body, active, created_at, updated_at)
                VALUES (1, 'Generic', 'Prism: {{event}}', 'Body {{link}}', true, now(), now());
                INSERT INTO notification_rule (id, name, trigger_code, enabled, deliver_in_app, deliver_email, template_id, created_at, updated_at)
                VALUES (1, 'Mail rule', 'CASE_COMPLETED', true, true, true, 1, now(), now());
                """);

        String templates = one(db, "select string_agg(id || name || subject || body, ',' order by id) from notification_template");
        String rules = one(db, "select string_agg(id || name || coalesce(template_id::text, '-') || deliver_email::text, ',' order by id) from notification_rule");

        flyway(db, null).migrate();

        assertEquals(templates, one(db, "select string_agg(id || name || subject || body, ',' order by id) from notification_template"), "no template is changed");
        assertEquals(rules, one(db, "select string_agg(id || name || coalesce(template_id::text, '-') || deliver_email::text, ',' order by id) from notification_rule"));
        assertEquals("EMAIL", one(db, "select channel from notification_template"), "what was a template is an email template");
        assertEquals("1", one(db, "select count(*) from notification_rule where in_app_template_id is null and email_subject_override is null and email_body_override is null "
                + "and in_app_title_override is null and in_app_message_override is null"), "an existing rule has no channel content of its own: it means what it meant before");
    }

    @Test
    void theChannelCheckAndTheNewColumnsHaveSafeDefaultsAndLimits() throws Exception {
        assertEquals(Set.of("channel", "in_app_template_id", "email_subject_override", "email_body_override", "in_app_title_override", "in_app_message_override"),
                addedColumns("V16__channel_content_templates.sql"));

        String db = ScratchPostgres.createMigrated("prism_p22tc_");
        created.add(db);

        assertEquals("'EMAIL'::character varying", one(db, "select column_default from information_schema.columns where table_name = 'notification_template' and column_name = 'channel'"));
        assertEquals("NO", one(db, "select is_nullable from information_schema.columns where table_name = 'notification_template' and column_name = 'channel'"));

        String insert = "INSERT INTO notification_template (name, subject, body, channel, created_at, updated_at) VALUES ('%s', 's', 'b', '%s', now(), now())";

        run(db, String.format(insert, "A", "EMAIL"));
        run(db, String.format(insert, "B", "IN_APP"));
        assertThrows(SQLException.class, () -> run(db, String.format(insert, "C", "SMS")));

        for (String column : List.of("in_app_template_id", "email_subject_override", "email_body_override", "in_app_title_override", "in_app_message_override")) {
            assertEquals("YES", one(db, "select is_nullable from information_schema.columns where table_name = 'notification_rule' and column_name = '" + column + "'"), column);
        }

        assertEquals("100", one(db, "select character_maximum_length from information_schema.columns where table_name = 'notification_rule' and column_name = 'in_app_title_override'"));
        assertEquals("300", one(db, "select character_maximum_length from information_schema.columns where table_name = 'notification_rule' and column_name = 'in_app_message_override'"));
    }

    // ------------------------------------------------------------ rules for every Phase 2.2 script

    @Test
    void eachScriptCanBeRunAgainWithoutErrorAndWithoutChangingTheSchema() throws Exception {
        String db = ScratchPostgres.createMigrated("prism_p22re_");
        created.add(db);

        String shape = "select md5(string_agg(table_name || '.' || column_name || ':' || data_type || ':' || is_nullable || ':' || coalesce(column_default, ''), ',' order by table_name, column_name)) "
                + "from information_schema.columns where table_schema = 'public'";
        String indexes = "select md5(string_agg(indexname, ',' order by indexname)) from pg_indexes where schemaname = 'public'";
        String constraints = "select md5(string_agg(conname || pg_get_constraintdef(oid), ',' order by conname)) from pg_constraint where connamespace = 'public'::regnamespace";
        String before = one(db, shape) + one(db, indexes) + one(db, constraints);

        for (String file : PHASE_2_2) {
            run(db, script(file));
            run(db, script(file));
        }

        assertEquals(before, one(db, shape) + one(db, indexes) + one(db, constraints), "re-running changed no column, default, index or constraint");
    }

    @Test
    void theScriptsOnlyAddNeverDeleteRewriteOrRenameExceptTheGuardedWidening() throws Exception {
        for (String file : PHASE_2_2) {
            String sql = code(script(file)).toUpperCase();

            for (String forbidden : new String[] {"DROP TABLE", "DROP COLUMN", "DROP INDEX", "TRUNCATE", "DELETE FROM", "UPDATE ", "RENAME", "INSERT INTO",
                    "ALTER COLUMN", "SET NOT NULL"}) {
                assertFalse(sql.contains(forbidden), file + " must not contain: " + forbidden);
            }

            if (!WIDENING_SCRIPTS.contains(file)) {
                assertFalse(sql.contains("DROP CONSTRAINT"), file + " must not replace a constraint");
            } else {
                assertTrue(sql.indexOf("IF EXISTS (SELECT 1 FROM PG_CONSTRAINT") < sql.indexOf("DROP CONSTRAINT"), "the drop sits inside the guard");
            }

            assertFalse(sql.contains("ADD COLUMN ") && !sql.contains("IF NOT EXISTS"), file + ": every addition is guarded");
        }
    }

    @Test
    void theRollbackEachScriptDocumentsNamesEveryColumnItAddsAndStatesTheHistoryStep() throws Exception {
        for (String file : PHASE_2_2) {
            String raw = script(file);
            String comments = raw.lines().filter(l -> l.trim().startsWith("--")).map(l -> l.trim().substring(2).trim()).reduce("", (a, b) -> a + " " + b);

            for (String column : addedColumns(file)) {
                assertTrue(comments.contains("DROP COLUMN IF EXISTS " + column), file + ": rollback must drop " + column);
            }

            Matcher tables = CREATE_TABLE.matcher(code(script(file)));

            while (tables.find()) {
                assertTrue(comments.contains("DROP TABLE IF EXISTS public." + tables.group(1).toLowerCase()), file + ": rollback must drop the table " + tables.group(1));
            }

            assertTrue(comments.contains("flyway_schema_history"), file + " says to remove its history row");
        }
    }

    @Test
    void everyScriptStatesThatItIsAdditiveAndIdempotent() throws Exception {
        for (String file : PHASE_2_2) {
            String header = script(file).lines().takeWhile(l -> l.startsWith("--")).reduce("", (a, b) -> a + " " + b).toLowerCase();

            assertTrue(header.contains("additive"), file);
            assertTrue(header.contains("idempotent") || header.contains("if not exists"), file);
        }
    }

    /** SHA-256 of V1 to V14 (line endings normalised, as Flyway does), recorded when Phase 2.2 began. They were applied to installations. */
    private static final java.util.Map<String, String> APPLIED = java.util.Map.ofEntries(
            java.util.Map.entry("V1__baseline_schema.sql", "c16c1b050cf343e1c1d1a804de5e62382b65dfbb036bfc83f88622fb747d81f5"),
            java.util.Map.entry("V2__corrections_holds_preferences_share_limits.sql", "7d6ef9a882f111cc3e8db1257864bb7e3a16fe16e8b67145ca923b62340d9eba"),
            java.util.Map.entry("V3__foundation_user_directory_job_runs.sql", "3a9ee8cc56a635114ad35b30f7177350610f8d32ca67e625639b2910b162e99f"),
            java.util.Map.entry("V4__dicom_study_discovery.sql", "f64fa30af7f01954d5506b4a49524e565a4a2e735bf9efa178a05b17670dacda"),
            java.util.Map.entry("V5__work_management_and_sla.sql", "dad69bf23238809c2e98846d32a6dab2d43a1c74a57eec782d57997a08919857"),
            java.util.Map.entry("V6__notifications.sql", "4ec77c7aaabb976556aaf9238405e24c429cfcd1403683b2ce2cc4e40d9564f8"),
            java.util.Map.entry("V7__protocol_validation.sql", "eba5113778dee36eb5e431e839c072d8aad64ed69829d62354821d226907f19a"),
            java.util.Map.entry("V8__system_health.sql", "70fcf6816232e1088b087a4dda7ffc8d883135f62ac4d748446e3ad0179bdf3b"),
            java.util.Map.entry("V9__discovery_upcoming_verification.sql", "79c6b8a0eed664a306911e7bc4eb183f627d1798d49bbfc9b6212a13f44b4ca4"),
            java.util.Map.entry("V10__turnaround_blocked_intervals_task_scope.sql", "3698a553447da159480e11cdd77066d1daf6ec48bdd9f92fc86f750310e6604a"),
            java.util.Map.entry("V11__patient_orders.sql", "4b460cc8d4bff3233ef22b523684649f874055382538e241f6002dc41aaba013"),
            java.util.Map.entry("V12__case_team_ownership.sql", "0281b4d997541e253ae07a5007d1a2448162a9741408225f9ba2e93ee8dc6d29"),
            java.util.Map.entry("V13__notification_lifecycle.sql", "4862dfe78331e0234fad51f2720b5d0cef459bf2424ad491c7a47c7615a85097"),
            java.util.Map.entry("V14__notification_automation.sql", "5445394190bafd04b47743fab9edd5f80bf7d6a9b212a632c9274f14d0aa40bd"));

    @Test
    void thePreviouslyAppliedScriptsAreByteForByteUnchanged() throws Exception {
        assertEquals(14, APPLIED.size());

        for (var entry : APPLIED.entrySet()) {
            byte[] bytes = script(entry.getKey()).replace("\r\n", "\n").getBytes(StandardCharsets.UTF_8);
            String hash = java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes));

            assertEquals(entry.getValue(), hash, entry.getKey() + " was applied to installations and must never change: add a new migration instead");
        }
    }
}
