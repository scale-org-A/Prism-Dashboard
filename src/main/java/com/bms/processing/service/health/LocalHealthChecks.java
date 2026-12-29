package com.bms.processing.service.health;

import com.bms.processing.entity.HealthComponentEntity;
import com.bms.processing.entity.ScheduledJobRunEntity;
import com.bms.processing.model.EmailOutboxStatus;
import com.bms.processing.model.HealthKind;
import com.bms.processing.repository.EmailOutboxRepository;
import com.bms.processing.service.JobRunRecorder;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

/**
 * The checks that only look at this application's own surroundings: its database, its disk, its queue, its jobs and its
 * memory. They contact no other system, so they are monitored from the start.
 */
final class LocalHealthChecks {

    private LocalHealthChecks() {
    }

    static String since(Duration age) {
        if (age.toMinutes() < 1) {
            return "less than a minute";
        }

        if (age.toHours() < 1) {
            return age.toMinutes() + " minutes";
        }

        if (age.toDays() < 1) {
            return age.toHours() + " hours";
        }

        return age.toDays() + " days";
    }

    // ------------------------------------------------------------------ database

    @Component
    static class Database implements HealthCheck {
        static final long SLOW_MS = 1_000;

        private final JdbcTemplate jdbc;

        Database(JdbcTemplate jdbc) {
            this.jdbc = jdbc;
        }

        @Override
        public HealthKind kind() {
            return HealthKind.DATABASE;
        }

        @Override
        public Outcome check(HealthComponentEntity component) {
            long start = System.nanoTime();
            Integer one = jdbc.queryForObject("select 1", Integer.class);
            long ms = (System.nanoTime() - start) / 1_000_000;

            if (one == null || one != 1) {
                return Outcome.down("The database answered, but not correctly.");
            }

            return ms > SLOW_MS ? Outcome.degraded("The database is answering slowly (" + ms + " ms).") : Outcome.healthy("Answers queries.");
        }
    }

    // ------------------------------------------------------------------ file storage

    @Component
    static class FileStorage implements HealthCheck {
        private final Path root;
        private final long warnBytes;
        private final long downBytes;

        FileStorage(
                @Value("${prism.files.storage-path}") String storagePath,
                @Value("${prism.health.storage.warn-free-mb:5120}") long warnFreeMb,
                @Value("${prism.health.storage.down-free-mb:512}") long downFreeMb
        ) {
            this.root = Path.of(storagePath).toAbsolutePath().normalize();
            this.warnBytes = warnFreeMb * 1024 * 1024;
            this.downBytes = downFreeMb * 1024 * 1024;
        }

        @Override
        public HealthKind kind() {
            return HealthKind.FILE_STORAGE;
        }

        @Override
        public Outcome check(HealthComponentEntity component) throws IOException {
            if (!Files.isDirectory(root)) {
                return Outcome.down("The storage folder does not exist.");
            }

            if (!Files.isWritable(root)) {
                return Outcome.down("The storage folder is not writable.");
            }

            long free = Files.getFileStore(root).getUsableSpace();
            long freeMb = free / (1024 * 1024);

            if (free < downBytes) {
                return Outcome.down("Almost no free space is left (" + freeMb + " MB).");
            }

            if (free < warnBytes) {
                return Outcome.degraded("Free space is running low (" + freeMb + " MB).");
            }

            return Outcome.healthy("Writable, " + freeMb + " MB free.");
        }
    }

    // ------------------------------------------------------------------ email queue

    @Component
    static class EmailOutbox implements HealthCheck {
        static final Duration WARN_AFTER = Duration.ofMinutes(30);
        static final Duration DOWN_AFTER = Duration.ofHours(2);

        private final EmailOutboxRepository outbox;
        private final Clock clock;

        EmailOutbox(EmailOutboxRepository outbox, Clock clock) {
            this.outbox = outbox;
            this.clock = clock;
        }

        @Override
        public HealthKind kind() {
            return HealthKind.EMAIL_OUTBOX;
        }

        @Override
        public Outcome check(HealthComponentEntity component) {
            long failed = outbox.countByStatus(EmailOutboxStatus.FAILED);
            Optional<Instant> oldestDue = outbox.findByStatusOrderByNextAttemptAtAsc(EmailOutboxStatus.PENDING, PageRequest.of(0, 1))
                    .stream().findFirst().map(e -> e.getNextAttemptAt());
            Duration waiting = oldestDue.map(t -> Duration.between(t, clock.instant())).orElse(Duration.ZERO);

            if (waiting.compareTo(DOWN_AFTER) > 0) {
                return Outcome.down("Emails are not being sent: the oldest has waited " + since(waiting) + ".");
            }

            if (waiting.compareTo(WARN_AFTER) > 0) {
                return Outcome.degraded("Emails are waiting longer than expected (" + since(waiting) + ").");
            }

            if (failed > 0) {
                return Outcome.degraded(failed + (failed == 1 ? " email" : " emails") + " could not be delivered and need attention.");
            }

            return Outcome.healthy("The queue is moving.");
        }
    }

    // ------------------------------------------------------------------ scheduled jobs

    @Component
    static class ScheduledJob implements HealthCheck {
        static final int OVERDUE_INTERVALS = 3;

        private final JobRunRecorder recorder;
        private final Clock clock;

        ScheduledJob(JobRunRecorder recorder, Clock clock) {
            this.recorder = recorder;
            this.clock = clock;
        }

        @Override
        public HealthKind kind() {
            return HealthKind.SCHEDULED_JOB;
        }

        @Override
        public Outcome check(HealthComponentEntity component) {
            String name = component.getComponentKey().substring("job:".length());
            Duration interval = recorder.expectations().get(name);

            if (interval == null) {
                return Outcome.unknown("This job is no longer registered.");
            }

            Optional<ScheduledJobRunEntity> last = recorder.lastRun(name);

            if (last.isEmpty()) {
                return Outcome.unknown("The job has not run yet.");
            }

            if (last.get().getStatus() == ScheduledJobRunEntity.Status.FAILED) {
                String type = last.get().getErrorType() == null ? "an error" : last.get().getErrorType();

                return Outcome.degraded("The last run failed (" + type + ").");
            }

            Optional<ScheduledJobRunEntity> success = recorder.lastSuccess(name);

            if (success.isEmpty() || success.get().getFinishedAt() == null) {
                return Outcome.degraded("The job has not completed successfully yet.");
            }

            Duration age = Duration.between(success.get().getFinishedAt(), clock.instant());

            return age.compareTo(interval.multipliedBy(OVERDUE_INTERVALS)) > 0
                    ? Outcome.degraded("Overdue: the last success was " + since(age) + " ago.")
                    : Outcome.healthy("Last success " + since(age) + " ago.");
        }
    }

    // ------------------------------------------------------------------ the application itself

    @Component
    static class Application implements HealthCheck {
        static final int WARN_PERCENT = 90;

        @Override
        public HealthKind kind() {
            return HealthKind.APPLICATION;
        }

        @Override
        public Outcome check(HealthComponentEntity component) {
            Runtime runtime = Runtime.getRuntime();
            long max = runtime.maxMemory();
            long used = runtime.totalMemory() - runtime.freeMemory();
            int percent = max <= 0 ? 0 : (int) (used * 100 / max);
            Duration uptime = Duration.ofMillis(ManagementFactory.getRuntimeMXBean().getUptime());

            return percent >= WARN_PERCENT
                    ? Outcome.degraded("Memory is almost full (" + percent + "% of the maximum is used).")
                    : Outcome.healthy("Memory " + percent + "% used, running for " + since(uptime) + ".");
        }
    }
}
