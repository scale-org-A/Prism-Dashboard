package com.bms.processing.service.health;

import com.bms.processing.config.AccessPolicy;
import com.bms.processing.entity.HealthCheckResultEntity;
import com.bms.processing.entity.HealthComponentEntity;
import com.bms.processing.model.HealthCriticality;
import com.bms.processing.model.HealthKind;
import com.bms.processing.model.HealthStatus;
import com.bms.processing.repository.AuditEventRepository;
import com.bms.processing.repository.HealthCheckResultRepository;
import com.bms.processing.repository.HealthComponentRepository;
import com.bms.processing.service.AuditEventService;
import com.bms.processing.service.CurrentUserService;
import com.bms.processing.service.health.HealthCheckRunner.Measured;
import com.bms.processing.service.health.SystemHealthService.Overview;
import com.bms.processing.service.health.SystemHealthService.Update;
import com.bms.processing.support.MutableClock;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.test.context.support.WithAnonymousUser;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.util.List;

import static com.bms.processing.service.health.HealthFixtures.T0;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** System health is for system administrators only; what they see is honest about what is unknown. */
@DataJpaTest(properties = "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({SystemHealthService.class, HealthMonitorService.class, AuditEventService.class, CurrentUserService.class, AccessPolicy.class,
        SystemHealthServiceTest.Config.class})
class SystemHealthServiceTest {

    @TestConfiguration
    @EnableMethodSecurity
    static class Config {
        @Bean
        MutableClock clock() {
            return new MutableClock(T0);
        }
    }

    @Autowired SystemHealthService service;
    @Autowired HealthComponentRepository components;
    @Autowired HealthCheckResultRepository results;
    @Autowired AuditEventRepository audits;
    @Autowired MutableClock clock;
    @Autowired JdbcTemplate jdbc;
    @MockitoBean HealthCheckRunner runner;

    private HealthComponentEntity db;

    @BeforeEach
    void setUp() {
        clock.set(T0);
        db = fresh("database", HealthKind.DATABASE, true, HealthCriticality.CRITICAL, "Core", HealthStatus.HEALTHY, 30);
    }

    @AfterEach
    void tearDown() {
        jdbc.update("delete from health_check_result");
        jdbc.update("delete from health_component");
        jdbc.update("delete from audit_event");
        Mockito.reset(runner);
    }

    private HealthComponentEntity fresh(String key, HealthKind kind, boolean enabled, HealthCriticality crit, String system, HealthStatus status, int secondsAgo) {
        HealthComponentEntity c = HealthFixtures.component(key, kind, enabled, crit, system, null);

        if (status != null) {
            c.setLastStatus(status);
            c.setLastCheckedAt(T0.minusSeconds(secondsAgo));
            c.setLastMessage("said so");
        }

        return components.save(c);
    }

    private static Update update(boolean enabled, int interval, int notify) {
        return new Update(enabled, HealthCriticality.IMPORTANT, interval, "Core platform", "Site A", notify);
    }

    // ------------------------------------------------------------ who may

    @Test
    @WithMockUser(username = "sys", roles = "SYSTEM_ADMIN")
    void aSystemAdministratorMayDoEverything() {
        when(runner.run(any())).thenReturn(new Measured(HealthStatus.HEALTHY, "ok", 1, null));

        assertEquals(1, service.overview().root().total());
        assertTrue(service.history(db.getId(), 10).isEmpty());
        assertEquals(HealthStatus.HEALTHY, service.recheck(db.getId()).status());
        assertEquals(1, service.recheckAll().checked());
        assertEquals("Site A", service.update(db.getId(), update(true, 60, 2)).getSiteName());
    }

    @Test
    @WithMockUser(username = "boss", roles = {"ADMIN", "USER", "PRISM", "BMS"})
    void anAdministratorWithEveryOtherRoleStillCannotSeeOrChangeSystemHealth() {
        assertThrows(AccessDeniedException.class, () -> service.overview());
        assertThrows(AccessDeniedException.class, () -> service.history(db.getId(), 10));
        assertThrows(AccessDeniedException.class, () -> service.recheck(db.getId()));
        assertThrows(AccessDeniedException.class, () -> service.recheckAll());
        assertThrows(AccessDeniedException.class, () -> service.update(db.getId(), update(true, 60, 2)));

        verify(runner, never()).run(any());
    }

