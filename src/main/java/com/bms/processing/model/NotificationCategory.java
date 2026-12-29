package com.bms.processing.model;

/** What a notification is about. Labels are generic on purpose: they appear in emails and push previews. */
public enum NotificationCategory {
    INCOMING_STUDY_REVIEW("Incoming study needs review"),
    DEMOGRAPHIC_MISMATCH("Study demographics differ from the case"),
    INCOMPLETE_TRANSFER("Incomplete image transfer"),
    CASE_ASSIGNED("Case assigned to you"),
    TASK_ASSIGNED("Task assigned to you"),
    TASK_DUE_SOON("Task approaching its deadline"),
    TASK_OVERDUE("Task overdue"),
    SLA_EXCEEDED("Case SLA exceeded"),
    THIRD_PARTY_FAILURE("Third-party processing failure"),
    PROTOCOL_VALIDATION_FAILED("Protocol validation needs attention"),
    SECURE_SHARE_EXPIRING("Secure share expiring"),
    SECURE_SHARE_DELIVERY_FAILED("Secure share email not delivered"),
    WORKFLOW_BLOCKER("Case blocked"),
    SYSTEM_HEALTH("System health problem"),
    EMAIL_DELIVERY_FAILED("Email delivery failed"),
    ORDER_CREATED("Urgent patient order received"),
    ORDER_CLAIMED("Patient order claimed"),
    ORDER_DEADLINE_NEAR("Patient order nearing its deadline"),
    ORDER_OVERDUE("Patient order overdue"),
    ORDER_BLOCKED("Patient order blocked"),
    ORDER_READY_FOR_BMS("Patient order ready for BMS"),
    ORDER_COMPLETED("Patient order completed"),
    ORDER_CANCELLED("Patient order cancelled"),
    ORDER_ESCALATED("Patient order escalated to the Prism lead"),
    TURNAROUND_EXCEEDED("Processing turnaround exceeded"),
    WORKFLOW_UNBLOCKED("Blocking issue resolved"),
    // 10182026 automation rules: events that notify nobody until an administrator's rule names recipients (see DefaultRoutes)
    PATIENT_CREATED("Patient case created"),
    IMAGES_RECEIVED("Images received"),
    PROCESSING_STARTED("Processing started"),
    TURNAROUND_APPROACHING("Processing turnaround approaching"),
    CASE_PROCESSED("Case processed"),
    CASE_COMPLETED("Case completed"),
    // 10202026 the BMS_CACHE study-arrival relay: a new study was reported by the archive and is waiting for intake review
    STUDY_RECEIVED("New study received");

    private final String label;

    NotificationCategory(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }
}
