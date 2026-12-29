package com.bms.processing.model;

/**
 * The channel a notification template is written for. Each channel has its own content: an email has a subject and a message of up to a
 * few thousand characters; an in-app notification has a short title and a short message and is read in the bell and on the Notifications
 * page. A rule that uses both channels names a template (or writes its own words) for each, and the two are never copied from one another.
 */
public enum TemplateChannel {
    EMAIL("Email"),
    IN_APP("In-app");

    private final String label;

    TemplateChannel(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }
}
