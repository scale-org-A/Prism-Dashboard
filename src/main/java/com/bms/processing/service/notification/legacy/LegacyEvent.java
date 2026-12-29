package com.bms.processing.service.notification.legacy;

import com.bms.processing.service.notification.automation.NotificationTrigger;

import java.util.Optional;

/**
 * 10202026 The four event emails that exist since before automation rules (the "earlier email setup"): who they go to is a recipient group
 * named by the event key, what they say is an optional template with the same key. {@code trigger} is the automation trigger that announces
 * the same moment, so the two mechanisms can be told apart and a person is never emailed about one event twice; {@code CASE_ERROR} has no
 * counterpart yet.
 */
public enum LegacyEvent {

    PATIENT_CREATED("PATIENT_CREATED", "Patient created", NotificationTrigger.PATIENT_CREATED),
    CASE_FINALIZED("CASE_FINALIZED", "Patient processed", NotificationTrigger.CASE_PROCESSED),
    CASE_COMPLETED("CASE_COMPLETED", "Case completed", NotificationTrigger.CASE_COMPLETED),
    CASE_ERROR("CASE_ERROR", "Error reported", null);

    private final String key;
    private final String label;
    private final NotificationTrigger trigger;

    LegacyEvent(String key, String label, NotificationTrigger trigger) {
        this.key = key;
        this.label = label;
        this.trigger = trigger;
    }

    /** The recipient group and template key the earlier setup used. */
    public String key() {
        return key;
    }

    public String label() {
        return label;
    }

    /** The automation trigger for the same moment, or null when there is none. */
    public NotificationTrigger trigger() {
        return trigger;
    }

    public static Optional<LegacyEvent> byKey(String key) {
        for (LegacyEvent event : values()) {
            if (event.key.equals(key)) {
                return Optional.of(event);
            }
        }

        return Optional.empty();
    }
}
