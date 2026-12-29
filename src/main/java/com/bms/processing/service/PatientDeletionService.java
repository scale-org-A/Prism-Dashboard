package com.bms.processing.service;

import com.bms.processing.entity.CaseRecordEntity;
import com.bms.processing.entity.PatientFileEntity;
import com.bms.processing.repository.CaseCorrectionRepository;
import com.bms.processing.repository.CaseIssueRepository;
import com.bms.processing.repository.CaseRecordRepository;
import com.bms.processing.repository.CaseSecureShareRepository;
import com.bms.processing.repository.PatientFileRepository;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/**
 * Permanent (hard) deletion of a patient that was previously marked for deletion.
 *
 * Soft deletion, restoration and secure-share revocation live in {@link CaseRecordService}.
 * This service removes only data owned by the dashboard: the case record, its issues,
 * secure shares, patient-file rows and the locally stored files. It never contacts a PACS,
 * so DICOM studies on external systems are untouched.
 *
 * Failure model:
 * <ul>
 *   <li>All database deletes and the file-cleanup task rows commit or roll back together.</li>
 *   <li>Physical files are removed only after that commit. If the filesystem fails, the
 *       persisted {@code file_cleanup_task} rows are retried by {@link FileCleanupService}.</li>
 *   <li>The deletion audit event survives: {@code audit_event} has no foreign key to the case.</li>
 * </ul>
 */
@Service
public class PatientDeletionService {

    private final CaseRecordRepository caseRecordRepository;
    private final CaseIssueRepository caseIssueRepository;
    private final CaseCorrectionRepository caseCorrectionRepository;
    private final CaseSecureShareRepository caseSecureShareRepository;
    private final PatientFileRepository patientFileRepository;
    private final FileCleanupService fileCleanupService;
    private final AuditEventService auditEventService;
    private final Clock clock;
    private final long minimumRecordAgeDays;
    private final ObjectProvider<CaseRelatedDataPurger> purgers;

    public PatientDeletionService(
            CaseRecordRepository caseRecordRepository,
            CaseIssueRepository caseIssueRepository,
            CaseCorrectionRepository caseCorrectionRepository,
            CaseSecureShareRepository caseSecureShareRepository,
            PatientFileRepository patientFileRepository,
            FileCleanupService fileCleanupService,
            AuditEventService auditEventService,
            Clock clock,
            @Value("${prism.retention.minimum-record-age-days:0}") long minimumRecordAgeDays,
            ObjectProvider<CaseRelatedDataPurger> purgers
    ) {
        this.caseRecordRepository = caseRecordRepository;
        this.caseIssueRepository = caseIssueRepository;
        this.caseCorrectionRepository = caseCorrectionRepository;
        this.caseSecureShareRepository = caseSecureShareRepository;
        this.patientFileRepository = patientFileRepository;
        this.fileCleanupService = fileCleanupService;
        this.auditEventService = auditEventService;
        this.clock = clock;
        this.minimumRecordAgeDays = Math.max(0, minimumRecordAgeDays);
        this.purgers = purgers;
    }

    /**
     * Why this record cannot be permanently deleted right now, or empty if it can.
     * Used by the UI to explain a disabled button; the same rules are enforced again in
     * {@link #permanentlyDeletePatient}.
     */
    @PreAuthorize("@access.canRead(authentication)")
    public Optional<String> findDeletionBlocker(CaseRecordEntity record) {
        if (record == null) {
            return Optional.of("Patient not found.");
        }

        if (!record.isPendingDeletion()) {
            return Optional.of("Patient must be marked for deletion first.");
        }

        if (record.isLegalHold()) {
            return Optional.of("Patient is under a legal hold. Release the hold before deleting.");
        }

        LocalDateTime now = LocalDateTime.now(clock);

        if (record.getDeletionEligibleAt() == null
                || now.isBefore(record.getDeletionEligibleAt())) {
            return Optional.of("Patient is not yet eligible for permanent deletion.");
        }

        if (minimumRecordAgeDays > 0) {
            LocalDateTime anchor = retentionAnchor(record);

            // Missing history is treated conservatively: without a date the age cannot be proven.
            if (anchor == null || now.isBefore(anchor.plusDays(minimumRecordAgeDays))) {
                return Optional.of(
                        "Medical-record retention period of " + minimumRecordAgeDays
                                + " days has not elapsed."
                );
            }
        }

        return Optional.empty();
    }

