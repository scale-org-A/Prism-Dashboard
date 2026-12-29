package com.bms.processing.service;

import com.bms.processing.config.CorrectionPolicy;
import com.bms.processing.entity.CaseCorrectionEntity;
import com.bms.processing.entity.CaseRecordEntity;
import com.bms.processing.model.CaseIssueSource;
import com.bms.processing.model.CaseIssueStatus;
import com.bms.processing.model.CaseIssueType;
import com.bms.processing.model.CorrectionStatus;
import com.bms.processing.model.PatientStatus;
import com.bms.processing.model.ThirdPartyStatus;
import com.bms.processing.repository.AuditEventRepository;
import com.bms.processing.repository.CaseCorrectionRepository;
import com.bms.processing.repository.CaseIssueRepository;
import com.bms.processing.repository.CaseRecordRepository;
import com.bms.processing.support.MutableClock;
import com.bms.processing.support.SyntheticData;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DataJpaTest(properties = "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({
        CaseCorrectionService.class,
        CaseRecordService.class,
        CaseIssueService.class,
        AuditEventService.class,
        PatientDeletionService.class,
        FileCleanupService.class,
        CorrectionPolicy.class,
        com.bms.processing.config.AccessPolicy.class,
        CaseCorrectionIntegrationTest.Config.class
})
class CaseCorrectionIntegrationTest {

    @TestConfiguration
    @EnableMethodSecurity
    static class Config {
        @Bean
        MutableClock clock() {
            return new MutableClock(Instant.parse("2026-10-01T12:00:00Z"));
        }
    }

