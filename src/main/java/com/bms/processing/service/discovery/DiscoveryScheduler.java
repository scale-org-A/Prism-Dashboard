package com.bms.processing.service.discovery;

import com.bms.processing.service.JobRunRecorder;
import com.bms.processing.service.discovery.StudyDiscoveryService.PollOutcome;
import jakarta.annotation.PostConstruct;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Wakes up regularly and polls every enabled endpoint that is due. Each endpoint keeps its own interval, so a tick is
 * cheap when nothing is due. One failing endpoint never prevents the others from being polled.
 *
 * {@code prism.discovery.enabled=false} switches the whole feature off (endpoints are also disabled individually
 * and are created disabled).
 */
@Component
public class DiscoveryScheduler {

    public static final String JOB_NAME = "discovery-scheduler";

    private final StudyDiscoveryService discovery;
    private final JobRunRecorder recorder;
    private final boolean enabled;
    private final long tickSeconds;
    private final String transitionMode;

    public DiscoveryScheduler(
            StudyDiscoveryService discovery,
            JobRunRecorder recorder,
            @Value("${prism.discovery.enabled:true}") boolean enabled,
            @Value("${prism.discovery.tick-seconds:30}") long tickSeconds,
            @Value("${prism.discovery.transition-mode:STAFF_CONFIRMED}") String transitionMode
    ) {
        this.discovery = discovery;
        this.recorder = recorder;
        this.enabled = enabled;
        this.tickSeconds = Math.max(5, tickSeconds);
        this.transitionMode = transitionMode;
    }

    @PostConstruct
    void start() {
        // Only staff-confirmed transitions exist. Refuse a value that implies automation rather than ignore it silently.
        if (!"STAFF_CONFIRMED".equals(transitionMode)) {
            throw new IllegalStateException("prism.discovery.transition-mode must be STAFF_CONFIRMED: "
                    + "automatic Upcoming -> Acquired transitions are not implemented.");
        }

        recorder.expect(JOB_NAME, Duration.ofSeconds(tickSeconds));
    }

    @Scheduled(fixedDelayString = "${prism.discovery.tick-seconds:30}", initialDelayString = "${prism.discovery.tick-seconds:30}", timeUnit = TimeUnit.SECONDS)
    public void tick() {
        if (!enabled) {
            return;
        }

        recorder.run(JOB_NAME, () -> {
            List<Long> due = discovery.dueEndpointIds();
            int polled = 0;
            int failed = 0;

            for (Long id : due) {
                PollOutcome[] outcome = new PollOutcome[1];

                recorder.run("discovery-poll:" + id, () -> {
                    outcome[0] = discovery.pollEndpoint(id);

                    if (outcome[0].attempted() && !outcome[0].success()) {
                        throw new JobRunRecorder.JobFailure(outcome[0].message());
                    }

                    return outcome[0].message();
                });

                if (outcome[0] != null && outcome[0].attempted()) {
                    polled++;

                    if (!outcome[0].success()) {
                        failed++;
                    }
                }
            }

            return due.isEmpty() ? "nothing due" : polled + " polled, " + failed + " failed";
        });
    }
}
