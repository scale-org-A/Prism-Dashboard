package com.bms.processing.service;

import com.bms.processing.entity.CaseIssueEntity;
import com.bms.processing.entity.CaseRecordEntity;
import com.bms.processing.model.PatientStatus;
import com.bms.processing.model.ThirdPartyStatus;
import com.bms.processing.repository.CaseCorrectionRepository;
import com.bms.processing.repository.CaseRecordRepository;
import com.bms.processing.repository.CaseSecureShareRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Regression tests for the vendor (IMEKA / DuraMap / Neuroreader) rules and the workflow transitions.
 * They describe the behaviour implemented today; where the implementation contradicts itself the test
 * says so instead of choosing a side.
 */
class ThirdPartyAndWorkflowRulesTest {

    private static final LocalDate SENT = LocalDate.of(2026, 3, 1);

    private CaseRecordService service;
    private CaseIssueService issueService;

    @BeforeEach
    void setUp() {
        CaseRecordRepository repository = mock(CaseRecordRepository.class);
        issueService = mock(CaseIssueService.class);

        service = new CaseRecordService(
                repository,
                mock(AuditEventService.class),
                mock(NotificationService.class),
                issueService,
                mock(CaseSecureShareRepository.class),
                mock(CaseCorrectionRepository.class),
                mock(com.bms.processing.repository.DiscoveredStudyRepository.class)
        );

        when(repository.save(any(CaseRecordEntity.class))).thenAnswer(i -> i.getArgument(0));
        when(issueService.findActiveByCaseRecord(any())).thenReturn(List.of());
    }

    private static CaseRecordEntity adult() {
        CaseRecordEntity record = new CaseRecordEntity();
        record.setPatientStatus(PatientStatus.PROCESSING);
        record.setDateOfBirth(LocalDate.of(1980, 1, 1));
        record.setDateScanned(LocalDate.of(2026, 1, 15));
        record.setImekaStatus(ThirdPartyStatus.NOT_SENT);
        record.setDuramapStatus(ThirdPartyStatus.NOT_SENT);
        record.setNeuroreaderStatus(ThirdPartyStatus.NOT_SENT);
        return record;
    }

    private static CaseRecordEntity minor() {
        CaseRecordEntity record = adult();
        record.setDateOfBirth(LocalDate.of(2015, 6, 1));
        return record;
    }

    // ------------------------------------------------------------ age rule

    @Test
    void thirdPartyAgeThresholdIsSixteenAtTheDateOfTheScan() {
        CaseRecordEntity record = adult();
        record.setDateScanned(LocalDate.of(2026, 6, 1));

        record.setDateOfBirth(LocalDate.of(2010, 6, 2)); // 15 on the scan date (birthday is the next day)
        assertTrue(record.isMinorAtScan());

        record.setDateOfBirth(LocalDate.of(2010, 6, 1)); // exactly 16
        assertFalse(record.isMinorAtScan());

        record.setDateOfBirth(LocalDate.of(2008, 6, 1)); // 18
        assertFalse(record.isMinorAtScan());
    }

    @Test
    void ageIsMeasuredAtTheScanNotToday() {
        CaseRecordEntity record = adult();
        record.setDateOfBirth(LocalDate.of(2012, 1, 1));
        record.setDateScanned(LocalDate.of(2026, 1, 1)); // 14 at scan, whatever the age is today

        assertTrue(record.isMinorAtScan());
    }

    @Test
    void unknownBirthDateIsNeverTreatedAsAMinor() {
        CaseRecordEntity record = adult();
        record.setDateOfBirth(null);

        assertFalse(record.isMinorAtScan());
    }

    // ------------------------------------------------------------ IMEKA

    @Test
    void imekaIsNotUsedForMinorsAndNeverUsesCompleted() {
        assertThrows(InvalidWorkflowTransitionException.class,
                () -> service.updateImekaStatus(minor(), ThirdPartyStatus.SENT, null, SENT));
        assertThrows(InvalidWorkflowTransitionException.class,
                () -> service.updateImekaStatus(adult(), ThirdPartyStatus.COMPLETED, null, SENT));
    }