    @Test
    @WithMockUser(username = "nurse", roles = "USER")
    void ordinaryUsersAndViewersAreRefused() {
        assertThrows(AccessDeniedException.class, () -> service.overview());
        assertThrows(AccessDeniedException.class, () -> service.update(db.getId(), update(true, 60, 2)));
    }

    @Test
    @WithMockUser(username = "viewer", roles = "VIEWER")
    void aViewerIsRefused() {
        assertThrows(AccessDeniedException.class, () -> service.overview());
    }

    @Test
    @WithMockUser(username = "stranger", roles = "SOMETHING_ELSE")
    void anAccountWithoutAnApplicationRoleIsRefused() {
        assertThrows(AccessDeniedException.class, () -> service.overview());
    }

    @Test
    @WithAnonymousUser
    void anAnonymousCallerIsRefused() {
        assertThrows(AccessDeniedException.class, () -> service.overview());
        assertThrows(AccessDeniedException.class, () -> service.recheckAll());
    }

    // ------------------------------------------------------------ the overview

    @Test
    @WithMockUser(username = "sys", roles = "SYSTEM_ADMIN")
    void theOverviewCountsMonitoredComponentsByWhatIsKnownNowAndUnmonitoredOnesSeparately() {
        fresh("storage", HealthKind.FILE_STORAGE, true, HealthCriticality.CRITICAL, "Core", HealthStatus.DEGRADED, 10);
        fresh("outbox", HealthKind.EMAIL_OUTBOX, true, HealthCriticality.IMPORTANT, "Email", HealthStatus.HEALTHY, 3600); // stale
        fresh("jobs", HealthKind.SCHEDULED_JOB, true, HealthCriticality.IMPORTANT, "Jobs", null, 0); // never checked
        fresh("smtp", HealthKind.SMTP, false, HealthCriticality.IMPORTANT, "Email", HealthStatus.HEALTHY, 10); // not monitored

        Overview overview = service.overview();

        assertEquals(1L, overview.counts().get(HealthStatus.HEALTHY));
        assertEquals(1L, overview.counts().get(HealthStatus.DEGRADED));
        assertEquals(2L, overview.counts().get(HealthStatus.UNKNOWN), "a stale result and a never-checked component are both unknown");
        assertEquals(0L, overview.counts().get(HealthStatus.DOWN));
        assertEquals(1, overview.unmonitored());
        assertEquals(SystemHealthService.ORGANIZATION, overview.root().name());
        assertEquals(T0, overview.generatedAt());
        assertEquals(HealthStatus.DEGRADED, overview.root().status());
    }

    @Test
    @WithMockUser(username = "sys", roles = "SYSTEM_ADMIN")
    void withNothingCheckedYetTheWholePictureIsUnknownNotHealthy() {
        components.deleteAll();
        fresh("database", HealthKind.DATABASE, true, HealthCriticality.CRITICAL, "Core", null, 0);

        assertEquals(HealthStatus.UNKNOWN, service.overview().root().status());
    }

    @Test
    @WithMockUser(username = "sys", roles = "SYSTEM_ADMIN")
    void historyIsNewestFirstAndTheLimitIsKeptSane() {
        for (int i = 0; i < 5; i++) {
            HealthCheckResultEntity r = new HealthCheckResultEntity();
            r.setComponentId(db.getId());
            r.setCheckedAt(T0.plus(Duration.ofMinutes(i)));
            r.setStatus(HealthStatus.HEALTHY);
            results.save(r);
        }

        List<HealthCheckResultEntity> three = service.history(db.getId(), 3);

        assertEquals(3, three.size());
        assertEquals(T0.plus(Duration.ofMinutes(4)), three.get(0).getCheckedAt());
        assertEquals(1, service.history(db.getId(), 0).size(), "at least one");
        assertEquals(5, service.history(db.getId(), 100_000).size());
    }

    // ------------------------------------------------------------ rechecking

    @Test
    @WithMockUser(username = "sys", roles = "SYSTEM_ADMIN")
    void aComponentNobodyMonitorsIsNotCheckedEvenOnRequestSoNothingExternalIsContacted() {
        HealthComponentEntity off = fresh("keycloak", HealthKind.KEYCLOAK, false, HealthCriticality.CRITICAL, "Identity", null, 0);

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, () -> service.recheck(off.getId()));

