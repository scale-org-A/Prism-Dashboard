package com.bms.processing.support;

import org.flywaydb.core.Flyway;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.UUID;

/**
 * Creates and drops throwaway databases on a DISPOSABLE PostgreSQL named by {@code PRISM_TEST_PG_ADMIN_URL},
 * {@code PRISM_TEST_PG_USER} and optionally {@code PRISM_TEST_PG_PASSWORD}. Never point those at a database that holds
 * real data: every database made here is dropped again, but the server itself is only ever used through CREATE/DROP DATABASE.
 */
public final class ScratchPostgres {

    public static final String ADMIN_URL = System.getenv("PRISM_TEST_PG_ADMIN_URL");
    public static final String USER = System.getenv("PRISM_TEST_PG_USER");
    public static final String PASSWORD = System.getenv().getOrDefault("PRISM_TEST_PG_PASSWORD", "");

    private ScratchPostgres() {
    }

    public static boolean available() {
        return ADMIN_URL != null && !ADMIN_URL.isBlank();
    }

    /** Creates an empty database and returns its name. */
    public static String create(String prefix) throws SQLException {
        String name = prefix + UUID.randomUUID().toString().replace("-", "").substring(0, 12);

        try (Connection c = DriverManager.getConnection(ADMIN_URL, USER, PASSWORD);
             Statement s = c.createStatement()) {
            s.execute("CREATE DATABASE \"" + name + "\"");
        }

        return name;
    }

    /** Creates a database and applies every Flyway migration, exactly as a fresh installation would. */
    public static String createMigrated(String prefix) throws SQLException {
        String name = create(prefix);

        Flyway.configure().dataSource(url(name), USER, PASSWORD).locations("classpath:db/migration").load().migrate();

        return name;
    }

    public static String url(String database) {
        return ADMIN_URL.substring(0, ADMIN_URL.lastIndexOf('/') + 1) + database;
    }

    public static void drop(String database) {
        if (database == null) {
            return;
        }

        try (Connection c = DriverManager.getConnection(ADMIN_URL, USER, PASSWORD);
             Statement s = c.createStatement()) {
            s.execute("DROP DATABASE IF EXISTS \"" + database + "\" WITH (FORCE)");
        } catch (SQLException ignored) {
            // best effort: a leftover scratch database is harmless
        }
    }
}
