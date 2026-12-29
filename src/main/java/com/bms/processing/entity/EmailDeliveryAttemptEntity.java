package com.bms.processing.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;

/** One try at sending a queued email: when, how it ended, and the exception type if it failed (never a message or an address). */
@Entity
@Table(name = "email_delivery_attempt")
public class EmailDeliveryAttemptEntity {

    public static final String SENT = "SENT";
    public static final String FAILED = "FAILED";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "outbox_id", nullable = false)
    private Long outboxId;

    @Column(name = "attempt_no", nullable = false)
    private int attemptNo;

    @Column(name = "attempted_at", nullable = false)
    private Instant attemptedAt;

    @Column(nullable = false, length = 10)
    private String outcome;

    @Column(name = "error_type", length = 200)
    private String errorType;

    public EmailDeliveryAttemptEntity() {
    }

    public EmailDeliveryAttemptEntity(Long outboxId, int attemptNo, Instant attemptedAt, String outcome, String errorType) {
        this.outboxId = outboxId;
        this.attemptNo = attemptNo;
        this.attemptedAt = attemptedAt;
        this.outcome = outcome;
        this.errorType = errorType;
    }

    public Long getId() {
        return id;
    }

    public Long getOutboxId() {
        return outboxId;
    }

    public int getAttemptNo() {
        return attemptNo;
    }

    public Instant getAttemptedAt() {
        return attemptedAt;
    }

    public String getOutcome() {
        return outcome;
    }

    public String getErrorType() {
        return errorType;
    }
}