    @Test
    void imekaSentNeedsADateErrorNeedsANoteAndNotSentClearsTheDate() {
        assertThrows(InvalidWorkflowTransitionException.class,
                () -> service.updateImekaStatus(adult(), ThirdPartyStatus.SENT, null, null));
        assertThrows(InvalidWorkflowTransitionException.class,
                () -> service.updateImekaStatus(adult(), ThirdPartyStatus.ERROR, "  ", null));

        CaseRecordEntity record = adult();
        service.updateImekaStatus(record, ThirdPartyStatus.SENT, null, SENT);
        assertEquals(SENT, record.getImekaSentDate());

        service.updateImekaStatus(record, ThirdPartyStatus.NOT_SENT, null, null);
        assertNull(record.getImekaSentDate());
    }

    @Test
    void imekaUploadedTimestampIsOnlyKeptWhileTheStatusIsUploaded() {
        CaseRecordEntity record = adult();
        service.updateImekaStatus(record, ThirdPartyStatus.SENT, null, SENT);
        assertNull(record.getImekaUploadedDate());

        service.updateImekaStatus(record, ThirdPartyStatus.UPLOADED, null, null);
        LocalDateTime uploadedAt = record.getImekaUploadedDate();
        assertNotNull(uploadedAt);

        service.updateImekaStatus(record, ThirdPartyStatus.UPLOADED, null, null);
        assertEquals(uploadedAt, record.getImekaUploadedDate(), "re-saving UPLOADED keeps the original time");

        service.updateImekaStatus(record, ThirdPartyStatus.SENT, null, SENT);
        assertNull(record.getImekaUploadedDate(), "a stale upload time must not survive leaving UPLOADED");
    }

    // ------------------------------------------------------------ DuraMap

    @Test
    void duramapIsOnlyForMinorsOrWhenImekaIsInError() {
        assertThrows(InvalidWorkflowTransitionException.class,
                () -> service.updateDuramapStatus(adult(), ThirdPartyStatus.SENT, null, SENT));

        CaseRecordEntity imekaFailed = adult();
        imekaFailed.setImekaStatus(ThirdPartyStatus.ERROR);
        service.updateDuramapStatus(imekaFailed, ThirdPartyStatus.SENT, null, SENT);
        assertEquals(ThirdPartyStatus.SENT, imekaFailed.getDuramapStatus());

        CaseRecordEntity child = minor();
        service.updateDuramapStatus(child, ThirdPartyStatus.SENT, null, SENT);
        assertEquals(ThirdPartyStatus.SENT, child.getDuramapStatus());
    }

    @Test
    void duramapOnlyUsesNotSentSentAndErrorEverywhere() {
        CaseRecordEntity child = minor();

        assertThrows(InvalidWorkflowTransitionException.class,
                () -> service.updateDuramapStatus(child, ThirdPartyStatus.COMPLETED, null, SENT));
        assertThrows(InvalidWorkflowTransitionException.class,
                () -> service.updateDuramapStatus(child, ThirdPartyStatus.UPLOADED, null, SENT));

        // the edit/save path must apply the same rule instead of letting it through
        CaseRecordEntity viaEdit = minor();
        viaEdit.setDuramapStatus(ThirdPartyStatus.COMPLETED);
        assertThrows(InvalidWorkflowTransitionException.class, () -> service.saveEditedCase(viaEdit));
    }

    @Test
    void duramapSentNeedsADateAndErrorNeedsANote() {
        CaseRecordEntity child = minor();

        assertThrows(InvalidWorkflowTransitionException.class,
                () -> service.updateDuramapStatus(child, ThirdPartyStatus.SENT, null, null));
        assertThrows(InvalidWorkflowTransitionException.class,
                () -> service.updateDuramapStatus(child, ThirdPartyStatus.ERROR, "", null));
    }

    @Test
    void duramapFallbackIsResetWhenImekaRecovers() {
        CaseRecordEntity record = adult();
        record.setImekaStatus(ThirdPartyStatus.ERROR);
        service.updateDuramapStatus(record, ThirdPartyStatus.SENT, null, SENT);

        service.updateImekaStatus(record, ThirdPartyStatus.SENT, null, SENT);

        assertEquals(ThirdPartyStatus.NOT_SENT, record.getDuramapStatus());
        assertNull(record.getDuramapSentDate());
    }

    // ------------------------------------------------------------ Neuroreader

