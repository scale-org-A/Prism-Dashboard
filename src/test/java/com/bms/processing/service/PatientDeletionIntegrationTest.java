package com.bms.processing.service;

import com.bms.processing.entity.CaseIssueEntity;
import com.bms.processing.entity.CaseRecordEntity;
import com.bms.processing.entity.CaseSecureShareEntity;
import com.bms.processing.entity.FileCleanupTaskEntity;
import com.bms.processing.entity.PatientFileEntity;
import com.bms.processing.model.CaseIssueSource;
import com.bms.processing.model.CaseIssueStatus;
import com.bms.processing.model.CaseIssueType;
import com.bms.processing.repository.AuditEventRepository;
import com.bms.processing.repository.CaseIssueRepository;
import com.bms.processing.repository.CaseRecordRepository;
import com.bms.processing.repository.CaseSecureShareRepository;
import com.bms.processing.repository.FileCleanupTaskRepository;
import com.bms.processing.repository.PatientFileRepository;
import com.bms.processing.support.MutableClock;
import com.bms.processing.support.SyntheticData;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;

/**
 * End-to-end behaviour of soft deletion, restoration and permanent deletion against an in-memory
 * database with synthetic data. Not transactional: the after-commit file cleanup must really run.
 */
@DataJpaTest(properties = "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({
        PatientDeletionService.class,
        com.bms.processing.config.AccessPolicy.class,
        FileCleanupService.class,
        CaseRecordService.class,
        CaseIssueService.class,
        AuditEventService.class,
        PatientDeletionIntegrationTest.Config.class
})
class PatientDeletionIntegrationTest {

    private static Path storageRoot;

    @TestConfiguration
    @EnableMethodSecurity
    static class Config {
        @Bean
        MutableClock clock() {
            return new MutableClock(Instant.parse("2026-10-01T12:00:00Z"));
        }
    }

