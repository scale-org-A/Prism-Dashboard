package com.bms.processing.service.discovery;

import com.bms.processing.config.AccessPolicy;
import com.bms.processing.entity.CaseRecordEntity;
import com.bms.processing.entity.DicomDiscoveryEndpointEntity;
import com.bms.processing.entity.DiscoveredStudyEntity;
import com.bms.processing.model.DiscoveryMethod;
import com.bms.processing.model.IntakeState;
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
import com.bms.processing.service.discovery.IntakeStates.Verification;
import com.bms.processing.service.discovery.UpcomingIntakeService.Item;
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

/**
 * What staff must verify before images are marked received, the gate in the case workflow, creating a case from a study, and
 * the Upcoming overview, all through the real method-security interceptors.
 */
@DataJpaTest(properties = "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({
        IncomingStudyService.class,
        UpcomingIntakeService.class,
        StudyIngestService.class,
        StaffConfirmedTransitionPolicy.class,
        CaseRecordService.class,
        CaseIssueService.class,
        AuditEventService.class,
        CurrentUserService.class,
        AccessPolicy.class,
        IntakeVerificationServiceTest.Config.class
})
@WithMockUser(username = "nurse", roles = "USER")
class IntakeVerificationServiceTest {

    private static final Verification IDENTITY_AND_STUDY = new Verification(true, true, false);
    private static final Verification ALL = new Verification(true, true, true);

    @TestConfiguration
    @EnableMethodSecurity
    static class Config {
        @Bean
        MutableClock clock() {
            return new MutableClock(Instant.parse("2026-10-01T12:00:00Z"));
        }
    }

    @Autowired IncomingStudyService incoming;
    @Autowired UpcomingIntakeService upcoming;
    @Autowired CaseRecordService caseService;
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

    private DiscoveredStudyEntity study(String uid, StudyCompleteness completeness, StudyReviewStatus status, Long caseId) {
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
        s.setMatchCaseId(caseId);
        return studies.save(s);
    }

    private long auditCount(String type) {
        return audits.findAll().stream().filter(a -> type.equals(a.getEventType())).count();
    }

    private Item itemOf(CaseRecordEntity record) {
        return upcoming.overview().items().stream().filter(i -> i.record() != null && i.record().getId().equals(record.getId()))
                .findFirst().orElseThrow();
    }

    // ------------------------------------------------------------ what must be stated

    @Test
    void identityMustBeConfirmedToLinkAStudyAndNothingChangesWithout() {
        CaseRecordEntity record = waitingCase("1");
        DiscoveredStudyEntity s = study("1.2.3.1", StudyCompleteness.STABLE, StudyReviewStatus.MATCHED, record.getId());

        var ex = assertThrows(InvalidWorkflowTransitionException.class,
                () -> incoming.confirmAssociation(s.getId(), record.getId(), null, false, new Verification(false, true, true), null));

        assertTrue(ex.getMessage().contains("patient"));
        assertEquals(StudyReviewStatus.MATCHED, studies.findById(s.getId()).orElseThrow().getReviewStatus());
        assertNull(cases.findById(record.getId()).orElseThrow().getStudyInstanceUid());
    }

    @Test
    void theStudyAssociationMustBeConfirmedToo() {
        CaseRecordEntity record = waitingCase("1");
        DiscoveredStudyEntity s = study("1.2.3.1", StudyCompleteness.STABLE, StudyReviewStatus.MATCHED, record.getId());

        var ex = assertThrows(InvalidWorkflowTransitionException.class,
                () -> incoming.confirmAssociation(s.getId(), record.getId(), null, false, new Verification(true, false, true), null));

        assertTrue(ex.getMessage().contains("study ordered"));
    }

