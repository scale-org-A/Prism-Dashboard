package com.bms.processing.model;

public enum EmailOutboxStatus {
    PENDING,
    SENDING,
    SENT,
    /** Gave up after the maximum number of attempts; needs a person. */
    FAILED,
    /** An administrator discarded it. */
    DISCARDED
}