    @Transactional
    @PreAuthorize("hasRole('ADMIN')")
    public PermanentDeletionResult permanentlyDeletePatient(
            Long caseId,
            String username
    ) {
        CaseRecordEntity record = caseRecordRepository.findById(caseId)
                .orElseThrow(() -> new InvalidWorkflowTransitionException("Patient not found."));

        findDeletionBlocker(record).ifPresent(reason -> {
            throw new InvalidWorkflowTransitionException(reason);
        });

        List<PatientFileEntity> files =
                patientFileRepository.findByCaseRecordIdOrderByFileDateDesc(caseId);

        // Queued in this transaction: if anything below fails, nothing is queued and nothing is deleted.
        List<Long> cleanupTaskIds = fileCleanupService.enqueue(
                caseId,
                files.stream().map(PatientFileEntity::getStoragePath).toList()
        );

        // Case id only; the patient's name and ID are intentionally not copied into the surviving audit trail.
        auditEventService.logEvent(
                caseId,
                "PATIENT_PERMANENTLY_DELETED",
                "Patient permanently deleted by " + username
                        + ". Deletion requested by " + record.getDeletionRequestedBy()
                        + ". " + files.size() + " stored file(s) queued for removal. "
                        + "External PACS data was not modified.",
                CaseRecordEntity.DELETION_PENDING,
                "DELETED",
                username,
                false
        );

        var shares = caseSecureShareRepository.findByCaseRecordId(caseId);

        for (var share : shares) {
            share.getFiles().clear();
            caseSecureShareRepository.save(share);
        }

        caseSecureShareRepository.flush();
        caseSecureShareRepository.deleteAll(shares);

        caseIssueRepository.deleteByCaseRecord(record);
        caseCorrectionRepository.deleteByCaseRecord(record);
        patientFileRepository.deleteAll(files);

        // 10162026 Phase 2 data that belongs to the case (tasks, status history, ...) removes itself here, in the
        // same transaction, so a failure rolls everything back together.
        purgers.orderedStream().forEach(purger -> purger.purge(caseId));

        caseRecordRepository.delete(record);

        // Force constraint violations now, while the whole operation can still be rolled back.
        caseRecordRepository.flush();

        runAfterCommit(cleanupTaskIds);

        return new PermanentDeletionResult(caseId, files.size());
    }

    /**
     * Places or releases a legal hold. A held patient cannot be permanently deleted.
     */
    @Transactional
    @PreAuthorize("hasRole('ADMIN')")
    public CaseRecordEntity setLegalHold(
            Long caseId,
            boolean hold,
            String reason,
            String username
    ) {
        if (reason == null || reason.isBlank()) {
            throw new InvalidWorkflowTransitionException("A reason is required to change a legal hold.");
        }

        CaseRecordEntity record = caseRecordRepository.findById(caseId)
                .orElseThrow(() -> new InvalidWorkflowTransitionException("Patient not found."));

        if (record.isLegalHold() == hold) {
            throw new InvalidWorkflowTransitionException(
                    hold ? "Patient is already under legal hold." : "Patient is not under legal hold."
            );
        }

        record.setLegalHold(hold);
        record.setLegalHoldReason(hold ? reason.trim() : null);
        record.setLegalHoldSetBy(hold ? username : null);
        record.setLegalHoldSetAt(hold ? LocalDateTime.now(clock) : null);

        CaseRecordEntity saved = caseRecordRepository.save(record);

        auditEventService.logAdminAuditEvent(
                hold ? "LEGAL_HOLD_PLACED" : "LEGAL_HOLD_RELEASED",
                saved,
                reason.trim(),
                hold ? "NO_HOLD" : "LEGAL_HOLD",
                hold ? "LEGAL_HOLD" : "NO_HOLD",
                username
        );

        return saved;
    }

    private LocalDateTime retentionAnchor(CaseRecordEntity record) {
        if (record.getCompletedDate() != null) {
            return record.getCompletedDate();
        }

        if (record.getProcessedDate() != null) {
            return record.getProcessedDate();
        }

        LocalDate scanned = record.getDateScanned();
        return scanned == null ? null : scanned.atStartOfDay();
    }

    private void runAfterCommit(List<Long> cleanupTaskIds) {
        if (cleanupTaskIds.isEmpty()) {
            return;
        }

        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    fileCleanupService.processTasks(cleanupTaskIds);
                }
            });
        } else {
            fileCleanupService.processTasks(cleanupTaskIds);
        }
    }

    public record PermanentDeletionResult(Long caseId, int filesQueued) {
    }
}
