package com.bms.processing.model;

/**
 * Whether the condition a notification reported still needs attention. Stored on the notification, so it is the same for
 * every recipient. A recipient hiding it for themselves is a separate fact (see {@link NotificationState}).
 */
public enum NotificationLifecycle {
    /** The condition still applies. */
    ACTIVE,
    /** The condition no longer applies. The record is kept as history. */
    RESOLVED
}
