package com.bms.processing.service.health;

import com.bms.processing.service.JobRunRecorder;
import com.bms.processing.service.health.HealthMonitorService.Round;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.TimeUnit;

/**
 * Keeps the list of components current, runs the checks that are due, and prunes old results (at most hourly). A problem
 * found is a result, not a failure of this job; the job fails only if it could not do its own work.
 */
@Component
public class HealthScheduler {

    public static final String JOB_NAME = "health-checks";
    private static final Logger log = LoggerFactory.getLogger(HealthScheduler.class);

    private final HealthComponentRegistry registry;
    private final HealthMonitorService monitor;
    private final JobRunRecorder recorder;
    private final Clock clock;
    private final Duration retention;
    private Instant lastPrune = Instant.EPOCH;

    public HealthScheduler(
            HealthComponentRegistry registry,
            HealthMonitorService monitor,
            JobRunRecorder recorder,
            Clock clock,
            @Value("${prism.health.retention-days:30}") long retentionDays
    ) {
        this.registry = registry;
        this.monitor = monitor;
        this.recorder = recorder;
        this.clock = clock;
        this.retention = Duration.ofDays(Math.max(1, retentionDays));
    }

    @PostConstruct
    void register() {
        recorder.expect(JOB_NAME, Duration.ofMinutes(1));
    }

    /** The components exist as soon as the application is up, so the page is not empty until the first scheduled run. */
    @EventListener(ApplicationReadyEvent.class)
    void onReady() {
        try {
            registry.sync();
        } catch (RuntimeException ex) {
            log.warn("Health components could not be registered: {}", ex.getClass().getSimpleName());
        }
    }

    // 10162026 The timing is configurable so a browser test that counts results is not raced by this job.
    @Scheduled(fixedDelayString = "${prism.health.scheduler-interval-seconds:30}",
            initialDelayString = "${prism.health.scheduler-initial-delay-seconds:45}", timeUnit = TimeUnit.SECONDS)
    public void run() {
        recorder.run(JOB_NAME, this::runOnce);
    }

    String runOnce() {
        registry.sync();
        Round round = monitor.runDue();
        Instant now = clock.instant();
        String pruned = "";

        if (Duration.between(lastPrune, now).compareTo(Duration.ofHours(1)) >= 0) {
            int removed = monitor.prune(retention);
            lastPrune = now;
            pruned = removed > 0 ? ", " + removed + " old results removed" : "";
        }

        return round.checked() + " checked, " + round.problems() + " with problems" + pruned;
    }
}
