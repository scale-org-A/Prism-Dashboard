package com.bms.processing.entity;

import com.bms.processing.model.HealthCriticality;
import com.bms.processing.model.HealthKind;
import com.bms.processing.model.HealthStatus;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;

/**
 * One monitored thing and the latest thing known about it. The key says what it is ("database", "endpoint:12",
 * "job:email-outbox"). {@code system} and {@code siteName} place it in the hierarchy Component, System, Site,
 * Organization. The last-state columns are a cache of the newest result so lists do not read the history.
 */
@Entity
@Table(name = "health_component")
public class HealthComponentEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "component_key", nullable = false, length = 100)
    private String componentKey;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 30)
    private HealthKind kind;

    @Column(name = "display_name", nullable = false, length = 120)
    private String displayName;

    @Column(nullable = false)
    private boolean enabled;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10)
    private HealthCriticality criticality = HealthCriticality.IMPORTANT;

    @Column(name = "system_name", nullable = false, length = 100)
    private String systemName;

    @Column(name = "site_name", length = 255)
    private String siteName;

    @Column(name = "interval_seconds", nullable = false)
    private int intervalSeconds = 300;

    @Column(name = "notify_after_failures", nullable = false)
    private int notifyAfterFailures = 2;

    @Column(name = "last_checked_at")
    private Instant lastCheckedAt;

    @Enumerated(EnumType.STRING)
    @Column(name = "last_status", length = 10)
    private HealthStatus lastStatus;

    @Column(name = "last_status_since")
    private Instant lastStatusSince;

    @Column(name = "last_latency_ms")
    private Long lastLatencyMs;

    @Column(name = "last_message", length = 255)
    private String lastMessage;

    @Column(name = "consecutive_failures", nullable = false)
    private int consecutiveFailures;

    @Column(name = "incident_open", nullable = false)
    private boolean incidentOpen;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    public Long getId() { return id; }

    public String getComponentKey() { return componentKey; }

    public void setComponentKey(String componentKey) { this.componentKey = componentKey; }

    public HealthKind getKind() { return kind; }

    public void setKind(HealthKind kind) { this.kind = kind; }

    public String getDisplayName() { return displayName; }

    public void setDisplayName(String displayName) { this.displayName = displayName; }

    public boolean isEnabled() { return enabled; }

    public void setEnabled(boolean enabled) { this.enabled = enabled; }

    public HealthCriticality getCriticality() { return criticality; }

    public void setCriticality(HealthCriticality criticality) { this.criticality = criticality; }

    public String getSystemName() { return systemName; }

    public void setSystemName(String systemName) { this.systemName = systemName; }

    public String getSiteName() { return siteName; }

    public void setSiteName(String siteName) { this.siteName = siteName; }

    public int getIntervalSeconds() { return intervalSeconds; }

    public void setIntervalSeconds(int intervalSeconds) { this.intervalSeconds = intervalSeconds; }

    public int getNotifyAfterFailures() { return notifyAfterFailures; }

    public void setNotifyAfterFailures(int notifyAfterFailures) { this.notifyAfterFailures = notifyAfterFailures; }

    public Instant getLastCheckedAt() { return lastCheckedAt; }

    public void setLastCheckedAt(Instant lastCheckedAt) { this.lastCheckedAt = lastCheckedAt; }

    public HealthStatus getLastStatus() { return lastStatus; }

    public void setLastStatus(HealthStatus lastStatus) { this.lastStatus = lastStatus; }

    public Instant getLastStatusSince() { return lastStatusSince; }

    public void setLastStatusSince(Instant lastStatusSince) { this.lastStatusSince = lastStatusSince; }

    public Long getLastLatencyMs() { return lastLatencyMs; }

    public void setLastLatencyMs(Long lastLatencyMs) { this.lastLatencyMs = lastLatencyMs; }

    public String getLastMessage() { return lastMessage; }

    public void setLastMessage(String lastMessage) { this.lastMessage = lastMessage; }

    public int getConsecutiveFailures() { return consecutiveFailures; }

    public void setConsecutiveFailures(int consecutiveFailures) { this.consecutiveFailures = consecutiveFailures; }

    public boolean isIncidentOpen() { return incidentOpen; }

    public void setIncidentOpen(boolean incidentOpen) { this.incidentOpen = incidentOpen; }

    public Instant getCreatedAt() { return createdAt; }

    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
}
