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
 * The Phase 2.1 migrations (V9 onward) on a DISPOSABLE PostgreSQL: they only add, they can be run again without effect, an
 * installation that already holds Phase 2 data keeps every row and gets safe defaults, and the rollback each one documents
 * names exactly what it adds. Skipped without {@code PRISM_TEST_PG_ADMIN_URL}; never point this at a database with real data.
 */
@EnabledIfEnvironmentVariable(named = "PRISM_TEST_PG_ADMIN_URL", matches = ".+")
class Phase21MigrationTest {

    /** Add each Phase 2.1 script here as it is written. */
    private static final String[] PHASE_2_1 = {"V9__discovery_upcoming_verification.sql", "V10__turnaround_blocked_intervals_task_scope.sql",
            "V11__patient_orders.sql", "V12__case_team_ownership.sql", "V13__notification_lifecycle.sql",
            "V14__notification_automation.sql"};

    /** The one script that replaces a constraint (to widen it); see the widening tests below. */
    private static final String WIDENING_SCRIPT = "V11__patient_orders.sql";

    private static final Pattern ADD_COLUMN = Pattern.compile("ADD COLUMN IF NOT EXISTS ([a-z_]+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern CREATE_TABLE = Pattern.compile("CREATE TABLE IF NOT EXISTS (?:public\\.)?([a-z_]+)", Pattern.CASE_INSENSITIVE);

    private final List<String> created = new ArrayList<>();

    @AfterEach
    void dropDatabases() {
        created.forEach(ScratchPostgres::drop);
    }

    // ------------------------------------------------------------ helpers

    private static String script(String name) throws IOException {
        try (InputStream in = Phase21MigrationTest.class.getClassLoader().getResourceAsStream("db/migration/" + name)) {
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

    // ------------------------------------------------------------ V9: what it adds

    @Test
    void aFreshMigrationHasTheNewColumnsWithSafeDefaults() throws Exception {
        String db = ScratchPostgres.createMigrated("prism_p21_");
        created.add(db);

        for (String column : List.of("identity_verified", "association_verified", "completeness_verified", "case_auto_create_blocked")) {
            assertEquals("false", one(db, "select column_default from information_schema.columns where table_name = 'discovered_study' and column_name = '" + column + "'"), column);
            assertEquals("NO", one(db, "select is_nullable from information_schema.columns where table_name = 'discovered_study' and column_name = '" + column + "'"), column);
        }

        assertEquals("true", one(db, "select column_default from information_schema.columns where table_name = 'dicom_discovery_endpoint' and column_name = 'auto_create_cases'"));

        for (String column : List.of("verified_by", "verified_at", "verification_note", "created_case_id", "case_created_by")) {
            assertEquals("YES", one(db, "select is_nullable from information_schema.columns where table_name = 'discovered_study' and column_name = '" + column + "'"), column + " is optional");
        }
    }

    @Test
    void anInstallationAlreadyHoldingDiscoveryDataKeepsEveryRowAndGetsTheDefaults() throws Exception {
        String db = ScratchPostgres.create("prism_p21up_");
        created.add(db);

        flyway(db, "8").migrate(); // the database as Phase 2 left it

        run(db, """
                INSERT INTO case_record (id, patient_status, patient_last_name, patient_id, deletion_status)
                VALUES (1, 'UPCOMING', 'Testpatient', 'TEST-1', 'ACTIVE');
                INSERT INTO dicom_discovery_endpoint (id, name, enabled, created_at) VALUES (5, 'Synthetic archive', true, now());
                INSERT INTO discovered_study (endpoint_id, study_instance_uid, patient_id, first_seen_at, last_seen_at, last_changed_at,
                                              review_status, match_case_id)
                VALUES (5, '1.2.3.4', 'TEST-1', now(), now(), now(), 'MATCHED', 1);
                """);

        String before = one(db, "select study_instance_uid || review_status || match_case_id from discovered_study");

        flyway(db, null).migrate();

        assertEquals(before, one(db, "select study_instance_uid || review_status || match_case_id from discovered_study"), "the study row is untouched");
        assertEquals("1", one(db, "select count(*) from case_record"));
        assertEquals("false", one(db, "select identity_verified::text from discovered_study"), "nothing is verified by migration");
        assertEquals("false", one(db, "select completeness_verified::text from discovered_study"));
        assertEquals("false", one(db, "select case_auto_create_blocked::text from discovered_study"));
        assertEquals("true", one(db, "select auto_create_cases::text from dicom_discovery_endpoint"));
        assertEquals("true", one(db, "select enabled::text from dicom_discovery_endpoint"), "an endpoint's own setting is not changed");
        assertEquals("1", one(db, "select count(*) from discovered_study where created_case_id is null and verified_by is null"));
    }

    // ------------------------------------------------------------ V10: what it adds

    @Test
    void anInstallationAlreadyHoldingTasksKeepsEveryTaskAndTheyBecomeIndividualTasks() throws Exception {
        String db = ScratchPostgres.create("prism_p21t_");
        created.add(db);

        flyway(db, "9").migrate(); // the database as stage B left it

        run(db, """
                INSERT INTO case_task (version, title, created_by_name, priority, status, created_at, updated_at, source_type)
                VALUES (0, 'Synthetic task', 'tester', 'NORMAL', 'OPEN', now(), now(), 'MANUAL'),
                       (0, 'Another synthetic task', 'tester', 'HIGH', 'BLOCKED', now(), now(), 'MANUAL');
                """);

        String before = one(db, "select string_agg(title || status, ',' order by id) from case_task");

        flyway(db, null).migrate();

        assertEquals(before, one(db, "select string_agg(title || status, ',' order by id) from case_task"), "no task is changed");
        assertEquals("2", one(db, "select count(*) from case_task where scope = 'INDIVIDUAL' and assigned_team is null"));
        assertEquals("0", one(db, "select count(*) from case_blocked_interval"), "a migration records no history it did not see");
    }

    @Test
    void aTaskScopeOtherThanIndividualOrTeamIsRefused() throws Exception {
        String db = ScratchPostgres.createMigrated("prism_p21s_");
        created.add(db);

        String insert = "INSERT INTO case_task (version, title, created_by_name, priority, status, created_at, updated_at, source_type, scope) "
                + "VALUES (0, 't', 'tester', 'NORMAL', 'OPEN', now(), now(), 'MANUAL', '%s')";

        run(db, String.format(insert, "TEAM"));

        org.junit.jupiter.api.Assertions.assertThrows(SQLException.class, () -> run(db, String.format(insert, "EVERYONE")));
    }

    @Test
    void anIssueCanHaveOnlyOneOpenBlockedIntervalButManyClosedOnes() throws Exception {
        String db = ScratchPostgres.createMigrated("prism_p21b_");
        created.add(db);

        run(db, "INSERT INTO case_blocked_interval (case_record_id, issue_id, started_at, ended_at) VALUES (1, 5, now(), now())");
        run(db, "INSERT INTO case_blocked_interval (case_record_id, issue_id, started_at, ended_at) VALUES (1, 5, now(), now())");
        run(db, "INSERT INTO case_blocked_interval (case_record_id, issue_id, started_at) VALUES (1, 5, now())");
        run(db, "INSERT INTO case_blocked_interval (case_record_id, issue_id, started_at) VALUES (1, 6, now())");

        org.junit.jupiter.api.Assertions.assertThrows(SQLException.class,
                () -> run(db, "INSERT INTO case_blocked_interval (case_record_id, issue_id, started_at) VALUES (1, 5, now())"),
                "a second open interval for the same issue is refused by the database");
    }

    // ------------------------------------------------------------ V11: what it adds

    private static final List<String> OLD_SOURCES = List.of("MANUAL", "CASE_ISSUE", "NOTIFICATION", "OPERATIONAL_ERROR", "INCOMING_STUDY",
            "PROTOCOL_VALIDATION", "SLA");

    private static String taskInsert(String source, String ref) {
        return "INSERT INTO case_task (version, title, created_by_name, priority, status, created_at, updated_at, source_type, source_ref) "
                + "VALUES (0, 't', 'tester', 'NORMAL', 'OPEN', now(), now(), '" + source + "', " + (ref == null ? "null" : "'" + ref + "'") + ")";
    }

    @Test
    void anInstallationAtV10KeepsEveryTaskAndGainsEmptyOrderTables() throws Exception {
        String db = ScratchPostgres.create("prism_p21o_");
        created.add(db);

        flyway(db, "10").migrate(); // the database as stage C left it

        for (String source : OLD_SOURCES) {
            run(db, taskInsert(source, source.equals("MANUAL") ? null : "ref-" + source));
        }

        String before = one(db, "select string_agg(source_type || coalesce(source_ref, ''), ',' order by id) from case_task");

        flyway(db, null).migrate();

        assertEquals(before, one(db, "select string_agg(source_type || coalesce(source_ref, ''), ',' order by id) from case_task"), "no task is changed");
        assertEquals("7", one(db, "select count(*) from case_task"));

        for (String table : List.of("patient_order", "patient_order_event", "patient_order_file")) {
            assertEquals("0", one(db, "select count(*) from " + table), table + " starts empty");
        }
    }

    @Test
    void theWidenedSourceCheckStillAllowsEveryEarlierValueAndAddsOrder() throws Exception {
        String db = ScratchPostgres.createMigrated("prism_p21w_");
        created.add(db);

        for (String source : OLD_SOURCES) {
            run(db, taskInsert(source, null));
        }

        run(db, taskInsert("ORDER", "order:1:fulfil"));

        org.junit.jupiter.api.Assertions.assertThrows(SQLException.class, () -> run(db, taskInsert("SOMETHING_ELSE", null)),
                "the check is widened by exactly one value, not removed");
    }

    @Test
    void onlyOneTaskCanExistPerOrderReferenceButOtherSourcesMayShareARef() throws Exception {
        String db = ScratchPostgres.createMigrated("prism_p21r_");
        created.add(db);

        run(db, taskInsert("ORDER", "order:1:fulfil"));
        run(db, taskInsert("ORDER", "order:1:review"));
        run(db, taskInsert("ORDER", "order:2:fulfil"));
        run(db, taskInsert("CASE_ISSUE", "order:1:fulfil"));
        run(db, taskInsert("CASE_ISSUE", "order:1:fulfil"));

        org.junit.jupiter.api.Assertions.assertThrows(SQLException.class, () -> run(db, taskInsert("ORDER", "order:1:fulfil")),
                "a retry cannot create a second fulfilment task for the same order");
    }

    @Test
    void theOrderTablesRefuseValuesOutsideTheirLifecycle() throws Exception {
        String db = ScratchPostgres.createMigrated("prism_p21v_");
        created.add(db);

        String order = "INSERT INTO patient_order (case_record_id, order_type, status, requested_by_name, requested_at) VALUES (1, '%s', '%s', 'tester', now())";

        for (String status : List.of("REQUESTED", "IN_PROGRESS", "BLOCKED", "READY_FOR_BMS", "COMPLETED", "CANCELLED")) {
            run(db, String.format(order, "CD", status));
        }

        run(db, String.format(order, "LINKS", "REQUESTED"));

        org.junit.jupiter.api.Assertions.assertThrows(SQLException.class, () -> run(db, String.format(order, "DVD", "REQUESTED")));
        org.junit.jupiter.api.Assertions.assertThrows(SQLException.class, () -> run(db, String.format(order, "CD", "SHIPPED")));
        org.junit.jupiter.api.Assertions.assertThrows(SQLException.class,
                () -> run(db, "INSERT INTO patient_order_file (order_id, patient_file_id, kind, uploaded_at) VALUES (1, 1, 'OTHER', now())"));
        run(db, "INSERT INTO patient_order_file (order_id, patient_file_id, kind, uploaded_at) VALUES (1, 1, 'RAW', now())");
    }

    @Test
    void theWideningIsTheOnlyConstraintChangeAndOnlyHappensWhenOrderIsNotYetAllowed() throws Exception {
        String sql = code(script(WIDENING_SCRIPT));
        String upper = sql.toUpperCase();

        assertEquals(1, upper.split("DROP CONSTRAINT", -1).length - 1, "exactly one constraint is replaced");
        assertTrue(upper.contains("DROP CONSTRAINT") && sql.contains("case_task_source_check"));
        assertTrue(sql.contains("NOT LIKE '%''ORDER''%'"), "the replacement runs only while ORDER is not allowed yet");
        assertTrue(upper.indexOf("IF EXISTS (SELECT 1 FROM PG_CONSTRAINT") < upper.indexOf("DROP CONSTRAINT"), "the drop sits inside the guard");

        for (String source : OLD_SOURCES) {
            assertTrue(sql.contains("'" + source + "'"), "the new check keeps " + source);
        }
    }

    // ------------------------------------------------------------ V12: team ownership

    @Test
    void anInstallationAtV11KeepsItsAssignmentsAndHistoryAndGainsSafeDefaults() throws Exception {
        String db = ScratchPostgres.create("prism_p21ow_");
        created.add(db);

        flyway(db, "11").migrate(); // the database as the orders stage left it

        run(db, """
                INSERT INTO case_record (id, patient_status, patient_last_name, patient_id, deletion_status)
                VALUES (1, 'PROCESSING', 'Testpatient', 'TEST-1', 'ACTIVE');
                INSERT INTO case_assignment (case_record_id, owner_user_id, owner_name, assigned_at, assigned_by)
                VALUES (1, 'sub-a', 'Alice Example', now(), 'tester');
                INSERT INTO case_assignment_event (case_record_id, to_user_id, to_name, actor, created_at)
                VALUES (1, 'sub-a', 'Alice Example', 'tester', now());
                """);

        String before = one(db, "select owner_user_id || owner_name || assigned_by from case_assignment");

        flyway(db, null).migrate();

        assertEquals(before, one(db, "select owner_user_id || owner_name || assigned_by from case_assignment"), "the assignment is untouched");
        assertEquals("PRISM", one(db, "select team from case_assignment"), "existing assignments count as Prism's");
        assertEquals("NO", one(db, "select is_nullable from information_schema.columns where table_name = 'case_assignment' and column_name = 'team'"));
        assertEquals("1", one(db, "select count(*) from case_assignment_event where event_type is null and from_team is null and to_team is null"),
                "earlier history keeps empty team columns and reads as a plain assignment");
        assertEquals("1", one(db, "select count(*) from case_record"));
    }

    @Test
    void theOwnershipColumnsAreAddedWithTheNamesTheEntitiesMap() throws Exception {
        assertEquals(Set.of("team", "event_type", "from_team", "to_team"), addedColumns("V12__case_team_ownership.sql"));

        String db = ScratchPostgres.createMigrated("prism_p21ot_");
        created.add(db);

        assertEquals("'PRISM'::character varying", one(db, "select column_default from information_schema.columns where table_name = 'case_assignment' and column_name = 'team'"));

        for (String column : List.of("event_type", "from_team", "to_team")) {
            assertEquals("YES", one(db, "select is_nullable from information_schema.columns where table_name = 'case_assignment_event' and column_name = '" + column + "'"), column);
        }
    }

    // ------------------------------------------------------------ V13: notification lifecycle

    @Test
    void anInstallationAtV12KeepsEveryNotificationAndEveryRecipientRowAndAllOfThemStayActive() throws Exception {
        String db = ScratchPostgres.create("prism_p21nl_");
        created.add(db);

        flyway(db, "12").migrate(); // the database as the ownership stage left it

        run(db, """
                INSERT INTO notification (id, category, severity, title, body, case_record_id, dedupe_key, created_at)
                VALUES (1, 'TURNAROUND_EXCEEDED', 'WARNING', 'Synthetic', 'Synthetic body', 7, 'TURNAROUND:7:100', now()),
                       (2, 'TASK_ASSIGNED', 'INFO', 'Synthetic task', null, null, 'TASKASSIGN:1:a:1', now());
                INSERT INTO user_notification (notification_id, recipient_user_id, delivered_at, read_at)
                VALUES (1, 'sub-a', now(), null), (1, 'sub-b', now(), now()), (2, 'sub-a', now(), null);
                """);

        String before = one(db, "select string_agg(id || category || dedupe_key, ',' order by id) from notification");
        String rows = one(db, "select string_agg(notification_id || recipient_user_id || coalesce(read_at::text, '-'), ',' order by id) from user_notification");

        flyway(db, null).migrate();

        assertEquals(before, one(db, "select string_agg(id || category || dedupe_key, ',' order by id) from notification"), "the notifications are untouched");
        assertEquals(rows, one(db, "select string_agg(notification_id || recipient_user_id || coalesce(read_at::text, '-'), ',' order by id) from user_notification"),
                "so are the recipients' rows and their read state");
        assertEquals("2", one(db, "select count(*) from notification where state = 'ACTIVE' and resolved_at is null and resolved_reason is null"),
                "nothing is resolved by a migration; the application's reconciliation does that, with the real state in front of it");
        assertEquals("0", one(db, "select count(*) from user_notification where dismissed_at is not null"));
    }

    @Test
    void theLifecycleColumnsHaveSafeDefaultsAndTheStateCheckRefusesAnythingButActiveOrResolved() throws Exception {
        assertEquals(Set.of("state", "resolved_at", "resolved_reason", "dismissed_at"), addedColumns("V13__notification_lifecycle.sql"));

        String db = ScratchPostgres.createMigrated("prism_p21ns_");
        created.add(db);

        assertEquals("'ACTIVE'::character varying", one(db, "select column_default from information_schema.columns where table_name = 'notification' and column_name = 'state'"));
        assertEquals("NO", one(db, "select is_nullable from information_schema.columns where table_name = 'notification' and column_name = 'state'"));

        for (String column : List.of("resolved_at", "resolved_reason")) {
            assertEquals("YES", one(db, "select is_nullable from information_schema.columns where table_name = 'notification' and column_name = '" + column + "'"), column);
        }

        assertEquals("YES", one(db, "select is_nullable from information_schema.columns where table_name = 'user_notification' and column_name = 'dismissed_at'"));

        String insert = "INSERT INTO notification (category, severity, title, created_at, state) VALUES ('SYSTEM_HEALTH', 'INFO', 't', now(), '%s')";

        run(db, String.format(insert, "ACTIVE"));
        run(db, String.format(insert, "RESOLVED"));
        org.junit.jupiter.api.Assertions.assertThrows(SQLException.class, () -> run(db, String.format(insert, "DISMISSED")),
                "dismissal belongs to a recipient, never to the notification");
    }

    // ------------------------------------------------------------ V14: notification automation

    private static final List<String> AUTOMATION_TABLES = List.of("notification_template", "notification_recipient_group", "notification_rule",
            "notification_recipient_ref", "notification_rule_hit", "email_delivery_attempt");

    @Test
    void anInstallationAtV13KeepsItsNotificationsAndQueuedEmailsAndGainsEmptyAutomationTables() throws Exception {
        String db = ScratchPostgres.create("prism_p21au_");
        created.add(db);

        flyway(db, "13").migrate(); // the database as the lifecycle stage left it

        run(db, """
                INSERT INTO notification (id, category, severity, title, dedupe_key, created_at) VALUES (1, 'ORDER_OVERDUE', 'WARNING', 'Synthetic', 'ORDERDL:1:OVERDUE', now());
                INSERT INTO email_outbox (id, notification_id, to_addresses, subject, body, status, attempts, next_attempt_at, created_at)
                VALUES (1, 1, 'someone@example.test', 'Prism: test', 'Generic', 'PENDING', 0, now(), now()),
                       (2, null, 'other@example.test', 'Prism: test', 'Generic', 'SENT', 1, now(), now());
                """);

        String before = one(db, "select string_agg(id || to_addresses || status || attempts, ',' order by id) from email_outbox");

        flyway(db, null).migrate();

        assertEquals(before, one(db, "select string_agg(id || to_addresses || status || attempts, ',' order by id) from email_outbox"), "no queued email is touched");
        assertEquals("1", one(db, "select count(*) from notification"));
        assertEquals("2", one(db, "select count(*) from email_outbox where rule_id is null"), "existing emails belong to no rule");
        assertEquals("YES", one(db, "select is_nullable from information_schema.columns where table_name = 'email_outbox' and column_name = 'rule_id'"));

        for (String table : AUTOMATION_TABLES) {
            assertEquals("0", one(db, "select count(*) from " + table), table + " starts empty: a migration creates no rule, template or group");
        }
    }

    @Test
    void theAutomationTablesRefuseValuesOutsideTheirModelAndDuplicates() throws Exception {
        String db = ScratchPostgres.createMigrated("prism_p21av_");
        created.add(db);

        String rule = "INSERT INTO notification_rule (name, trigger_code, created_at, updated_at, approaching_hours, escalate_after_minutes) VALUES ('%s', 'CASE_COMPLETED', now(), now(), %s, %s)";

        run(db, String.format(rule, "First", "null", "null"));
        org.junit.jupiter.api.Assertions.assertThrows(SQLException.class, () -> run(db, String.format(rule, "FIRST", "null", "null")), "rule names are unique ignoring case");
        org.junit.jupiter.api.Assertions.assertThrows(SQLException.class, () -> run(db, String.format(rule, "Hours0", "0", "null")));
        org.junit.jupiter.api.Assertions.assertThrows(SQLException.class, () -> run(db, String.format(rule, "Hours30", "30", "null")));
        run(db, String.format(rule, "Hours6", "6", "30"));
        org.junit.jupiter.api.Assertions.assertThrows(SQLException.class, () -> run(db, String.format(rule, "Wait4", "null", "4")));
        assertEquals("false", one(db, "select enabled::text from notification_rule where name = 'First'"), "a rule is off unless switched on");

        String template = "INSERT INTO notification_template (name, subject, body, created_at, updated_at) VALUES ('%s', 's', 'b', now(), now())";
        run(db, String.format(template, "T1"));
        org.junit.jupiter.api.Assertions.assertThrows(SQLException.class, () -> run(db, String.format(template, "t1")), "template names are unique ignoring case");

        String ref = "INSERT INTO notification_recipient_ref (owner_type, owner_id, kind, ref_value) VALUES ('%s', 1, '%s', null)";
        run(db, String.format(ref, "RULE", "USER"));
        run(db, String.format(ref, "GROUP", "EXTERNAL_EMAIL"));
        run(db, String.format(ref, "ESCALATION", "CASE_OPERATOR"));
        org.junit.jupiter.api.Assertions.assertThrows(SQLException.class, () -> run(db, String.format(ref, "SOMEONE", "USER")));
        org.junit.jupiter.api.Assertions.assertThrows(SQLException.class, () -> run(db, String.format(ref, "RULE", "EVERYBODY")));

        run(db, "INSERT INTO notification (id, category, severity, title, created_at) VALUES (1, 'CASE_COMPLETED', 'INFO', 't', now())");
        String hit = "INSERT INTO notification_rule_hit (rule_id, notification_id, matched_at) VALUES (1, 1, now())";
        run(db, hit);
        org.junit.jupiter.api.Assertions.assertThrows(SQLException.class, () -> run(db, hit), "a rule never acts twice on the same notification");

        run(db, "INSERT INTO email_outbox (id, to_addresses, subject, body, next_attempt_at, created_at) VALUES (1, 'a@example.test', 's', 'b', now(), now())");
        String attempt = "INSERT INTO email_delivery_attempt (outbox_id, attempt_no, attempted_at, outcome) VALUES (1, 1, now(), '%s')";
        run(db, String.format(attempt, "SENT"));
        run(db, String.format(attempt, "FAILED"));
        org.junit.jupiter.api.Assertions.assertThrows(SQLException.class, () -> run(db, String.format(attempt, "MAYBE")));

        run(db, "DELETE FROM email_outbox WHERE id = 1");
        assertEquals("0", one(db, "select count(*) from email_delivery_attempt"), "attempts go with their email");
        run(db, "DELETE FROM notification WHERE id = 1");
        assertEquals("0", one(db, "select count(*) from notification_rule_hit"), "hits go with their notification");
    }

    @Test
    void theAutomationScriptAddsExactlyTheOneColumnAndTheTablesItDocuments() throws Exception {
        assertEquals(Set.of("rule_id"), addedColumns("V14__notification_automation.sql"));

        Matcher tables = CREATE_TABLE.matcher(code(script("V14__notification_automation.sql")));
        Set<String> created = new TreeSet<>();

        while (tables.find()) {
            created.add(tables.group(1).toLowerCase());
        }

        assertEquals(new TreeSet<>(AUTOMATION_TABLES), created);
        assertFalse(code(script("V14__notification_automation.sql")).toLowerCase().contains("password") || code(script("V14__notification_automation.sql")).toLowerCase().contains("secret"),
                "no secret is stored in these tables");
    }

    // ------------------------------------------------------------ rules for every Phase 2.1 script


    @Test
    void eachScriptCanBeRunAgainWithoutErrorAndWithoutChangingTheSchema() throws Exception {
        String db = ScratchPostgres.createMigrated("prism_p21re_");
        created.add(db);

        String shape = "select md5(string_agg(table_name || '.' || column_name || ':' || data_type || ':' || is_nullable || ':' || coalesce(column_default, ''), ',' order by table_name, column_name)) "
                + "from information_schema.columns where table_schema = 'public'";
        String indexes = "select md5(string_agg(indexname, ',' order by indexname)) from pg_indexes where schemaname = 'public'";
        String before = one(db, shape) + one(db, indexes);

        for (String file : PHASE_2_1) {
            run(db, script(file));
            run(db, script(file));
        }

        assertEquals(before, one(db, shape) + one(db, indexes), "re-running changed no column, default or index");
    }

    @Test
    void theScriptsOnlyAddAndNeverDeleteRewriteOrRename() throws Exception {
        for (String file : PHASE_2_1) {
            String sql = code(script(file)).toUpperCase();

            for (String forbidden : new String[] {"DROP TABLE", "DROP COLUMN", "DROP CONSTRAINT", "DROP INDEX", "TRUNCATE", "DELETE FROM",
                    "UPDATE ", "RENAME", "INSERT INTO", "ALTER COLUMN", "SET NOT NULL"}) {
                // the single, guarded widening of case_task_source_check is tested on its own
                boolean widening = file.equals(WIDENING_SCRIPT) && forbidden.equals("DROP CONSTRAINT");

                assertTrue(widening || !sql.contains(forbidden), file + " must not contain: " + forbidden);
            }

            assertFalse(sql.contains("ADD COLUMN ") && !sql.contains("IF NOT EXISTS"), file + ": every addition is guarded");
        }
    }

    @Test
    void theRollbackEachScriptDocumentsNamesEveryColumnItAddsAndStatesTheHistoryStep() throws Exception {
        for (String file : PHASE_2_1) {
            String raw = script(file);
            String comments = raw.lines().filter(l -> l.trim().startsWith("--")).map(l -> l.trim().substring(2).trim()).reduce("", (a, b) -> a + " " + b);

            for (String column : addedColumns(file)) {
                assertTrue(comments.contains("DROP COLUMN IF EXISTS " + column), file + ": rollback must drop " + column);
            }

            Matcher tables = CREATE_TABLE.matcher(code(script(file)));

            while (tables.find()) {
                assertTrue(comments.contains("DROP TABLE IF EXISTS public." + tables.group(1).toLowerCase()),
                        file + ": rollback must drop the table " + tables.group(1));
            }

            assertTrue(comments.contains("flyway_schema_history"), file + " says to remove its history row");
        }
    }

    @Test
    void everyScriptStatesThatItIsAdditiveAndIdempotent() throws Exception {
        for (String file : PHASE_2_1) {
            String header = script(file).lines().takeWhile(l -> l.startsWith("--")).reduce("", (a, b) -> a + " " + b).toLowerCase();

            assertTrue(header.contains("additive"), file);
            assertTrue(header.contains("idempotent") || header.contains("if not exists"), file);
        }
    }
}
