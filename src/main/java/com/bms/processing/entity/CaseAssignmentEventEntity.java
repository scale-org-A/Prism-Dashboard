package com.bms.processing.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;

import com.bms.processing.model.OwningTeam;

import java.time.Instant;

/** History of case ownership: assigned, reassigned or released. Never updated. */
@Entity
@Table(name = "case_assignment_event", indexes = @Index(name = "idx_case_assignment_event_case", columnList = "case_record_id, created_at"))
public class CaseAssignmentEventEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "case_record_id", nullable = false)
    private Long caseRecordId;

    @Column(name = "from_user_id", length = 100)
    private String fromUserId;

    @Column(name = "from_name")
    private String fromName;

    /** Null when the case was released (no owner). */
    @Column(name = "to_user_id", length = 100)
    private String toUserId;

    @Column(name = "to_name")
    private String toName;

    @Column(nullable = false)
    private String actor;

    @Column(columnDefinition = "TEXT")
    private String note;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    /** 10162026 ASSIGNED, AUTO_ASSIGNED, RELEASED or TEAM_TRANSFER; empty on rows written before team ownership existed. */
    @Column(name = "event_type", length = 20)
    private String eventType;

    /** Set on TEAM_TRANSFER (and on assignments, to the team the person worked for). */
    @Enumerated(EnumType.STRING)
    @Column(name = "from_team", length = 10)
    private OwningTeam fromTeam;

    @Enumerated(EnumType.STRING)
    @Column(name = "to_team", length = 10)
    private OwningTeam toTeam;

    public String getEventType() {
        return eventType;
    }

    public void setEventType(String eventType) {
        this.eventType = eventType;
    }

    public OwningTeam getFromTeam() {
        return fromTeam;
    }

    public void setFromTeam(OwningTeam fromTeam) {
        this.fromTeam = fromTeam;
    }

    public OwningTeam getToTeam() {
        return toTeam;
    }

    public void setToTeam(OwningTeam toTeam) {
        this.toTeam = toTeam;
    }

    public Long getId() {
        return id;
    }

    public Long getCaseRecordId() {
        return caseRecordId;
    }

    public void setCaseRecordId(Long caseRecordId) {
        this.caseRecordId = caseRecordId;
    }

    public String getFromUserId() {
        return fromUserId;
    }

    public void setFromUserId(String fromUserId) {
        this.fromUserId = fromUserId;
    }

    public String getFromName() {
        return fromName;
    }

    public void setFromName(String fromName) {
        this.fromName = fromName;
    }

    public String getToUserId() {
        return toUserId;
    }

    public void setToUserId(String toUserId) {
        this.toUserId = toUserId;
    }

    public String getToName() {
        return toName;
    }

    public void setToName(String toName) {
        this.toName = toName;
    }

    public String getActor() {
        return actor;
    }

    public void setActor(String actor) {
        this.actor = actor;
    }

    public String getNote() {
        return note;
    }

    public void setNote(String note) {
        this.note = note;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(Instant createdAt) {
        this.createdAt = createdAt;
    }
}