    @Test
    void neuroreaderUsesCompletedNeverUploadedAndNeedsSentDates() {
        CaseRecordEntity record = adult();

        assertThrows(InvalidWorkflowTransitionException.class,
                () -> service.updateNeuroreaderStatus(record, ThirdPartyStatus.UPLOADED, null, SENT));
        assertThrows(InvalidWorkflowTransitionException.class,
                () -> service.updateNeuroreaderStatus(record, ThirdPartyStatus.SENT, null, null));
        assertThrows(InvalidWorkflowTransitionException.class,
                () -> service.updateNeuroreaderStatus(record, ThirdPartyStatus.COMPLETED, null, null));
        assertThrows(InvalidWorkflowTransitionException.class,
                () -> service.updateNeuroreaderStatus(record, ThirdPartyStatus.ERROR, "", null));

        service.updateNeuroreaderStatus(record, ThirdPartyStatus.COMPLETED, null, SENT);
        assertEquals(ThirdPartyStatus.COMPLETED, record.getNeuroreaderStatus());
        assertEquals(SENT, record.getNeuroreaderSentDate());
    }

    // ------------------------------------------------------------ finalization

    @Test
    void adultsAreReadyWhenImekaIsUploadedOrErroredAndNeuroreaderIsDoneOrErrored() {
        CaseRecordEntity record = adult();
        assertFalse(service.isReadyToFinalize(record));

        record.setImekaStatus(ThirdPartyStatus.UPLOADED);
        assertFalse(service.isReadyToFinalize(record), "Neuroreader still outstanding");

        record.setNeuroreaderStatus(ThirdPartyStatus.COMPLETED);
        assertTrue(service.isReadyToFinalize(record));

        record.setImekaStatus(ThirdPartyStatus.SENT);
        assertFalse(service.isReadyToFinalize(record), "IMEKA only sent, not uploaded");

        record.setImekaStatus(ThirdPartyStatus.ERROR);
        record.setNeuroreaderStatus(ThirdPartyStatus.ERROR);
        assertTrue(service.isReadyToFinalize(record), "errors are final outcomes for finalization purposes");
    }

    @Test
    void onlyCasesInProcessingCanBeFinalized() {
        CaseRecordEntity record = adult();
        record.setImekaStatus(ThirdPartyStatus.UPLOADED);
        record.setNeuroreaderStatus(ThirdPartyStatus.COMPLETED);

        for (PatientStatus status : List.of(PatientStatus.UPCOMING, PatientStatus.ACQUIRED, PatientStatus.PROCESSED,
                PatientStatus.COMPLETED, PatientStatus.ON_HOLD)) {
            record.setPatientStatus(status);
            assertFalse(service.isReadyToFinalize(record), status + " must not be finalizable");
        }
    }

    /**
     * OPEN QUESTION - not resolved here because the rule is not established anywhere.
     * Processing grid, processing dialog and finalization require Neuroreader for minors, while the edit/save path
     * and "images received" reset Neuroreader to NOT_SENT for minors and the Summary view shows only DuraMap.
     * This documents what finalization does today.
     */
    @Test
    void minorsCurrentlyStillNeedNeuroreaderToFinalizeWhileImekaIsSkipped() {
        CaseRecordEntity child = minor();
        child.setNeuroreaderStatus(ThirdPartyStatus.NOT_SENT);
        assertFalse(service.isReadyToFinalize(child));

        child.setNeuroreaderStatus(ThirdPartyStatus.COMPLETED);
        assertTrue(service.isReadyToFinalize(child));
    }

    @Test
    void finalizeRequiresTheStudyConfirmationAndReadiness() {
        CaseRecordEntity ready = adult();
        ready.setImekaStatus(ThirdPartyStatus.UPLOADED);
        ready.setNeuroreaderStatus(ThirdPartyStatus.COMPLETED);

        assertThrows(InvalidWorkflowTransitionException.class, () -> service.finalizeCase(ready, false));
        assertThrows(InvalidWorkflowTransitionException.class, () -> service.finalizeCase(adult(), true));

        CaseRecordEntity processed = service.finalizeCase(ready, true);
        assertEquals(PatientStatus.PROCESSED, processed.getPatientStatus());
        assertNotNull(processed.getProcessedDate());
    }

    // ------------------------------------------------------------ transitions and timestamps

    @Test
    void startProcessingOnlyFromAcquired() {
        for (PatientStatus status : List.of(PatientStatus.UPCOMING, PatientStatus.PROCESSING, PatientStatus.PROCESSED,
                PatientStatus.COMPLETED)) {
            CaseRecordEntity record = adult();
            record.setPatientStatus(status);
            assertThrows(InvalidWorkflowTransitionException.class, () -> service.startProcessing(record));
        }

        CaseRecordEntity acquired = adult();
        acquired.setPatientStatus(PatientStatus.ACQUIRED);
        assertEquals(PatientStatus.PROCESSING, service.startProcessing(acquired).getPatientStatus());
    }

