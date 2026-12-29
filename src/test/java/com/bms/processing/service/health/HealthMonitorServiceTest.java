package com.bms.processing.service.health;

import com.bms.processing.entity.HealthComponentEntity;
import com.bms.processing.model.HealthCriticality;
import com.bms.processing.model.HealthKind;
import com.bms.processing.model.HealthStatus;
import com.bms.processing.repository.HealthCheckResultRepository;
import com.bms.processing.repository.HealthComponentRepository;
import com.bms.processing.service.health.HealthCheckRunner.Measured;
import com.bms.processing.service.health.HealthMonitorService.Round;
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
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;

import static com.bms.processing.service.health.HealthFixtures.T0;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Recording results, deciding when people are told, and which components are due. */
@DataJpaTest(properties = "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({HealthMonitorService.class, HealthMonitorServiceTest.Config.class})
class HealthMonitorServiceTest {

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

    @Autowired HealthMonitorService monitor;
    @Autowired HealthComponentRepository components;
    @Autowired HealthCheckResultRepository results;
    @Autowired Captured captured;
    @Autowired MutableClock clock;
    @Autowired JdbcTemplate jdbc;
    @MockitoBean HealthCheckRunner runner;

    private HealthComponentEntity component;

    @BeforeEach
    void setUp() {
        clock.set(T0);
        captured.events.clear();
        component = components.save(HealthFixtures.component("database", HealthKind.DATABASE, true, HealthCriticality.CRITICAL, "Core", null));
    }

    @AfterEach
    void tearDown() {
        jdbc.update("delete from health_check_result");
        jdbc.update("delete from health_component");
        Mockito.reset(runner);
    }

    private void answers(HealthStatus... statuses) {
        Measured[] measured = new Measured[statuses.length];

        for (int i = 0; i < statuses.length; i++) {
            measured[i] = new Measured(statuses[i], statuses[i].name() + " message", 12, null);
        }

        when(runner.run(any())).thenReturn(measured[0], java.util.Arrays.copyOfRange(measured, 1, measured.length));
    }

    private HealthComponentEntity fresh() {
        return components.findById(component.getId()).orElseThrow();
    }

    private void checkOnce() {
        clock.advance(Duration.ofSeconds(60));
        monitor.check(component.getId());
    }

    // ------------------------------------------------------------ recording

    @Test
    void aCheckIsStoredInTheHistoryAndInTheComponentsLatestState() {
        answers(HealthStatus.HEALTHY);

        Optional<Measured> measured = monitor.check(component.getId());

        assertTrue(measured.isPresent());
        assertEquals(1, results.countByComponentId(component.getId()));

        HealthComponentEntity c = fresh();
        assertEquals(HealthStatus.HEALTHY, c.getLastStatus());
        assertEquals(T0, c.getLastCheckedAt());
        assertEquals(T0, c.getLastStatusSince());
        assertEquals(12L, c.getLastLatencyMs());
        assertEquals("HEALTHY message", c.getLastMessage());
        assertEquals(0, c.getConsecutiveFailures());
    }

    @Test
    void theTimeASameStatusSinceStaysAndOnlyChangesWhenTheStatusChanges() {
        answers(HealthStatus.HEALTHY, HealthStatus.HEALTHY, HealthStatus.DEGRADED);

        monitor.check(component.getId());
        checkOnce();
        assertEquals(T0, fresh().getLastStatusSince(), "still healthy since the first check");

        checkOnce();
        assertEquals(T0.plusSeconds(120), fresh().getLastStatusSince());
    }

    @Test
    void aMessageIsCutToWhatTheColumnHolds() {
        when(runner.run(any())).thenReturn(new Measured(HealthStatus.HEALTHY, "m".repeat(400), 1, "e".repeat(400)));

        monitor.check(component.getId());

        assertEquals(255, fresh().getLastMessage().length());
        assertEquals(200, results.findAll().get(0).getErrorType().length());
    }

    @Test
    void anUnmonitoredOrMissingComponentIsNotCheckedAndNothingExternalIsContacted() {
        component.setEnabled(false);
        components.save(component);

        assertTrue(monitor.check(component.getId()).isEmpty());
        assertTrue(monitor.check(-1L).isEmpty());

        verify(runner, never()).run(any());
        assertEquals(0, results.count());
    }

    // ------------------------------------------------------------ when people are told

    @Test
    void oneBadCheckIsNotEnoughToTellAnyoneButTwoInARowAre() {
        answers(HealthStatus.DOWN, HealthStatus.DOWN, HealthStatus.DOWN, HealthStatus.DOWN);

        monitor.check(component.getId());
        assertTrue(captured.events.isEmpty(), "a single blip");

        checkOnce();
        assertEquals(1, captured.events.size());

        HealthStatusChanged event = captured.events.get(0);
        assertEquals(HealthStatus.DOWN, event.status());
        assertFalse(event.recovered());
        assertEquals("Component database", event.componentName());
        assertEquals(HealthCriticality.CRITICAL, event.criticality());
        assertEquals("DOWN message", event.message());
        assertTrue(fresh().isIncidentOpen());

        checkOnce();
        checkOnce();
        assertEquals(1, captured.events.size(), "the same incident is announced once");
    }

    @Test
    void aBlipThatClearsBeforeTheThresholdNeverBecomesAnIncident() {
        answers(HealthStatus.DOWN, HealthStatus.HEALTHY, HealthStatus.DOWN, HealthStatus.HEALTHY);

        monitor.check(component.getId());
        checkOnce();
        checkOnce();
        checkOnce();

        assertTrue(captured.events.isEmpty(), "no incident, so no recovery notice either");
        assertFalse(fresh().isIncidentOpen());
        assertEquals(0, fresh().getConsecutiveFailures());
    }

    @Test
    void gettingWorseIsAnnouncedAgainAndRecoveryOnce() {
        answers(HealthStatus.DEGRADED, HealthStatus.DEGRADED, HealthStatus.DOWN, HealthStatus.HEALTHY, HealthStatus.HEALTHY);

        monitor.check(component.getId());
        checkOnce();
        assertEquals(List.of(HealthStatus.DEGRADED), captured.events.stream().map(HealthStatusChanged::status).toList());

        checkOnce();
        assertEquals(List.of(HealthStatus.DEGRADED, HealthStatus.DOWN), captured.events.stream().map(HealthStatusChanged::status).toList());

        checkOnce();
        assertEquals(3, captured.events.size());
        assertTrue(captured.events.get(2).recovered());
        assertEquals(HealthStatus.HEALTHY, captured.events.get(2).status());
        assertFalse(fresh().isIncidentOpen());

        checkOnce();
        assertEquals(3, captured.events.size(), "staying healthy says nothing");
    }

    @Test
    void theThresholdIsPerComponent() {
        component.setNotifyAfterFailures(1);
        components.save(component);
        answers(HealthStatus.DOWN);

        monitor.check(component.getId());

        assertEquals(1, captured.events.size());
    }

    @Test
    void anUnknownAnswerIsNotAFailureAndDoesNotCloseAnIncident() {
        answers(HealthStatus.DOWN, HealthStatus.DOWN, HealthStatus.UNKNOWN, HealthStatus.DOWN, HealthStatus.HEALTHY);

        monitor.check(component.getId());
        checkOnce();
        assertEquals(1, captured.events.size());

        checkOnce();
        assertEquals(0, fresh().getConsecutiveFailures());
        assertTrue(fresh().isIncidentOpen(), "not knowing is not recovery");
        assertEquals(1, captured.events.size());

        checkOnce();
        assertEquals(1, captured.events.size(), "the incident is still the same one");

        checkOnce();
        assertEquals(2, captured.events.size());
        assertTrue(captured.events.get(1).recovered());
    }

    // ------------------------------------------------------------ which are due

    @Test
    void onlyComponentsWhoseIntervalHasPassedAreChecked() {
        HealthComponentEntity never = components.save(HealthFixtures.component("storage", HealthKind.FILE_STORAGE, true, HealthCriticality.CRITICAL, "Core", null));
        HealthComponentEntity recent = HealthFixtures.component("outbox", HealthKind.EMAIL_OUTBOX, true, HealthCriticality.IMPORTANT, "Email", null);
        recent.setLastCheckedAt(T0.minusSeconds(30));
        recent.setLastStatus(HealthStatus.HEALTHY);
        recent = components.save(recent);
        HealthComponentEntity overdue = HealthFixtures.component("application", HealthKind.APPLICATION, true, HealthCriticality.CRITICAL, "Core", null);
        overdue.setLastCheckedAt(T0.minusSeconds(61));
        overdue.setLastStatus(HealthStatus.HEALTHY);
        overdue = components.save(overdue);
        HealthComponentEntity off = components.save(HealthFixtures.component("smtp", HealthKind.SMTP, false, HealthCriticality.IMPORTANT, "Email", null));

        when(runner.run(any())).thenReturn(new Measured(HealthStatus.HEALTHY, "ok", 1, null));

        Round round = monitor.runDue();

        // the fixture component from setUp (never checked), "storage" (never checked) and "application" (61 s ago, 60 s interval)
        assertEquals(3, round.checked());
        assertEquals(0, round.problems());
        verify(runner, times(3)).run(any());
        assertNull(components.findById(off.getId()).orElseThrow().getLastCheckedAt());
        assertEquals(T0.minusSeconds(30), components.findById(recent.getId()).orElseThrow().getLastCheckedAt());
        assertEquals(T0, components.findById(never.getId()).orElseThrow().getLastCheckedAt());
        assertEquals(T0, components.findById(overdue.getId()).orElseThrow().getLastCheckedAt());
    }

    @Test
    void theRoundCountsProblemsFound() {
        components.save(HealthFixtures.component("storage", HealthKind.FILE_STORAGE, true, HealthCriticality.CRITICAL, "Core", null));
        when(runner.run(any())).thenReturn(new Measured(HealthStatus.DOWN, "down", 1, null), new Measured(HealthStatus.DEGRADED, "slow", 1, null));

        Round round = monitor.runDue();

        assertEquals(2, round.checked());
        assertEquals(2, round.problems());
    }

    // ------------------------------------------------------------ retention

    @Test
    void pruningRemovesOnlyResultsOlderThanTheRetentionPeriod() {
        answers(HealthStatus.HEALTHY, HealthStatus.HEALTHY, HealthStatus.HEALTHY);

        monitor.check(component.getId());
        clock.advance(Duration.ofDays(10));
        monitor.check(component.getId());
        clock.advance(Duration.ofDays(25));
        monitor.check(component.getId());

        int removed = monitor.prune(Duration.ofDays(30));

        assertEquals(1, removed, "only the first is older than 30 days");
        assertEquals(2, results.countByComponentId(component.getId()));
        assertEquals(0, monitor.prune(Duration.ofDays(30)));
    }
}
