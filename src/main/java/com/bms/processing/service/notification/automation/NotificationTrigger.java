package com.bms.processing.service.notification.automation;

import com.bms.processing.model.NotificationCategory;

import java.util.EnumSet;
import java.util.Optional;
import java.util.Set;

/**
 * The registry of what an automation rule can react to. Every entry is something the application really does detect
 * (a workflow transition, an issue, an order, a deterministic deadline condition) and maps to the notification category its
 * event is published under; a rule cannot name anything that is not listed, so an option here is never decoration.
 *
 * Administrators see {@link #label()} and {@link #description()}; the code is internal. {@link #conditions()} lists the
 * optional filters that make sense for the trigger, and {@link #variables()} the template placeholders that have a value
 * when it fires.
 */
public enum NotificationTrigger {

    PATIENT_CREATED("Patient case created", "A new patient case is added to the dashboard.", Group.CASES,
            NotificationCategory.PATIENT_CREATED, EnumSet.of(RuleCondition.SITE), false),
    IMAGES_RECEIVED("Images received", "A case is marked as acquired because its images arrived.", Group.CASES,
            NotificationCategory.IMAGES_RECEIVED, EnumSet.of(RuleCondition.SITE), false),
    PROCESSING_STARTED("Case processing started", "A case moves into Processing.", Group.CASES,
            NotificationCategory.PROCESSING_STARTED, EnumSet.of(RuleCondition.SITE), false),
    SLA_APPROACHING("Processing deadline approaching",
            "A case in processing is within a number of operating hours of its 30-hour turnaround deadline.", Group.DEADLINES,
            NotificationCategory.TURNAROUND_APPROACHING, EnumSet.of(RuleCondition.SITE, RuleCondition.APPROACHING_HOURS), true),
    SLA_EXCEEDED("Processing deadline exceeded", "A case in processing has used up its 30-hour turnaround.", Group.DEADLINES,
            NotificationCategory.TURNAROUND_EXCEEDED, EnumSet.of(RuleCondition.SITE), true),
    CASE_PROCESSED("Case processed", "A case is finalized and moves to Processed.", Group.CASES,
            NotificationCategory.CASE_PROCESSED, EnumSet.of(RuleCondition.SITE), false),
    CASE_COMPLETED("Case completed", "A case is completed.", Group.CASES,
            NotificationCategory.CASE_COMPLETED, EnumSet.of(RuleCondition.SITE), false),
    BLOCKING_ISSUE_CREATED("Blocking issue raised", "A case gets an issue that blocks its workflow.", Group.ISSUES,
            NotificationCategory.WORKFLOW_BLOCKER, EnumSet.of(RuleCondition.SITE), false),
    BLOCKING_ISSUE_RESOLVED("Blocking issue resolved", "A blocking issue is resolved and the case can move again.", Group.ISSUES,
            NotificationCategory.WORKFLOW_UNBLOCKED, EnumSet.of(RuleCondition.SITE), false),
    THIRD_PARTY_FAILURE("Third-party processing failure", "A processing vendor (IMEKA, DuraMap or Neuroreader) reports an error.", Group.ISSUES,
            NotificationCategory.THIRD_PARTY_FAILURE, EnumSet.of(RuleCondition.SITE, RuleCondition.VENDOR), false),
    ORDER_CREATED("CD or download-links order created", "BMS asks Prism for a CD or a set of download links.", Group.ORDERS,
            NotificationCategory.ORDER_CREATED, EnumSet.of(RuleCondition.SITE, RuleCondition.ORDER_TYPE), false),
    ORDER_READY_FOR_BMS("Order ready for BMS", "Prism has prepared an order and handed it to BMS.", Group.ORDERS,
            NotificationCategory.ORDER_READY_FOR_BMS, EnumSet.of(RuleCondition.SITE, RuleCondition.ORDER_TYPE), false),
    ORDER_OVERDUE("Order overdue", "An order Prism still has to prepare is past its deadline.", Group.ORDERS,
            NotificationCategory.ORDER_OVERDUE, EnumSet.of(RuleCondition.SITE, RuleCondition.ORDER_TYPE), true),
    STUDY_RECEIVED("Study received at BMS_CACHE", "The archive reports a new imaging study (or more series of one) and it has settled: it is waiting for intake review in Upcoming.",
            Group.INTAKE, NotificationCategory.STUDY_RECEIVED, EnumSet.noneOf(RuleCondition.class), false);

    /** How the triggers are grouped in the rule editor. */
    public enum Group {
        CASES("Case progress"),
        DEADLINES("Deadlines"),
        ISSUES("Issues and failures"),
        ORDERS("Patient orders"),
        INTAKE("Imaging intake");

        private final String label;

        Group(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }
    }

    private final String label;
    private final String description;
    private final Group group;
    private final NotificationCategory category;
    private final Set<RuleCondition> conditions;
    private final boolean condition;

    NotificationTrigger(String label, String description, Group group, NotificationCategory category, Set<RuleCondition> conditions,
                        boolean condition) {
        this.label = label;
        this.description = description;
        this.group = group;
        this.category = category;
        this.conditions = conditions;
        this.condition = condition;
    }

    public String label() {
        return label;
    }

    public String description() {
        return description;
    }

    public Group group() {
        return group;
    }

    /** The notification category the event is published under. */
    public NotificationCategory category() {
        return category;
    }

    /** The optional filters a rule on this trigger may use. */
    public Set<RuleCondition> conditions() {
        return conditions;
    }

    /**
     * True for a state that can end (a deadline passed, an order overdue) and so ends its notification when it does (see
     * the notification lifecycle); false for a moment in time (a case was completed).
     */
    public boolean isCondition() {
        return condition;
    }

    /** True when the trigger concerns a patient order. */
    public boolean concernsOrder() {
        return group == Group.ORDERS;
    }

    public static Optional<NotificationTrigger> forCategory(NotificationCategory category) {
        for (NotificationTrigger t : values()) {
            if (t.category == category) {
                return Optional.of(t);
            }
        }

        return Optional.empty();
    }
}
