package com.bms.processing.model;

public enum TaskStatus {
    OPEN,
    IN_PROGRESS,
    BLOCKED,
    COMPLETED,
    CANCELED;

    /** Still needs work: counts toward queues and can become overdue. */
    public boolean isActive() {
        return this == OPEN || this == IN_PROGRESS || this == BLOCKED;
    }

    /**
     * Can be worked on right now: counts toward overdue. A BLOCKED task is still active (it stays in the lists, marked
     * as blocked) but is not actionable, so it is never counted or escalated as overdue.
     */
    public boolean isActionable() {
        return this == OPEN || this == IN_PROGRESS;
    }

    public boolean isClosed() {
        return !isActive();
    }
}
