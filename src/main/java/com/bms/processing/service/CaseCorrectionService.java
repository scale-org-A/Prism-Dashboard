package com.bms.processing.service;

import com.bms.processing.entity.CaseCorrectionEntity;
import com.bms.processing.entity.CaseIssueEntity;
import com.bms.processing.entity.CaseRecordEntity;
import com.bms.processing.model.CaseIssueSource;
import com.bms.processing.model.CaseIssueStatus;
import com.bms.processing.model.CaseIssueType;
import com.bms.processing.model.CorrectionStatus;
import com.bms.processing.model.PatientStatus;
import com.bms.processing.repository.CaseCorrectionRepository;
import com.bms.processing.repository.CaseIssueRepository;
import com.bms.processing.repository.CaseRecordRepository;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Correction cycles for cases that already reached COMPLETED.
 *
 * <pre>
 *   COMPLETED --request--> REPORT_CORRECTION_REQUIRED --complete--> COMPLETED | PROCESSED
 *                                     \--cancel--> COMPLETED
 * </pre>
 *
 * Guarantees:
 * <ul>
 *   <li>The case's {@code completedDate} is never changed by any step here; each cycle snapshots it.</li>
 *   <li>A reason is required to open, and resolution notes to close; both are stored with who and when.</li>
 *   <li>At most one cycle per case is open; closed cycles are kept as history.</li>
 *   <li>Opening and closing are restricted by {@code CorrectionPolicy} (administrators by default).</li>
 * </ul>
 */
@Service
public class CaseCorrectionService {

    /** States a finished correction may return the case to. */
    static final Set<PatientStatus> RETURN_TARGETS = Set.of(PatientStatus.COMPLETED, PatientStatus.PROCESSED);

    private static final int MAX_TEXT_LENGTH = 4000;

    private final CaseCorrectionRepository corrections;
    private final CaseRecordRepository cases;
    private final CaseIssueRepository issues;
    private final CaseIssueService issueService;
    private final AuditEventService auditEventService;
    private final Clock clock;

    public CaseCorrectionService(
            CaseCorrectionRepository corrections,
            CaseRecordRepository cases,
            CaseIssueRepository issues,
            CaseIssueService issueService,
            AuditEventService auditEventService,
            Clock clock
    ) {
        this.corrections = corrections;
        this.cases = cases;
        this.issues = issues;
        this.issueService = issueService;
        this.auditEventService = auditEventService;
        this.clock = clock;
    }

    @Transactional
    @PreAuthorize("@correctionPolicy.canRequest(authentication)")
    public CaseCorrectionEntity requestCorrection(Long caseId, String reason, String username) {
        String cleanReason = requireText(reason, "A correction reason is required.");

        CaseRecordEntity record = lockCase(caseId);

        if (record.isPendingDeletion()) {
            throw new InvalidWorkflowTransitionException(
                    "This patient is pending deletion and cannot be modified. Restore the patient first."
            );
        }

        if (record.getPatientStatus() != PatientStatus.COMPLETED) {
            throw new InvalidWorkflowTransitionException(
                    "Only completed cases can be reopened for correction."
            );
        }

        if (corrections.existsByCaseAndStatus(caseId, CorrectionStatus.OPEN)) {
            throw new InvalidWorkflowTransitionException(
                    "This case already has a correction in progress."
            );
        }

        LocalDateTime now = LocalDateTime.now(clock);
        int number = corrections.findMaxCorrectionNumber(caseId) + 1;

        CaseCorrectionEntity correction = new CaseCorrectionEntity();
        correction.setCaseRecord(record);
        correction.setCorrectionNumber(number);
        correction.setStatus(CorrectionStatus.OPEN);
        // Snapshot only; the case keeps its own completedDate untouched.
        correction.setOriginalCompletedAt(record.getCompletedDate());
        correction.setReason(cleanReason);
        correction.setRequestedBy(username);
        correction.setRequestedAt(now);

        record.setPatientStatus(PatientStatus.REPORT_CORRECTION_REQUIRED);
        cases.save(record);

        // Surfaces the case in the Errors view alongside other blocking work.
        CaseIssueEntity issue = issueService.createIssue(
                record,
                CaseIssueSource.ADMINISTRATIVE,
                CaseIssueType.REPORT_CORRECTION,
                true,
                "Correction #" + number,
                cleanReason,
                username
        );
        correction.setIssueId(issue.getId());

        CaseCorrectionEntity saved = corrections.save(correction);

        auditEventService.logTimelineEvent(
                "CORRECTION_REQUESTED",
                record,
                "Correction #" + number + " requested",
                PatientStatus.COMPLETED.name(),
                PatientStatus.REPORT_CORRECTION_REQUIRED.name() + " - " + cleanReason,
                username
        );

        return saved;
    }

    /**
     * Closes the open correction and returns the case to a finalized state.
     *
     * @param returnTo COMPLETED (default choice) or PROCESSED when the corrected case must go through
     *                 completion again; either way the original completion timestamp is retained
     */
    @Transactional
    @PreAuthorize("@correctionPolicy.canResolve(authentication)")
    public CaseCorrectionEntity completeCorrection(
            Long correctionId,
            PatientStatus returnTo,
            String resolutionNotes,
            String username
    ) {
        String notes = requireText(resolutionNotes, "Resolution notes are required.");

        if (returnTo == null || !RETURN_TARGETS.contains(returnTo)) {
            throw new InvalidWorkflowTransitionException(
                    "A corrected case can only be returned to Completed or Processed."
            );
        }

        CaseCorrectionEntity correction = openCorrection(correctionId);
        CaseRecordEntity record = lockCase(correction.getCaseRecord().getId());

        resolveCorrectionIssue(correction, username, "Correction completed: " + notes);

        if (returnTo == PatientStatus.COMPLETED) {
            boolean blockedByOtherIssue = issues
                    .findByCaseRecordAndStatus(record, CaseIssueStatus.ACTIVE)
                    .stream()
                    .anyMatch(issue -> Boolean.TRUE.equals(issue.getBlocking()));

            if (blockedByOtherIssue) {
                throw new InvalidWorkflowTransitionException(
                        "Resolve the case's other blocking issues before returning it to Completed."
                );
            }
        }

        return close(correction, record, CorrectionStatus.COMPLETED, returnTo, notes, username,
                "CORRECTION_COMPLETED", "Correction #" + correction.getCorrectionNumber() + " completed");
    }

