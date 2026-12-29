package com.bms.processing.service.task;

import java.time.Instant;

/**
 * Domain events published by the task and ownership services. The notification module listens to them; these services
 * know nothing about notifications. They carry ids only, never patient data or task titles.
 */
public final class TaskEvents {

    private TaskEvents() {
    }

    /** A task was assigned or reassigned to {@code assigneeUserId}. */
    public record TaskAssigned(Long taskId, String assigneeUserId, String actorUserId) {
    }

    public enum DeadlineKind {
        DUE_SOON, OVERDUE
    }

    /** A task is close to or past its due time. Published repeatedly by the deadline job; consumers de-duplicate. */
    public record TaskDeadline(Long taskId, DeadlineKind kind, Instant dueAt, String assigneeUserId, String createdByUserId) {
    }

    /**
     * 10192026 A task was completed, cancelled, reopened or given a new due time. Ends the task's deadline alerts (see TaskCondition);
     * it carries the id only.
     */
    public record TaskChanged(Long taskId) {
    }

    /** A case was given an owner. */
    public record CaseAssigned(Long caseId, String ownerUserId, String actorUserId) {
    }
}