    @Test
    void verifyingIdentityAndStudyRecordsWhoAndWhenButNotCompleteness() {
        CaseRecordEntity record = waitingCase("1");
        DiscoveredStudyEntity s = study("1.2.3.1", StudyCompleteness.STABLE, StudyReviewStatus.MATCHED, record.getId());

        incoming.confirmAssociation(s.getId(), record.getId(), null, false, IDENTITY_AND_STUDY, null);

        DiscoveredStudyEntity after = studies.findById(s.getId()).orElseThrow();
        assertEquals(StudyReviewStatus.CONFIRMED, after.getReviewStatus());
        assertTrue(after.isIdentityVerified());
        assertTrue(after.isAssociationVerified());
        assertFalse(after.isCompletenessVerified(), "completeness is stated separately");
        assertEquals("nurse", after.getVerifiedBy());
        assertNotNull(after.getVerifiedAt());
        assertEquals(IntakeState.AWAITING_VERIFICATION, itemOf(record).state(), "still not ready: completeness is not verified");
    }

    @Test
    void completenessOfASettledStudyCanBeConfirmedLaterAndTheCaseBecomesReady() {
        CaseRecordEntity record = waitingCase("1");
        DiscoveredStudyEntity s = study("1.2.3.1", StudyCompleteness.STABLE, StudyReviewStatus.MATCHED, record.getId());
        incoming.confirmAssociation(s.getId(), record.getId(), null, false, IDENTITY_AND_STUDY, null);

        incoming.confirmCompleteness(s.getId(), null);

        assertTrue(studies.findById(s.getId()).orElseThrow().isCompletenessVerified());
        assertEquals(IntakeState.READY, itemOf(record).state());
        assertEquals(1, auditCount("INCOMING_STUDY_COMPLETENESS_VERIFIED"));
    }

    @Test
    void completenessOfAStudyTheArchiveHasNotShownSettledNeedsAWrittenReason() {
        CaseRecordEntity record = waitingCase("1");
        DiscoveredStudyEntity s = study("1.2.3.1", StudyCompleteness.STABILIZING, StudyReviewStatus.MATCHED, record.getId());
        incoming.confirmAssociation(s.getId(), record.getId(), null, false, IDENTITY_AND_STUDY, null);

        assertThrows(InvalidWorkflowTransitionException.class, () -> incoming.confirmCompleteness(s.getId(), "short"));
        assertFalse(studies.findById(s.getId()).orElseThrow().isCompletenessVerified());

        incoming.confirmCompleteness(s.getId(), "The site confirmed that every series was sent");

        DiscoveredStudyEntity after = studies.findById(s.getId()).orElseThrow();
        assertTrue(after.isCompletenessVerified());
        assertEquals("The site confirmed that every series was sent", after.getVerificationNote());
    }

    @Test
    void anIncompleteStudyCannotHaveItsCompletenessConfirmed() {
        CaseRecordEntity record = waitingCase("1");
        DiscoveredStudyEntity s = study("1.2.3.1", StudyCompleteness.INCOMPLETE, StudyReviewStatus.MATCHED, record.getId());
        incoming.confirmAssociation(s.getId(), record.getId(), null, false, IDENTITY_AND_STUDY, null);

        var ex = assertThrows(InvalidWorkflowTransitionException.class, () -> incoming.confirmCompleteness(s.getId(), "I am sure about this"));

        assertTrue(ex.getMessage().contains("incomplete"));
        assertEquals(IntakeState.PROBLEM, itemOf(record).state());
    }

    @Test
    void completenessCannotBeConfirmedBeforeThePatientAndStudyAre() {
        CaseRecordEntity record = waitingCase("1");
        DiscoveredStudyEntity s = study("1.2.3.1", StudyCompleteness.STABLE, StudyReviewStatus.MATCHED, record.getId());

        assertThrows(InvalidWorkflowTransitionException.class, () -> incoming.confirmCompleteness(s.getId(), null));
    }

