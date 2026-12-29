package com.bms.processing.entity;

import com.bms.processing.model.CorrectionStatus;
import com.bms.processing.model.PatientStatus;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

import java.time.LocalDateTime;

/**
 * One correction cycle on a completed case.
 *
 * The case's own completion timestamp is never modified by a correction. This row snapshots it
 * ({@link #originalCompletedAt}) so the original completion stays provable even if the case is later
 * re-completed, and every cycle is kept: rows are only ever closed, never reused or deleted
 * (except when the whole patient is permanently deleted).
 */
@Entity
@Table(
        name = "case_correction",
        uniqueConstraints = @UniqueConstraint(
                name = "uk_case_correction_number",
                columnNames = {"case_record_id", "correction_number"}
        ),
        indexes = @Index(name = "idx_case_correction_case_status", columnList = "case_record_id, status")
)
public class CaseCorrectionEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "case_record_id", nullable = false)
    private CaseRecordEntity caseRecord;

    /** 1, 2, 3 ... per case. */
    @Column(name = "correction_number", nullable = false)
    private int correctionNumber;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    private CorrectionStatus status = CorrectionStatus.OPEN;

    /** Copy of the case's completion timestamp when the correction was requested. Never updated. */
    @Column(name = "original_completed_at")
    private LocalDateTime originalCompletedAt;

    @Column(name = "reason", nullable = false, columnDefinition = "TEXT")
    private String reason;

    @Column(name = "requested_by", nullable = false)
    private String requestedBy;

    @Column(name = "requested_at", nullable = false)
    private LocalDateTime requestedAt;

    @Column(name = "resolution_notes", columnDefinition = "TEXT")
    private String resolutionNotes;

    @Column(name = "resolved_by")
    private String resolvedBy;

    @Column(name = "resolved_at")
    private LocalDateTime resolvedAt;

    /** Status the case was returned to when the cycle closed. */
    @Enumerated(EnumType.STRING)
    @Column(name = "returned_to_status", length = 50)
    private PatientStatus returnedToStatus;

    /** The blocking issue that surfaces the open correction in the Errors view. */
    @Column(name = "issue_id")
    private Long issueId;

    public boolean isOpen() {
        return status == CorrectionStatus.OPEN;
    }

    public Long getId() {
        return id;
    }

    public CaseRecordEntity getCaseRecord() {
        return caseRecord;
    }

    public void setCaseRecord(CaseRecordEntity caseRecord) {
        this.caseRecord = caseRecord;
    }

    public int getCorrectionNumber() {
        return correctionNumber;
    }

    public void setCorrectionNumber(int correctionNumber) {
        this.correctionNumber = correctionNumber;
    }

    public CorrectionStatus getStatus() {
        return status;
    }

    public void setStatus(CorrectionStatus status) {
        this.status = status;
    }

    public LocalDateTime getOriginalCompletedAt() {
        return originalCompletedAt;
    }

    public void setOriginalCompletedAt(LocalDateTime originalCompletedAt) {
        this.originalCompletedAt = originalCompletedAt;
    }

    public String getReason() {
        return reason;
    }

    public void setReason(String reason) {
        this.reason = reason;
    }

    public String getRequestedBy() {
        return requestedBy;
    }

    public void setRequestedBy(String requestedBy) {
        this.requestedBy = requestedBy;
    }

    public LocalDateTime getRequestedAt() {
        return requestedAt;
    }

    public void setRequestedAt(LocalDateTime requestedAt) {
        this.requestedAt = requestedAt;
    }

    public String getResolutionNotes() {
        return resolutionNotes;
    }

    public void setResolutionNotes(String resolutionNotes) {
        this.resolutionNotes = resolutionNotes;
    }

    public String getResolvedBy() {
        return resolvedBy;
    }

    public void setResolvedBy(String resolvedBy) {
        this.resolvedBy = resolvedBy;
    }

    public LocalDateTime getResolvedAt() {
        return resolvedAt;
    }

    public void setResolvedAt(LocalDateTime resolvedAt) {
        this.resolvedAt = resolvedAt;
    }

    public PatientStatus getReturnedToStatus() {
        return returnedToStatus;
    }

    public void setReturnedToStatus(PatientStatus returnedToStatus) {
        this.returnedToStatus = returnedToStatus;
    }

    public Long getIssueId() {
        return issueId;
    }

    public void setIssueId(Long issueId) {
        this.issueId = issueId;
    }
}
