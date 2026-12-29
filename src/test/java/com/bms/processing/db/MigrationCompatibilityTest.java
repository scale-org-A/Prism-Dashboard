package com.bms.processing.db;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationState;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Runs the real migrations against a DISPOSABLE PostgreSQL. It is skipped unless
 * {@code PRISM_TEST_PG_ADMIN_URL} (for example {@code jdbc:postgresql://127.0.0.1:55432/postgres}) is set, together with
 * {@code PRISM_TEST_PG_USER} and optionally {@code PRISM_TEST_PG_PASSWORD}. The role needs CREATEDB.
 * Each test creates its own throwaway database and drops it afterwards. Point it only at a scratch server,
 * never at a database that holds real data.
 */
@EnabledIfEnvironmentVariable(named = "PRISM_TEST_PG_ADMIN_URL", matches = ".+")
class MigrationCompatibilityTest {

    private static final String ADMIN_URL = System.getenv("PRISM_TEST_PG_ADMIN_URL");
    private static final String USER = System.getenv("PRISM_TEST_PG_USER");
    private static final String PASSWORD = System.getenv().getOrDefault("PRISM_TEST_PG_PASSWORD", "");

    private final List<String> created = new ArrayList<>();

    @AfterEach
    void dropDatabases() throws SQLException {
        for (String name : created) {
            admin("DROP DATABASE IF EXISTS \"" + name + "\" WITH (FORCE)");
        }
    }

    // ---------------------------------------------------------------- scenarios

    @Test
    void aFreshDatabaseIsBuiltByV1ThenV2AndIsStableOnRerun() throws Exception {
        String db = newDatabase();

        var result = flyway(db).migrate();
        assertEquals(totalMigrations(), result.migrationsExecuted);

        assertTrue(
                tables(db).containsAll(Set.of("audit_event", "case_correction", "case_issue", "case_record", "case_secure_share",
                        "case_secure_share_file", "dicom_config", "email_template", "file_cleanup_task",
                        "notification_recipient", "patient_file", "site", "site_contact", "user_dashboard_preference")),
                "the Phase 1 tables are all present"
        );

        assertEquals(0, flyway(db).migrate().migrationsExecuted, "a second run changes nothing");
        assertTrue(flyway(db).info().all().length >= 2);
    }

    @Test
    void anExistingInstallationKeepsEveryRowWhenBaselinedAtOneAndMigrated() throws Exception {
        String db = newDatabase();

        // What an installation created by the older application looks like: the V1 schema plus data, no Flyway history.
        run(db, resource("db/migration/V1__baseline_schema.sql"));

        run(db, """
                INSERT INTO case_record (id, patient_status, patient_last_name, patient_first_name, patient_id, deletion_status)
                VALUES (1, 'COMPLETED', 'Testpatient', 'Synthetic', 'TEST-1', 'ACTIVE'),
                       (2, 'PROCESSING', 'Testpatient2', 'Synthetic', 'TEST-2', 'ACTIVE');
                INSERT INTO case_secure_share (id, case_record_id, recipient_name, recipient_email, token_hash, allow_view,
                       allow_download, expires_at, created_at, download_count, access_code_attempts)
                VALUES (1, 1, 'R', 'r@example.test', 'hash1', true, true, now() + interval '7 days', now(), 0, 0);
                INSERT INTO audit_event (id, case_record_id, event_type, message, created_by, created_at)
                VALUES (1, 1, 'TEST', 'synthetic', 'tester', now());
                """);

        Flyway flyway = Flyway.configure()
                .dataSource(url(db), USER, PASSWORD)
                .locations("classpath:db/migration")
                .baselineVersion("1")
                .baselineOnMigrate(true)
                .load();

        var result = flyway.migrate();
        assertEquals(totalMigrations() - 1, result.migrationsExecuted, "everything after V1 runs; V1 is the baseline");

        assertEquals("2", count(db, "select count(*) from case_record"));
        assertEquals("1", count(db, "select count(*) from case_secure_share"));
        assertEquals("1", count(db, "select count(*) from audit_event"));
        assertEquals("Testpatient", count(db, "select patient_last_name from case_record where id = 1"));

        assertEquals("f", count(db, "select legal_hold from case_record where id = 1"),
                "existing patients start with no legal hold");
        assertEquals("", count(db, "select coalesce(total_failed_attempts::text, '') from case_secure_share where id = 1"),
                "existing shares get NULL counters, which the application reads as zero");

        MigrationState v2 = java.util.Arrays.stream(flyway.info().all())
                .filter(i -> "2".equals(i.getVersion().getVersion()))
                .findFirst().orElseThrow().getState();
        assertEquals(MigrationState.SUCCESS, v2);
    }

    @Test
    void v2IsIdempotentSoADatabaseAlreadyUpdatedByHibernateDoesNotFail() throws Exception {
        String db = newDatabase();
        run(db, resource("db/migration/V1__baseline_schema.sql"));

        String v2 = resource("db/migration/V2__corrections_holds_preferences_share_limits.sql");
        run(db, v2); // as if the application had already created these objects with ddl-auto=update
        run(db, v2); // and again

        Flyway.configure().dataSource(url(db), USER, PASSWORD)
                .locations("classpath:db/migration").baselineVersion("1").baselineOnMigrate(true)
                .load().migrate();
    }

    @Test
    void theDatabaseItselfRefusesASecondOpenCorrectionForTheSameCase() throws Exception {
        String db = newDatabase();
        flyway(db).migrate();

        run(db, "INSERT INTO case_record (id, patient_status, deletion_status) VALUES (1, 'COMPLETED', 'ACTIVE')");
        run(db, """
                INSERT INTO case_correction (case_record_id, correction_number, reason, requested_at, requested_by, status, attempts_placeholder)
                VALUES (1, 1, 'r', now(), 'u', 'OPEN', 0)
                """.replace(", attempts_placeholder", "").replace(", 0)", ")"));

        assertThrows(SQLException.class, () -> run(db, """
                INSERT INTO case_correction (case_record_id, correction_number, reason, requested_at, requested_by, status)
                VALUES (1, 2, 'r2', now(), 'u', 'OPEN')
                """), "two open corrections for one case must be impossible at the database level");

        // closed cycles may coexist with a new open one
        run(db, "UPDATE case_correction SET status = 'COMPLETED' WHERE correction_number = 1");
        run(db, """
                INSERT INTO case_correction (case_record_id, correction_number, reason, requested_at, requested_by, status)
                VALUES (1, 2, 'r2', now(), 'u', 'OPEN')
                """);
    }

    @Test
    void theWidenedFinalOutcomeCheckAcceptsOldAndCurrentNamesButNothingElse() throws Exception {
        String db = newDatabase();
        flyway(db).migrate();

        run(db, "INSERT INTO case_record (id, patient_status, deletion_status) VALUES (1, 'COMPLETED', 'ACTIVE')");
        run(db, "UPDATE case_record SET final_outcome = 'PROCESSED_WITH_ERRORS' WHERE id = 1");
        run(db, "UPDATE case_record SET final_outcome = 'COMPLETED_WITH_ERRORS' WHERE id = 1");

        assertThrows(SQLException.class, () -> run(db, "UPDATE case_record SET final_outcome = 'BOGUS' WHERE id = 1"));
    }

    @Test
    void aStudyCanOnlyBeLinkedToOneCaseOnceTheIndexExists() throws Exception {
        String db = newDatabase();
        flyway(db).migrate();

        run(db, "INSERT INTO case_record (id, patient_status, deletion_status, study_instance_uid) VALUES (1, 'UPCOMING', 'ACTIVE', '1.2.3')");
        run(db, "INSERT INTO case_record (id, patient_status, deletion_status, study_instance_uid) VALUES (2, 'UPCOMING', 'ACTIVE', NULL)");
        run(db, "INSERT INTO case_record (id, patient_status, deletion_status, study_instance_uid) VALUES (3, 'UPCOMING', 'ACTIVE', '')");
        run(db, "INSERT INTO case_record (id, patient_status, deletion_status, study_instance_uid) VALUES (4, 'UPCOMING', 'ACTIVE', '')");

        assertThrows(SQLException.class, () -> run(db,
                "INSERT INTO case_record (id, patient_status, deletion_status, study_instance_uid) VALUES (5, 'UPCOMING', 'ACTIVE', '1.2.3')"),
                "the same study cannot be linked twice");
    }

    @Test
    void historicalDuplicateStudiesDoNotBlockTheMigrationAndSkipOnlyTheIndex() throws Exception {
        String db = newDatabase();
        run(db, resource("db/migration/V1__baseline_schema.sql"));
        run(db, "INSERT INTO case_record (id, patient_status, deletion_status, study_instance_uid) VALUES (1, 'COMPLETED', 'ACTIVE', '9.9.9')");
        run(db, "INSERT INTO case_record (id, patient_status, deletion_status, study_instance_uid) VALUES (2, 'COMPLETED', 'ACTIVE', '9.9.9')");

        var result = Flyway.configure().dataSource(url(db), USER, PASSWORD)
                .locations("classpath:db/migration").baselineVersion("1").baselineOnMigrate(true)
                .load().migrate();

        assertEquals(totalMigrations() - 1, result.migrationsExecuted, "V2 completes even though the index had to be skipped");
        assertEquals("2", count(db, "select count(*) from case_record"), "no data was touched");
        assertEquals("0", count(db, "select count(*) from pg_indexes where indexname = 'uk_case_record_study_instance_uid'"));
    }

    @Test
    void preferencesAreUniquePerKeycloakUser() throws Exception {
        String db = newDatabase();
        flyway(db).migrate();

        String insert = "INSERT INTO user_dashboard_preference (keycloak_user_id, preferences, schema_version, created_at, updated_at) "
                + "VALUES ('sub-1', '{}', 1, now(), now())";
        run(db, insert);

        assertThrows(SQLException.class, () -> run(db, insert));
    }

    // ---------------------------------------------------------------- helpers

    private Flyway flyway(String db) {
        return Flyway.configure().dataSource(url(db), USER, PASSWORD).locations("classpath:db/migration").load();
    }

    private String newDatabase() throws SQLException {
        String name = "prism_mig_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        admin("CREATE DATABASE \"" + name + "\"");
        created.add(name);
        return name;
    }

    private String url(String db) {
        return ADMIN_URL.substring(0, ADMIN_URL.lastIndexOf('/') + 1) + db;
    }

    private void admin(String sql) throws SQLException {
        try (Connection c = DriverManager.getConnection(ADMIN_URL, USER, PASSWORD);
             Statement s = c.createStatement()) {
            s.execute(sql);
        }
    }

    private void run(String db, String sql) throws SQLException {
        try (Connection c = DriverManager.getConnection(url(db), USER, PASSWORD);
             Statement s = c.createStatement()) {
            s.execute(sql);
        }
    }

    private String count(String db, String query) throws SQLException {
        try (Connection c = DriverManager.getConnection(url(db), USER, PASSWORD);
             Statement s = c.createStatement();
             var rs = s.executeQuery(query)) {
            rs.next();
            return rs.getString(1);
        }
    }

    private Set<String> tables(String db) throws SQLException {
        Set<String> names = new TreeSet<>();
        try (Connection c = DriverManager.getConnection(url(db), USER, PASSWORD);
             Statement s = c.createStatement();
             var rs = s.executeQuery("select tablename from pg_tables where schemaname = 'public' and tablename <> 'flyway_schema_history'")) {
            while (rs.next()) {
                names.add(rs.getString(1));
            }
        }
        return names;
    }

    /** Number of V*.sql scripts on the classpath, so adding a migration does not break the counts above. */
    private int totalMigrations() throws Exception {
        return new org.springframework.core.io.support.PathMatchingResourcePatternResolver()
                .getResources("classpath:db/migration/V*.sql").length;
    }

    private String resource(String path) throws Exception {
        try (InputStream in = getClass().getClassLoader().getResourceAsStream(path)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
