package com.bms.processing.service.intake;

import com.bms.processing.service.JobRunRecorder;
import jakarta.annotation.PostConstruct;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.concurrent.TimeUnit;

/**
 * 10202026 Runs {@link IntakeRelayProcessor} on a short cycle. While the relay is off a run does nothing. Recorded like every other job, so a
 * relay whose job stopped shows up in System Health as a job that did not run.
 */
@Component
public class IntakeRelayJob {

    public static final String JOB_NAME = "intake-relay";

    private final IntakeRelayProcessor processor;
    private final JobRunRecorder recorder;
    private final long intervalSeconds;

    public IntakeRelayJob(IntakeRelayProcessor processor, JobRunRecorder recorder, @Value("${prism.intake.relay.job-seconds:15}") long intervalSeconds) {
        this.processor = processor;
        this.recorder = recorder;
        this.intervalSeconds = Math.max(5, intervalSeconds);
    }

    @PostConstruct
    void register() {
        recorder.expect(JOB_NAME, Duration.ofSeconds(intervalSeconds));
    }

    @Scheduled(fixedDelayString = "${prism.intake.relay.job-seconds:15}", initialDelayString = "30", timeUnit = TimeUnit.SECONDS)
    public void run() {
        recorder.run(JOB_NAME, () -> processor.runOnce().toString());
    }
}
