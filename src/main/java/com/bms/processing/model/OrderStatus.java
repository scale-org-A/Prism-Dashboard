package com.bms.processing.model;

/**
 * Where a patient order is. Prism owns REQUESTED, IN_PROGRESS and BLOCKED (its fulfilment clock runs until READY_FOR_BMS);
 * BMS owns READY_FOR_BMS and the final COMPLETED.
 */
public enum OrderStatus {
    REQUESTED("Requested"),
    IN_PROGRESS("In progress"),
    BLOCKED("Blocked"),
    READY_FOR_BMS("Ready for BMS"),
    COMPLETED("Completed"),
    CANCELLED("Cancelled");

    private final String label;

    OrderStatus(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }

    /** Neither finished nor cancelled. */
    public boolean isOpen() {
        return this != COMPLETED && this != CANCELLED;
    }

    /** Prism still has work to do: its fulfilment clock is running. */
    public boolean isWithPrism() {
        return this == REQUESTED || this == IN_PROGRESS || this == BLOCKED;
    }

    /** Prism's files are final and BMS may download and share them. */
    public boolean isDeliverable() {
        return this == READY_FOR_BMS || this == COMPLETED;
    }
}
