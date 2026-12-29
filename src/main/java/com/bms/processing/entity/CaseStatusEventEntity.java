package com.bms.processing.entity;

import com.bms.processing.model.PatientStatus;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;

import java.time.Instant;

/**
 * One workflow transition of a case, with the time it happened and who did it. Rows are written by
 * {@code CaseStatusEventListener}, which sees every change of the status column no matter which code made it, and are
 * never updated. Cases that moved before this table existed have no rows: their history is derived elsewhere and is
 * labelled as such, never invented here.
 */
@Entity
@Table(name = "case_status_event", indexes = @Index(name = "idx_case_status_event_case", columnList = "case_record_id, occurred_at"))
public class CaseStatusEventEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "case_record_id", nullable = false)
    private Long caseRecordId;

    /** Null for the creation of the case. */
    @Enumerated(EnumType.STRING)
    @Column(name = "from_status", length = 40)
    private PatientStatus fromStatus;

    @Enumerated(EnumType.STRING)
    @Column(name = "to_status", nullable = false, length = 40)
    private PatientStatus toStatus;

    @Column(name = "occurred_at", nullable = false)
    private Instant occurredAt;

    @Column(nullable = false)
    private String actor;

    public Long getId() {
        return id;
    }

    public Long getCaseRecordId() {
        return caseRecordId;
    }

    public PatientStatus getFromStatus() {
        return fromStatus;
    }

    public PatientStatus getToStatus() {
        return toStatus;
    }

    public Instant getOccurredAt() {
        return occurredAt;
    }

    public String getActor() {
        return actor;
    }
}