    @Test
    void markCompletedNeedsProcessedStatusAProcessedDateAndNoBlockingIssue() {
        CaseRecordEntity notProcessed = adult();
        assertThrows(InvalidWorkflowTransitionException.class, () -> service.markCompleted(notProcessed));

        CaseRecordEntity noDate = adult();
        noDate.setPatientStatus(PatientStatus.PROCESSED);
        assertThrows(InvalidWorkflowTransitionException.class, () -> service.markCompleted(noDate));

        CaseRecordEntity blocked = adult();
        blocked.setPatientStatus(PatientStatus.PROCESSED);
        blocked.setProcessedDate(LocalDateTime.now());
        CaseIssueEntity issue = new CaseIssueEntity();
        issue.setBlocking(true);
        when(issueService.findActiveByCaseRecord(blocked)).thenReturn(List.of(issue));
        assertThrows(InvalidWorkflowTransitionException.class, () -> service.markCompleted(blocked));
        assertEquals(PatientStatus.PROCESSED, blocked.getPatientStatus());
    }

    @Test
    void markCompletedStampsTheCompletionOnceAndNeverOverwritesIt() {
        LocalDateTime original = LocalDateTime.of(2026, 3, 2, 9, 30);

        CaseRecordEntity first = adult();
        first.setPatientStatus(PatientStatus.PROCESSED);
        first.setProcessedDate(LocalDateTime.of(2026, 3, 1, 9, 0));
        assertNotNull(service.markCompleted(first).getCompletedDate());

        CaseRecordEntity again = adult();
        again.setPatientStatus(PatientStatus.PROCESSED);
        again.setProcessedDate(LocalDateTime.of(2026, 3, 1, 9, 0));
        again.setCompletedDate(original);
        assertEquals(original, service.markCompleted(again).getCompletedDate());
    }

    @Test
    void rollbackAndOverrideRequireAReasonAndRollbackOnlyGoesBackward() {
        CaseRecordEntity record = adult();
        record.setPatientStatus(PatientStatus.PROCESSED);

        assertThrows(InvalidWorkflowTransitionException.class,
                () -> service.rollbackWorkflowStatus(record, PatientStatus.PROCESSING, " ", "u"));
        assertThrows(InvalidWorkflowTransitionException.class,
                () -> service.rollbackWorkflowStatus(record, PatientStatus.COMPLETED, "forward", "u"));
        assertThrows(InvalidWorkflowTransitionException.class,
                () -> service.rollbackWorkflowStatus(record, PatientStatus.PROCESSED, "same", "u"));
        assertThrows(InvalidWorkflowTransitionException.class,
                () -> service.adminOverrideWorkflowStatus(record, PatientStatus.ACQUIRED, "", "u"));
        assertThrows(InvalidWorkflowTransitionException.class,
                () -> service.adminOverrideWorkflowStatus(record, PatientStatus.ON_HOLD, "not a stage", "u"));

        assertEquals(PatientStatus.PROCESSING,
                service.rollbackWorkflowStatus(record, PatientStatus.PROCESSING, "fix", "u").getPatientStatus());
    }

    @Test
    void anyActiveCaseCanBeMovedToAnErrorStateWithAnExplanation() {
        // backlog #10: the old "only Acquired and Processing" restriction must stay gone
        for (PatientStatus status : List.of(PatientStatus.UPCOMING, PatientStatus.VERIFYING, PatientStatus.ACQUIRED,
                PatientStatus.PROCESSING, PatientStatus.PROCESSED)) {
            CaseRecordEntity record = adult();
            record.setPatientStatus(status);
            assertEquals(PatientStatus.ON_HOLD, service.markCaseAsError(record, "Missing series").getPatientStatus());
        }

        CaseRecordEntity completed = adult();
        completed.setPatientStatus(PatientStatus.COMPLETED);
        assertThrows(InvalidWorkflowTransitionException.class, () -> service.markCaseAsError(completed, "x"));
        assertThrows(InvalidWorkflowTransitionException.class, () -> service.markCaseAsError(adult(), " "));
    }

    @Test
    void blockedCasesReturnToProcessingButOthersCannot() {
        CaseRecordEntity held = adult();
        held.setPatientStatus(PatientStatus.ON_HOLD);
        assertEquals(PatientStatus.PROCESSING, service.returnToProcessing(held).getPatientStatus());

        CaseRecordEntity processing = adult();
        assertThrows(InvalidWorkflowTransitionException.class, () -> service.returnToProcessing(processing));
    }
}