    @TempDir
    static Path storage;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("prism.files.storage-path", () -> storage.toString());
    }

    @Autowired CaseCorrectionService corrections;
    @Autowired CaseRecordService caseRecordService;
    @Autowired PatientDeletionService deletionService;
    @Autowired CaseIssueService issueService;
    @Autowired CaseRecordRepository caseRepository;
    @Autowired CaseCorrectionRepository correctionRepository;
    @Autowired CaseIssueRepository issueRepository;
    @Autowired AuditEventRepository auditRepository;
    @Autowired JdbcTemplate jdbc;
    @Autowired MutableClock clock;

    @MockitoBean NotificationService notificationService;

    private static final LocalDateTime ORIGINAL_COMPLETION = LocalDateTime.of(2026, 3, 2, 9, 30);

    @AfterEach
    void tearDown() {
        jdbc.update("delete from case_correction");
        jdbc.update("delete from case_issue");
        jdbc.update("delete from file_cleanup_task");
        jdbc.update("delete from audit_event");
        jdbc.update("delete from case_record");
    }

    // ------------------------------------------------------------ opening a correction

    @Test
    @WithMockUser(username = "admin", roles = "ADMIN")
    void requestingACorrectionReopensTheCaseWithoutTouchingTheCompletionTimestamp() {
        CaseRecordEntity record = completedCase("1");

        CaseCorrectionEntity correction = corrections.requestCorrection(record.getId(), "Wrong laterality in report", "admin");

        CaseRecordEntity reloaded = caseRepository.findById(record.getId()).orElseThrow();
        assertEquals(PatientStatus.REPORT_CORRECTION_REQUIRED, reloaded.getPatientStatus());
        assertEquals(ORIGINAL_COMPLETION, reloaded.getCompletedDate(), "original completion must be preserved");

        assertEquals(1, correction.getCorrectionNumber());
        assertEquals(CorrectionStatus.OPEN, correction.getStatus());
        assertEquals(ORIGINAL_COMPLETION, correction.getOriginalCompletedAt());
        assertEquals("Wrong laterality in report", correction.getReason());
        assertEquals("admin", correction.getRequestedBy());
        assertNotNull(correction.getRequestedAt());
        assertNull(correction.getResolvedAt());

        var activeIssues = issueRepository.findByCaseRecordAndStatus(reloaded, CaseIssueStatus.ACTIVE);
        assertEquals(1, activeIssues.size());
        assertTrue(activeIssues.get(0).getBlocking());
        assertEquals(CaseIssueType.REPORT_CORRECTION, activeIssues.get(0).getIssueType());

        assertTrue(auditRepository.findByCaseRecordIdOrderByCreatedAtDesc(record.getId()).stream()
                .anyMatch(e -> "CORRECTION_REQUESTED".equals(e.getEventType())));
    }

    @Test
    @WithMockUser(username = "admin", roles = "ADMIN")
    void aReasonIsRequiredAndOnlyCompletedCasesQualify() {
        CaseRecordEntity completed = completedCase("2");
        CaseRecordEntity processing = caseRepository.save(SyntheticData.adultCase("2b"));

        assertThrows(InvalidWorkflowTransitionException.class,
                () -> corrections.requestCorrection(completed.getId(), "   ", "admin"));
        assertThrows(InvalidWorkflowTransitionException.class,
                () -> corrections.requestCorrection(completed.getId(), null, "admin"));
        assertThrows(InvalidWorkflowTransitionException.class,
                () -> corrections.requestCorrection(processing.getId(), "reason", "admin"));

        assertEquals(0, correctionRepository.count());
        assertEquals(PatientStatus.COMPLETED, caseRepository.findById(completed.getId()).orElseThrow().getPatientStatus());
    }

    @Test
    @WithMockUser(username = "admin", roles = "ADMIN")
    void onlyOneCorrectionCanBeOpenPerCase() {
        CaseRecordEntity record = completedCase("3");
        corrections.requestCorrection(record.getId(), "first", "admin");

        assertThrows(InvalidWorkflowTransitionException.class,
                () -> corrections.requestCorrection(record.getId(), "second", "admin"));

        assertEquals(1, correctionRepository.count());
    }

    @Test
    @WithMockUser(username = "admin", roles = "ADMIN")
    void casesPendingDeletionCannotBeReopened() {
        CaseRecordEntity record = completedCase("4");
        record.setDeletionStatus(CaseRecordEntity.DELETION_PENDING);
        caseRepository.save(record);

        assertThrows(InvalidWorkflowTransitionException.class,
                () -> corrections.requestCorrection(record.getId(), "reason", "admin"));
    }

    // ------------------------------------------------------------ authorization

    @Test
    @WithMockUser(username = "user", roles = "USER")
    void nonAdministratorsCannotReopenOrCloseCorrectionsByDefault() {
        CaseRecordEntity record = completedCase("5");

        assertThrows(AccessDeniedException.class,
                () -> corrections.requestCorrection(record.getId(), "reason", "user"));
        assertThrows(AccessDeniedException.class,
                () -> corrections.completeCorrection(1L, PatientStatus.COMPLETED, "notes", "user"));
        assertThrows(AccessDeniedException.class,
                () -> corrections.cancelCorrection(1L, "notes", "user"));

        assertEquals(PatientStatus.COMPLETED, caseRepository.findById(record.getId()).orElseThrow().getPatientStatus());
    }

    @Test
    void anonymousCallersAreRejected() {
        CaseRecordEntity record = completedCase("6");

        assertThrows(Exception.class, () -> corrections.requestCorrection(record.getId(), "reason", "anon"));
    }

    @Test
    void policyRolesAreConfigurable() {
        var policy = new CorrectionPolicy("ADMIN, user", "ADMIN");
        var userAuth = new org.springframework.security.authentication.TestingAuthenticationToken(
                "u", "n/a", "ROLE_USER");

        assertTrue(policy.canRequest(userAuth));
        assertFalse(policy.canResolve(userAuth));
        assertFalse(policy.canRequest(null));
    }

    // ------------------------------------------------------------ closing a correction

    @Test
    @WithMockUser(username = "admin", roles = "ADMIN")
    void completingACorrectionReturnsTheCaseToCompletedAndKeepsEveryDate() {
        CaseRecordEntity record = completedCase("7");
        CaseCorrectionEntity opened = corrections.requestCorrection(record.getId(), "Report typo", "admin");

        clock.advance(Duration.ofDays(2));
        LocalDateTime expectedResolvedAt = LocalDateTime.now(clock);
        CaseCorrectionEntity closed = corrections.completeCorrection(
                opened.getId(), PatientStatus.COMPLETED, "Corrected report re-issued", "admin2");

        CaseRecordEntity reloaded = caseRepository.findById(record.getId()).orElseThrow();
        assertEquals(PatientStatus.COMPLETED, reloaded.getPatientStatus());
        assertEquals(ORIGINAL_COMPLETION, reloaded.getCompletedDate(), "completion date is never reset");

        assertEquals(CorrectionStatus.COMPLETED, closed.getStatus());
        assertEquals("Corrected report re-issued", closed.getResolutionNotes());
        assertEquals("admin2", closed.getResolvedBy());
        assertEquals(expectedResolvedAt, closed.getResolvedAt());
        assertEquals(PatientStatus.COMPLETED, closed.getReturnedToStatus());
        assertEquals(ORIGINAL_COMPLETION, closed.getOriginalCompletedAt());

        assertTrue(issueRepository.findByCaseRecordAndStatus(reloaded, CaseIssueStatus.ACTIVE).isEmpty(),
                "the correction's blocking issue is resolved");
    }

    @Test
    @WithMockUser(username = "admin", roles = "ADMIN")
    void aCaseReturnedToProcessedKeepsItsOriginalCompletionWhenCompletedAgain() {
        CaseRecordEntity record = completedCase("8");
        record.setProcessedDate(ORIGINAL_COMPLETION.minusDays(1));
        caseRepository.save(record);

        CaseCorrectionEntity opened = corrections.requestCorrection(record.getId(), "Needs re-review", "admin");
        corrections.completeCorrection(opened.getId(), PatientStatus.PROCESSED, "Re-reviewed", "admin");

        CaseRecordEntity processed = caseRepository.findById(record.getId()).orElseThrow();
        assertEquals(PatientStatus.PROCESSED, processed.getPatientStatus());
        assertEquals(ORIGINAL_COMPLETION, processed.getCompletedDate());

        clock.advance(Duration.ofDays(30));
        caseRecordService.markCompleted(processed);

        CaseRecordEntity recompleted = caseRepository.findById(record.getId()).orElseThrow();
        assertEquals(PatientStatus.COMPLETED, recompleted.getPatientStatus());
        assertEquals(ORIGINAL_COMPLETION, recompleted.getCompletedDate(),
                "re-completion must not overwrite the original completion timestamp");
    }

    @Test
    @WithMockUser(username = "admin", roles = "ADMIN")
    void otherBlockingIssuesPreventReturningToCompletedAndNothingIsHalfApplied() {
        CaseRecordEntity record = completedCase("9");
        CaseCorrectionEntity opened = corrections.requestCorrection(record.getId(), "reason", "admin");

        CaseRecordEntity current = caseRepository.findById(record.getId()).orElseThrow();
        issueService.createIssue(current, CaseIssueSource.IMEKA, CaseIssueType.VENDOR_FAILURE, true,
                "Vendor issue", "Synthetic", "admin");

        assertThrows(InvalidWorkflowTransitionException.class,
                () -> corrections.completeCorrection(opened.getId(), PatientStatus.COMPLETED, "notes", "admin"));

        assertEquals(CorrectionStatus.OPEN, correctionRepository.findById(opened.getId()).orElseThrow().getStatus());
        assertEquals(PatientStatus.REPORT_CORRECTION_REQUIRED,
                caseRepository.findById(record.getId()).orElseThrow().getPatientStatus());
        assertEquals(2, issueRepository.findByCaseRecordAndStatus(current, CaseIssueStatus.ACTIVE).size(),
                "the correction issue stays active because the whole operation rolled back");
    }

    @Test
    @WithMockUser(username = "admin", roles = "ADMIN")
    void notesAreRequiredAndTargetMustBeAFinalizedState() {
        CaseRecordEntity record = completedCase("10");
        CaseCorrectionEntity opened = corrections.requestCorrection(record.getId(), "reason", "admin");

        assertThrows(InvalidWorkflowTransitionException.class,
                () -> corrections.completeCorrection(opened.getId(), PatientStatus.COMPLETED, " ", "admin"));
        assertThrows(InvalidWorkflowTransitionException.class,
                () -> corrections.completeCorrection(opened.getId(), PatientStatus.PROCESSING, "notes", "admin"));
        assertThrows(InvalidWorkflowTransitionException.class,
                () -> corrections.completeCorrection(opened.getId(), null, "notes", "admin"));
        assertThrows(InvalidWorkflowTransitionException.class,
                () -> corrections.cancelCorrection(opened.getId(), "", "admin"));
    }

    @Test
    @WithMockUser(username = "admin", roles = "ADMIN")
    void cancellingReturnsTheCaseToCompletedAndClosedCyclesStayClosed() {
        CaseRecordEntity record = completedCase("11");
        CaseCorrectionEntity opened = corrections.requestCorrection(record.getId(), "opened by mistake", "admin");

        CaseCorrectionEntity cancelled = corrections.cancelCorrection(opened.getId(), "Not needed", "admin");

        assertEquals(CorrectionStatus.CANCELLED, cancelled.getStatus());
        assertEquals(PatientStatus.COMPLETED, caseRepository.findById(record.getId()).orElseThrow().getPatientStatus());

        assertThrows(InvalidWorkflowTransitionException.class,
                () -> corrections.cancelCorrection(opened.getId(), "again", "admin"));
        assertThrows(InvalidWorkflowTransitionException.class,
                () -> corrections.completeCorrection(opened.getId(), PatientStatus.COMPLETED, "notes", "admin"));
    }

    @Test
    @WithMockUser(username = "admin", roles = "ADMIN")
    void multipleCyclesAreKeptAsHistoryWithIncreasingNumbers() {
        CaseRecordEntity record = completedCase("12");

        CaseCorrectionEntity first = corrections.requestCorrection(record.getId(), "first reason", "admin");
        corrections.completeCorrection(first.getId(), PatientStatus.COMPLETED, "first fix", "admin");

        CaseCorrectionEntity second = corrections.requestCorrection(record.getId(), "second reason", "admin");

        assertEquals(2, second.getCorrectionNumber());

        List<CaseCorrectionEntity> history = corrections.findHistory(record.getId());
        assertEquals(2, history.size());
        assertEquals(2, history.get(0).getCorrectionNumber());
        assertEquals("first reason", history.get(1).getReason(), "earlier cycles are not rewritten");
        assertEquals("first fix", history.get(1).getResolutionNotes());
        assertEquals(CorrectionStatus.COMPLETED, history.get(1).getStatus());

        var summary = corrections.summarize(List.of(record.getId())).get(record.getId());
        assertEquals(2, summary.total());
        assertTrue(summary.open());
    }

    // ------------------------------------------------------------ no bypasses

    @Test
    @WithMockUser(username = "admin", roles = "ADMIN")
    void genericMovesCannotReopenACompletedCase() {
        CaseRecordEntity record = completedCase("13");

        assertThrows(InvalidWorkflowTransitionException.class,
                () -> caseRecordService.rollbackWorkflowStatus(record, PatientStatus.PROCESSED, "oops", "admin"));
        assertThrows(InvalidWorkflowTransitionException.class,
                () -> caseRecordService.adminOverrideWorkflowStatus(record, PatientStatus.PROCESSING, "oops", "admin"));
        assertThrows(InvalidWorkflowTransitionException.class,
                () -> caseRecordService.saveEditedCase(record), "completed cases are locked against edits");

        assertEquals(PatientStatus.COMPLETED, caseRepository.findById(record.getId()).orElseThrow().getPatientStatus());
    }

    @Test
    @WithMockUser(username = "admin", roles = "ADMIN")
    void aCaseUnderCorrectionCannotBeMovedAroundOrReturnedToProcessingBehindTheWorkflow() {
        CaseRecordEntity record = completedCase("14");
        corrections.requestCorrection(record.getId(), "reason", "admin");
        CaseRecordEntity underCorrection = caseRepository.findById(record.getId()).orElseThrow();

        assertThrows(InvalidWorkflowTransitionException.class,
                () -> caseRecordService.returnToProcessing(underCorrection));
        assertThrows(InvalidWorkflowTransitionException.class,
                () -> caseRecordService.adminOverrideWorkflowStatus(underCorrection, PatientStatus.PROCESSING, "oops", "admin"));
        assertThrows(InvalidWorkflowTransitionException.class,
                () -> caseRecordService.adminOverrideWorkflowStatus(underCorrection, PatientStatus.COMPLETED, "oops", "admin"));

        assertTrue(correctionRepository.existsByCaseAndStatus(record.getId(), CorrectionStatus.OPEN));
    }

    // ------------------------------------------------------------ permanent deletion

    @Test
    @WithMockUser(username = "admin", roles = "ADMIN")
    void permanentDeletionRemovesCorrectionRowsButKeepsTheAuditTrail() {
        CaseRecordEntity record = completedCase("15");
        CaseCorrectionEntity opened = corrections.requestCorrection(record.getId(), "reason", "admin");
        corrections.cancelCorrection(opened.getId(), "mistake", "admin");

        CaseRecordEntity current = caseRepository.findById(record.getId()).orElseThrow();
        current.setDeletionStatus(CaseRecordEntity.DELETION_PENDING);
        current.setDeletionRequestedBy("admin");
        current.setDeletionEligibleAt(LocalDateTime.now(clock).minusDays(1));
        caseRepository.save(current);

        deletionService.permanentlyDeletePatient(record.getId(), "admin");

        assertEquals(0, correctionRepository.count());
        assertFalse(caseRepository.existsById(record.getId()));
        assertTrue(auditRepository.findByCaseRecordIdOrderByCreatedAtDesc(record.getId()).stream()
                .anyMatch(e -> "CORRECTION_REQUESTED".equals(e.getEventType())),
                "earlier audit entries about the corrections survive");
    }

    // ------------------------------------------------------------ helpers

    private CaseRecordEntity completedCase(String suffix) {
        CaseRecordEntity record = SyntheticData.adultCase(suffix);
        record.setPatientStatus(PatientStatus.COMPLETED);
        record.setCompletedDate(ORIGINAL_COMPLETION);
        record.setImekaStatus(ThirdPartyStatus.UPLOADED);
        record.setNeuroreaderStatus(ThirdPartyStatus.COMPLETED);
        return caseRepository.save(record);
    }
}