    @Test
    void markingAcquiredFromTheStudyNeedsAllThreeConfirmations() {
        CaseRecordEntity record = waitingCase("1");
        DiscoveredStudyEntity s = study("1.2.3.1", StudyCompleteness.STABLE, StudyReviewStatus.MATCHED, record.getId());

        var ex = assertThrows(InvalidWorkflowTransitionException.class,
                () -> incoming.confirmAndMarkAcquired(s.getId(), record.getId(), null, false, null, IDENTITY_AND_STUDY));

        assertTrue(ex.getMessage().contains("Confirm that all images of the study have arrived"),
                "refused for the missing confirmation itself, not only by the later Mark Received gate: " + ex.getMessage());
        assertEquals(PatientStatus.UPCOMING, cases.findById(record.getId()).orElseThrow().getPatientStatus());

        incoming.confirmAndMarkAcquired(s.getId(), record.getId(), null, false, null, ALL);

        assertEquals(PatientStatus.ACQUIRED, cases.findById(record.getId()).orElseThrow().getPatientStatus());
        assertTrue(studies.findById(s.getId()).orElseThrow().isFullyVerified());
    }

    // ------------------------------------------------------------ the Mark Received gate

    @Test
    void aCaseWithAnUnverifiedDiscoveredStudyCannotBeMarkedReceived() {
        CaseRecordEntity record = waitingCase("1");
        study("1.2.3.1", StudyCompleteness.STABLE, StudyReviewStatus.MATCHED, record.getId());

        var ex = assertThrows(InvalidWorkflowTransitionException.class, () -> caseService.markImagesReceived(record));

        assertTrue(ex.getMessage().contains("Verify"));
        assertEquals(PatientStatus.UPCOMING, cases.findById(record.getId()).orElseThrow().getPatientStatus());
        assertEquals(0, auditCount("IMAGES_RECEIVED"));
    }

    @Test
    void aSettledStudyThatNobodyVerifiedStillDoesNotLetTheCaseThrough() {
        CaseRecordEntity record = waitingCase("1");
        study("1.2.3.1", StudyCompleteness.ATTESTED, StudyReviewStatus.MATCHED, record.getId());

        assertThrows(InvalidWorkflowTransitionException.class, () -> caseService.markImagesReceived(record));
    }

    @Test
    void aCaseWithAVerifiedStudyCanBeMarkedReceived() {
        CaseRecordEntity record = waitingCase("1");
        DiscoveredStudyEntity s = study("1.2.3.1", StudyCompleteness.STABLE, StudyReviewStatus.MATCHED, record.getId());
        incoming.confirmAssociation(s.getId(), record.getId(), null, false, ALL, null);

        caseService.markImagesReceived(cases.findById(record.getId()).orElseThrow());

        assertEquals(PatientStatus.ACQUIRED, cases.findById(record.getId()).orElseThrow().getPatientStatus());
    }

    @Test
    void aCaseNoStudyRefersToStillBehavesAsBefore() {
        CaseRecordEntity record = waitingCase("1");

        caseService.markImagesReceived(record);

        assertEquals(PatientStatus.ACQUIRED, cases.findById(record.getId()).orElseThrow().getPatientStatus());
    }

    @Test
    void aDismissedStudyDoesNotBlockTheCase() {
        CaseRecordEntity record = waitingCase("1");
        study("1.2.3.1", StudyCompleteness.STABLE, StudyReviewStatus.DISMISSED, record.getId());

        caseService.markImagesReceived(record);

        assertEquals(PatientStatus.ACQUIRED, cases.findById(record.getId()).orElseThrow().getPatientStatus());
    }

    @Test
    void theGateAlsoCoversTheResolveIssuesRoute() {
        CaseRecordEntity record = waitingCase("1");
        study("1.2.3.1", StudyCompleteness.STABLE, StudyReviewStatus.MATCHED, record.getId());

        assertThrows(InvalidWorkflowTransitionException.class, () -> caseService.resolveIssuesAndMarkImagesReceived(record, "nurse"));
        assertEquals(PatientStatus.UPCOMING, cases.findById(record.getId()).orElseThrow().getPatientStatus());
    }