    @TempDir
    static Path sharedTempDir;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        storageRoot = sharedTempDir.resolve("storage");
        registry.add("prism.files.storage-path", () -> storageRoot.toString());
        registry.add("prism.retention.minimum-record-age-days", () -> "0");
    }

    @Autowired CaseRecordService caseRecordService;
    @Autowired PatientDeletionService deletionService;
    @Autowired FileCleanupService fileCleanupService;
    @Autowired CaseRecordRepository caseRepository;
    @Autowired CaseIssueRepository issueRepository;
    @Autowired CaseSecureShareRepository shareRepository;
    @Autowired PatientFileRepository fileRepository;
    @Autowired FileCleanupTaskRepository taskRepository;
    @Autowired AuditEventRepository auditRepository;
    @Autowired MutableClock clock;
    @Autowired org.springframework.jdbc.core.JdbcTemplate jdbc;

    @MockitoBean NotificationService notificationService;
    @MockitoSpyBean AuditEventService auditEventService;

    @BeforeEach
    void setUp() throws IOException {
        Files.createDirectories(storageRoot);
    }

    @AfterEach
    void tearDown() throws IOException {
        taskRepository.deleteAll();
        jdbc.update("delete from case_secure_share_file");
        shareRepository.deleteAll();
        issueRepository.deleteAll();
        fileRepository.deleteAll();
        caseRepository.deleteAll();
        auditRepository.deleteAll();

        try (var walk = Files.walk(storageRoot)) {
            walk.sorted(java.util.Comparator.reverseOrder())
                    .filter(path -> !path.equals(storageRoot))
                    .forEach(path -> path.toFile().delete());
        }
    }

    // ---------------------------------------------------------------- soft deletion

    @Test
    @WithMockUser(username = "admin", roles = "ADMIN")
    void softDeleteRequiresReasonAndHidesPatientFromNormalListing() {
        CaseRecordEntity record = caseRepository.save(SyntheticData.adultCase("1"));

        assertThrows(InvalidWorkflowTransitionException.class,
                () -> caseRecordService.markForDeletion(record.getId(), "  ", "admin"));

        assertTrue(caseRecordService.findAll().stream().anyMatch(c -> c.getId().equals(record.getId())));

        CaseRecordEntity pending = caseRecordService.markForDeletion(record.getId(), "Duplicate entry", "admin");

        assertTrue(pending.isPendingDeletion());
        assertEquals("admin", pending.getDeletionRequestedBy());
        assertEquals("Duplicate entry", pending.getDeletionReason());
        assertEquals(
                pending.getDeletionRequestedAt().plusDays(30),
                pending.getDeletionEligibleAt()
        );

        assertFalse(caseRecordService.findAll().stream().anyMatch(c -> c.getId().equals(record.getId())));
        assertEquals(1, caseRecordService.findPendingDeletion().size());
        assertTrue(auditRepository.findByCaseRecordIdOrderByCreatedAtDesc(record.getId()).stream()
                .anyMatch(e -> "PATIENT_DELETION_REQUESTED".equals(e.getEventType())));
    }

    @Test
    @WithMockUser(username = "admin", roles = "ADMIN")
    void softDeleteRevokesActiveSharesAndRestoreDoesNotReviveThem() {
        CaseRecordEntity record = caseRepository.save(SyntheticData.adultCase("2"));
        CaseSecureShareEntity share = newShare(record, "hash-2");

        caseRecordService.markForDeletion(record.getId(), "Requested by site", "admin");

        CaseSecureShareEntity revoked = shareRepository.findById(share.getId()).orElseThrow();
        assertTrue(revoked.getRevokedAt() != null, "share must be revoked at soft deletion");

        caseRecordService.restorePatient(record.getId(), "admin");

        CaseSecureShareEntity afterRestore = shareRepository.findById(share.getId()).orElseThrow();
        assertTrue(afterRestore.getRevokedAt() != null, "restoring a patient must not re-enable old links");
        assertFalse(caseRepository.findById(record.getId()).orElseThrow().isPendingDeletion());
    }

    @Test
    @WithMockUser(username = "admin", roles = "ADMIN")
    void pendingDeletionPatientCannotBeModifiedEvenThroughStaleDetachedCopy() {
        CaseRecordEntity stale = caseRepository.save(SyntheticData.adultCase("3"));

        // Someone else marks the patient for deletion after this copy was loaded.
        caseRecordService.markForDeletion(stale.getId(), "Wrong patient", "admin");

        assertFalse(stale.isPendingDeletion(), "detached copy is stale by design in this test");

        assertThrows(InvalidWorkflowTransitionException.class,
                () -> caseRecordService.saveEditedCase(stale));

        // The stale save must not have un-deleted the patient.
        assertTrue(caseRepository.findById(stale.getId()).orElseThrow().isPendingDeletion());
    }

    // ---------------------------------------------------------------- permanent deletion

    @Test
    @WithMockUser(username = "admin", roles = "ADMIN")
    void permanentDeletionRequiresPendingStatusAndElapsedWaitingPeriod() {
        CaseRecordEntity active = caseRepository.save(SyntheticData.adultCase("4"));

        assertThrows(InvalidWorkflowTransitionException.class,
                () -> deletionService.permanentlyDeletePatient(active.getId(), "admin"));

        caseRecordService.markForDeletion(active.getId(), "Duplicate", "admin");

        // markForDeletion uses the wall clock, so move test time relative to the stored eligibility.
        CaseRecordEntity pending = caseRepository.findById(active.getId()).orElseThrow();
        assertTrue(deletionService.findDeletionBlocker(pending).isPresent());

        assertThrows(InvalidWorkflowTransitionException.class,
                () -> deletionService.permanentlyDeletePatient(active.getId(), "admin"));

        assertTrue(caseRepository.existsById(active.getId()));
    }

    @Test
    @WithMockUser(username = "admin", roles = "ADMIN")
    void permanentDeletionRemovesAllDashboardDataAndFilesButKeepsAuditTrail() throws IOException {
        CaseRecordEntity record = eligibleForDeletion("5");
        Path file = storeFile(record, "report.pdf");
        PatientFileEntity fileRow = fileRepository.findByCaseRecordIdOrderByFileDateDesc(record.getId()).get(0);
        newIssue(record);
        CaseSecureShareEntity share = newShare(record, "hash-5");
        share.setFiles(Set.of(fileRow));
        shareRepository.save(share);

        var result = deletionService.permanentlyDeletePatient(record.getId(), "admin");

        assertEquals(1, result.filesQueued());
        assertFalse(caseRepository.existsById(record.getId()));
        assertTrue(issueRepository.findAll().isEmpty());
        assertTrue(shareRepository.findAll().isEmpty());
        assertTrue(fileRepository.findAll().isEmpty());
        assertFalse(Files.exists(file), "physical file must be removed after commit");
        assertFalse(Files.exists(file.getParent()), "empty per-case directory must be removed");

        List<FileCleanupTaskEntity> tasks = taskRepository.findAll();
        assertEquals(1, tasks.size());
        assertEquals(FileCleanupTaskEntity.DONE, tasks.get(0).getStatus());

        var audit = auditRepository.findByCaseRecordIdOrderByCreatedAtDesc(record.getId());
        assertTrue(audit.stream().anyMatch(e -> "PATIENT_PERMANENTLY_DELETED".equals(e.getEventType())),
                "the deletion event must outlive the patient record");
        assertFalse(
                audit.stream().anyMatch(e ->
                        (e.getMessage() != null && e.getMessage().contains(record.getPatientLastName()))),
                "surviving audit entries must not copy the patient's name"
        );
    }

    @Test
    @WithMockUser(username = "admin", roles = "ADMIN")
    void filesystemFailureAfterCommitIsRetriedAndNeverLosesTrackOfTheFile() throws IOException {
        CaseRecordEntity record = eligibleForDeletion("6");
        Path file = storeFile(record, "report.pdf");

        // Make the deletion fail: a path that is a non-empty directory cannot be deleted as a file.
        Files.delete(file);
        Files.createDirectory(file);
        Path blocker = Files.createFile(file.resolve("blocker.txt"));

        deletionService.permanentlyDeletePatient(record.getId(), "admin");

        assertFalse(caseRepository.existsById(record.getId()), "database deletion is not rolled back by a file failure");

        FileCleanupTaskEntity task = taskRepository.findAll().get(0);
        assertEquals(FileCleanupTaskEntity.PENDING, task.getStatus());
        assertEquals(1, task.getAttempts());
        assertTrue(task.getNextAttemptAt().isAfter(LocalDateTime.now(clock)));

        // Not yet due: the scheduler leaves it alone.
        fileCleanupService.processDue();
        assertEquals(1, taskRepository.findAll().get(0).getAttempts());

        // Underlying problem fixed, time passes, scheduler retries.
        Files.delete(blocker);
        clock.advance(Duration.ofHours(2));
        fileCleanupService.processDue();

        assertEquals(FileCleanupTaskEntity.DONE, taskRepository.findAll().get(0).getStatus());
        assertFalse(Files.exists(file));
    }

    @Test
    @WithMockUser(username = "admin", roles = "ADMIN")
    void databaseFailureRollsBackEverythingAndLeavesFilesUntouched() throws IOException {
        CaseRecordEntity record = eligibleForDeletion("7");
        Path file = storeFile(record, "report.pdf");

        doThrow(new IllegalStateException("simulated database failure"))
                .when(auditEventService)
                .logEvent(any(), eq("PATIENT_PERMANENTLY_DELETED"), any(), any(), any(), any(), any());

        assertThrows(IllegalStateException.class,
                () -> deletionService.permanentlyDeletePatient(record.getId(), "admin"));

        assertTrue(caseRepository.existsById(record.getId()));
        assertEquals(1, fileRepository.count());
        assertTrue(Files.exists(file), "no file may be touched when the transaction rolls back");
        assertEquals(0, taskRepository.count(), "no cleanup task may survive a rollback");
    }

    @Test
    @WithMockUser(username = "admin", roles = "ADMIN")
    void pathsOutsideStorageRootAreNeverDeleted() throws IOException {
        CaseRecordEntity record = eligibleForDeletion("8");

        Path outsider = Files.createFile(sharedTempDir.resolve("not-ours.txt"));
        PatientFileEntity row = new PatientFileEntity();
        row.setCaseRecordId(record.getId());
        row.setFileName("not-ours.txt");
        row.setOriginalFileName("not-ours.txt");
        row.setFileType("PDF");
        row.setSource("Manual Upload");
        row.setStoragePath(outsider.toString());
        fileRepository.save(row);

        deletionService.permanentlyDeletePatient(record.getId(), "admin");

        assertTrue(Files.exists(outsider), "a tampered storage path must not cause deletion outside the root");
        assertEquals(FileCleanupTaskEntity.FAILED, taskRepository.findAll().get(0).getStatus());
    }

    @Test
    @WithMockUser(username = "admin", roles = "ADMIN")
    void legalHoldBlocksPermanentDeletionUntilReleased() {
        CaseRecordEntity record = eligibleForDeletion("9");

        deletionService.setLegalHold(record.getId(), true, "Litigation hold", "admin");

        assertThrows(InvalidWorkflowTransitionException.class,
                () -> deletionService.permanentlyDeletePatient(record.getId(), "admin"));
        assertTrue(caseRepository.existsById(record.getId()));

        deletionService.setLegalHold(record.getId(), false, "Hold lifted", "admin");
        deletionService.permanentlyDeletePatient(record.getId(), "admin");

        assertFalse(caseRepository.existsById(record.getId()));
    }

    // ---------------------------------------------------------------- authorization

    @Test
    @WithMockUser(username = "user", roles = "USER")
    void nonAdminsCannotDeleteRestoreOrHoldPatients() {
        CaseRecordEntity record = caseRepository.save(SyntheticData.adultCase("10"));

        assertThrows(AccessDeniedException.class,
                () -> caseRecordService.markForDeletion(record.getId(), "reason", "user"));
        assertThrows(AccessDeniedException.class,
                () -> caseRecordService.restorePatient(record.getId(), "user"));
        assertThrows(AccessDeniedException.class,
                () -> caseRecordService.findPendingDeletion());
        assertThrows(AccessDeniedException.class,
                () -> deletionService.permanentlyDeletePatient(record.getId(), "user"));
        assertThrows(AccessDeniedException.class,
                () -> deletionService.setLegalHold(record.getId(), true, "reason", "user"));

        assertFalse(caseRepository.findById(record.getId()).orElseThrow().isPendingDeletion());
    }

    @Test
    void unauthenticatedCallersAreRejected() {
        CaseRecordEntity record = caseRepository.save(SyntheticData.adultCase("11"));

        assertThrows(Exception.class,
                () -> deletionService.permanentlyDeletePatient(record.getId(), "anonymous"));
    }

    // ---------------------------------------------------------------- helpers

    /** A patient already marked for deletion whose waiting period has elapsed. */
    private CaseRecordEntity eligibleForDeletion(String suffix) {
        CaseRecordEntity record = SyntheticData.adultCase(suffix);
        record.setDeletionStatus(CaseRecordEntity.DELETION_PENDING);
        record.setDeletionRequestedBy("admin");
        record.setDeletionReason("Synthetic test");
        record.setDeletionRequestedAt(LocalDateTime.now(clock).minusDays(31));
        record.setDeletionEligibleAt(LocalDateTime.now(clock).minusDays(1));
        return caseRepository.save(record);
    }

    private Path storeFile(CaseRecordEntity record, String name) throws IOException {
        Path dir = storageRoot.resolve("patient-files").resolve(record.getId().toString());
        Files.createDirectories(dir);
        Path file = Files.writeString(dir.resolve(java.util.UUID.randomUUID() + ".pdf"), "synthetic " + name);

        PatientFileEntity row = new PatientFileEntity();
        row.setCaseRecordId(record.getId());
        row.setFileName(file.getFileName().toString());
        row.setOriginalFileName(name);
        row.setFileType("PDF");
        row.setSource("Manual Upload");
        row.setStoragePath(file.toString());
        fileRepository.save(row);

        return file;
    }

    private CaseSecureShareEntity newShare(CaseRecordEntity record, String tokenHash) {
        CaseSecureShareEntity share = new CaseSecureShareEntity();
        share.setCaseRecord(record);
        share.setRecipientName("Recipient");
        share.setRecipientEmail("recipient@example.test");
        share.setTokenHash(tokenHash);
        share.setExpiresAt(LocalDateTime.now(clock).plusDays(7));
        return shareRepository.save(share);
    }

    private void newIssue(CaseRecordEntity record) {
        CaseIssueEntity issue = new CaseIssueEntity();
        issue.setCaseRecord(record);
        issue.setIssueSource(CaseIssueSource.values()[0]);
        issue.setIssueType(CaseIssueType.MISSING_DATA);
        issue.setStatus(CaseIssueStatus.ACTIVE);
        issue.setBlocking(false);
        issue.setTitle("Synthetic issue");
        issue.setDescription("Synthetic description");
        issue.setCreatedBy("tester");
        issue.setCreatedAt(LocalDateTime.now(clock));
        issueRepository.save(issue);
    }
}