        assertTrue(ex.getMessage().contains("Turn monitoring on"));
        assertThrows(IllegalArgumentException.class, () -> service.recheck(-1L));
        verify(runner, never()).run(any());
    }

    @Test
    @WithMockUser(username = "sys", roles = "SYSTEM_ADMIN")
    void recheckAllChecksOnlyMonitoredComponentsAndCountsProblems() {
        fresh("keycloak", HealthKind.KEYCLOAK, false, HealthCriticality.CRITICAL, "Identity", null, 0);
        fresh("storage", HealthKind.FILE_STORAGE, true, HealthCriticality.CRITICAL, "Core", null, 0);
        when(runner.run(any())).thenReturn(new Measured(HealthStatus.DOWN, "down", 1, null), new Measured(HealthStatus.HEALTHY, "ok", 1, null));

        var round = service.recheckAll();

        assertEquals(2, round.checked());
        assertEquals(1, round.problems());
    }

    // ------------------------------------------------------------ configuration

    @Test
    @WithMockUser(username = "sys", roles = "SYSTEM_ADMIN")
    void aChangeIsStoredAndAudited() {
        HealthComponentEntity changed = service.update(db.getId(), new Update(false, HealthCriticality.OPTIONAL, 600, "  Other system ", " Site B ", 5));

        HealthComponentEntity stored = components.findById(db.getId()).orElseThrow();
        assertFalse(stored.isEnabled());
        assertEquals(HealthCriticality.OPTIONAL, stored.getCriticality());
        assertEquals(600, stored.getIntervalSeconds());
        assertEquals("Other system", stored.getSystemName());
        assertEquals("Site B", stored.getSiteName());
        assertEquals(5, stored.getNotifyAfterFailures());
        assertEquals(changed.getId(), stored.getId());
        assertEquals(1, audits.findAll().stream().filter(a -> "CONFIG_CHANGED".equals(a.getEventType()) && a.getMessage().contains("Health monitoring")).count());
    }

    @Test
    @WithMockUser(username = "sys", roles = "SYSTEM_ADMIN")
    void aBlankSiteMeansOrganizationWide() {
        service.update(db.getId(), new Update(true, HealthCriticality.IMPORTANT, 60, "Core", "   ", 2));

        assertEquals(null, components.findById(db.getId()).orElseThrow().getSiteName());
    }

    @Test
    @WithMockUser(username = "sys", roles = "SYSTEM_ADMIN")
    void nonsenseIsRefused() {
        assertThrows(IllegalArgumentException.class, () -> service.update(db.getId(), update(true, 14, 2)));
        assertThrows(IllegalArgumentException.class, () -> service.update(db.getId(), update(true, 86_401, 2)));
        assertThrows(IllegalArgumentException.class, () -> service.update(db.getId(), update(true, 60, 0)));
        assertThrows(IllegalArgumentException.class, () -> service.update(db.getId(), update(true, 60, 21)));
        assertThrows(IllegalArgumentException.class, () -> service.update(db.getId(), new Update(true, null, 60, "Core", null, 2)));
        assertThrows(IllegalArgumentException.class, () -> service.update(db.getId(), new Update(true, HealthCriticality.IMPORTANT, 60, "  ", null, 2)));
        assertThrows(IllegalArgumentException.class, () -> service.update(db.getId(), new Update(true, HealthCriticality.IMPORTANT, 60, "x".repeat(101), null, 2)));
        assertThrows(IllegalArgumentException.class, () -> service.update(-1L, update(true, 60, 2)));

        assertEquals(60, components.findById(db.getId()).orElseThrow().getIntervalSeconds(), "nothing was changed");
        assertEquals(0, audits.count());
    }

    @Test
    @WithMockUser(username = "sys", roles = "SYSTEM_ADMIN")
    void stoppingMonitoringEndsAnOpenIncidentQuietly() {
        db.setIncidentOpen(true);
        db.setConsecutiveFailures(4);
        components.save(db);

        service.update(db.getId(), update(false, 60, 2));

        HealthComponentEntity stored = components.findById(db.getId()).orElseThrow();
        assertFalse(stored.isIncidentOpen(), "nobody gets a 'recovered' notice about something nobody watches");
        assertEquals(0, stored.getConsecutiveFailures());
    }

    @Test
    @WithMockUser(username = "sys", roles = "SYSTEM_ADMIN")
    void keepingMonitoringOnLeavesAnOpenIncidentAlone() {
        db.setIncidentOpen(true);
        db.setConsecutiveFailures(4);
        components.save(db);

        service.update(db.getId(), update(true, 120, 2));

        assertTrue(components.findById(db.getId()).orElseThrow().isIncidentOpen());
        assertEquals(4, components.findById(db.getId()).orElseThrow().getConsecutiveFailures());
    }
}
