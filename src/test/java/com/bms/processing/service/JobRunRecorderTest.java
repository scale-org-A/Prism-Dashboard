package com.bms.processing.service;

import com.bms.processing.entity.ScheduledJobRunEntity;
import com.bms.processing.repository.ScheduledJobRunRepository;
import com.bms.processing.support.MutableClock;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DataJpaTest(properties = "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({JobRunRecorder.class, JobRunRecorderTest.Config.class})
class JobRunRecorderTest {

    @TestConfiguration
    static class Config {
        @Bean
        MutableClock clock() {
            return new MutableClock(Instant.parse("2026-10-01T12:00:00Z"));
        }
    }

    @Autowired JobRunRecorder recorder;
    @Autowired ScheduledJobRunRepository repository;
    @Autowired MutableClock clock;

    @AfterEach
    void tearDown() {
        repository.deleteAll();
    }

    @Test
    void aSuccessfulRunIsRecordedWithItsSummary() {
        var outcome = recorder.run("demo", () -> {
            clock.advance(Duration.ofMillis(250));
            return "2 endpoints polled";
        });

        assertEquals(JobRunRecorder.Outcome.SUCCESS, outcome);

        ScheduledJobRunEntity run = recorder.lastRun("demo").orElseThrow();
        assertEquals(ScheduledJobRunEntity.Status.SUCCESS, run.getStatus());
        assertEquals("2 endpoints polled", run.getDetail());
        assertEquals(250L, run.getDurationMs());
        assertNotNull(run.getFinishedAt());
        assertTrue(recorder.lastSuccess("demo").isPresent());
    }

    @Test
    void aFailingJobIsRecordedByExceptionTypeOnlyAndNeverEscapes() {
        var outcome = recorder.run("boom", () -> {
            throw new IllegalStateException("patient 12345 could not be read");
        });

        assertEquals(JobRunRecorder.Outcome.FAILED, outcome);

        ScheduledJobRunEntity run = recorder.lastRun("boom").orElseThrow();
        assertEquals(ScheduledJobRunEntity.Status.FAILED, run.getStatus());
        assertEquals("java.lang.IllegalStateException", run.getErrorType());
        assertFalse(String.valueOf(run.getDetail()).contains("12345"), "the message may carry identifiers and is not stored");
        assertTrue(recorder.lastSuccess("boom").isEmpty(), "a failure is not a success");
    }

    @Test
    void aJobThatIsStillRunningIsNotStartedASecondTime() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicReference<JobRunRecorder.Outcome> first = new AtomicReference<>();

        Thread worker = new Thread(() -> first.set(recorder.run("slow", () -> {
            started.countDown();
            release.await(5, TimeUnit.SECONDS);
            return null;
        })));
        worker.start();

        assertTrue(started.await(5, TimeUnit.SECONDS));

        assertEquals(JobRunRecorder.Outcome.SKIPPED_ALREADY_RUNNING, recorder.run("slow", () -> "should not run"));

        release.countDown();
        worker.join(5000);

        assertEquals(JobRunRecorder.Outcome.SUCCESS, first.get());
        assertEquals(1, repository.count(), "the skipped tick wrote nothing");

        // and the job can run again afterwards
        assertEquals(JobRunRecorder.Outcome.SUCCESS, recorder.run("slow", () -> null));
    }

    @Test
    void expectationsAreAvailableToTheHealthModel() {
        recorder.expect("demo", Duration.ofMinutes(5));

        assertEquals(Duration.ofMinutes(5), recorder.expectations().get("demo"));
    }

    @Test
    void oldRunsArePruned() {
        recorder.run("demo", () -> null);
        clock.advance(Duration.ofDays(20));
        recorder.run("demo", () -> null);

        assertEquals(1, recorder.prune(Duration.ofDays(14)));
        assertEquals(1, repository.count());
    }
}
