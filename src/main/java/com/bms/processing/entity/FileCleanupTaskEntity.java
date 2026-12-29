package com.bms.processing.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * A physical file that must be removed from local storage.
 *
 * Rows are written in the same transaction that deletes the database records
 * referencing the file, so a crash or filesystem error after commit can never
 * leave an untracked orphan: the task stays PENDING and is retried.
 * Deliberately has no foreign key to case_record, because the case row is gone
 * by the time the file is removed.
 */
@Entity
@Table(
        name = "file_cleanup_task",
        indexes = @Index(name = "idx_file_cleanup_task_status", columnList = "status, next_attempt_at")
)
public class FileCleanupTaskEntity {

    public static final String PENDING = "PENDING";
    public static final String DONE = "DONE";
    /** Needs an administrator: the path was rejected or retries were exhausted. */
    public static final String FAILED = "FAILED";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "storage_path", nullable = false, length = 1000)
    private String storagePath;

    /** Informational only; the case no longer exists once the task is queued. */
    @Column(name = "case_record_id")
    private Long caseRecordId;

    @Column(name = "status", nullable = false, length = 20)
    private String status = PENDING;

    @Column(name = "attempts", nullable = false)
    private int attempts = 0;

    @Column(name = "last_error", length = 500)
    private String lastError;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt = LocalDateTime.now();

    @Column(name = "next_attempt_at", nullable = false)
    private LocalDateTime nextAttemptAt = LocalDateTime.now();

    @Column(name = "completed_at")
    private LocalDateTime completedAt;

    public Long getId() {
        return id;
    }

    public String getStoragePath() {
        return storagePath;
    }

    public void setStoragePath(String storagePath) {
        this.storagePath = storagePath;
    }

    public Long getCaseRecordId() {
        return caseRecordId;
    }

    public void setCaseRecordId(Long caseRecordId) {
        this.caseRecordId = caseRecordId;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public int getAttempts() {
        return attempts;
    }

    public void setAttempts(int attempts) {
        this.attempts = attempts;
    }

    public String getLastError() {
        return lastError;
    }

    public void setLastError(String lastError) {
        this.lastError = lastError == null || lastError.length() <= 500
                ? lastError
                : lastError.substring(0, 500);
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    public LocalDateTime getNextAttemptAt() {
        return nextAttemptAt;
    }

    public void setNextAttemptAt(LocalDateTime nextAttemptAt) {
        this.nextAttemptAt = nextAttemptAt;
    }

    public LocalDateTime getCompletedAt() {
        return completedAt;
    }

    public void setCompletedAt(LocalDateTime completedAt) {
        this.completedAt = completedAt;
    }
}
