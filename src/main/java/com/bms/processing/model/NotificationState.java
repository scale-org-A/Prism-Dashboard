package com.bms.processing.model;

/**
 * A notification as one recipient sees it. ACTIVE: the condition still needs attention and the recipient has not hidden it.
 * RESOLVED: the condition no longer exists (for everybody). DISMISSED: this recipient hid it; nothing else changed.
 * RESOLVED wins over DISMISSED, because the end of the condition is the fact that matters.
 */
public enum NotificationState {
    ACTIVE("Active"),
    RESOLVED("Resolved"),
    DISMISSED("Dismissed");

    private final String label;

    NotificationState(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }
}