    // ------------------------------------------------------------ creating a case from a study

    @Test
    void staffCanCreateACaseFromAStudyNoCaseAccountsFor() {
        DiscoveredStudyEntity s = study("1.2.3.1", StudyCompleteness.STABLE, StudyReviewStatus.UNMATCHED, null);

        incoming.createCaseFromStudy(s.getId());

        assertEquals(1, cases.count());
        CaseRecordEntity created = cases.findAll().get(0);
        assertEquals(PatientStatus.UPCOMING, created.getPatientStatus());
        assertEquals("TESTPATIENT", created.getPatientLastName());

        DiscoveredStudyEntity after = studies.findById(s.getId()).orElseThrow();
        assertEquals(created.getId(), after.getCreatedCaseId());
        assertEquals("nurse", after.getCaseCreatedBy());
        assertEquals(StudyReviewStatus.MATCHED, after.getReviewStatus());
        assertFalse(after.isFullyVerified(), "a case made from a study is still unverified");
        assertEquals(1, auditCount("CASE_CREATED_FROM_STUDY"));
    }

    @Test
    void aStudyCanOnlyEverMakeOneCase() {
        DiscoveredStudyEntity s = study("1.2.3.1", StudyCompleteness.STABLE, StudyReviewStatus.UNMATCHED, null);
        incoming.createCaseFromStudy(s.getId());

        var ex = assertThrows(InvalidWorkflowTransitionException.class, () -> incoming.createCaseFromStudy(s.getId()));

        assertTrue(ex.getMessage().contains("already exists"));
        assertEquals(1, cases.count());
    }

    @Test
    void aStudyWithoutEnoughMetadataCannotMakeACase() {
        DiscoveredStudyEntity s = study("1.2.3.1", StudyCompleteness.STABLE, StudyReviewStatus.UNMATCHED, null);
        s.setPatientName(null);
        studies.save(s);

        var ex = assertThrows(InvalidWorkflowTransitionException.class, () -> incoming.createCaseFromStudy(s.getId()));

        assertTrue(ex.getMessage().contains("surname"));
        assertEquals(0, cases.count());
    }

    @Test
    void aDismissedStudyCannotMakeACaseUntilItIsReopened() {
        DiscoveredStudyEntity s = study("1.2.3.1", StudyCompleteness.STABLE, StudyReviewStatus.DISMISSED, null);

        assertThrows(InvalidWorkflowTransitionException.class, () -> incoming.createCaseFromStudy(s.getId()));
    }

    // ------------------------------------------------------------ authorization

    @Test
    @WithMockUser(username = "watcher", roles = "VIEWER")
    void aViewerCannotVerifyOrCreateAnything() {
        CaseRecordEntity record = waitingCase("1");
        DiscoveredStudyEntity s = study("1.2.3.1", StudyCompleteness.STABLE, StudyReviewStatus.MATCHED, record.getId());

        assertThrows(AccessDeniedException.class, () -> incoming.confirmAssociation(s.getId(), record.getId(), null, false, ALL, null));
        assertThrows(AccessDeniedException.class, () -> incoming.confirmCompleteness(s.getId(), null));
        assertThrows(AccessDeniedException.class, () -> incoming.createCaseFromStudy(s.getId()));
        assertThrows(AccessDeniedException.class, () -> caseService.markImagesReceived(record));
    }

    // ------------------------------------------------------------ the Upcoming overview

