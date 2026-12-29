package com.bms.processing.service.notification.automation;

import java.util.Optional;

/**
 * The registry of placeholders an email template may use: {@code {{site}}}, {@code {{caseStatus}}} and so on. A template can name
 * nothing else; a placeholder is replaced by plain text and is never evaluated, so there is no way to reach application data
 * beyond this list.
 *
 * {@link #phi()} marks placeholders that carry patient information. They are off by default
 * ({@code prism.notifications.phi-in-email-enabled}), never allowed in a subject line and never sent to an outside address.
 */
public enum TemplateVariable {
    EVENT("event", "What happened", "The name of the event, for example \"Case completed\".", false, "Case completed"),
    SITE("site", "Site", "The imaging site of the case.", false, "Example Imaging Center"),
    CASE_STATUS("caseStatus", "Case status", "Where the case is in the workflow.", false, "Processing"),
    OPERATOR("operator", "Assigned operator", "The person handling the case, if someone is assigned.", false, "Sample Operator"),
    DEADLINE("deadline", "Deadline", "The processing deadline or the order due time.", false, "Oct 20, 2026 4:00 PM"),
    ISSUE_TYPE("issueType", "Issue type", "The kind of issue, never its description.", false, "Missing data"),
    ORDER_TYPE("orderType", "Order type", "CD or download links.", false, "CD"),
    VENDOR("vendor", "Vendor", "The processing vendor that failed.", false, "IMEKA"),
    WHEN("when", "When it happened", "The time of the event.", false, "Oct 18, 2026 9:15 AM"),
    LINK("link", "Dashboard link", "A link to sign in to Prism. It leads to the sign-in page and shows nothing without a login.", false,
            "https://prism.example.test/notifications"),
    PATIENT_NAME("patientName", "Patient name", "Patient information. Off by default; never in a subject or sent outside.", true, "Sample Patient"),
    PATIENT_ID("patientId", "Patient ID", "Patient information. Off by default; never in a subject or sent outside.", true, "SAMPLE-0001"),
    PATIENT_FIRST_INITIAL("patientFirstInitial", "Patient first initial", "First letter of patient first name. Protected patient information.", true, "J"),
    PATIENT_LAST_NAME("patientLastName", "Patient last name", "Patient family name. Protected patient information.", true, "Smith");

    private final String code;
    private final String label;
    private final String description;
    private final boolean phi;
    private final String sample;

    TemplateVariable(String code, String label, String description, boolean phi, String sample) {
        this.code = code;
        this.label = label;
        this.description = description;
        this.phi = phi;
        this.sample = sample;
    }

    /** The name used between the braces. */
    public String code() {
        return code;
    }

    public String label() {
        return label;
    }

    public String description() {
        return description;
    }

    /** Carries patient information. */
    public boolean phi() {
        return phi;
    }

    /** Synthetic value for previews and test emails. Never a real person's data. */
    public String sample() {
        return sample;
    }

    /**
     * Whether an in-app notification may use it. Never patient information (a notification is shown on shared screens and kept as
     * history), and not the sign-in link (the notification is itself the way in: a click opens what it is about).
     */
    public boolean allowedInApp() {
        return !phi && this != LINK;
    }

    /** What to type in a template. */
    public String placeholder() {
        return "{{" + code + "}}";
    }

    /** Whether the event has a value for it. */
    public boolean availableFor(NotificationTrigger trigger) {
        return switch (this) {
            case DEADLINE -> trigger == NotificationTrigger.SLA_APPROACHING || trigger == NotificationTrigger.SLA_EXCEEDED
                    || trigger == NotificationTrigger.ORDER_CREATED || trigger == NotificationTrigger.ORDER_OVERDUE;
            case ISSUE_TYPE -> trigger == NotificationTrigger.BLOCKING_ISSUE_CREATED || trigger == NotificationTrigger.BLOCKING_ISSUE_RESOLVED;
            case ORDER_TYPE -> trigger.concernsOrder();
            case VENDOR -> trigger == NotificationTrigger.THIRD_PARTY_FAILURE;
            case OPERATOR, CASE_STATUS, PATIENT_NAME, PATIENT_ID, PATIENT_FIRST_INITIAL, PATIENT_LAST_NAME -> true;
            default -> true;
        };
    }

    public static Optional<TemplateVariable> byCode(String code) {
        for (TemplateVariable v : values()) {
            if (v.code.equals(code)) {
                return Optional.of(v);
            }
        }

        return Optional.empty();
    }
}
