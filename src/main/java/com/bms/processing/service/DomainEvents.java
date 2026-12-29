package com.bms.processing.service;

/**
 * Small events published by core services so that other modules (notifications, health) can react without the core
 * services knowing about them. They carry ids and creator names only, never patient data or free text.
 */
public final class DomainEvents {

    private DomainEvents() {
    }

    /** A case issue was created. Listen AFTER_COMMIT. */
    public record CaseIssueCreated(Long issueId, Long caseId, boolean blocking, String createdBy) {
    }

    /** A case issue was resolved. Listen AFTER_COMMIT. {@code resolvedBy} is a login name, not a subject. */
    public record CaseIssueResolved(Long issueId, Long caseId, boolean blocking, String resolvedBy) {
    }

    /**
     * The workflow status of a case changed, by whichever code path. Published by {@link CaseStatusEventListener} from the
     * persistence layer. Listen AFTER_COMMIT, on the same thread (case ownership reads the signed-in person from it).
     */
    public record CaseStatusChanged(Long caseId, com.bms.processing.model.PatientStatus from, com.bms.processing.model.PatientStatus to,
                                    java.time.Instant at) {

        public CaseStatusChanged(Long caseId, com.bms.processing.model.PatientStatus from, com.bms.processing.model.PatientStatus to) {
            this(caseId, from, to, null);
        }
    }

    /** A case was created, with the status it started in. Listen AFTER_COMMIT, on the same thread. */
    public record CaseCreated(Long caseId, com.bms.processing.model.PatientStatus status, java.time.Instant at) {
    }

    /**
     * A secure-share email (link or verification code) could not be sent. Published even when the surrounding transaction
     * rolls back, so listeners must NOT depend on that transaction (use a plain event listener).
     */
    public record SecureShareDeliveryFailed(Long shareId, Long caseId, String createdBy) {
    }
}
