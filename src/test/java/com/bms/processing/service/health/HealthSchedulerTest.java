package com.bms.processing.service.health;

import com.bms.processing.entity.HealthCheckResultEntity;
import com.bms.processing.entity.HealthComponentEntity;
import com.bms.processing.model.HealthStatus;
import com.bms.processing.repository.HealthCheckResultRepository;
import com.bms.processing.repository.HealthComponentRepository;
import com.bms.processing.service.JobRunRecorder;
import com.bms.processing.service.health.HealthCheckRunner.Measured;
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
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;

import static com.bms.processing.service.health.HealthFixtures.T0;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/** The scheduled round: it keeps the component list current, runs what is due, prunes hourly, and records itself. */
@DataJpaTest(properties = "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({HealthScheduler.class, HealthComponentRegistry.class, HealthMonitorService.class, JobRunRecorder.class, HealthSchedulerTest.Config.class})
class HealthSchedulerTest {

    @TestConfiguration
    static class Config {
        @Bean
        MutableClock clock() {
            return new MutableClock(T0);
        }
    }

    @Autowired HealthScheduler scheduler;
    @Autowired HealthComponentRepository components;
    @Autowired HealthCheckResultRepository results;
    @Autowired JobRunRecorder recorder;
    @Autowired MutableClock clock;
    @Autowired JdbcTemplate jdbc;
    @MockitoBean HealthCheckRunner runner;

    @BeforeEach
    void setUp() {
        clock.set(T0);
        when(runner.run(any())).thenReturn(new Measured(HealthStatus.HEALTHY, "ok", 1, null));
    }

    @AfterEach
    void tearDown() {
        jdbc.update("delete from health_check_result");
        jdbc.update("delete from health_component");
        jdbc.update("delete from scheduled_job_run");
        Mockito.reset(runner);
    }

    private void oldResult(Long componentId, Duration age) {
        HealthCheckResultEntity r = new HealthCheckResultEntity();
        r.setComponentId(componentId);
        r.setCheckedAt(clock.instant().minus(age));
        r.setStatus(HealthStatus.HEALTHY);
        results.save(r);
    }

    @Test
    void aRoundRegistersTheComponentsAndChecksTheMonitoredOnes() {
        String summary = scheduler.runOnce();

        assertTrue(components.count() >= 4, "the built-in components exist after the first round");
        assertEquals(HealthStatus.HEALTHY, components.findByComponentKey("database").orElseThrow().getLastStatus());
        assertEquals(null, components.findByComponentKey("keycloak").orElseThrow().getLastStatus(), "an external component that nobody enabled is not checked");
        assertTrue(summary.contains("checked"), summary);
    }

    @Test
    void theRoundIsRecordedAsAJobSoItsOwnHealthCanBeJudged() {
        scheduler.run();

        assertTrue(recorder.lastSuccess(HealthScheduler.JOB_NAME).isPresent());
        assertEquals(Duration.ofMinutes(1), recorder.expectations().get(HealthScheduler.JOB_NAME));
    }

    @Test
    void oldResultsArePrunedAtMostOncePerHour() {
        scheduler.runOnce();
        HealthComponentEntity db = components.findByComponentKey("database").orElseThrow();
        oldResult(db.getId(), Duration.ofDays(31));

        // the first round already pruned (nothing was old yet): within the hour the old row stays
        clock.advance(Duration.ofMinutes(10));
        scheduler.runOnce();
        assertEquals(1, results.findAll().stream().filter(r -> r.getCheckedAt().isBefore(clock.instant().minus(Duration.ofDays(30)))).count());

        clock.advance(Duration.ofMinutes(51));
        String summary = scheduler.runOnce();

        assertEquals(0, results.findAll().stream().filter(r -> r.getCheckedAt().isBefore(clock.instant().minus(Duration.ofDays(30)))).count());
        assertTrue(summary.contains("old results removed"), summary);
    }
}
