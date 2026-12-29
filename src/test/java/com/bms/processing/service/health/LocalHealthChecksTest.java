package com.bms.processing.service.health;

import com.bms.processing.entity.EmailOutboxEntity;
import com.bms.processing.entity.HealthComponentEntity;
import com.bms.processing.entity.ScheduledJobRunEntity;
import com.bms.processing.model.EmailOutboxStatus;
import com.bms.processing.model.HealthCriticality;
import com.bms.processing.model.HealthKind;
import com.bms.processing.model.HealthStatus;
import com.bms.processing.repository.EmailOutboxRepository;
import com.bms.processing.service.JobRunRecorder;
import com.bms.processing.service.health.HealthCheck.Outcome;
import com.bms.processing.support.MutableClock;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static com.bms.processing.service.health.HealthFixtures.T0;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** The checks that only look at this application's own surroundings. */
class LocalHealthChecksTest {

    private static HealthComponentEntity component(String key, HealthKind kind) {
        return HealthFixtures.component(key, kind, true, HealthCriticality.CRITICAL, "Core", null);
    }

    // ------------------------------------------------------------ database

    @Test
    void theDatabaseIsHealthyWhenItAnswersAQuery() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForObject("select 1", Integer.class)).thenReturn(1);

        Outcome outcome = new LocalHealthChecks.Database(jdbc).check(component("database", HealthKind.DATABASE));

        assertEquals(HealthStatus.HEALTHY, outcome.status());
    }

    @Test
    void aDatabaseThatAnswersWronglyIsDown() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForObject("select 1", Integer.class)).thenReturn(7);

        assertEquals(HealthStatus.DOWN, new LocalHealthChecks.Database(jdbc).check(component("database", HealthKind.DATABASE)).status());
    }

    @Test
    void aDatabaseThatThrowsLetsTheRunnerTurnItIntoDown() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForObject("select 1", Integer.class)).thenThrow(new IllegalStateException("connection refused to db.internal"));

        assertThrows(IllegalStateException.class, () -> new LocalHealthChecks.Database(jdbc).check(component("database", HealthKind.DATABASE)));
    }

    // ------------------------------------------------------------ file storage

    @Test
    void aWritableFolderWithEnoughSpaceIsHealthy(@TempDir Path dir) throws Exception {
        Outcome outcome = new LocalHealthChecks.FileStorage(dir.toString(), 0, 0).check(component("storage", HealthKind.FILE_STORAGE));

        assertEquals(HealthStatus.HEALTHY, outcome.status());
        assertTrue(outcome.message().contains("MB free"));
    }

    @Test
    void aMissingFolderOrAFileInsteadOfAFolderIsDown(@TempDir Path dir) throws Exception {
        Path file = Files.createFile(dir.resolve("not-a-folder"));

        assertEquals(HealthStatus.DOWN, new LocalHealthChecks.FileStorage(dir.resolve("missing").toString(), 0, 0)
                .check(component("storage", HealthKind.FILE_STORAGE)).status());
        assertEquals(HealthStatus.DOWN, new LocalHealthChecks.FileStorage(file.toString(), 0, 0)
                .check(component("storage", HealthKind.FILE_STORAGE)).status());
    }

    @Test
    void lowFreeSpaceDegradesAndAlmostNoneIsDown(@TempDir Path dir) throws Exception {
        long petabyteInMb = 1_000_000_000L;

        assertEquals(HealthStatus.DEGRADED, new LocalHealthChecks.FileStorage(dir.toString(), petabyteInMb, 0)
                .check(component("storage", HealthKind.FILE_STORAGE)).status());
        assertEquals(HealthStatus.DOWN, new LocalHealthChecks.FileStorage(dir.toString(), petabyteInMb, petabyteInMb)
                .check(component("storage", HealthKind.FILE_STORAGE)).status());
    }

    @Test
    void theStorageCheckWritesNothing(@TempDir Path dir) throws Exception {
        new LocalHealthChecks.FileStorage(dir.toString(), 0, 0).check(component("storage", HealthKind.FILE_STORAGE));

        try (var files = Files.list(dir)) {
            assertEquals(0, files.count(), "a health check must not leave files in the patient file store");
        }
    }

    // ------------------------------------------------------------ email queue

    private static EmailOutboxEntity waiting(MutableClock clock, Duration age) {
        EmailOutboxEntity e = new EmailOutboxEntity();
        e.setNextAttemptAt(clock.instant().minus(age));

        return e;
    }

    private static LocalHealthChecks.EmailOutbox outbox(EmailOutboxRepository repo, MutableClock clock) {
        return new LocalHealthChecks.EmailOutbox(repo, clock);
    }

    @Test
    void anEmptyOrMovingQueueIsHealthy() {
        MutableClock clock = new MutableClock(T0);
        EmailOutboxRepository repo = mock(EmailOutboxRepository.class);
        when(repo.findByStatusOrderByNextAttemptAtAsc(any(), any())).thenReturn(List.of());

        assertEquals(HealthStatus.HEALTHY, outbox(repo, clock).check(component("outbox", HealthKind.EMAIL_OUTBOX)).status());

        when(repo.findByStatusOrderByNextAttemptAtAsc(any(), any())).thenReturn(List.of(waiting(clock, Duration.ofMinutes(5))));

        assertEquals(HealthStatus.HEALTHY, outbox(repo, clock).check(component("outbox", HealthKind.EMAIL_OUTBOX)).status(), "a short wait is normal");
    }

    @Test
    void failedEmailsDegradeTheQueue() {
        MutableClock clock = new MutableClock(T0);
        EmailOutboxRepository repo = mock(EmailOutboxRepository.class);
        when(repo.countByStatus(EmailOutboxStatus.FAILED)).thenReturn(1L);
        when(repo.findByStatusOrderByNextAttemptAtAsc(any(), any())).thenReturn(List.of());

        Outcome one = outbox(repo, clock).check(component("outbox", HealthKind.EMAIL_OUTBOX));

        assertEquals(HealthStatus.DEGRADED, one.status());
        assertEquals("1 email could not be delivered and need attention.", one.message());

        when(repo.countByStatus(EmailOutboxStatus.FAILED)).thenReturn(3L);
        assertTrue(outbox(repo, clock).check(component("outbox", HealthKind.EMAIL_OUTBOX)).message().startsWith("3 emails"));
    }

    @Test
    void emailsThatWaitTooLongDegradeAndThenDownTheQueueAndDownBeatsFailed() {
        MutableClock clock = new MutableClock(T0);
        EmailOutboxRepository repo = mock(EmailOutboxRepository.class);
        when(repo.countByStatus(EmailOutboxStatus.FAILED)).thenReturn(2L);

        when(repo.findByStatusOrderByNextAttemptAtAsc(any(), any())).thenReturn(List.of(waiting(clock, Duration.ofMinutes(31))));
        assertEquals(HealthStatus.DEGRADED, outbox(repo, clock).check(component("outbox", HealthKind.EMAIL_OUTBOX)).status());

        when(repo.findByStatusOrderByNextAttemptAtAsc(any(), any())).thenReturn(List.of(waiting(clock, Duration.ofHours(3))));
        Outcome down = outbox(repo, clock).check(component("outbox", HealthKind.EMAIL_OUTBOX));

        assertEquals(HealthStatus.DOWN, down.status());
        assertTrue(down.message().contains("3 hours"));
    }

    // ------------------------------------------------------------ scheduled jobs

    private static ScheduledJobRunEntity run(ScheduledJobRunEntity.Status status, Duration agoFinished, String errorType) {
        ScheduledJobRunEntity r = new ScheduledJobRunEntity();
        r.setJobName("j");
        r.setStatus(status);
        r.setErrorType(errorType);
        r.setStartedAt(T0.minus(agoFinished));
        r.setFinishedAt(T0.minus(agoFinished));

        return r;
    }

    private static LocalHealthChecks.ScheduledJob jobCheck(JobRunRecorder recorder) {
        return new LocalHealthChecks.ScheduledJob(recorder, new MutableClock(T0));
    }

    @Test
    void aJobThatIsNoLongerRegisteredOrHasNeverRunIsUnknown() {
        JobRunRecorder recorder = mock(JobRunRecorder.class);
        when(recorder.expectations()).thenReturn(Map.of());

        assertEquals(HealthStatus.UNKNOWN, jobCheck(recorder).check(component("job:j", HealthKind.SCHEDULED_JOB)).status());

        when(recorder.expectations()).thenReturn(Map.of("j", Duration.ofMinutes(5)));
        when(recorder.lastRun("j")).thenReturn(Optional.empty());

        Outcome neverRan = jobCheck(recorder).check(component("job:j", HealthKind.SCHEDULED_JOB));
        assertEquals(HealthStatus.UNKNOWN, neverRan.status(), "no record is not a healthy record");
    }

    @Test
    void aJobThatSucceededRecentlyIsHealthyAndOneThatIsOverdueIsDegraded() {
        JobRunRecorder recorder = mock(JobRunRecorder.class);
        when(recorder.expectations()).thenReturn(Map.of("j", Duration.ofMinutes(5)));

        ScheduledJobRunEntity fresh = run(ScheduledJobRunEntity.Status.SUCCESS, Duration.ofMinutes(10), null);
        when(recorder.lastRun("j")).thenReturn(Optional.of(fresh));
        when(recorder.lastSuccess("j")).thenReturn(Optional.of(fresh));
        assertEquals(HealthStatus.HEALTHY, jobCheck(recorder).check(component("job:j", HealthKind.SCHEDULED_JOB)).status(), "10 minutes is within three 5-minute intervals");

        ScheduledJobRunEntity old = run(ScheduledJobRunEntity.Status.SUCCESS, Duration.ofMinutes(16), null);
        when(recorder.lastRun("j")).thenReturn(Optional.of(old));
        when(recorder.lastSuccess("j")).thenReturn(Optional.of(old));
        Outcome overdue = jobCheck(recorder).check(component("job:j", HealthKind.SCHEDULED_JOB));

        assertEquals(HealthStatus.DEGRADED, overdue.status());
        assertTrue(overdue.message().startsWith("Overdue"));
    }

    @Test
    void aJobWhoseLastRunFailedIsDegradedWithTheErrorTypeOnly() {
        JobRunRecorder recorder = mock(JobRunRecorder.class);
        when(recorder.expectations()).thenReturn(Map.of("j", Duration.ofMinutes(5)));
        when(recorder.lastRun("j")).thenReturn(Optional.of(run(ScheduledJobRunEntity.Status.FAILED, Duration.ofMinutes(1), "java.net.ConnectException")));

        Outcome outcome = jobCheck(recorder).check(component("job:j", HealthKind.SCHEDULED_JOB));

        assertEquals(HealthStatus.DEGRADED, outcome.status());
        assertTrue(outcome.message().contains("java.net.ConnectException"));
    }

    @Test
    void aJobThatRanButNeverSucceededIsDegraded() {
        JobRunRecorder recorder = mock(JobRunRecorder.class);
        when(recorder.expectations()).thenReturn(Map.of("j", Duration.ofMinutes(5)));
        when(recorder.lastRun("j")).thenReturn(Optional.of(run(ScheduledJobRunEntity.Status.RUNNING, Duration.ofMinutes(1), null)));
        when(recorder.lastSuccess("j")).thenReturn(Optional.empty());

        assertEquals(HealthStatus.DEGRADED, jobCheck(recorder).check(component("job:j", HealthKind.SCHEDULED_JOB)).status());
    }

    // ------------------------------------------------------------ application

    @Test
    void theApplicationCheckReportsMemoryAndUptime() {
        Outcome outcome = new LocalHealthChecks.Application().check(component("application", HealthKind.APPLICATION));

        assertTrue(outcome.status() == HealthStatus.HEALTHY || outcome.status() == HealthStatus.DEGRADED);
        assertTrue(outcome.message().contains("Memory"));
    }

    @Test
    void durationsAreWrittenInWords() {
        assertEquals("less than a minute", LocalHealthChecks.since(Duration.ofSeconds(20)));
        assertEquals("5 minutes", LocalHealthChecks.since(Duration.ofMinutes(5)));
        assertEquals("3 hours", LocalHealthChecks.since(Duration.ofHours(3)));
        assertEquals("2 days", LocalHealthChecks.since(Duration.ofDays(2)));
    }
}
