package com.bms.processing.service.discovery;

import com.bms.processing.entity.AuditEventEntity;
import com.bms.processing.entity.CaseRecordEntity;
import com.bms.processing.entity.DicomDiscoveryEndpointEntity;
import com.bms.processing.entity.DiscoveredStudyEntity;
import com.bms.processing.model.DiscoveryMethod;
import com.bms.processing.model.PatientStatus;
import com.bms.processing.model.StudyReviewStatus;
import com.bms.processing.repository.AuditEventRepository;
import com.bms.processing.repository.CaseRecordRepository;
import com.bms.processing.repository.DicomDiscoveryEndpointRepository;
import com.bms.processing.repository.DiscoveredStudyRepository;
import com.bms.processing.service.AuditEventService;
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
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Studies PACS discovery finds that no case accounts for become Upcoming cases, once; everything else stays with staff.
 * Synthetic studies only: no archive is contacted.
 */
@DataJpaTest(properties = "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({StudyIngestService.class, AuditEventService.class, StudyAutoCreationTest.Config.class})
class StudyAutoCreationTest {

    @TestConfiguration
    static class Config {
        @Bean
        MutableClock clock() {
            return new MutableClock(Instant.parse("2026-10-01T12:00:00Z"));
        }
    }

    private static final Instant NOW = Instant.parse("2026-10-01T12:00:00Z");

    @Autowired StudyIngestService ingest;
    @Autowired DiscoveredStudyRepository studies;
    @Autowired DicomDiscoveryEndpointRepository endpoints;
    @Autowired CaseRecordRepository cases;
    @Autowired AuditEventRepository audit;

    private DicomDiscoveryEndpointEntity endpoint;

    @BeforeEach
    void setUp() {
        endpoint = new DicomDiscoveryEndpointEntity();
        endpoint.setName("Synthetic archive");
        endpoint.setMethod(DiscoveryMethod.QIDO_ONLY);
        endpoint.setSiteName("Test Site");
        endpoint.setCreatedAt(NOW);
        endpoint.setAutoCreateCases(true);
        endpoint = endpoints.save(endpoint);
    }

    @AfterEach
    void tearDown() {
        audit.deleteAll();
        studies.deleteAll();
        cases.deleteAll();
        endpoints.deleteAll();
    }

    private static DiscoveredStudyData study(String uid, String patientId, String name, String accession) {
        return new DiscoveredStudyData(uid, patientId, null, name, LocalDate.of(1975, 3, 4), "F", accession,
                LocalDate.of(2026, 10, 1), null, "Brain", "MR", 3, 100);
    }

    private DiscoveredStudyEntity stored(String uid) {
        return studies.findByEndpointIdAndStudyInstanceUid(endpoint.getId(), uid).orElseThrow();
    }

    private List<AuditEventEntity> auditOf(String type) {
        return audit.findAll().stream().filter(a -> type.equals(a.getEventType())).toList();
    }

    // ------------------------------------------------------------ creation

    @Test
    void aStudyNoCaseAccountsForBecomesOneUpcomingCaseMatchedToThatStudy() {
        ingest.ingest(endpoint, List.of(study("1.2.3.1", "TEST-A1", "TESTPATIENT^SYNTHETIC", "ACC-A1")), NOW);

        assertEquals(1, cases.count());
        CaseRecordEntity created = cases.findAll().get(0);
        assertEquals(PatientStatus.UPCOMING, created.getPatientStatus(), "never Acquired by the poller");
        assertEquals("TESTPATIENT", created.getPatientLastName());
        assertEquals("TEST-A1", created.getPatientId());
        assertEquals("Test Site", created.getSiteName());

        DiscoveredStudyEntity s = stored("1.2.3.1");
        assertEquals(StudyReviewStatus.MATCHED, s.getReviewStatus(), "a candidate, not a confirmation");
        assertEquals(created.getId(), s.getMatchCaseId());
        assertEquals(created.getId(), s.getCreatedCaseId());
        assertEquals("SYSTEM", s.getCaseCreatedBy());
        assertTrue(s.isCaseAutoCreateBlocked());
        assertFalse(s.isIdentityVerified() || s.isAssociationVerified() || s.isCompletenessVerified(), "nothing is verified yet");
    }

    @Test
    void repeatedPollingNeverCreatesASecondCase() {
        List<DiscoveredStudyData> data = List.of(study("1.2.3.2", "TEST-A2", "TESTPATIENT^SYNTHETIC", "ACC-A2"));

        for (int poll = 0; poll < 6; poll++) {
            ingest.ingest(endpoint, data, NOW.plusSeconds(poll * 300L));
        }

        assertEquals(1, cases.count());
        assertEquals(1, studies.count());
        assertEquals(1, auditOf("CASE_AUTO_CREATED").size(), "one creation, one record");
        assertEquals(StudyReviewStatus.MATCHED, stored("1.2.3.2").getReviewStatus(), "later polls keep it matched to the case they made");
    }

    @Test
    void aStudyWithOnlyAnAccessionNumberStaysMatchedAfterLaterPolls() {
        // a thin match (accession, name and birth date only) must not drop below the automatic threshold on the next poll
        List<DiscoveredStudyData> data = List.of(study("1.2.3.3", null, "TESTPATIENT^SYNTHETIC", "ACC-A3"));

        ingest.ingest(endpoint, data, NOW);
        ingest.ingest(endpoint, data, NOW.plusSeconds(300));
        ingest.ingest(endpoint, data, NOW.plusSeconds(600));

        assertEquals(1, cases.count());
        assertEquals(StudyReviewStatus.MATCHED, stored("1.2.3.3").getReviewStatus());
    }

    // ------------------------------------------------------------ every reason not to create

    @Test
    void anEndpointNotSetToCreateCasesLeavesTheStudyForStaff() {
        endpoint.setAutoCreateCases(false);
        endpoint = endpoints.save(endpoint);

        ingest.ingest(endpoint, List.of(study("1.2.3.4", "TEST-B1", "TESTPATIENT^SYNTHETIC", "ACC-B1")), NOW);

        assertEquals(0, cases.count());
        assertEquals(StudyReviewStatus.UNMATCHED, stored("1.2.3.4").getReviewStatus());
        assertNull(stored("1.2.3.4").getCreatedCaseId());
    }

    @Test
    void aStudyWithoutASurnameOrWithoutAnyIdentifierIsNotTurnedIntoACase() {
        ingest.ingest(endpoint, List.of(
                study("1.2.3.5", "TEST-B2", null, "ACC-B2"),
                study("1.2.3.6", null, "TESTPATIENT^SYNTHETIC", null),
                study("1.2.3.7", "TEST-B3", "^SYNTHETIC", null)), NOW);

        assertEquals(0, cases.count());

        for (String uid : List.of("1.2.3.5", "1.2.3.6", "1.2.3.7")) {
            assertEquals(StudyReviewStatus.UNMATCHED, stored(uid).getReviewStatus(), uid);
        }
    }

    @Test
    void anExistingCaseSharingAnyIdentifierMeansAPersonDecidesEvenIfTheMatchIsWeak() {
        // same patient ID, but everything else differs: not a confident match, and not a certain stranger either
        CaseRecordEntity other = SyntheticData.adultCase("W1");
        other.setPatientId("TEST-W1");
        other.setPatientLastName("Different");
        other.setDateOfBirth(LocalDate.of(1950, 5, 5));
        other.setPatientStatus(PatientStatus.UPCOMING);
        cases.save(other);

        ingest.ingest(endpoint, List.of(study("1.2.3.8", "TEST-W1", "TESTPATIENT^SYNTHETIC", "ACC-W1")), NOW);

        assertEquals(1, cases.count(), "no second record for the same patient ID");
        assertNull(stored("1.2.3.8").getCreatedCaseId());
        assertNotNull(stored("1.2.3.8").getReviewStatus());
        assertTrue(stored("1.2.3.8").getReviewStatus() == StudyReviewStatus.REVIEW_REQUIRED
                || stored("1.2.3.8").getReviewStatus() == StudyReviewStatus.UNMATCHED, "left for staff: " + stored("1.2.3.8").getReviewStatus());
    }

    @Test
    void aCaseThatSharesOnlyASurnameAndBirthDateIsTooWeakToMatchButStillStopsAutomaticCreation() {
        // no patient ID on the study, so the case is found by surname and birth date; that alone scores below the review
        // threshold, so the matcher calls the study UNMATCHED. It may still be the same person, so no second record is made.
        CaseRecordEntity samePerson = SyntheticData.adultCase("WK1");
        samePerson.setPatientId("TEST-OTHER-MRN");
        samePerson.setPatientLastName("TESTPATIENT");
        samePerson.setPatientFirstName("DIFFERENT");
        samePerson.setDateOfBirth(LocalDate.of(1975, 3, 4));
        samePerson.setDateScanned(LocalDate.of(2020, 1, 1));
        samePerson.setPatientStatus(PatientStatus.UPCOMING);
        cases.save(samePerson);

        ingest.ingest(endpoint, List.of(study("1.2.3.18", null, "TESTPATIENT^SYNTHETIC", "ACC-WK1")), NOW);

        assertEquals(StudyReviewStatus.UNMATCHED, stored("1.2.3.18").getReviewStatus(), "too weak for the matcher to suggest the case");
        assertEquals(1, cases.count(), "yet no second record is created for a person who may already be known");
        assertNull(stored("1.2.3.18").getCreatedCaseId());
    }

    @Test
    void severalPlausibleCasesSendTheStudyToNeedsMatchingAndCreateNothing() {
        for (String suffix : List.of("M1", "M2")) {
            CaseRecordEntity c = SyntheticData.adultCase(suffix);
            c.setPatientId("TEST-M");
            c.setPatientLastName("TESTPATIENT");
            c.setPatientFirstName("SYNTHETIC");
            c.setDateOfBirth(LocalDate.of(1975, 3, 4));
            c.setPatientStatus(PatientStatus.UPCOMING);
            cases.save(c);
        }

        ingest.ingest(endpoint, List.of(study("1.2.3.9", "TEST-M", "TESTPATIENT^SYNTHETIC", "ACC-M")), NOW);

        assertEquals(2, cases.count());
        assertEquals(StudyReviewStatus.REVIEW_REQUIRED, stored("1.2.3.9").getReviewStatus());
        assertNull(stored("1.2.3.9").getCreatedCaseId());
    }

    @Test
    void aPatientPendingDeletionWithTheSameIdBlocksCreation() {
        CaseRecordEntity pending = SyntheticData.adultCase("D1");
        pending.setPatientId("TEST-D1");
        pending.setDeletionStatus(CaseRecordEntity.DELETION_PENDING);
        pending.setPatientStatus(PatientStatus.UPCOMING);
        cases.save(pending);

        ingest.ingest(endpoint, List.of(study("1.2.3.10", "TEST-D1", "TESTPATIENT^SYNTHETIC", "ACC-D1")), NOW);

        assertEquals(1, cases.count(), "the person must not get a second record while the first can still be restored");
        assertNull(stored("1.2.3.10").getCreatedCaseId());
    }

    // ------------------------------------------------------------ deletion

    @Test
    void aPermanentlyDeletedPatientIsNotRecreatedByTheNextPoll() {
        List<DiscoveredStudyData> data = List.of(study("1.2.3.11", "TEST-E1", "TESTPATIENT^SYNTHETIC", "ACC-E1"));
        ingest.ingest(endpoint, data, NOW);
        Long caseId = cases.findAll().get(0).getId();

        // what permanent deletion does: the study is detached from the case, then the case is gone
        new DiscoveredStudyCasePurger(studies).purge(caseId);
        cases.deleteById(caseId);

        ingest.ingest(endpoint, data, NOW.plusSeconds(300));
        ingest.ingest(endpoint, data, NOW.plusSeconds(600));

        assertEquals(0, cases.count(), "the deleted patient stays deleted");
        DiscoveredStudyEntity s = stored("1.2.3.11");
        assertNull(s.getMatchCaseId());
        assertTrue(s.isCaseAutoCreateBlocked());
        assertTrue(IntakeStates.needsMatching(s) || s.getCreatedCaseId() != null, "it waits for staff instead");
    }

    @Test
    void aStudyStaffLinkedToAHandMadeCaseDoesNotRecreateThePatientAfterThatCaseIsDeleted() {
        // discovery first runs with case creation off, as an archive set up by staff who make cases by hand
        endpoint.setAutoCreateCases(false);
        endpoint = endpoints.save(endpoint);

        CaseRecordEntity handMade = SyntheticData.adultCase("HM1");
        handMade.setPatientId("TEST-HM1");
        handMade.setPatientLastName("TESTPATIENT");
        handMade.setPatientFirstName("SYNTHETIC");
        handMade.setDateOfBirth(LocalDate.of(1975, 3, 4));
        handMade.setPatientStatus(PatientStatus.UPCOMING);
        handMade = cases.save(handMade);

        List<DiscoveredStudyData> data = List.of(study("1.2.3.17", "TEST-HM1", "TESTPATIENT^SYNTHETIC", "ACC-HM1"));
        ingest.ingest(endpoint, data, NOW);
        assertEquals(handMade.getId(), stored("1.2.3.17").getMatchCaseId(), "matched to the hand-made case");
        assertNull(stored("1.2.3.17").getCreatedCaseId(), "the poller made nothing");

        // the case is permanently deleted, and later an administrator turns case creation on
        new DiscoveredStudyCasePurger(studies).purge(handMade.getId());
        cases.deleteById(handMade.getId());
        endpoint.setAutoCreateCases(true);
        endpoint = endpoints.save(endpoint);

        ingest.ingest(endpoint, data, NOW.plusSeconds(300));

        assertEquals(0, cases.count(), "a patient staff deliberately deleted is not brought back by the next poll");
        assertTrue(stored("1.2.3.17").isCaseAutoCreateBlocked());
    }

    // ------------------------------------------------------------ audit

    @Test
    void theCreationIsAuditedWithoutThePatientsName() {
        ingest.ingest(endpoint, List.of(study("1.2.3.12", "TEST-F1", "TESTPATIENT^SYNTHETIC", "ACC-F1")), NOW);

        List<AuditEventEntity> created = auditOf("CASE_AUTO_CREATED");
        assertEquals(1, created.size());
        assertEquals("SYSTEM", created.get(0).getCreatedBy());
        assertEquals(cases.findAll().get(0).getId(), created.get(0).getCaseRecordId());

        for (AuditEventEntity event : audit.findAll()) {
            assertFalse(event.getMessage().toUpperCase().contains("TESTPATIENT"), "no patient name in audit text: " + event.getMessage());
            assertFalse(event.getMessage().contains("TEST-F1"), "no patient ID in audit text: " + event.getMessage());
        }
    }

    @Test
    void aStudyMatchedToAnExistingCaseIsAuditedOnceAsACandidate() {
        CaseRecordEntity existing = SyntheticData.adultCase("G1");
        existing.setPatientId("TEST-G1");
        existing.setPatientLastName("TESTPATIENT");
        existing.setPatientFirstName("SYNTHETIC");
        existing.setDateOfBirth(LocalDate.of(1975, 3, 4));
        existing.setAccessionNumber("ACC-G1");
        existing.setPatientStatus(PatientStatus.UPCOMING);
        existing = cases.save(existing);

        List<DiscoveredStudyData> data = List.of(study("1.2.3.13", "TEST-G1", "TESTPATIENT^SYNTHETIC", "ACC-G1"));
        ingest.ingest(endpoint, data, NOW);
        ingest.ingest(endpoint, data, NOW.plusSeconds(300));

        List<AuditEventEntity> matched = auditOf("STUDY_MATCHED");
        assertEquals(1, matched.size(), "a repeated poll adds no record");
        assertEquals(existing.getId(), matched.get(0).getCaseRecordId());
        assertEquals(1, cases.count(), "an existing case is matched, not duplicated");
        assertEquals(PatientStatus.UPCOMING, cases.findById(existing.getId()).orElseThrow().getPatientStatus());
        assertEquals(0, auditOf("CASE_AUTO_CREATED").size());
    }

    @Test
    void aStudyThatCannotBePlacedIsAuditedAsNeedingMatching() {
        endpoint.setAutoCreateCases(false);
        endpoint = endpoints.save(endpoint);

        ingest.ingest(endpoint, List.of(study("1.2.3.14", "TEST-H1", "TESTPATIENT^SYNTHETIC", "ACC-H1")), NOW);

        assertEquals(1, auditOf("STUDY_NEEDS_MATCHING").size());
    }

    // ------------------------------------------------------------ verification does not survive changed images

    @Test
    void imagesChangingAfterCompletenessWasVerifiedRevokeThatVerification() {
        ingest.ingest(endpoint, List.of(study("1.2.3.15", "TEST-I1", "TESTPATIENT^SYNTHETIC", "ACC-I1")), NOW);

        DiscoveredStudyEntity s = stored("1.2.3.15");
        s.setReviewStatus(StudyReviewStatus.CONFIRMED);
        s.setIdentityVerified(true);
        s.setAssociationVerified(true);
        s.setCompletenessVerified(true);
        s.setVerifiedBy("tester");
        studies.save(s);

        // more images arrive
        ingest.ingest(endpoint, List.of(new DiscoveredStudyData("1.2.3.15", "TEST-I1", null, "TESTPATIENT^SYNTHETIC",
                LocalDate.of(1975, 3, 4), "F", "ACC-I1", LocalDate.of(2026, 10, 1), null, "Brain", "MR", 3, 140)), NOW.plusSeconds(300));

        DiscoveredStudyEntity after = stored("1.2.3.15");
        assertFalse(after.isCompletenessVerified(), "the earlier verification described a different study");
        assertTrue(after.isIdentityVerified(), "who the patient is has not changed");
        assertEquals(1, auditOf("STUDY_IMAGES_CHANGED").size());
    }

    @Test
    void unchangedImagesKeepTheVerification() {
        ingest.ingest(endpoint, List.of(study("1.2.3.16", "TEST-I2", "TESTPATIENT^SYNTHETIC", "ACC-I2")), NOW);

        DiscoveredStudyEntity s = stored("1.2.3.16");
        s.setReviewStatus(StudyReviewStatus.CONFIRMED);
        s.setCompletenessVerified(true);
        studies.save(s);

        ingest.ingest(endpoint, List.of(study("1.2.3.16", "TEST-I2", "TESTPATIENT^SYNTHETIC", "ACC-I2")), NOW.plusSeconds(300));

        assertTrue(stored("1.2.3.16").isCompletenessVerified());
        assertEquals(0, auditOf("STUDY_IMAGES_CHANGED").size());
    }
}