    @Test
    void everyCaseAndStudyLandsInExactlyOneOfTheFiveStatesAndTheyAreCounted() {
        CaseRecordEntity manual = waitingCase("MAN");

        CaseRecordEntity awaiting = waitingCase("AWT");
        study("1.1.1", StudyCompleteness.STABLE, StudyReviewStatus.MATCHED, awaiting.getId());

        CaseRecordEntity problem = waitingCase("PRB");
        study("1.1.2", StudyCompleteness.INCOMPLETE, StudyReviewStatus.MATCHED, problem.getId());

        CaseRecordEntity ready = waitingCase("RDY");
        DiscoveredStudyEntity r = study("1.1.3", StudyCompleteness.STABLE, StudyReviewStatus.MATCHED, ready.getId());
        incoming.confirmAssociation(r.getId(), ready.getId(), null, false, ALL, null);

        study("1.1.4", StudyCompleteness.STABLE, StudyReviewStatus.REVIEW_REQUIRED, null);
        study("1.1.5", StudyCompleteness.STABLE, StudyReviewStatus.UNMATCHED, null);

        var overview = upcoming.overview();

        assertEquals(IntakeState.AWAITING_IMAGES, itemOf(manual).state());
        assertEquals(IntakeState.AWAITING_VERIFICATION, itemOf(awaiting).state());
        assertEquals(IntakeState.PROBLEM, itemOf(problem).state());
        assertEquals(IntakeState.READY, itemOf(ready).state());
        assertEquals(1L, overview.counts().get(IntakeState.AWAITING_IMAGES));
        assertEquals(1L, overview.counts().get(IntakeState.AWAITING_VERIFICATION));
        assertEquals(2L, overview.counts().get(IntakeState.NEEDS_MATCHING));
        assertEquals(1L, overview.counts().get(IntakeState.PROBLEM));
        assertEquals(1L, overview.counts().get(IntakeState.READY));
        assertEquals(6, overview.items().size(), "four cases and two studies, each once");
    }

    @Test
    void theItemsThatNeedADecisionComeFirst() {
        waitingCase("MAN");
        study("1.1.4", StudyCompleteness.STABLE, StudyReviewStatus.REVIEW_REQUIRED, null);

        List<Item> items = upcoming.overview().items();

        assertEquals(IntakeState.NEEDS_MATCHING, items.get(0).state());
        assertEquals(IntakeState.AWAITING_IMAGES, items.get(items.size() - 1).state());
    }

    @Test
    void aCaseThatLeftUpcomingIsNotListedAndAStudyForADeletedOrCreatedCaseIsNotListedAsNeedingMatching() {
        CaseRecordEntity acquired = waitingCase("ACQ");
        acquired.setPatientStatus(PatientStatus.ACQUIRED);
        cases.save(acquired);
        DiscoveredStudyEntity created = study("1.1.6", StudyCompleteness.STABLE, StudyReviewStatus.UNMATCHED, null);
        created.setCreatedCaseId(99L);
        studies.save(created);

        assertTrue(upcoming.overview().items().isEmpty());
    }

    @Test
    void dismissedStudiesAreListedSeparatelySoTheyCanBeReopened() {
        study("1.1.7", StudyCompleteness.STABLE, StudyReviewStatus.DISMISSED, null);

        var overview = upcoming.overview();

        assertEquals(1, overview.dismissed().size());
        assertTrue(overview.items().isEmpty(), "a dismissed study is not work");
    }

    @Test
    @WithMockUser(username = "watcher", roles = "VIEWER")
    void aViewerCanReadTheOverviewAndAnAccountWithoutARoleCannot() {
        waitingCase("V1");

        assertEquals(1, upcoming.overview().items().size());
    }

    @Test
    @WithMockUser(username = "stranger", roles = "SOMETHING_ELSE")
    void anAccountWithoutAnApplicationRoleCannotReadTheOverview() {
        assertThrows(AccessDeniedException.class, () -> upcoming.overview());
    }

    @Test
    void aStudyOnlyRowReadsItsNameFromTheDicomName() {
        study("1.1.8", StudyCompleteness.STABLE, StudyReviewStatus.UNMATCHED, null);

        Item item = upcoming.overview().items().get(0);

        assertEquals("TESTPATIENT", item.lastName());
        assertEquals("SYNTHETIC", item.firstName());
        assertEquals("TEST-X", item.patientId());
        assertTrue(item.isStudyOnly());
    }
}
