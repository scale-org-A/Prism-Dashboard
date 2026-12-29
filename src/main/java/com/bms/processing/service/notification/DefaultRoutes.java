package com.bms.processing.service.notification;

import com.bms.processing.model.NotificationCategory;
import com.bms.processing.model.RouteTargetType;

import java.util.List;

/**
 * Who is told when nobody has configured routing for a category. These are starting points, not policy: which roles
 * should receive which categories is an organizational decision, changed on the routing page (administrators).
 */
public final class DefaultRoutes {

    public record Target(RouteTargetType type, String value) {
    }

    private DefaultRoutes() {
    }

    public static List<Target> forCategory(NotificationCategory category) {
        return switch (category) {
            case INCOMING_STUDY_REVIEW, DEMOGRAPHIC_MISMATCH, INCOMPLETE_TRANSFER ->
                    List.of(new Target(RouteTargetType.ROLE, "ADMIN"), new Target(RouteTargetType.ROLE, "USER"));
            case TASK_ASSIGNED, TASK_DUE_SOON, TASK_OVERDUE ->
                    List.of(new Target(RouteTargetType.TASK_ASSIGNEE, null));
            // explicit recipients only (ORDER_ESCALATED: the Prism leads chosen by the order deadline job)
            case CASE_ASSIGNED, SECURE_SHARE_EXPIRING, SECURE_SHARE_DELIVERY_FAILED, ORDER_ESCALATED ->
                    List.of();
            case SLA_EXCEEDED, PROTOCOL_VALIDATION_FAILED, WORKFLOW_BLOCKER, TURNAROUND_EXCEEDED, WORKFLOW_UNBLOCKED ->
                    List.of(new Target(RouteTargetType.CASE_OWNER, null), new Target(RouteTargetType.ROLE, "ADMIN"));
            case THIRD_PARTY_FAILURE ->
                    List.of(new Target(RouteTargetType.CASE_OWNER, null), new Target(RouteTargetType.ROLE, "ADMIN"),
                            new Target(RouteTargetType.ROLE, "USER"));
            case SYSTEM_HEALTH ->
                    List.of(new Target(RouteTargetType.ROLE, "SYSTEM_ADMIN"));
            case ORDER_CREATED, ORDER_DEADLINE_NEAR, ORDER_OVERDUE ->
                    List.of(new Target(RouteTargetType.GROUP, "PRISM"));
            // both sides need to know: the reason is on the order, never in the notification
            case ORDER_BLOCKED ->
                    List.of(new Target(RouteTargetType.GROUP, "PRISM"), new Target(RouteTargetType.GROUP, "BMS"));
            case ORDER_READY_FOR_BMS, ORDER_CLAIMED ->
                    List.of(new Target(RouteTargetType.GROUP, "BMS"));
            case ORDER_COMPLETED ->
                    List.of(new Target(RouteTargetType.GROUP, "PRISM"));
            case ORDER_CANCELLED ->
                    List.of(new Target(RouteTargetType.GROUP, "PRISM"), new Target(RouteTargetType.GROUP, "BMS"));
            case EMAIL_DELIVERY_FAILED ->
                    List.of(new Target(RouteTargetType.ROLE, "SYSTEM_ADMIN"), new Target(RouteTargetType.ROLE, "ADMIN"));
            // 10202026 a new study reported by the archive relay: the Prism team does the intake review
            case STUDY_RECEIVED ->
                    List.of(new Target(RouteTargetType.GROUP, "PRISM"));
            // 10182026: nobody unless an automation rule names recipients
            case PATIENT_CREATED, IMAGES_RECEIVED, PROCESSING_STARTED, TURNAROUND_APPROACHING, CASE_PROCESSED, CASE_COMPLETED ->
                    List.of();
        };
    }
}
