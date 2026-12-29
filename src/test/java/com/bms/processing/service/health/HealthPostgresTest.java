package com.bms.processing.service.health;

import com.bms.processing.entity.HealthCheckResultEntity;
import com.bms.processing.entity.HealthComponentEntity;
import com.bms.processing.model.HealthCriticality;
import com.bms.processing.model.HealthKind;
import com.bms.processing.model.HealthStatus;
import com.bms.processing.repository.HealthCheckResultRepository;
import com.bms.processing.repository.HealthComponentRepository;
import com.bms.processing.service.health.HealthCheckRunner.Measured;
import com.bms.processing.support.MutableClock;
import com.bms.processing.support.ScratchPostgres;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.event.EventListener;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static com.bms.processing.service.health.HealthFixtures.T0;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/** The health tables on real PostgreSQL, on a schema built only by the migrations (V8). */
@EnabledIfEnvironmentVariable(named = "PRISM_TEST_PG_ADMIN_URL", matches = ".+")
@DataJpaTest(properties = {"spring.jpa.hibernate.ddl-auto=validate", "spring.jpa.show-sql=false"})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({HealthMonitorService.class, HealthPostgresTest.Config.class})
class HealthPostgresTest {

    static class Captured {
        final List<HealthStatusChanged> events = new CopyOnWriteArrayList<>();

        @EventListener
        void on(HealthStatusChanged event) {
            events.add(event);
        }
    }

    @TestConfiguration
    static class Config {
        @Bean
        MutableClock clock() {
            return new MutableClock(T0);
        }

        @Bean
        Captured captured() {
            return new Captured();
        }
    }

    private static String database;

    @DynamicPropertySource
    static void migratedDatabase(DynamicPropertyRegistry registry) throws Exception {
        database = ScratchPostgres.createMigrated("prism_health_");

        registry.add("spring.datasource.url", () -> ScratchPostgres.url(database));
        registry.add("spring.datasource.username", () -> ScratchPostgres.USER);
        registry.add("spring.datasource.password", () -> ScratchPostgres.PASSWORD);
    }

    @AfterAll
    static void drop() {
        ScratchPostgres.drop(database);
    }

    @Autowired HealthMonitorService monitor;
    @Autowired HealthComponentRepository components;
    @Autowired HealthCheckResultRepository results;
    @Autowired Captured captured;
    @Autowired JdbcTemplate jdbc;
    @MockitoBean HealthCheckRunner runner;

    @AfterEach
    void tearDown() {
        jdbc.update("delete from health_check_result");
        jdbc.update("delete from health_component");
        captured.events.clear();
        Mockito.reset(runner);
    }

    private HealthComponentEntity component(String key) {
        return components.save(HealthFixtures.component(key, HealthKind.DATABASE, true, HealthCriticality.CRITICAL, "Core", null));
    }

    @Test
    void aCheckIsStoredOnRealPostgres() {
        HealthComponentEntity c = component("database");
        when(runner.run(any())).thenReturn(new Measured(HealthStatus.HEALTHY, "ok", 5, null));

        monitor.check(c.getId());

        assertEquals(1, results.countByComponentId(c.getId()));
        assertEquals(HealthStatus.HEALTHY, components.findById(c.getId()).orElseThrow().getLastStatus());
    }

    @Test
    void manyChecksOfOneComponentAtOnceAnnounceTheIncidentExactlyOnce() throws Exception {
        HealthComponentEntity c = component("database");
        c.setNotifyAfterFailures(1);
        components.save(c);
        when(runner.run(any())).thenAnswer(call -> {
            Thread.sleep(30);

            return new Measured(HealthStatus.DOWN, "down", 30, null);
        });
        int threads = 8;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);

        try {
            List<Future<?>> futures = new ArrayList<>();

            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    start.await();
                    monitor.check(c.getId());

                    return null;
                }));
            }

            start.countDown();

            for (Future<?> f : futures) {
                f.get(60, TimeUnit.SECONDS);
            }

            assertEquals(1, captured.events.size(), "one incident, one announcement");
            assertEquals(threads, results.countByComponentId(c.getId()), "every check is in the history");
            assertEquals(threads, components.findById(c.getId()).orElseThrow().getConsecutiveFailures());
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void theDatabaseRefusesDuplicatesAndUnknownValues() {
        component("database");

        assertThrows(DataIntegrityViolationException.class, () -> jdbc.update(
                "insert into health_component (component_key, kind, display_name, system_name, created_at) values ('database', 'DATABASE', 'x', 'y', now())"),
                "one component per key");
        assertThrows(DataIntegrityViolationException.class, () -> jdbc.update(
                "insert into health_component (component_key, kind, display_name, system_name, interval_seconds, created_at) values ('a', 'DATABASE', 'x', 'y', 5, now())"),
                "an interval below 15 seconds");
        assertThrows(DataIntegrityViolationException.class, () -> jdbc.update(
                "insert into health_component (component_key, kind, display_name, system_name, criticality, created_at) values ('b', 'DATABASE', 'x', 'y', 'VITAL', now())"));
        assertThrows(DataIntegrityViolationException.class, () -> jdbc.update(
                "insert into health_component (component_key, kind, display_name, system_name, last_status, created_at) values ('c', 'DATABASE', 'x', 'y', 'FINE', now())"),
                "there is no status that means fine");
        assertThrows(DataIntegrityViolationException.class, () -> jdbc.update(
                "insert into health_component (component_key, kind, display_name, system_name, notify_after_failures, created_at) values ('d', 'DATABASE', 'x', 'y', 0, now())"));
    }

    @Test
    void aNewComponentStartsDisabledAtTheDatabaseLevelToo() {
        jdbc.update("insert into health_component (component_key, kind, display_name, system_name, created_at) values ('raw', 'KEYCLOAK', 'x', 'y', now())");

        assertEquals(false, jdbc.queryForObject("select enabled from health_component where component_key = 'raw'", Boolean.class),
                "a row inserted without saying so is not monitored: nothing external is contacted by default");
    }

    @Test
    void deletingAComponentRemovesItsHistoryAndOnlyItsHistory() {
        HealthComponentEntity a = component("a");
        HealthComponentEntity b = component("b");

        for (HealthComponentEntity c : List.of(a, a, b)) {
            HealthCheckResultEntity r = new HealthCheckResultEntity();
            r.setComponentId(c.getId());
            r.setCheckedAt(T0);
            r.setStatus(HealthStatus.HEALTHY);
            results.save(r);
        }

        jdbc.update("delete from health_component where id = ?", a.getId());

        assertEquals(0, results.countByComponentId(a.getId()));
        assertEquals(1, results.countByComponentId(b.getId()));
    }

    @Test
    void pruningRemovesOnlyOldRowsOnRealPostgres() {
        HealthComponentEntity c = component("database");

        for (int days : new int[] {40, 31, 5, 0}) {
            HealthCheckResultEntity r = new HealthCheckResultEntity();
            r.setComponentId(c.getId());
            r.setCheckedAt(T0.minus(Duration.ofDays(days)));
            r.setStatus(HealthStatus.HEALTHY);
            results.save(r);
        }

        assertEquals(2, monitor.prune(Duration.ofDays(30)));
        assertTrue(results.findAll().stream().allMatch(r -> r.getCheckedAt().isAfter(T0.minus(Duration.ofDays(30)))));
    }
}
