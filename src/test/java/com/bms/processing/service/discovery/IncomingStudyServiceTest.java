package com.bms.processing.service.discovery;

import com.bms.processing.config.AccessPolicy;
import com.bms.processing.entity.CaseRecordEntity;
import com.bms.processing.entity.DicomDiscoveryEndpointEntity;
import com.bms.processing.entity.DiscoveredStudyEntity;
import com.bms.processing.model.DiscoveryMethod;
import com.bms.processing.model.PatientStatus;
import com.bms.processing.model.StudyCompleteness;
import com.bms.processing.model.StudyReviewStatus;
import com.bms.processing.repository.AuditEventRepository;
import com.bms.processing.repository.CaseRecordRepository;
import com.bms.processing.repository.DicomDiscoveryEndpointRepository;
import com.bms.processing.repository.DiscoveredStudyRepository;
import com.bms.processing.service.AuditEventService;
import com.bms.processing.service.CaseIssueService;
import com.bms.processing.service.CaseRecordService;
import com.bms.processing.service.CurrentUserService;
import com.bms.processing.service.InvalidWorkflowTransitionException;
import com.bms.processing.service.NotificationService;
import com.bms.processing.service.discovery.IncomingStudyService.Filter;
import com.bms.processing.service.discovery.IncomingStudyService.Queue;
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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Staff decisions in the Incoming Studies queue, through the real method-security interceptors. */
@DataJpaTest(properties = "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({
        IncomingStudyService.class,
        StudyIngestService.class,
        StaffConfirmedTransitionPolicy.class,
        CaseRecordService.class,
        CaseIssueService.class,
        AuditEventService.class,
        CurrentUserService.class,
        AccessPolicy.class,
        IncomingStudyServiceTest.Config.class
})
class IncomingStudyServiceTest {

    /** Identity and association confirmed; completeness is confirmed only where a test needs it. */
    private static final com.bms.processing.service.discovery.IntakeStates.Verification VERIFIED =
            new com.bms.processing.service.discovery.IntakeStates.Verification(true, true, false);
    private static final com.bms.processing.service.discovery.IntakeStates.Verification ALL_VERIFIED =
            new com.bms.processing.service.discovery.IntakeStates.Verification(true, true, true);

    @TestConfiguration
    @EnableMethodSecurity
    static class Config {
        @Bean
        MutableClock clock() {
            return new MutableClock(Instant.parse("2026-10-01T12:00:00Z"));
        }
    }

    @Autowired IncomingStudyService incoming;
    @Autowired DiscoveredStudyRepository studies;
    @Autowired DicomDiscoveryEndpointRepository endpoints;
    @Autowired CaseRecordRepository cases;
    @Autowired AuditEventRepository audits;
    @Autowired JdbcTemplate jdbc;

    @MockitoBean NotificationService notificationService;

    private DicomDiscoveryEndpointEntity endpoint;

    @BeforeEach
    void setUp() {
        endpoint = new DicomDiscoveryEndpointEntity();
        endpoint.setName("Synthetic archive");
        endpoint.setMethod(DiscoveryMethod.QIDO_ONLY);
        endpoint.setSiteName("Test Site");
        endpoint.setCreatedAt(Instant.parse("2026-10-01T12:00:00Z"));
        endpoint = endpoints.save(endpoint);
    }

    @AfterEach
    void tearDown() {
        jdbc.update("delete from discovered_study");
        jdbc.update("delete from dicom_discovery_endpoint");
        jdbc.update("delete from audit_event");
        jdbc.update("delete from case_issue");
        jdbc.update("delete from case_record");
    }

    // ------------------------------------------------------------ fixtures

    private CaseRecordEntity waitingCase(String suffix) {
        CaseRecordEntity record = SyntheticData.adultCase(suffix);
        record.setPatientStatus(PatientStatus.UPCOMING);
        return cases.save(record);
    }

