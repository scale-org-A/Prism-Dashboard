package com.bms.processing.model;

/** Why a notification was resolved. Stored as the enum name (a short code, never free text). */
public enum ResolutionReason {
    CASE_PROCESSED("The case was processed"),
    CASE_COMPLETED("The case was completed"),
    CASE_LEFT_PROCESSING("The case is no longer in processing"),
    TURNAROUND_CLEARED("The case is no longer past its turnaround"),
    DEADLINE_CHANGED("The case has a new deadline"),
    SLA_CLEARED("The case is no longer past the SLA target"),
    ISSUE_RESOLVED("The blocking issue was resolved"),
    VENDOR_RECOVERED("The third-party step no longer reports an error"),
    ORDER_READY("The order was prepared for BMS"),
    ORDER_COMPLETED("The order was completed"),
    ORDER_CANCELLED("The order was cancelled"),
    ORDER_UNBLOCKED("The order is no longer blocked"),
    TASK_COMPLETED("The task was completed"),
    TASK_CANCELLED("The task was cancelled"),
    TASK_DEADLINE_CHANGED("The task has a new due time"),
    DATA_RECEIVED("The missing data was received"),
    VALIDATION_PASSED("The study now meets its protocol"),
    CONDITION_ENDED("The condition no longer applies");

    private final String label;

    ResolutionReason(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }

    /** Reads a stored code; an unknown or empty code is shown generically instead of failing. */
    public static String labelOf(String code) {
        if (code == null || code.isBlank()) {
            return "";
        }

        try {
            return valueOf(code).label();
        } catch (IllegalArgumentException ex) {
            return CONDITION_ENDED.label();
        }
    }
}