    /** Abandons an open correction (for example one opened by mistake); the case returns to COMPLETED. */
    @Transactional
    @PreAuthorize("@correctionPolicy.canResolve(authentication)")
    public CaseCorrectionEntity cancelCorrection(Long correctionId, String notes, String username) {
        String cleanNotes = requireText(notes, "A reason for cancelling the correction is required.");

        CaseCorrectionEntity correction = openCorrection(correctionId);
        CaseRecordEntity record = lockCase(correction.getCaseRecord().getId());

        resolveCorrectionIssue(correction, username, "Correction cancelled: " + cleanNotes);

        return close(correction, record, CorrectionStatus.CANCELLED, PatientStatus.COMPLETED, cleanNotes, username,
                "CORRECTION_CANCELLED", "Correction #" + correction.getCorrectionNumber() + " cancelled");
    }

    @Transactional(readOnly = true)
    @PreAuthorize("@access.canRead(authentication)")
    public List<CaseCorrectionEntity> findHistory(Long caseId) {
        return corrections.findHistory(caseId);
    }

    @Transactional(readOnly = true)
    @PreAuthorize("@access.canRead(authentication)")
    public java.util.Optional<CaseCorrectionEntity> findOpen(Long caseId) {
        return corrections.findByCaseAndStatus(caseId, CorrectionStatus.OPEN);
    }

    /** One batched query for list views. */
    @Transactional(readOnly = true)
    @PreAuthorize("@access.canRead(authentication)")
    public Map<Long, CorrectionSummary> summarize(java.util.Collection<Long> caseIds) {
        Map<Long, CorrectionSummary> result = new HashMap<>();

        if (caseIds == null || caseIds.isEmpty()) {
            return result;
        }

        Map<Long, Map<CorrectionStatus, Long>> counts = new HashMap<>();

        for (var row : corrections.countByCaseAndStatus(caseIds)) {
            counts.computeIfAbsent(row.getCaseId(), id -> new EnumMap<>(CorrectionStatus.class))
                    .put(row.getStatus(), row.getTotal());
        }

        counts.forEach((caseId, byStatus) -> {
            long total = byStatus.values().stream().mapToLong(Long::longValue).sum();
            result.put(caseId, new CorrectionSummary(total, byStatus.getOrDefault(CorrectionStatus.OPEN, 0L) > 0));
        });

        return result;
    }

    // ------------------------------------------------------------------ internals

    private CaseCorrectionEntity close(
            CaseCorrectionEntity correction,
            CaseRecordEntity record,
            CorrectionStatus outcome,
            PatientStatus returnTo,
            String notes,
            String username,
            String auditType,
            String auditTarget
    ) {
        correction.setStatus(outcome);
        correction.setResolutionNotes(notes);
        correction.setResolvedBy(username);
        correction.setResolvedAt(LocalDateTime.now(clock));
        correction.setReturnedToStatus(returnTo);

        // completedDate is deliberately not touched.
        record.setPatientStatus(returnTo);
        cases.save(record);

        CaseCorrectionEntity saved = corrections.save(correction);

        auditEventService.logTimelineEvent(
                auditType,
                record,
                auditTarget,
                PatientStatus.REPORT_CORRECTION_REQUIRED.name(),
                returnTo.name() + " - " + notes,
                username
        );

        return saved;
    }

    private void resolveCorrectionIssue(CaseCorrectionEntity correction, String username, String note) {
        if (correction.getIssueId() == null) {
            return;
        }

        issues.findById(correction.getIssueId())
                .filter(issue -> issue.getStatus() == CaseIssueStatus.ACTIVE)
                .ifPresent(issue -> issueService.resolveIssue(issue, username, note));
    }

    private CaseCorrectionEntity openCorrection(Long correctionId) {
        CaseCorrectionEntity correction = corrections.findById(correctionId)
                .orElseThrow(() -> new InvalidWorkflowTransitionException("Correction not found."));

        if (!correction.isOpen()) {
            throw new InvalidWorkflowTransitionException("This correction is already closed.");
        }

        return correction;
    }

    /** Row lock so two administrators cannot open or close corrections for one case at the same time. */
    private CaseRecordEntity lockCase(Long caseId) {
        return cases.findByIdForUpdate(caseId)
                .orElseThrow(() -> new InvalidWorkflowTransitionException("Patient not found."));
    }

    private String requireText(String value, String message) {
        if (value == null || value.isBlank()) {
            throw new InvalidWorkflowTransitionException(message);
        }

        String trimmed = value.trim();

        if (trimmed.length() > MAX_TEXT_LENGTH) {
            throw new InvalidWorkflowTransitionException(
                    "Text is too long (maximum " + MAX_TEXT_LENGTH + " characters)."
            );
        }

        return trimmed;
    }

    public record CorrectionSummary(long total, boolean open) {
    }
}