    private DiscoveredStudyEntity study(String uid, StudyCompleteness completeness, StudyReviewStatus status) {
        DiscoveredStudyEntity s = new DiscoveredStudyEntity();
        s.setEndpointId(endpoint.getId());
        s.setStudyInstanceUid(uid);
        s.setPatientId("TEST-X");
        s.setPatientName("TESTPATIENT^SYNTHETIC");
        s.setAccessionNumber("ACC-" + uid);
        s.setStudyDate(LocalDate.of(2026, 10, 1));
        s.setFirstSeenAt(Instant.parse("2026-10-01T11:00:00Z"));
        s.setLastSeenAt(Instant.parse("2026-10-01T11:30:00Z"));
        s.setLastChangedAt(Instant.parse("2026-10-01T11:00:00Z"));
        s.setInstanceCount(100);
        s.setCompleteness(completeness);
        s.setCompletenessBasis("synthetic");
        s.setReviewStatus(status);
        return studies.save(s);
    }

    private long auditCount(String type) {
        return audits.findAll().stream().filter(a -> type.equals(a.getEventType())).count();
    }

    // ------------------------------------------------------------ confirming an association

    @Test
    @WithMockUser(username = "nurse", roles = "USER")
    void confirmingLinksTheStudyThroughTheExistingRulesAndLeavesTheCaseStatusAlone() {
        CaseRecordEntity record = waitingCase("1");
        DiscoveredStudyEntity s = study("1.2.3.1", StudyCompleteness.STABLE, StudyReviewStatus.MATCHED);

        incoming.confirmAssociation(s.getId(), record.getId(), null, false, VERIFIED, null);

        CaseRecordEntity after = cases.findById(record.getId()).orElseThrow();
        assertEquals("1.2.3.1", after.getStudyInstanceUid());
        assertEquals("ACC-1.2.3.1", after.getAccessionNumber());
        assertTrue(after.getDicomLinked());
        assertEquals(PatientStatus.UPCOMING, after.getPatientStatus(), "linking is not a workflow transition");

        DiscoveredStudyEntity confirmed = studies.findById(s.getId()).orElseThrow();
        assertEquals(StudyReviewStatus.CONFIRMED, confirmed.getReviewStatus());
        assertEquals(record.getId(), confirmed.getMatchCaseId());
        assertEquals("nurse", confirmed.getReviewedBy());
        assertEquals(1, auditCount("INCOMING_STUDY_CONFIRMED"));
    }

    @Test
    @WithMockUser(username = "nurse", roles = "USER")
    void reportedConflictsNeedAWrittenReasonBeforeConfirming() {
        CaseRecordEntity record = waitingCase("1");
        DiscoveredStudyEntity s = study("1.2.3.1", StudyCompleteness.STABLE, StudyReviewStatus.REVIEW_REQUIRED);
        s.setDemographicMismatch(true);
        studies.save(s);

        var ex = assertThrows(InvalidWorkflowTransitionException.class,
                () -> incoming.confirmAssociation(s.getId(), record.getId(), "  ", false, VERIFIED, null));
        assertTrue(ex.getMessage().contains("Record why"));
        assertNull(cases.findById(record.getId()).orElseThrow().getStudyInstanceUid());

        incoming.confirmAssociation(s.getId(), record.getId(), "Verified by phone with the site", false, VERIFIED, null);
        assertEquals("1.2.3.1", cases.findById(record.getId()).orElseThrow().getStudyInstanceUid());
    }

    @Test
    @WithMockUser(username = "nurse", roles = "USER")
    void aCaseAlreadyLinkedToAnotherStudyIsNotRelinkedWithoutAnExplicitReplace() {
        CaseRecordEntity record = waitingCase("1");
        record.setStudyInstanceUid("9.9.9.9");
        record.setDicomLinked(true);
        cases.save(record);
        DiscoveredStudyEntity s = study("1.2.3.1", StudyCompleteness.STABLE, StudyReviewStatus.REVIEW_REQUIRED);

        var refused = assertThrows(InvalidWorkflowTransitionException.class,
                () -> incoming.confirmAssociation(s.getId(), record.getId(), "second study", false, VERIFIED, null));
        assertTrue(refused.getMessage().contains("already linked to a different study"));
        assertEquals("9.9.9.9", cases.findById(record.getId()).orElseThrow().getStudyInstanceUid());

        incoming.confirmAssociation(s.getId(), record.getId(), "Replacing the earlier, wrong study", true, VERIFIED, null);
        assertEquals("1.2.3.1", cases.findById(record.getId()).orElseThrow().getStudyInstanceUid());
    }

