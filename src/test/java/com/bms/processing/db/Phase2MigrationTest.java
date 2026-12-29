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
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The Phase 2 migrations (V3 to V8) on a DISPOSABLE PostgreSQL: they build from nothing, they build on an existing
 * installation that has only ever known V1 (baselined at 1) without disturbing its rows, each can be run again without
 * effect, they only add, they seed no data, and the rollback each one documents matches what it creates.
 * Skipped without {@code PRISM_TEST_PG_ADMIN_URL}; never point this at a database that holds real data.
 */
@EnabledIfEnvironmentVariable(named = "PRISM_TEST_PG_ADMIN_URL", matches = ".+")
class Phase2MigrationTest {

    private static final String[] PHASE_2 = {
            "V3__foundation_user_directory_job_runs.sql", "V4__dicom_study_discovery.sql", "V5__work_management_and_sla.sql",
            "V6__notifications.sql", "V7__protocol_validation.sql", "V8__system_health.sql"};

    private static final Pattern CREATE_TABLE = Pattern.compile("CREATE TABLE IF NOT EXISTS (?:public\\.)?([a-z_]+)", Pattern.CASE_INSENSITIVE);

    private final List<String> created = new ArrayList<>();

    @AfterEach
    void dropDatabases() {
        created.forEach(ScratchPostgres::drop);
    }

    // ------------------------------------------------------------ helpers

