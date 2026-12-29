package com.bms.processing.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import java.time.Instant;

/**
 * 10202026 One study the relay has reported, grouped by Study Instance UID. It is ARRIVING while reports keep coming and SETTLED once none
 * came for the settling window. A series that arrives after it settled sets {@code additional}: the study is reported once more and its
 * earlier verification no longer describes it. Settled never means complete: staff still verify completeness.
 */
@Entity
@Table(name = "intake_relay_arrival")
public class IntakeRelayArrivalEntity {

    public enum State { ARRIVING, SETTLED }

    public enum Lookup { PENDING, DONE, FAILED }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "study_instance_uid", nullable = false, length = 64)
    private String studyInstanceUid;

    @Column(name = "source_ae", length = 16)
    private String sourceAe;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10)
    private State state = State.ARRIVING;

    @Column(name = "first_event_at", nullable = false)
    private Instant firstEventAt;

    @Column(name = "last_event_at", nullable = false)
    private Instant lastEventAt;

    @Column(name = "event_count", nullable = false)
    private int eventCount = 1;

    @Column(name = "series_count", nullable = false)
    private int seriesCount = 0;

    @Column(name = "instance_count", nullable = false)
    private int instanceCount = 0;

    @Column(name = "settled_series_count", nullable = false)
    private int settledSeriesCount = 0;

    @Column(nullable = false)
    private boolean additional = false;

    @Column(nullable = false)
    private int reports = 0;

    @Enumerated(EnumType.STRING)
    @Column(name = "lookup_state", nullable = false, length = 10)
    private Lookup lookupState = Lookup.PENDING;

    @Column(name = "lookup_attempts", nullable = false)
    private int lookupAttempts = 0;

    @Column(name = "next_attempt_at")
    private Instant nextAttemptAt;

    @Column(name = "last_error_type", length = 200)
    private String lastErrorType;

    @Column(name = "discovered_study_id")
    private Long discoveredStudyId;

    @Column(name = "last_settled_at")
    private Instant lastSettledAt;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Version
    @Column(nullable = false)
    private long version;

    public Long getId() {
        return id;
    }

    public String getStudyInstanceUid() {
        return studyInstanceUid;
    }

    public void setStudyInstanceUid(String studyInstanceUid) {
        this.studyInstanceUid = studyInstanceUid;
    }

    public String getSourceAe() {
        return sourceAe;
    }

    public void setSourceAe(String sourceAe) {
        this.sourceAe = sourceAe;
    }

    public State getState() {
        return state;
    }

    public void setState(State state) {
        this.state = state;
    }

    public Instant getFirstEventAt() {
        return firstEventAt;
    }

    public void setFirstEventAt(Instant firstEventAt) {
        this.firstEventAt = firstEventAt;
    }

    public Instant getLastEventAt() {
        return lastEventAt;
    }

    public void setLastEventAt(Instant lastEventAt) {
        this.lastEventAt = lastEventAt;
    }

    public int getEventCount() {
        return eventCount;
    }

    public void setEventCount(int eventCount) {
        this.eventCount = eventCount;
    }

    public int getSeriesCount() {
        return seriesCount;
    }

    public void setSeriesCount(int seriesCount) {
        this.seriesCount = seriesCount;
    }

    public int getInstanceCount() {
        return instanceCount;
    }

    public void setInstanceCount(int instanceCount) {
        this.instanceCount = instanceCount;
    }

    public int getSettledSeriesCount() {
        return settledSeriesCount;
    }

    public void setSettledSeriesCount(int settledSeriesCount) {
        this.settledSeriesCount = settledSeriesCount;
    }

    public boolean isAdditional() {
        return additional;
    }

    public void setAdditional(boolean additional) {
        this.additional = additional;
    }

    public int getReports() {
        return reports;
    }

    public void setReports(int reports) {
        this.reports = reports;
    }

    public Lookup getLookupState() {
        return lookupState;
    }

    public void setLookupState(Lookup lookupState) {
        this.lookupState = lookupState;
    }

    public int getLookupAttempts() {
        return lookupAttempts;
    }

    public void setLookupAttempts(int lookupAttempts) {
        this.lookupAttempts = lookupAttempts;
    }

    public Instant getNextAttemptAt() {
        return nextAttemptAt;
    }

    public void setNextAttemptAt(Instant nextAttemptAt) {
        this.nextAttemptAt = nextAttemptAt;
    }

    public String getLastErrorType() {
        return lastErrorType;
    }

    public void setLastErrorType(String lastErrorType) {
        this.lastErrorType = lastErrorType;
    }

    public Long getDiscoveredStudyId() {
        return discoveredStudyId;
    }

    public void setDiscoveredStudyId(Long discoveredStudyId) {
        this.discoveredStudyId = discoveredStudyId;
    }

    public Instant getLastSettledAt() {
        return lastSettledAt;
    }

    public void setLastSettledAt(Instant lastSettledAt) {
        this.lastSettledAt = lastSettledAt;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(Instant createdAt) {
        this.createdAt = createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(Instant updatedAt) {
        this.updatedAt = updatedAt;
    }

    public long getVersion() {
        return version;
    }
}