    @Test
    @WithMockUser(username = "nurse", roles = "USER")
    void aStudyAlreadyLinkedToAnotherCaseIsRefusedByTheExistingUniqueLinkRule() {
        CaseRecordEntity first = waitingCase("1");
        CaseRecordEntity second = waitingCase("2");
        DiscoveredStudyEntity s = study("1.2.3.1", StudyCompleteness.STABLE, StudyReviewStatus.MATCHED);

        incoming.confirmAssociation(s.getId(), first.getId(), null, false, VERIFIED, null);

        DiscoveredStudyEntity other = study("1.2.3.1b", StudyCompleteness.STABLE, StudyReviewStatus.MATCHED);
        other.setStudyInstanceUid("1.2.3.1"); // same UID reported by a second archive
        other.setEndpointId(endpoints.save(copyEndpoint("Second archive")).getId());
        studies.save(other);

        var ex = assertThrows(InvalidWorkflowTransitionException.class,
                () -> incoming.confirmAssociation(other.getId(), second.getId(), null, false, VERIFIED, null));
        assertTrue(ex.getMessage().contains("already linked to another patient case"));
    }

    private DicomDiscoveryEndpointEntity copyEndpoint(String name) {
        DicomDiscoveryEndpointEntity e = new DicomDiscoveryEndpointEntity();
        e.setName(name);
        e.setMethod(DiscoveryMethod.QIDO_ONLY);
        e.setCreatedAt(Instant.parse("2026-10-01T12:00:00Z"));
        return e;
    }

    @Test
    @WithMockUser(username = "boss", roles = "ADMIN")
    void aPatientPendingDeletionCannotBeLinked() {
        CaseRecordEntity record = waitingCase("1");
        record.setDeletionStatus(CaseRecordEntity.DELETION_PENDING);
        cases.save(record);
        DiscoveredStudyEntity s = study("1.2.3.1", StudyCompleteness.STABLE, StudyReviewStatus.MATCHED);

        var ex = assertThrows(InvalidWorkflowTransitionException.class,
                () -> incoming.confirmAssociation(s.getId(), record.getId(), null, false, VERIFIED, null));

        assertTrue(ex.getMessage().contains("pending deletion"));
        assertEquals(StudyReviewStatus.MATCHED, studies.findById(s.getId()).orElseThrow().getReviewStatus());
    }

    // ------------------------------------------------------------ the staff-confirmed transition

    @Test
    @WithMockUser(username = "nurse", roles = "USER")
    void aSettledStudyMovesTheCaseToAcquiredOnStaffConfirmation() {
        CaseRecordEntity record = waitingCase("1");
        DiscoveredStudyEntity s = study("1.2.3.1", StudyCompleteness.STABLE, StudyReviewStatus.MATCHED);

        incoming.confirmAndMarkAcquired(s.getId(), record.getId(), null, false, null, ALL_VERIFIED);

        CaseRecordEntity after = cases.findById(record.getId()).orElseThrow();
        assertEquals(PatientStatus.ACQUIRED, after.getPatientStatus());
        assertNotNull(after.getImagesReceivedDate());
        assertEquals("1.2.3.1", after.getStudyInstanceUid());
        assertEquals(1, auditCount("INCOMING_STUDY_ACQUIRED"));
    }

