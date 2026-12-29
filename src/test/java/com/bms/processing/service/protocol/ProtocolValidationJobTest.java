package com.bms.processing.service.protocol;

import com.bms.processing.entity.DiscoveredStudyEntity;
import com.bms.processing.entity.ProtocolRuleEntity;
import com.bms.processing.model.StudyCompleteness;
import com.bms.processing.model.StudyReviewStatus;
import com.bms.processing.repository.DiscoveredStudyRepository;
import com.bms.processing.repository.ProtocolRuleRepository;
import com.bms.processing.service.JobRunRecorder;
import com.bms.processing.service.protocol.ProtocolValidationJob.Counts;
import com.bms.processing.service.protocol.ProtocolValidationService.Outcome;
import com.bms.processing.service.protocol.ProtocolValidationService.OutcomeStatus;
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
import java.time.Instant;
import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The background job's bounds: what it looks at, how much it asks an archive, and how it backs off. */
@DataJpaTest(properties = "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({ProtocolValidationJob.class, JobRunRecorder.class, ProtocolValidationJobTest.Config.class})
class ProtocolValidationJobTest {

    private static final Instant T0 = Instant.parse("2026-10-01T12:00:00Z");

    @TestConfiguration
    static class Config {
        @Bean
        MutableClock clock() {
            return new MutableClock(T0);
        }
    }

    @Autowired ProtocolValidationJob job;
    @Autowired DiscoveredStudyRepository studies;
    @Autowired ProtocolRuleRepository rules;
    @Autowired JobRunRecorder recorder;
    @Autowired MutableClock clock;
    @Autowired JdbcTemplate jdbc;
    @MockitoBean ProtocolValidationService service;

    @BeforeEach
    void setUp() {
        clock.set(T0);
        ProtocolRuleEntity rule = new ProtocolRuleEntity();
        rule.setName("Any");
        rule.setCreatedAt(T0);
        rule.setUpdatedAt(T0);
        rules.save(rule);
    }

    @AfterEach
    void tearDown() {
        jdbc.update("delete from discovered_study");
        jdbc.update("delete from protocol_rule");
        jdbc.update("delete from scheduled_job_run");
        Mockito.reset(service);
    }

    private DiscoveredStudyEntity study(String uid, StudyCompleteness completeness, int minutesAgo) {
        DiscoveredStudyEntity s = new DiscoveredStudyEntity();
        s.setEndpointId(1L);
        s.setStudyInstanceUid(uid);
        s.setStudyDate(LocalDate.of(2026, 10, 1));
        s.setFirstSeenAt(T0.minus(Duration.ofHours(5)));
        s.setLastSeenAt(T0.minus(Duration.ofHours(4)));
        s.setLastChangedAt(T0.minus(Duration.ofMinutes(minutesAgo)));
        s.setCompleteness(completeness);
        s.setCompletenessBasis("synthetic");
        s.setReviewStatus(StudyReviewStatus.DISCOVERED);

        return studies.save(s);
    }

    private static Outcome outcome(OutcomeStatus status) {
        return new Outcome(status, status.name(), null);
    }

    private void everyStudyIs(OutcomeStatus status) {
        when(service.validateStudy(anyLong(), anyString(), anyBoolean(), anyBoolean())).thenReturn(outcome(status));
    }

    @Test
    void withNoEnabledRuleNothingIsLookedAtAndNoArchiveIsAsked() {
        jdbc.update("update protocol_rule set enabled = false");
        study("1.1", StudyCompleteness.STABLE, 10);

        assertEquals(new Counts(0, 0, 0), job.runOnce());

        verify(service, never()).validateStudy(anyLong(), anyString(), anyBoolean(), anyBoolean());
    }

    @Test
    void onlySettledStudiesAreHandedToTheValidator() {
        DiscoveredStudyEntity stable = study("1.1", StudyCompleteness.STABLE, 10);
        DiscoveredStudyEntity attested = study("1.2", StudyCompleteness.ATTESTED, 20);
        study("1.3", StudyCompleteness.STABILIZING, 30);
        study("1.4", StudyCompleteness.INCOMPLETE, 40);
        study("1.5", StudyCompleteness.UNVERIFIED, 50);
        everyStudyIs(OutcomeStatus.UNCHANGED);

        Counts counts = job.runOnce();

        assertEquals(2, counts.examined());
        verify(service).validateStudy(eq(stable.getId()), eq(ProtocolValidationService.ACTOR), eq(false), eq(true));
        verify(service).validateStudy(eq(attested.getId()), eq(ProtocolValidationService.ACTOR), eq(false), eq(true));
        verify(service, times(2)).validateStudy(anyLong(), anyString(), anyBoolean(), anyBoolean());
    }

    @Test
    void theJobRunsAsTheSystemAndAsksOnlyForWhatIsNeeded() {
        DiscoveredStudyEntity s = study("1.1", StudyCompleteness.STABLE, 10);
        when(service.validateStudy(anyLong(), anyString(), anyBoolean(), anyBoolean())).thenAnswer(call -> {
            var auth = org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
            assertEquals("SYSTEM", auth.getName());

            return outcome(OutcomeStatus.UNCHANGED);
        });

        job.runOnce();

        verify(service).validateStudy(eq(s.getId()), anyString(), eq(false), eq(true));
    }

    @Test
    void noMoreThanTheCapOfStudiesIsSentToAnArchiveInOneRun() {
        for (int i = 0; i < ProtocolValidationJob.MAX_ARCHIVE_CALLS + 10; i++) {
            study("1." + i, StudyCompleteness.STABLE, i + 1);
        }

        everyStudyIs(OutcomeStatus.VALIDATED);

        Counts first = job.runOnce();

        assertEquals(ProtocolValidationJob.MAX_ARCHIVE_CALLS, first.validated());
        assertEquals(ProtocolValidationJob.MAX_ARCHIVE_CALLS, first.examined());
    }

    @Test
    void studiesThatNeedNoArchiveCallDoNotUseUpTheCap() {
        for (int i = 0; i < ProtocolValidationJob.MAX_ARCHIVE_CALLS + 10; i++) {
            study("1." + i, StudyCompleteness.STABLE, i + 1);
        }

        everyStudyIs(OutcomeStatus.UNCHANGED);

        assertEquals(ProtocolValidationJob.MAX_ARCHIVE_CALLS + 10, job.runOnce().examined());
    }

    @Test
    void aStudyTheArchiveCouldNotAnswerForIsLeftAloneForAGrowingTime() {
        DiscoveredStudyEntity s = study("1.1", StudyCompleteness.STABLE, 10);
        everyStudyIs(OutcomeStatus.ARCHIVE_ERROR);

        assertEquals(1, job.runOnce().archiveErrors());
        assertEquals(0, job.runOnce().examined(), "waiting out the first delay");

        clock.set(T0.plus(Duration.ofMinutes(4)));
        assertEquals(0, job.runOnce().examined());

        clock.set(T0.plus(Duration.ofMinutes(5)));
        assertEquals(1, job.runOnce().archiveErrors(), "tried again after five minutes");

        clock.set(T0.plus(Duration.ofMinutes(5 + 9)));
        assertEquals(0, job.runOnce().examined(), "the second delay is ten minutes");

        clock.set(T0.plus(Duration.ofMinutes(5 + 10)));
        everyStudyIs(OutcomeStatus.VALIDATED);
        assertEquals(1, job.runOnce().validated());
        assertEquals(1, job.runOnce().examined(), "success clears the delay");

        verify(service, times(4)).validateStudy(eq(s.getId()), anyString(), anyBoolean(), anyBoolean());
    }

    @Test
    void theDelayGrowsToAnHourAndNoFurther() {
        assertEquals(Duration.ofMinutes(5), ProtocolValidationJob.backoff(1));
        assertEquals(Duration.ofMinutes(10), ProtocolValidationJob.backoff(2));
        assertEquals(Duration.ofMinutes(20), ProtocolValidationJob.backoff(3));
        assertEquals(Duration.ofMinutes(40), ProtocolValidationJob.backoff(4));
        assertEquals(Duration.ofHours(1), ProtocolValidationJob.backoff(5));
        assertEquals(Duration.ofHours(1), ProtocolValidationJob.backoff(500));
    }

    @Test
    void aRunWithArchiveErrorsIsRecordedAsAFailureAndACleanOneAsASuccess() {
        study("1.1", StudyCompleteness.STABLE, 10);
        everyStudyIs(OutcomeStatus.ARCHIVE_ERROR);

        job.run();

        var failed = recorder.lastRun(ProtocolValidationJob.JOB_NAME).orElseThrow();
        assertTrue(failed.getDetail().contains("could not be fetched"), failed.getDetail());
        assertEquals(java.util.Optional.empty(), recorder.lastSuccess(ProtocolValidationJob.JOB_NAME));

        clock.set(T0.plus(Duration.ofHours(2)));
        everyStudyIs(OutcomeStatus.UNCHANGED);
        job.run();

        assertTrue(recorder.lastSuccess(ProtocolValidationJob.JOB_NAME).isPresent());
    }
}
