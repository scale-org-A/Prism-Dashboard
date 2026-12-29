package com.bms.processing.entity;

import com.bms.processing.model.StudyCompleteness;
import com.bms.processing.model.StudyReviewStatus;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

import java.time.Instant;
import java.time.LocalDate;

/**
 * A study seen in an archive. One row per (endpoint, Study Instance UID): repeated polls update the row, they do not
 * create new ones. Holds identifiers and demographics reported by the archive, which are PHI like the case record.
 */
@Entity
@Table(name = "discovered_study",
        uniqueConstraints = @UniqueConstraint(name = "uk_discovered_study_endpoint_uid", columnNames = {"endpoint_id", "study_instance_uid"}),
        indexes = {
                @Index(name = "idx_discovered_study_review", columnList = "review_status"),
                @Index(name = "idx_discovered_study_uid", columnList = "study_instance_uid"),
                @Index(name = "idx_discovered_study_case", columnList = "match_case_id")
        })
public class DiscoveredStudyEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "endpoint_id", nullable = false)
    private Long endpointId;

    @Column(name = "study_instance_uid", nullable = false, length = 64)
    private String studyInstanceUid;

    @Column(name = "patient_id", length = 64)
    private String patientId;

    @Column(name = "issuer_of_patient_id", length = 64)
    private String issuerOfPatientId;

    @Column(name = "patient_name")
    private String patientName;

    @Column(name = "patient_birth_date")
    private LocalDate patientBirthDate;

    @Column(name = "patient_sex", length = 16)
    private String patientSex;

    @Column(name = "accession_number", length = 64)
    private String accessionNumber;

    @Column(name = "study_date")
    private LocalDate studyDate;

    @Column(name = "study_time", length = 16)
    private String studyTime;

    @Column(name = "study_description")
    private String studyDescription;

    /** Comma separated, e.g. {@code MR,SR}. */
    @Column(length = 100)
    private String modalities;

    /** Null when the archive did not report it. */
    @Column(name = "series_count")
    private Integer seriesCount;

    /** Null when the archive did not report it. */
    @Column(name = "instance_count")
    private Integer instanceCount;

    @Column(name = "first_seen_at", nullable = false)
    private Instant firstSeenAt;

    @Column(name = "last_seen_at", nullable = false)
    private Instant lastSeenAt;

    /** When the counts last changed (or the study was first seen). The quiet period is measured from here. */
    @Column(name = "last_changed_at", nullable = false)
    private Instant lastChangedAt;

    /** Consecutive observations with unchanged counts. */
    @Column(name = "stable_polls", nullable = false)
    private int stablePolls = 0;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private StudyCompleteness completeness = StudyCompleteness.UNVERIFIED;

    /** Plain-language reason for the completeness value, shown next to it. */
    @Column(name = "completeness_basis", length = 500)
    private String completenessBasis;

    @Column(name = "completeness_set_by")
    private String completenessSetBy;

    @Column(name = "completeness_set_at")
    private Instant completenessSetAt;

    /** Instances a protocol rule or a person says to expect. Null when unknown. */
    @Column(name = "expected_instance_count")
    private Integer expectedInstanceCount;

    @Enumerated(EnumType.STRING)
    @Column(name = "review_status", nullable = false, length = 20)
    private StudyReviewStatus reviewStatus = StudyReviewStatus.DISCOVERED;

    /** The best candidate while matched / review required; the linked case once confirmed. */
    @Column(name = "match_case_id")
    private Long matchCaseId;

    @Column(name = "match_confidence")
    private Integer matchConfidence;

    /** One evidence line per row, for example {@code PATIENT_ID: exact}. Contains no demographics values. */
    @Column(name = "match_evidence", columnDefinition = "TEXT")
    private String matchEvidence;

    @Column(name = "possible_duplicate", nullable = false)
    private boolean possibleDuplicate = false;

    @Column(name = "demographic_mismatch", nullable = false)
    private boolean demographicMismatch = false;

    @Column(name = "identifier_conflict", nullable = false)
    private boolean identifierConflict = false;

    @Column(name = "reviewed_by")
    private String reviewedBy;

    @Column(name = "reviewed_at")
    private Instant reviewedAt;

    @Column(name = "review_note", columnDefinition = "TEXT")
    private String reviewNote;

    // 10162026 Phase 2.1: what staff verified before the case may be marked received
    @Column(name = "identity_verified", nullable = false)
    private boolean identityVerified = false;

    @Column(name = "association_verified", nullable = false)
    private boolean associationVerified = false;

    @Column(name = "completeness_verified", nullable = false)
    private boolean completenessVerified = false;

    @Column(name = "verified_by")
    private String verifiedBy;

    @Column(name = "verified_at")
    private Instant verifiedAt;

    /** Why completeness was accepted although the archive had not shown the study to be settled. */
    @Column(name = "verification_note", columnDefinition = "TEXT")
    private String verificationNote;

    /** The case created from this study (by the poller or by staff). One case per study, ever. */
    @Column(name = "created_case_id")
    private Long createdCaseId;

    /** "SYSTEM" for the poller, otherwise the person who created the case. */
    @Column(name = "case_created_by")
    private String caseCreatedBy;

    /**
     * Set when a case was created for this study, or when the case it belonged to was permanently deleted: the poller must
     * never create (or recreate) a case for it again. Staff can still create one deliberately.
     */
    @Column(name = "case_auto_create_blocked", nullable = false)
    private boolean caseAutoCreateBlocked = false;

    /** Identity, association and image completeness have all been verified by a person. */
    public boolean isFullyVerified() {
        return identityVerified && associationVerified && completenessVerified;
    }

    public boolean needsAttention() {
        return !reviewStatus.isClosed()
                && (reviewStatus == StudyReviewStatus.REVIEW_REQUIRED
                        || reviewStatus == StudyReviewStatus.UNMATCHED
                        || reviewStatus == StudyReviewStatus.MATCHED
                        || completeness == StudyCompleteness.INCOMPLETE);
    }

    public Long getId() {
        return id;
    }

    public Long getEndpointId() {
        return endpointId;
    }

    public void setEndpointId(Long endpointId) {
        this.endpointId = endpointId;
    }

    public String getStudyInstanceUid() {
        return studyInstanceUid;
    }

    public void setStudyInstanceUid(String studyInstanceUid) {
        this.studyInstanceUid = studyInstanceUid;
    }

    public String getPatientId() {
        return patientId;
    }

    public void setPatientId(String patientId) {
        this.patientId = patientId;
    }

    public String getIssuerOfPatientId() {
        return issuerOfPatientId;
    }

    public void setIssuerOfPatientId(String issuerOfPatientId) {
        this.issuerOfPatientId = issuerOfPatientId;
    }

    public String getPatientName() {
        return patientName;
    }

    public void setPatientName(String patientName) {
        this.patientName = patientName;
    }

    public LocalDate getPatientBirthDate() {
        return patientBirthDate;
    }

    public void setPatientBirthDate(LocalDate patientBirthDate) {
        this.patientBirthDate = patientBirthDate;
    }

    public String getPatientSex() {
        return patientSex;
    }

    public void setPatientSex(String patientSex) {
        this.patientSex = patientSex;
    }

    public String getAccessionNumber() {
        return accessionNumber;
    }

    public void setAccessionNumber(String accessionNumber) {
        this.accessionNumber = accessionNumber;
    }

    public LocalDate getStudyDate() {
        return studyDate;
    }

    public void setStudyDate(LocalDate studyDate) {
        this.studyDate = studyDate;
    }

    public String getStudyTime() {
        return studyTime;
    }

    public void setStudyTime(String studyTime) {
        this.studyTime = studyTime;
    }

    public String getStudyDescription() {
        return studyDescription;
    }

    public void setStudyDescription(String studyDescription) {
        this.studyDescription = studyDescription;
    }

    public String getModalities() {
        return modalities;
    }

    public void setModalities(String modalities) {
        this.modalities = modalities;
    }

    public Integer getSeriesCount() {
        return seriesCount;
    }

    public void setSeriesCount(Integer seriesCount) {
        this.seriesCount = seriesCount;
    }

    public Integer getInstanceCount() {
        return instanceCount;
    }

    public void setInstanceCount(Integer instanceCount) {
        this.instanceCount = instanceCount;
    }

    public Instant getFirstSeenAt() {
        return firstSeenAt;
    }

    public void setFirstSeenAt(Instant firstSeenAt) {
        this.firstSeenAt = firstSeenAt;
    }

    public Instant getLastSeenAt() {
        return lastSeenAt;
    }

    public void setLastSeenAt(Instant lastSeenAt) {
        this.lastSeenAt = lastSeenAt;
    }

    public Instant getLastChangedAt() {
        return lastChangedAt;
    }

    public void setLastChangedAt(Instant lastChangedAt) {
        this.lastChangedAt = lastChangedAt;
    }

    public int getStablePolls() {
        return stablePolls;
    }

    public void setStablePolls(int stablePolls) {
        this.stablePolls = stablePolls;
    }

    public StudyCompleteness getCompleteness() {
        return completeness;
    }

    public void setCompleteness(StudyCompleteness completeness) {
        this.completeness = completeness;
    }

    public String getCompletenessBasis() {
        return completenessBasis;
    }

    public void setCompletenessBasis(String completenessBasis) {
        this.completenessBasis = completenessBasis;
    }

    public String getCompletenessSetBy() {
        return completenessSetBy;
    }

    public void setCompletenessSetBy(String completenessSetBy) {
        this.completenessSetBy = completenessSetBy;
    }

    public Instant getCompletenessSetAt() {
        return completenessSetAt;
    }

    public void setCompletenessSetAt(Instant completenessSetAt) {
        this.completenessSetAt = completenessSetAt;
    }

    public Integer getExpectedInstanceCount() {
        return expectedInstanceCount;
    }

    public void setExpectedInstanceCount(Integer expectedInstanceCount) {
        this.expectedInstanceCount = expectedInstanceCount;
    }

    public StudyReviewStatus getReviewStatus() {
        return reviewStatus;
    }

    public void setReviewStatus(StudyReviewStatus reviewStatus) {
        this.reviewStatus = reviewStatus;
    }

    public Long getMatchCaseId() {
        return matchCaseId;
    }

    public void setMatchCaseId(Long matchCaseId) {
        this.matchCaseId = matchCaseId;
    }

    public Integer getMatchConfidence() {
        return matchConfidence;
    }

    public void setMatchConfidence(Integer matchConfidence) {
        this.matchConfidence = matchConfidence;
    }

    public String getMatchEvidence() {
        return matchEvidence;
    }

    public void setMatchEvidence(String matchEvidence) {
        this.matchEvidence = matchEvidence;
    }

    public boolean isPossibleDuplicate() {
        return possibleDuplicate;
    }

    public void setPossibleDuplicate(boolean possibleDuplicate) {
        this.possibleDuplicate = possibleDuplicate;
    }

    public boolean isDemographicMismatch() {
        return demographicMismatch;
    }

    public void setDemographicMismatch(boolean demographicMismatch) {
        this.demographicMismatch = demographicMismatch;
    }

    public boolean isIdentifierConflict() {
        return identifierConflict;
    }

    public void setIdentifierConflict(boolean identifierConflict) {
        this.identifierConflict = identifierConflict;
    }

    public String getReviewedBy() {
        return reviewedBy;
    }

    public void setReviewedBy(String reviewedBy) {
        this.reviewedBy = reviewedBy;
    }

    public Instant getReviewedAt() {
        return reviewedAt;
    }

    public void setReviewedAt(Instant reviewedAt) {
        this.reviewedAt = reviewedAt;
    }

    public String getReviewNote() {
        return reviewNote;
    }

    public void setReviewNote(String reviewNote) {
        this.reviewNote = reviewNote;
    }

    public boolean isIdentityVerified() {
        return identityVerified;
    }

    public void setIdentityVerified(boolean identityVerified) {
        this.identityVerified = identityVerified;
    }

    public boolean isAssociationVerified() {
        return associationVerified;
    }

    public void setAssociationVerified(boolean associationVerified) {
        this.associationVerified = associationVerified;
    }

    public boolean isCompletenessVerified() {
        return completenessVerified;
    }

    public void setCompletenessVerified(boolean completenessVerified) {
        this.completenessVerified = completenessVerified;
    }

    public String getVerifiedBy() {
        return verifiedBy;
    }

    public void setVerifiedBy(String verifiedBy) {
        this.verifiedBy = verifiedBy;
    }

    public Instant getVerifiedAt() {
        return verifiedAt;
    }

    public void setVerifiedAt(Instant verifiedAt) {
        this.verifiedAt = verifiedAt;
    }

    public String getVerificationNote() {
        return verificationNote;
    }

    public void setVerificationNote(String verificationNote) {
        this.verificationNote = verificationNote;
    }

    public Long getCreatedCaseId() {
        return createdCaseId;
    }

    public void setCreatedCaseId(Long createdCaseId) {
        this.createdCaseId = createdCaseId;
    }

    public String getCaseCreatedBy() {
        return caseCreatedBy;
    }

    public void setCaseCreatedBy(String caseCreatedBy) {
        this.caseCreatedBy = caseCreatedBy;
    }

    public boolean isCaseAutoCreateBlocked() {
        return caseAutoCreateBlocked;
    }

    public void setCaseAutoCreateBlocked(boolean caseAutoCreateBlocked) {
        this.caseAutoCreateBlocked = caseAutoCreateBlocked;
    }
}