    @Test
    @WithMockUser(username = "nurse", roles = "USER")
    void aStudyThatIsNotKnownToBeCompleteNeedsAWrittenReasonAndNothingHalfHappensWithout() {
        CaseRecordEntity record = waitingCase("1");
        DiscoveredStudyEntity s = study("1.2.3.1", StudyCompleteness.STABILIZING, StudyReviewStatus.MATCHED);

        var ex = assertThrows(InvalidWorkflowTransitionException.class,
                () -> incoming.confirmAndMarkAcquired(s.getId(), record.getId(), null, false, "short", ALL_VERIFIED));
        assertTrue(ex.getMessage().contains("not known to be complete"));

        CaseRecordEntity untouched = cases.findById(record.getId()).orElseThrow();
        assertEquals(PatientStatus.UPCOMING, untouched.getPatientStatus());
        assertNull(untouched.getStudyInstanceUid(), "a refused transition leaves no link behind");
        assertEquals(StudyReviewStatus.MATCHED, studies.findById(s.getId()).orElseThrow().getReviewStatus());

        incoming.confirmAndMarkAcquired(s.getId(), record.getId(), null, false, "Site confirmed all series were sent", ALL_VERIFIED);
        assertEquals(PatientStatus.ACQUIRED, cases.findById(record.getId()).orElseThrow().getPatientStatus());
    }

    @Test
    @WithMockUser(username = "nurse", roles = "USER")
    void anIncompleteStudyIsRefusedEvenWithAReasonUntilStaffStateItIsComplete() {
        CaseRecordEntity record = waitingCase("1");
        DiscoveredStudyEntity s = study("1.2.3.1", StudyCompleteness.INCOMPLETE, StudyReviewStatus.MATCHED);

        var ex = assertThrows(InvalidWorkflowTransitionException.class,
                () -> incoming.confirmAndMarkAcquired(s.getId(), record.getId(), null, false, "I really want to proceed now", ALL_VERIFIED));
        assertTrue(ex.getMessage().contains("incomplete"));

        incoming.attestComplete(s.getId(), "Archive restarted; all images re-sent and counted");
        incoming.confirmAndMarkAcquired(s.getId(), record.getId(), null, false, null, ALL_VERIFIED);

        assertEquals(PatientStatus.ACQUIRED, cases.findById(record.getId()).orElseThrow().getPatientStatus());
        assertEquals(1, auditCount("INCOMING_STUDY_COMPLETENESS_ATTESTED"));
    }

    @Test
    @WithMockUser(username = "nurse", roles = "USER")
    void onlyUpcomingOrVerifyingCasesCanBeMarkedAcquiredAndARefusalUndoesTheLink() {
        CaseRecordEntity record = waitingCase("1");
        record.setPatientStatus(PatientStatus.PROCESSING);
        cases.save(record);
        DiscoveredStudyEntity s = study("1.2.3.1", StudyCompleteness.STABLE, StudyReviewStatus.MATCHED);

        var ex = assertThrows(InvalidWorkflowTransitionException.class,
                () -> incoming.confirmAndMarkAcquired(s.getId(), record.getId(), null, false, null, ALL_VERIFIED));

        assertTrue(ex.getMessage().contains("Only Upcoming or Verifying"));
        assertNull(cases.findById(record.getId()).orElseThrow().getStudyInstanceUid());
        assertEquals(StudyReviewStatus.MATCHED, studies.findById(s.getId()).orElseThrow().getReviewStatus());
    }

    // ------------------------------------------------------------ dismissing, reopening, attesting

