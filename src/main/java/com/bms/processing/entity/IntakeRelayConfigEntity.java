package com.bms.processing.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import java.time.Instant;

/**
 * 10202026 The one configuration row of the BMS_CACHE study-arrival relay (id is always 1). Off until a system administrator switches it
 * on; {@code activatedAt} is when it was first switched on, and events older than that are history and are ignored.
 */
@Entity
@Table(name = "intake_relay_config")
public class IntakeRelayConfigEntity {

    public static final long ID = 1L;
    public static final int DEFAULT_SETTLE_SECONDS = 120;
    public static final int DEFAULT_MAX_LOOKUP_ATTEMPTS = 8;

    @Id
    private Long id = ID;

    @Column(nullable = false)
    private boolean enabled = false;

    @Column(name = "activated_at")
    private Instant activatedAt;

    /** The discovery endpoint (QIDO-RS) used to look one study up by its UID. Never used to list or poll. */
    @Column(name = "endpoint_id")
    private Long endpointId;

    @Column(name = "settle_seconds", nullable = false)
    private int settleSeconds = DEFAULT_SETTLE_SECONDS;

    @Column(name = "max_lookup_attempts", nullable = false)
    private int maxLookupAttempts = DEFAULT_MAX_LOOKUP_ATTEMPTS;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Column(name = "updated_by")
    private String updatedBy;

    @Version
    @Column(nullable = false)
    private long version;

    public Long getId() {
        return id;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public Instant getActivatedAt() {
        return activatedAt;
    }

    public void setActivatedAt(Instant activatedAt) {
        this.activatedAt = activatedAt;
    }

    public Long getEndpointId() {
        return endpointId;
    }

    public void setEndpointId(Long endpointId) {
        this.endpointId = endpointId;
    }

    public int getSettleSeconds() {
        return settleSeconds;
    }

    public void setSettleSeconds(int settleSeconds) {
        this.settleSeconds = settleSeconds;
    }

    public int getMaxLookupAttempts() {
        return maxLookupAttempts;
    }

    public void setMaxLookupAttempts(int maxLookupAttempts) {
        this.maxLookupAttempts = maxLookupAttempts;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(Instant updatedAt) {
        this.updatedAt = updatedAt;
    }

    public String getUpdatedBy() {
        return updatedBy;
    }

    public void setUpdatedBy(String updatedBy) {
        this.updatedBy = updatedBy;
    }

    public long getVersion() {
        return version;
    }
}
