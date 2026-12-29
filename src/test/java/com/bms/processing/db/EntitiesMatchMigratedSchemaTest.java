package com.bms.processing.db;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * Builds a database from the migrations only, then starts JPA with {@code ddl-auto=validate}. If an entity
 * maps a column or table the migrations do not create (or with the wrong type), the context fails to start.
 * Runs only against a disposable PostgreSQL (see {@link MigrationCompatibilityTest}).
 */
@EnabledIfEnvironmentVariable(named = "PRISM_TEST_PG_ADMIN_URL", matches = ".+")
@DataJpaTest(properties = {
        "spring.jpa.hibernate.ddl-auto=validate",
        "spring.jpa.show-sql=false"
})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class EntitiesMatchMigratedSchemaTest {

    private static final String ADMIN_URL = System.getenv("PRISM_TEST_PG_ADMIN_URL");
    private static final String USER = System.getenv("PRISM_TEST_PG_USER");
    private static final String PASSWORD = System.getenv().getOrDefault("PRISM_TEST_PG_PASSWORD", "");

    private static String database;

    @DynamicPropertySource
    static void migratedDatabase(DynamicPropertyRegistry registry) throws Exception {
        database = "prism_val_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);

        try (Connection c = DriverManager.getConnection(ADMIN_URL, USER, PASSWORD);
             Statement s = c.createStatement()) {
            s.execute("CREATE DATABASE \"" + database + "\"");
        }

        String url = ADMIN_URL.substring(0, ADMIN_URL.lastIndexOf('/') + 1) + database;

        Flyway.configure().dataSource(url, USER, PASSWORD).locations("classpath:db/migration").load().migrate();

        registry.add("spring.datasource.url", () -> url);
        registry.add("spring.datasource.username", () -> USER);
        registry.add("spring.datasource.password", () -> PASSWORD);
    }

    @org.junit.jupiter.api.AfterAll
    static void dropDatabase() throws Exception {
        if (database == null) {
            return;
        }

        try (Connection c = DriverManager.getConnection(ADMIN_URL, USER, PASSWORD);
             Statement s = c.createStatement()) {
            s.execute("DROP DATABASE IF EXISTS \"" + database + "\" WITH (FORCE)");
        }
    }

    @Autowired
    jakarta.persistence.EntityManagerFactory entityManagerFactory;

    @Test
    void everyEntityMapsOntoTheMigratedSchema() {
        assertNotNull(entityManagerFactory, "context started, so schema validation passed");
    }
}