    @Test
    @WithMockUser(username = "nurse", roles = "USER")
    void dismissingNeedsAReasonAndCanBeReopened() {
        DiscoveredStudyEntity s = study("1.2.3.1", StudyCompleteness.STABLE, StudyReviewStatus.UNMATCHED);

        assertThrows(InvalidWorkflowTransitionException.class, () -> incoming.dismiss(s.getId(), " "));

        incoming.dismiss(s.getId(), "Phantom scan, not a patient");
        DiscoveredStudyEntity dismissed = studies.findById(s.getId()).orElseThrow();
        assertEquals(StudyReviewStatus.DISMISSED, dismissed.getReviewStatus());
        assertEquals("Phantom scan, not a patient", dismissed.getReviewNote());

        var blocked = assertThrows(InvalidWorkflowTransitionException.class,
                () -> incoming.confirmAssociation(s.getId(), waitingCase("1").getId(), null, false, VERIFIED, null));
        assertTrue(blocked.getMessage().contains("dismissed"));

        incoming.reopen(s.getId());
        assertEquals(StudyReviewStatus.UNMATCHED, studies.findById(s.getId()).orElseThrow().getReviewStatus(),
                "reopening matches it again (still no case)");
    }

    @Test
    @WithMockUser(username = "nurse", roles = "USER")
    void aConfirmedStudyCannotBeDismissed() {
        CaseRecordEntity record = waitingCase("1");
        DiscoveredStudyEntity s = study("1.2.3.1", StudyCompleteness.STABLE, StudyReviewStatus.MATCHED);
        incoming.confirmAssociation(s.getId(), record.getId(), null, false, VERIFIED, null);

        assertThrows(InvalidWorkflowTransitionException.class, () -> incoming.dismiss(s.getId(), "not needed any more"));
    }

    @Test
    @WithMockUser(username = "nurse", roles = "USER")
    void markingIncompleteIsRecordedWithThePersonAndReason() {
        DiscoveredStudyEntity s = study("1.2.3.1", StudyCompleteness.STABLE, StudyReviewStatus.MATCHED);

        incoming.markIncomplete(s.getId(), "Series 4 is missing from the archive");

        DiscoveredStudyEntity after = studies.findById(s.getId()).orElseThrow();
        assertEquals(StudyCompleteness.INCOMPLETE, after.getCompleteness());
        assertEquals("nurse", after.getCompletenessSetBy());
        assertTrue(after.getCompletenessBasis().contains("Series 4"));
    }

    // ------------------------------------------------------------ authorization

    @Test
    @WithMockUser(username = "viewer", roles = "VIEWER")
    void viewersCanReadTheQueueButCannotDecideAnything() {
        DiscoveredStudyEntity s = study("1.2.3.1", StudyCompleteness.STABLE, StudyReviewStatus.MATCHED);
        CaseRecordEntity record = waitingCase("1");

        assertEquals(1, incoming.find(Filter.of(Queue.OPEN)).size());
        assertNotNull(incoming.counts());

        assertThrows(AccessDeniedException.class, () -> incoming.confirmAssociation(s.getId(), record.getId(), null, false, VERIFIED, null));
        assertThrows(AccessDeniedException.class, () -> incoming.confirmAndMarkAcquired(s.getId(), record.getId(), null, false, null, ALL_VERIFIED));
        assertThrows(AccessDeniedException.class, () -> incoming.dismiss(s.getId(), "no longer relevant"));
        assertThrows(AccessDeniedException.class, () -> incoming.attestComplete(s.getId(), "all images arrived"));
        assertThrows(AccessDeniedException.class, () -> incoming.markIncomplete(s.getId(), "images are missing"));
        assertThrows(AccessDeniedException.class, () -> incoming.reopen(s.getId()));
        assertThrows(AccessDeniedException.class, () -> incoming.rematch(s.getId()));
    }

    @Test
    @WithMockUser(username = "nobody", roles = "NOBODY")
    void accountsWithoutAnApplicationRoleSeeNothing() {
        assertThrows(AccessDeniedException.class, () -> incoming.find(Filter.of(Queue.OPEN)));
        assertThrows(AccessDeniedException.class, () -> incoming.counts());
        assertThrows(AccessDeniedException.class, () -> incoming.get(1L));
    }

    @Test
    @WithMockUser(username = "sys", roles = "SYSTEM_ADMIN")
    void aSystemAdministratorAloneDoesNotGetPatientBoundWork() {
        assertThrows(AccessDeniedException.class, () -> incoming.find(Filter.of(Queue.OPEN)),
                "SYSTEM_ADMIN is not a clinical role; it must be combined with USER or ADMIN to work the queue");
    }

