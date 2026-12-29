package com.bms.processing.service.discovery;

import com.bms.processing.entity.CaseRecordEntity;
import com.bms.processing.entity.DicomDiscoveryEndpointEntity;
import com.bms.processing.entity.DiscoveredStudyEntity;
import com.bms.processing.model.DiscoveryMethod;
import com.bms.processing.model.PatientStatus;
import com.bms.processing.model.StudyCompleteness;
import com.bms.processing.model.StudyReviewStatus;
import com.bms.processing.repository.CaseRecordRepository;
import com.bms.processing.repository.DicomDiscoveryEndpointRepository;
import com.bms.processing.repository.DiscoveredStudyRepository;
import com.bms.processing.service.discovery.DiscoveryException.Kind;
import com.bms.processing.service.discovery.StudyDiscoveryClient.StudyListing;
import com.bms.processing.service.discovery.StudyDiscoveryService.PollOutcome;
import com.bms.processing.support.MutableClock;
import com.bms.processing.support.SyntheticData;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The polling cycle with scripted archive answers: dedupe, checkpoint, failure handling, fallback, matching. */
@DataJpaTest(properties = "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@RecordApplicationEvents
@Import({StudyDiscoveryService.class, StudyIngestService.class, com.bms.processing.service.AuditEventService.class, StudyDiscoveryServiceTest.Config.class})
class StudyDiscoveryServiceTest {

    @TestConfiguration
    static class Config {
        @Bean
        MutableClock clock() {
            return new MutableClock(Instant.parse("2026-10-01T12:00:00Z"));
        }
    }

    private static final Instant START = Instant.parse("2026-10-01T12:00:00Z");

    @Autowired StudyDiscoveryService discovery;
    @Autowired DicomDiscoveryEndpointRepository endpoints;
    @Autowired DiscoveredStudyRepository studies;
    @Autowired CaseRecordRepository cases;
    @Autowired MutableClock clock;
    @Autowired ApplicationEvents events;

    @MockitoBean QidoRsDiscoveryClient qido;
    @MockitoBean CFindDiscoveryClient cfind;

    private DicomDiscoveryEndpointEntity endpoint;

    @BeforeEach
    void setUp() {
        clock.set(START);
        reset(qido, cfind);
        when(qido.methodName()).thenReturn("QIDO");
        when(cfind.methodName()).thenReturn("CFIND");

        endpoint = new DicomDiscoveryEndpointEntity();
        endpoint.setName("Synthetic archive");
        endpoint.setEnabled(true);
        endpoint.setAutoCreateCases(false); // these tests describe matching only; case creation has its own tests
        endpoint.setMethod(DiscoveryMethod.QIDO_ONLY);
        endpoint.setQidoBaseUrl("http://127.0.0.1:1");
        endpoint.setLookbackDays(2);
        endpoint.setPollIntervalSeconds(300);
        endpoint.setQuietPeriodSeconds(600);
        endpoint.setRequiredStablePolls(2);
        endpoint.setCreatedAt(START);
        endpoint = endpoints.save(endpoint);
    }

    @AfterEach
    void tearDown() {
        studies.deleteAll();
        endpoints.deleteAll();
        cases.deleteAll();
    }

    private static DiscoveredStudyData study(String uid, String patientId, Integer instances) {
        return new DiscoveredStudyData(uid, patientId, null, "TESTPATIENT^SYNTHETIC", LocalDate.of(1980, 1, 1), "F",
                "ACC-" + uid, LocalDate.of(2026, 10, 1), "091500", "MRI BRAIN", "MR", instances == null ? null : 3, instances);
    }

    private PollOutcome poll() throws Exception {
        return discovery.pollEndpoint(endpoint.getId());
    }

    /** The archive returns the given studies for their own study date (today) and nothing for the other days. */
    private void qidoReturns(List<DiscoveredStudyData> list) throws Exception {
        org.mockito.Mockito.doAnswer(invocation -> new StudyListing(
                LocalDate.of(2026, 10, 1).equals(invocation.getArgument(1)) ? list : List.of(), false))
                .when(qido).listStudies(any(), any(), anyInt());
    }

    // ------------------------------------------------------------ dedupe and stabilization

    @Test
    void aStudySeenAgainIsUpdatedNotDuplicated() throws Exception {
        qidoReturns(List.of(study("1.2.3.1", "TEST-1", 100)));

        PollOutcome first = poll();
        assertTrue(first.success());
        // the same study is returned for each of the three days in the window: it must exist once
        assertEquals(1, studies.count());

        clock.advance(Duration.ofMinutes(1));
        poll();
        assertEquals(1, studies.count(), "polling again never duplicates it");
        assertEquals(1, studies.findAll().get(0).getStablePolls() > 0 ? 1 : 0, "it was observed again");
    }

    @Test
    void repeatedPollsOfUnchangedCountsBecomeStableOnlyAfterTheQuietPeriod() throws Exception {
        qidoReturns(List.of(study("1.2.3.1", "TEST-1", 100)));

        poll();
        DiscoveredStudyEntity afterFirst = studies.findAll().get(0);
        assertEquals(StudyCompleteness.STABILIZING, afterFirst.getCompleteness());

        clock.advance(Duration.ofMinutes(5));
        poll();
        clock.advance(Duration.ofMinutes(4));
        poll();
        assertEquals(StudyCompleteness.STABILIZING, studies.findAll().get(0).getCompleteness(),
                "after 9 minutes: two unchanged polls but the 10-minute quiet period has not elapsed");

        clock.advance(Duration.ofMinutes(1));
        poll();
        DiscoveredStudyEntity stable = studies.findAll().get(0);
        assertEquals(StudyCompleteness.STABLE, stable.getCompleteness());
        assertTrue(stable.getCompletenessBasis().contains("not proof"));
    }

    @Test
    void anArchiveWithoutCountsLeavesTheStudyUnverified() throws Exception {
        qidoReturns(List.of(study("1.2.3.1", "TEST-1", null)));

        poll();
        clock.advance(Duration.ofHours(2));
        poll();

        DiscoveredStudyEntity s = studies.findAll().get(0);
        assertEquals(StudyCompleteness.UNVERIFIED, s.getCompleteness());
        assertNull(s.getInstanceCount());
    }

    // ------------------------------------------------------------ window and checkpoint

    @Test
    void theFirstRunLooksBackAndLaterRunsStartOneDayBeforeTheCheckpoint() throws Exception {
        qidoReturns(List.of());

        poll();

        verify(qido).listStudies(any(), eq(LocalDate.of(2026, 9, 29)), anyInt());
        verify(qido).listStudies(any(), eq(LocalDate.of(2026, 9, 30)), anyInt());
        verify(qido).listStudies(any(), eq(LocalDate.of(2026, 10, 1)), anyInt());

        assertEquals(LocalDate.of(2026, 10, 1), endpoints.findById(endpoint.getId()).orElseThrow().getCheckpointDate());

        reset(qido);
        when(qido.methodName()).thenReturn("QIDO");
        qidoReturns(List.of());
        clock.advance(Duration.ofHours(1));

        poll();

        verify(qido, never()).listStudies(any(), eq(LocalDate.of(2026, 9, 29)), anyInt());
        verify(qido, times(1)).listStudies(any(), eq(LocalDate.of(2026, 9, 30)), anyInt());
        verify(qido, times(1)).listStudies(any(), eq(LocalDate.of(2026, 10, 1)), anyInt());
    }

    @Test
    void aTruncatedDayKeepsTheCheckpointBeforeItSoNothingIsSkipped() throws Exception {
        when(qido.listStudies(any(), eq(LocalDate.of(2026, 9, 29)), anyInt())).thenReturn(new StudyListing(List.of(), false));
        when(qido.listStudies(any(), eq(LocalDate.of(2026, 9, 30)), anyInt()))
                .thenReturn(new StudyListing(List.of(study("1.2.3.7", "TEST-7", 50)), true));
        when(qido.listStudies(any(), eq(LocalDate.of(2026, 10, 1)), anyInt())).thenReturn(new StudyListing(List.of(), false));

        PollOutcome outcome = poll();

        assertTrue(outcome.success());
        assertEquals(1, outcome.truncatedDays());
        DicomDiscoveryEndpointEntity saved = endpoints.findById(endpoint.getId()).orElseThrow();
        assertEquals(LocalDate.of(2026, 9, 29), saved.getCheckpointDate(), "the truncated day and everything after it will be listed again");
        assertEquals("TRUNCATED", saved.getLastErrorType());
    }

    // ------------------------------------------------------------ failures, back-off, recovery

    @Test
    void failuresBackOffExponentiallyAreCappedAndRecoverOnSuccess() throws Exception {
        when(qido.listStudies(any(), any(), anyInt())).thenThrow(new DiscoveryException(Kind.UNREACHABLE, "The DICOMweb service could not be reached."));

        PollOutcome first = poll();
        assertFalse(first.success());

        DicomDiscoveryEndpointEntity saved = endpoints.findById(endpoint.getId()).orElseThrow();
        assertEquals(1, saved.getConsecutiveFailures());
        assertEquals("UNREACHABLE", saved.getLastErrorType());
        assertEquals(START.plusSeconds(300), saved.getNextPollAt());
        assertNull(saved.getLastSuccessAt(), "a failure is never recorded as a success");

        for (int i = 0; i < 8; i++) {
            clock.advance(Duration.ofHours(2));
            poll();
        }

        saved = endpoints.findById(endpoint.getId()).orElseThrow();
        assertEquals(9, saved.getConsecutiveFailures());
        assertTrue(Duration.between(clock.instant(), saved.getNextPollAt()).compareTo(Duration.ofHours(1)) <= 0, "back-off is capped at one hour");

        qidoReturns(List.of());
        clock.advance(Duration.ofHours(2));
        PollOutcome recovered = poll();

        assertTrue(recovered.success());
        saved = endpoints.findById(endpoint.getId()).orElseThrow();
        assertEquals(0, saved.getConsecutiveFailures());
        assertNull(saved.getLastErrorType());
        assertEquals(clock.instant().plusSeconds(300), saved.getNextPollAt());
    }

    @Test
    void aFailureMidWindowKeepsTheProgressAlreadyMade() throws Exception {
        when(qido.listStudies(any(), eq(LocalDate.of(2026, 9, 29)), anyInt())).thenReturn(new StudyListing(List.of(), false));
        when(qido.listStudies(any(), eq(LocalDate.of(2026, 9, 30)), anyInt()))
                .thenThrow(new DiscoveryException(Kind.TIMEOUT, "The DICOMweb service did not answer in time."));

        PollOutcome outcome = poll();

        assertFalse(outcome.success());
        assertEquals(LocalDate.of(2026, 9, 29), endpoints.findById(endpoint.getId()).orElseThrow().getCheckpointDate());
        verify(qido, never()).listStudies(any(), eq(LocalDate.of(2026, 10, 1)), anyInt());
    }

    // ------------------------------------------------------------ method fallback

    @Test
    void anUnsupportedQidoServiceFallsBackToCfindForTheRestOfTheCycle() throws Exception {
        endpoint.setMethod(DiscoveryMethod.QIDO_THEN_CFIND);
        endpoint.setDicomConfigId(1L);
        endpoints.save(endpoint);

        when(qido.listStudies(any(), any(), anyInt())).thenThrow(new DiscoveryException(Kind.UNSUPPORTED, "no QIDO"));
        when(cfind.listStudies(any(), any(), anyInt())).thenReturn(new StudyListing(List.of(), false));

        PollOutcome outcome = poll();

        assertTrue(outcome.success());
        verify(qido, times(1)).listStudies(any(), any(), anyInt());
        verify(cfind, times(3)).listStudies(any(), any(), anyInt());
        assertEquals("CFIND", endpoints.findById(endpoint.getId()).orElseThrow().getLastMethodUsed());
    }

    @Test
    void anAuthenticationFailureDoesNotFallBackBecauseAnotherMethodCannotFixCredentials() throws Exception {
        endpoint.setMethod(DiscoveryMethod.QIDO_THEN_CFIND);
        endpoint.setDicomConfigId(1L);
        endpoints.save(endpoint);

        when(qido.listStudies(any(), any(), anyInt())).thenThrow(new DiscoveryException(Kind.AUTH, "rejected"));

        PollOutcome outcome = poll();

        assertFalse(outcome.success());
        verify(cfind, never()).listStudies(any(), any(), anyInt());
        assertEquals("AUTH", endpoints.findById(endpoint.getId()).orElseThrow().getLastErrorType());
    }

    // ------------------------------------------------------------ scheduling rules

    @Test
    void onlyEnabledEndpointsWhoseTimeHasComeAreDue() throws Exception {
        assertEquals(List.of(endpoint.getId()), discovery.dueEndpointIds());

        qidoReturns(List.of());
        poll();
        assertTrue(discovery.dueEndpointIds().isEmpty(), "just polled: not due until the interval has passed");

        clock.advance(Duration.ofSeconds(301));
        assertEquals(List.of(endpoint.getId()), discovery.dueEndpointIds());

        endpoint = endpoints.findById(endpoint.getId()).orElseThrow();
        endpoint.setEnabled(false);
        endpoints.save(endpoint);
        assertTrue(discovery.dueEndpointIds().isEmpty());
        assertFalse(poll().attempted(), "a disabled endpoint is never queried, even on request");
        verify(qido, times(3)).listStudies(any(), any(), anyInt());
    }

    // ------------------------------------------------------------ matching on arrival

    private CaseRecordEntity caseFor(String patientId) {
        CaseRecordEntity record = SyntheticData.adultCase(patientId);
        record.setPatientId(patientId);
        record.setPatientLastName("Testpatient");
        record.setPatientFirstName("Synthetic");
        record.setDateOfBirth(LocalDate.of(1980, 1, 1));
        record.setSex("F");
        record.setPatientStatus(PatientStatus.UPCOMING);
        record.setDateScanned(LocalDate.of(2026, 10, 1));
        return cases.save(record);
    }

    @Test
    void aStudyForAWaitingCaseIsMatchedButTheCaseIsNotTouched() throws Exception {
        CaseRecordEntity record = caseFor("TEST-1");
        qidoReturns(List.of(study("1.2.3.1", "TEST-1", 100)));

        poll();

        DiscoveredStudyEntity s = studies.findAll().get(0);
        assertEquals(StudyReviewStatus.MATCHED, s.getReviewStatus());
        assertEquals(record.getId(), s.getMatchCaseId());

        CaseRecordEntity unchanged = cases.findById(record.getId()).orElseThrow();
        assertEquals(PatientStatus.UPCOMING, unchanged.getPatientStatus(), "discovery never transitions a case");
        assertNull(unchanged.getStudyInstanceUid(), "discovery never links a study");
    }

    @Test
    void aStudyWithNoCaseIsUnmatchedAndLaterMatchedWhenTheCaseIsCreated() throws Exception {
        qidoReturns(List.of(study("1.2.3.1", "TEST-1", 100)));

        poll();
        assertEquals(StudyReviewStatus.UNMATCHED, studies.findAll().get(0).getReviewStatus());

        CaseRecordEntity record = caseFor("TEST-1");
        clock.advance(Duration.ofMinutes(6));
        poll();

        DiscoveredStudyEntity s = studies.findAll().get(0);
        assertEquals(StudyReviewStatus.MATCHED, s.getReviewStatus());
        assertEquals(record.getId(), s.getMatchCaseId());
    }

    @Test
    void aStudyWhoseDemographicsDisagreeIsFlaggedForReviewNotMatched() throws Exception {
        caseFor("TEST-1");
        DiscoveredStudyData differentBirthDate = new DiscoveredStudyData("1.2.3.1", "TEST-1", null, "TESTPATIENT^SYNTHETIC",
                LocalDate.of(1999, 9, 9), "F", null, LocalDate.of(2026, 10, 1), null, null, "MR", 3, 100);
        qidoReturns(List.of(differentBirthDate));

        poll();

        DiscoveredStudyEntity s = studies.findAll().get(0);
        assertEquals(StudyReviewStatus.REVIEW_REQUIRED, s.getReviewStatus());
        assertTrue(s.isDemographicMismatch());
    }

    @Test
    void aPendingDeletionPatientIsNeverACandidate() throws Exception {
        CaseRecordEntity record = caseFor("TEST-1");
        record.setDeletionStatus(CaseRecordEntity.DELETION_PENDING);
        cases.save(record);
        qidoReturns(List.of(study("1.2.3.1", "TEST-1", 100)));

        poll();

        assertEquals(StudyReviewStatus.UNMATCHED, studies.findAll().get(0).getReviewStatus());
    }

    @Test
    void twoStudiesForTheSameAccessionAreFlaggedAsPossibleDuplicates() throws Exception {
        caseFor("TEST-1");
        DiscoveredStudyData a = new DiscoveredStudyData("1.2.3.1", "TEST-1", null, "TESTPATIENT^SYNTHETIC", LocalDate.of(1980, 1, 1),
                "F", "ACC-SAME", LocalDate.of(2026, 10, 1), null, null, "MR", 3, 100);
        DiscoveredStudyData b = new DiscoveredStudyData("1.2.3.2", "TEST-1", null, "TESTPATIENT^SYNTHETIC", LocalDate.of(1980, 1, 1),
                "F", "ACC-SAME", LocalDate.of(2026, 10, 1), null, null, "MR", 3, 100);
        qidoReturns(List.of(a, b));

        poll();
        clock.advance(Duration.ofMinutes(6));
        poll();

        List<DiscoveredStudyEntity> all = studies.findAll();
        assertEquals(2, all.size());
        assertTrue(all.stream().allMatch(DiscoveredStudyEntity::isPossibleDuplicate), "both are flagged once each has seen the other");
        assertTrue(all.stream().noneMatch(s -> s.getReviewStatus() == StudyReviewStatus.MATCHED));
    }

    @Test
    void aStudyStaffAlreadyConfirmedIsNotRematchedButKeepsBeingTracked() throws Exception {
        CaseRecordEntity record = caseFor("TEST-1");
        qidoReturns(List.of(study("1.2.3.1", "TEST-1", 100)));
        poll();

        DiscoveredStudyEntity s = studies.findAll().get(0);
        s.setReviewStatus(StudyReviewStatus.CONFIRMED);
        s.setMatchCaseId(record.getId());
        studies.save(s);

        // the case is then changed so that a re-match would disagree
        record.setPatientId("CHANGED");
        cases.save(record);

        qidoReturns(List.of(study("1.2.3.1", "TEST-1", 130)));
        clock.advance(Duration.ofMinutes(6));
        poll();

        DiscoveredStudyEntity after = studies.findAll().get(0);
        assertEquals(StudyReviewStatus.CONFIRMED, after.getReviewStatus());
        assertEquals(record.getId(), after.getMatchCaseId());
        assertEquals(130, after.getInstanceCount(), "counts are still tracked after confirmation");
    }

    // ------------------------------------------------------------ events carry ids only

    @Test
    void aNewStudyNeedingAttentionPublishesOneEventWithoutPatientData() throws Exception {
        qidoReturns(List.of(study("1.2.3.1", "TEST-1", 100)));

        poll();
        poll();

        List<IncomingStudyEvent> published = events.stream(IncomingStudyEvent.class).toList();
        assertEquals(1, published.stream().filter(e -> e.kind() == IncomingStudyEvent.Kind.UNMATCHED).count(),
                "the same unmatched study does not notify again on every poll");
        assertEquals(studies.findAll().get(0).getId(), published.get(0).studyId());
    }

    // ------------------------------------------------------------ backoff arithmetic

    @Test
    void backoffDoublesAndStopsAtOneHour() {
        assertEquals(Duration.ofSeconds(300), StudyDiscoveryService.backoff(300, 1));
        assertEquals(Duration.ofSeconds(600), StudyDiscoveryService.backoff(300, 2));
        assertEquals(Duration.ofSeconds(1200), StudyDiscoveryService.backoff(300, 3));
        assertEquals(Duration.ofHours(1), StudyDiscoveryService.backoff(300, 6));
        assertEquals(Duration.ofHours(1), StudyDiscoveryService.backoff(300, 40));
        assertEquals(Duration.ofHours(2), StudyDiscoveryService.backoff(7200, 3), "an interval longer than an hour is never shortened or stretched");
    }
}
