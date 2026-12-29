package com.bms.processing.entity;

import com.bms.processing.model.ThirdPartyStatus;
import com.bms.processing.model.Vendor;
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

/** A change of one vendor's status on a case (sent, completed, error ...), recorded like {@link CaseStatusEventEntity}. */
@Entity
@Table(name = "vendor_status_event", indexes = @Index(name = "idx_vendor_status_event_case", columnList = "case_record_id, vendor, occurred_at"))
public class VendorStatusEventEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "case_record_id", nullable = false)
    private Long caseRecordId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 15)
    private Vendor vendor;

    @Enumerated(EnumType.STRING)
    @Column(name = "from_status", length = 15)
    private ThirdPartyStatus fromStatus;

    @Enumerated(EnumType.STRING)
    @Column(name = "to_status", length = 15)
    private ThirdPartyStatus toStatus;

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

    public Vendor getVendor() {
        return vendor;
    }

    public ThirdPartyStatus getFromStatus() {
        return fromStatus;
    }

    public ThirdPartyStatus getToStatus() {
        return toStatus;
    }

    public Instant getOccurredAt() {
        return occurredAt;
    }

    public String getActor() {
        return actor;
    }
}