    private static String script(String name) throws IOException {
        try (InputStream in = Phase2MigrationTest.class.getClassLoader().getResourceAsStream("db/migration/" + name)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    /** The statements without the comment lines. */
    private static String code(String sql) {
        return sql.lines().filter(l -> !l.trim().startsWith("--")).reduce("", (a, b) -> a + "\n" + b);
    }

    private String freshMigrated() throws SQLException {
        String db = ScratchPostgres.createMigrated("prism_p2mig_");
        created.add(db);

        return db;
    }

    private String empty() throws SQLException {
        String db = ScratchPostgres.create("prism_p2base_");
        created.add(db);

        return db;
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

    private static Set<String> tables(String db) throws SQLException {
        Set<String> names = new TreeSet<>();

        try (Connection c = DriverManager.getConnection(ScratchPostgres.url(db), ScratchPostgres.USER, ScratchPostgres.PASSWORD);
             Statement s = c.createStatement();
             ResultSet r = s.executeQuery("select table_name from information_schema.tables where table_schema = 'public'")) {
            while (r.next()) {
                names.add(r.getString(1));
            }
        }

        return names;
    }

    private static Set<String> createdBy(String file) throws IOException {
        Set<String> names = new TreeSet<>();
        Matcher m = CREATE_TABLE.matcher(code(script(file)));

        while (m.find()) {
            names.add(m.group(1).toLowerCase());
        }

        return names;
    }


    /** The highest V<n> script on the classpath: a later phase adds scripts, and this test must not pin the count. */
    private static int latestVersion() throws IOException {
        try (var files = java.nio.file.Files.list(java.nio.file.Path.of("src/main/resources/db/migration"))) {
            return files.map(p -> p.getFileName().toString()).filter(n -> n.matches("V\\d+__.*\\.sql"))
                    .mapToInt(n -> Integer.parseInt(n.substring(1, n.indexOf("__")))).max().orElseThrow();
        }
    }

    private static Flyway baselinedAtOne(String db) {
        return Flyway.configure().dataSource(ScratchPostgres.url(db), ScratchPostgres.USER, ScratchPostgres.PASSWORD)
                .locations("classpath:db/migration").baselineVersion("1").baselineOnMigrate(true).load();
    }

    // ------------------------------------------------------------ the scenarios

    @Test
    void everyTableThePhase2ScriptsCreateExistsAfterAFreshMigrationAndStartsEmpty() throws Exception {
        String db = freshMigrated();
        Set<String> present = tables(db);

        for (String file : PHASE_2) {
            Set<String> expected = createdBy(file);

            assertFalse(expected.isEmpty(), file + " creates something");
            assertTrue(present.containsAll(expected), file + " tables are all present: " + expected);

            for (String table : expected) {
                assertEquals("0", one(db, "select count(*) from public." + table), table + " starts empty: a migration seeds nothing");
            }
        }
    }

    @Test
    void anExistingInstallationBaselinedAtOneGetsPhase2WithoutLosingOrChangingARow() throws Exception {
        String db = empty();
        run(db, script("V1__baseline_schema.sql"));
        run(db, """
                INSERT INTO case_record (id, patient_status, patient_last_name, patient_first_name, patient_id, deletion_status)
                VALUES (1, 'COMPLETED', 'Testpatient', 'Synthetic', 'TEST-1', 'ACTIVE'),
                       (2, 'PROCESSING', 'Testpatient2', 'Synthetic', 'TEST-2', 'ACTIVE');
                INSERT INTO audit_event (id, case_record_id, event_type, message, created_by, created_at)
                VALUES (1, 1, 'TEST', 'synthetic', 'tester', now());
                """);

        String before = one(db, "select string_agg(patient_status || patient_last_name || patient_id, ',' order by id) from case_record");

        baselinedAtOne(db).migrate();

        assertEquals(before, one(db, "select string_agg(patient_status || patient_last_name || patient_id, ',' order by id) from case_record"));
        assertEquals("1", one(db, "select count(*) from audit_event"));
        assertEquals(String.valueOf(latestVersion()), one(db, "select max(version::int)::text from flyway_schema_history where success"),
                "every migration on the classpath, including the later ones, was applied");

        for (String file : PHASE_2) {
            assertTrue(tables(db).containsAll(createdBy(file)), file);
        }
    }

    @Test
    void aMigratedInstallationWithPhase2DataSurvivesAFurtherMigrateRunUntouched() throws Exception {
        String db = freshMigrated();
        run(db, "INSERT INTO case_record (id, patient_status, patient_last_name, patient_id, deletion_status) VALUES (7, 'UPCOMING', 'Testpatient', 'TEST-7', 'ACTIVE')");
        run(db, "INSERT INTO health_component (component_key, kind, display_name, system_name, created_at) VALUES ('k', 'DATABASE', 'x', 'y', now())");
        run(db, "INSERT INTO notification (category, severity, title, created_at) VALUES ('SYSTEM_HEALTH', 'INFO', 't', now())");

        var result = baselinedAtOne(db).migrate();

        assertEquals(0, result.migrationsExecuted, "nothing more to apply");
        assertEquals("1", one(db, "select count(*) from health_component"));
        assertEquals("1", one(db, "select count(*) from notification"));
        assertEquals("1", one(db, "select count(*) from case_record"));
    }

    @Test
    void eachPhase2ScriptCanBeRunAgainWithoutErrorAndWithoutChangingTheSchema() throws Exception {
        String db = freshMigrated();
        String shape = "select md5(string_agg(table_name || '.' || column_name || ':' || data_type || ':' || is_nullable, ',' order by table_name, column_name)) "
                + "from information_schema.columns where table_schema = 'public'";
        String constraints = "select md5(string_agg(conname, ',' order by conname)) from pg_constraint where connamespace = 'public'::regnamespace";
        String before = one(db, shape) + one(db, constraints);

        for (String file : PHASE_2) {
            run(db, script(file)); // as if the application had already created these objects with ddl-auto=update
            run(db, script(file));
        }

        assertEquals(before, one(db, shape) + one(db, constraints), "re-running changed neither a column nor a constraint");
    }

    @Test
    void thePhase2ScriptsOnlyAddAndNeverDeleteRewriteOrRename() throws Exception {
        for (String file : PHASE_2) {
            String sql = code(script(file)).toUpperCase();

            for (String forbidden : new String[] {"DROP TABLE", "DROP COLUMN", "DROP CONSTRAINT", "DROP INDEX", "TRUNCATE", "DELETE FROM",
                    "UPDATE PUBLIC.", "UPDATE ", "RENAME", "INSERT INTO"}) {
                assertFalse(sql.contains(forbidden), file + " must not contain: " + forbidden);
            }
        }
    }

    @Test
    void theRollbackEachScriptDocumentsNamesExactlyTheTablesItCreates() throws Exception {
        for (String file : PHASE_2) {
            String raw = script(file);
            Matcher drop = Pattern.compile("DROP TABLE IF EXISTS ([^;]+);", Pattern.DOTALL).matcher(raw.lines().filter(l -> l.trim().startsWith("--"))
                    .map(l -> l.trim().substring(2).trim()).reduce("", (a, b) -> a + " " + b));

            assertTrue(drop.find(), file + " documents how to roll it back");

            Set<String> documented = new TreeSet<>();

            for (String name : drop.group(1).split(",")) {
                documented.add(name.trim().replace("public.", "").toLowerCase());
            }

            assertEquals(createdBy(file), documented, file + ": the documented rollback must drop exactly what the script creates");
            assertTrue(raw.contains("flyway_schema_history"), file + " says to remove its history row");
        }
    }

    @Test
    void everyPhase2ScriptStatesThatItIsAdditiveAndIdempotent() throws Exception {
        for (String file : PHASE_2) {
            String header = script(file).lines().takeWhile(l -> l.startsWith("--")).reduce("", (a, b) -> a + " " + b).toLowerCase();

            assertTrue(header.contains("additive"), file);
            assertTrue(header.contains("idempotent") || header.contains("if not exists"), file);
        }
    }
}
