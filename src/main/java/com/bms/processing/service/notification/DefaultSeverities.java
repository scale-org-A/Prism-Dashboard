package com.bms.processing.service.notification;

import com.bms.processing.model.NotificationCategory;
import com.bms.processing.model.NotificationSeverity;

/**
 * 10202026 The severity every kind of event is announced with, in one place so the scale is applied the same way everywhere
 * (see {@link NotificationSeverity} for what each level means). A trigger asks here instead of choosing a level of its own.
 *
 * <p>Severity is about the event, never about a task's priority: an urgent task does not make its notifications critical.
 * CRITICAL is not the default of any category: only a confirmed major incident is critical, and today that is a component the
 * administrators marked critical being reported down (decided where the health change is announced, see
 * {@link #forHealth}).
 */
public final class DefaultSeverities {

    private DefaultSeverities() {
    }

    public static NotificationSeverity of(NotificationCategory category) {
        return switch (category) {
            // routine events somebody should act on
            case INCOMING_STUDY_REVIEW, ORDER_CREATED, ORDER_READY_FOR_BMS, ORDER_DEADLINE_NEAR, TASK_DUE_SOON, TURNAROUND_APPROACHING,
                 CASE_PROCESSED, STUDY_RECEIVED -> NotificationSeverity.NORMAL;
            // time-sensitive exceptions
            case DEMOGRAPHIC_MISMATCH, INCOMPLETE_TRANSFER, TASK_OVERDUE, SLA_EXCEEDED, THIRD_PARTY_FAILURE, PROTOCOL_VALIDATION_FAILED,
                 SECURE_SHARE_DELIVERY_FAILED, WORKFLOW_BLOCKER, SYSTEM_HEALTH, EMAIL_DELIVERY_FAILED, ORDER_OVERDUE, ORDER_BLOCKED,
                 ORDER_ESCALATED, TURNAROUND_EXCEEDED -> NotificationSeverity.HIGH;
            // something to know
            case CASE_ASSIGNED, TASK_ASSIGNED, SECURE_SHARE_EXPIRING, ORDER_CLAIMED, ORDER_COMPLETED, ORDER_CANCELLED, WORKFLOW_UNBLOCKED,
                 PATIENT_CREATED, IMAGES_RECEIVED, PROCESSING_STARTED, CASE_COMPLETED -> NotificationSeverity.INFO;
        };
    }

    /** A recovery is information; a critical component being down is the one confirmed major incident; anything else that is wrong is high. */
    public static NotificationSeverity forHealth(boolean recovered, boolean down, boolean criticalComponent) {
        if (recovered) {
            return NotificationSeverity.INFO;
        }

        return down && criticalComponent ? NotificationSeverity.CRITICAL : NotificationSeverity.HIGH;
    }
}