    // ------------------------------------------------------------ queues

    @Test
    @WithMockUser(username = "nurse", roles = "USER")
    void eachQueueSelectsItsOwnStudiesAndFiltersCombine() {
        DiscoveredStudyEntity matched = study("1.1", StudyCompleteness.STABLE, StudyReviewStatus.MATCHED);
        study("1.2", StudyCompleteness.STABLE, StudyReviewStatus.UNMATCHED);
        DiscoveredStudyEntity dup = study("1.3", StudyCompleteness.STABLE, StudyReviewStatus.REVIEW_REQUIRED);
        dup.setPossibleDuplicate(true);
        studies.save(dup);
        DiscoveredStudyEntity mismatch = study("1.4", StudyCompleteness.STABLE, StudyReviewStatus.REVIEW_REQUIRED);
        mismatch.setDemographicMismatch(true);
        studies.save(mismatch);
        DiscoveredStudyEntity conflict = study("1.5", StudyCompleteness.STABLE, StudyReviewStatus.REVIEW_REQUIRED);
        conflict.setIdentifierConflict(true);
        studies.save(conflict);
        study("1.6", StudyCompleteness.INCOMPLETE, StudyReviewStatus.MATCHED);
        study("1.7", StudyCompleteness.INCOMPLETE, StudyReviewStatus.CONFIRMED);
        study("1.8", StudyCompleteness.INCOMPLETE, StudyReviewStatus.DISMISSED);
        study("1.9", StudyCompleteness.STABLE, StudyReviewStatus.DISMISSED);

        assertEquals(7, incoming.find(Filter.of(Queue.OPEN)).stream().filter(s -> s.getReviewStatus() != StudyReviewStatus.CONFIRMED).count() + 1,
                "open = everything not confirmed or dismissed");
        assertEquals(6, incoming.find(Filter.of(Queue.OPEN)).size());
        assertEquals(2, incoming.find(Filter.of(Queue.MATCHED)).size());
        assertEquals(1, incoming.find(Filter.of(Queue.UNMATCHED)).size());
        assertEquals(List.of("1.3"), incoming.find(Filter.of(Queue.POSSIBLE_DUPLICATES)).stream().map(DiscoveredStudyEntity::getStudyInstanceUid).toList());
        assertEquals(2, incoming.find(Filter.of(Queue.DEMOGRAPHIC_MISMATCHES)).size(), "demographic mismatch and identifier conflict");
        assertEquals(3, incoming.find(Filter.of(Queue.REVIEW_REQUIRED)).size());
        assertEquals(2, incoming.find(Filter.of(Queue.INCOMPLETE_TRANSFERS)).size(), "incomplete matters even after confirmation, never after dismissal");
        assertEquals(1, incoming.find(Filter.of(Queue.CONFIRMED)).size());
        assertEquals(2, incoming.find(Filter.of(Queue.DISMISSED)).size());

        assertEquals(1, incoming.find(new Filter(Queue.OPEN, endpoint.getId(), "test site", null, null, "ACC-1.1")).size(),
                "site, endpoint and text filters combine");
        assertEquals(0, incoming.find(new Filter(Queue.OPEN, null, "Another Site", null, null, null)).size());
        assertEquals(0, incoming.find(new Filter(Queue.OPEN, null, null, LocalDate.of(2026, 11, 1), null, null)).size());
        assertEquals(6, incoming.find(new Filter(Queue.OPEN, null, null, LocalDate.of(2026, 10, 1), LocalDate.of(2026, 10, 1), null)).size());

        assertEquals(matched.getId(), incoming.find(new Filter(Queue.MATCHED, null, null, null, null, "acc-1.1")).get(0).getId());
        assertFalse(incoming.counts().isEmpty());
        assertEquals(6L, incoming.counts().get(Queue.OPEN));
    }
}
