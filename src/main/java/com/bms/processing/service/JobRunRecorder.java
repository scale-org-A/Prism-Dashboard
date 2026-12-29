package com.bms.processing.service;

import com.bms.processing.entity.ScheduledJobRunEntity;
import com.bms.processing.repository.ScheduledJobRunRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Wraps every scheduled task so the system can answer "did it run, when, and did it fail?". The health model
 * reads these rows; a job that has never run reports UNKNOWN, never healthy.
 *
 * A job body never throws out of {@link #run}: a failing job is recorded and logged by exception type only
 * (messages can carry identifiers), and the scheduler thread survives. Overlapping runs of one job inside this
 * JVM are skipped, so a slow archive cannot cause polls to pile up.
 */
@Component
public class JobRunRecorder {

    private static final Logger log = LoggerFactory.getLogger(JobRunRecorder.class);

    /** A job body returns a short PHI-free summary, or null. */
    @FunctionalInterface
    public interface JobBody {
        String execute() throws Exception;
    }

    /**
     * Thrown by a job body that ran but did not achieve its purpose (for example an archive that could not be
     * reached). Its message is stored as the run detail, so it must contain no identifiers or patient data.
     */
    public static class JobFailure extends Exception {
        public JobFailure(String safeDetail) {
            super(safeDetail);
        }
    }

    public enum Outcome {
        SUCCESS, FAILED, SKIPPED_ALREADY_RUNNING
    }

    private final ScheduledJobRunRepository repository;
    private final Clock clock;
    private final Set<String> running = ConcurrentHashMap.newKeySet();
    private final Map<String, Duration> expectedIntervals = new ConcurrentHashMap<>();

    public JobRunRecorder(ScheduledJobRunRepository repository, Clock clock) {
        this.repository = repository;
        this.clock = clock;
    }

    /** Declares how often a job should run so that "overdue" can be detected. Idempotent. */
    public void expect(String jobName, Duration interval) {
        expectedIntervals.put(jobName, interval);
    }

    public Map<String, Duration> expectations() {
        return Map.copyOf(expectedIntervals);
    }

    public Outcome run(String jobName, JobBody body) {
        if (!running.add(jobName)) {
            log.debug("Job {} is still running; skipping this tick", jobName);
            return Outcome.SKIPPED_ALREADY_RUNNING;
        }

        ScheduledJobRunEntity run = new ScheduledJobRunEntity();
        Instant started = clock.instant();

        try {
            run.setJobName(jobName);
            run.setStartedAt(started);
            run = repository.save(run);
        } catch (RuntimeException ex) {
            // Bookkeeping must never stop the work itself; the run is simply not recorded.
            log.warn("Could not record start of job {}: {}", jobName, ex.getClass().getSimpleName());
            run = null;
        }

        try {
            String detail = body.execute();

            finish(run, started, ScheduledJobRunEntity.Status.SUCCESS, null, detail);

            return Outcome.SUCCESS;
        } catch (Exception ex) {
            log.warn("Job {} failed: {}", jobName, ex.getClass().getSimpleName());

            finish(run, started, ScheduledJobRunEntity.Status.FAILED, ex.getClass().getName(),
                    ex instanceof JobFailure ? ex.getMessage() : null);

            return Outcome.FAILED;
        } finally {
            running.remove(jobName);
        }
    }

    private void finish(
            ScheduledJobRunEntity run,
            Instant started,
            ScheduledJobRunEntity.Status status,
            String errorType,
            String detail
    ) {
        if (run == null) {
            return;
        }

        try {
            Instant finished = clock.instant();

            run.setFinishedAt(finished);
            run.setStatus(status);
            run.setErrorType(errorType == null ? null : truncate(errorType, 200));
            run.setDetail(detail == null ? null : truncate(detail, 500));
            run.setDurationMs(Duration.between(started, finished).toMillis());

            repository.save(run);
        } catch (RuntimeException ex) {
            log.warn("Could not record end of job {}: {}", run.getJobName(), ex.getClass().getSimpleName());
        }
    }

    public Optional<ScheduledJobRunEntity> lastRun(String jobName) {
        return repository.findFirstByJobNameOrderByStartedAtDesc(jobName);
    }

    public Optional<ScheduledJobRunEntity> lastSuccess(String jobName) {
        return repository.findFirstByJobNameAndStatusOrderByStartedAtDesc(jobName, ScheduledJobRunEntity.Status.SUCCESS);
    }

    @Transactional
    public int prune(Duration keep) {
        return repository.deleteOlderThan(clock.instant().minus(keep));
    }

    private static String truncate(String value, int max) {
        return value.length() <= max ? value : value.substring(0, max);
    }
}
