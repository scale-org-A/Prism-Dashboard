package com.bms.processing.entity;

import com.bms.processing.model.ValidationEvidence;
import com.bms.processing.model.ValidationResult;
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
 * The latest outcome of validating one study against one rule. The rule's name and version are copied so the result
 * stays understandable after the rule changes or is deleted. A staff override does not change {@code result}: it records
 * that a named person accepted the study anyway, and for which exact set of series (a changed series set voids it).
 */
@Entity
@Table(name = "protocol_validation")
public class ProtocolValidationEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "study_id", nullable = false)
    private Long studyId;

    @Column(name = "rule_id")
    private Long ruleId;

    @Column(name = "rule_name", nullable = false, length = 120)
    private String ruleName;

    @Column(name = "rule_version", nullable = false)
    private int ruleVersion;

    @Column(name = "case_record_id")
    private Long caseRecordId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10)
    private ValidationResult result;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private ValidationEvidence evidence;

    @Column(columnDefinition = "TEXT")
    private String detail;

    @Column(name = "series_count", nullable = false)
    private int seriesCount;

    @Column(name = "series_fingerprint", length = 64)
    private String seriesFingerprint;

    @Column(name = "evaluated_at", nullable = false)
    private Instant evaluatedAt;

    @Column(name = "evaluated_by", length = 100)
    private String evaluatedBy;

    @Column(name = "override_by", length = 100)
    private String overrideBy;

    @Column(name = "override_at")
    private Instant overrideAt;

    @Column(name = "override_reason", columnDefinition = "TEXT")
    private String overrideReason;

    @Column(name = "override_fingerprint", length = 64)
    private String overrideFingerprint;

    @Column(name = "case_issue_id")
    private Long caseIssueId;

    public boolean isOverridden() {
        return overrideBy != null;
    }

    public Long getId() { return id; }

    public Long getStudyId() { return studyId; }

    public void setStudyId(Long studyId) { this.studyId = studyId; }

    public Long getRuleId() { return ruleId; }

    public void setRuleId(Long ruleId) { this.ruleId = ruleId; }

    public String getRuleName() { return ruleName; }

    public void setRuleName(String ruleName) { this.ruleName = ruleName; }

    public int getRuleVersion() { return ruleVersion; }

    public void setRuleVersion(int ruleVersion) { this.ruleVersion = ruleVersion; }

    public Long getCaseRecordId() { return caseRecordId; }

    public void setCaseRecordId(Long caseRecordId) { this.caseRecordId = caseRecordId; }

    public ValidationResult getResult() { return result; }

    public void setResult(ValidationResult result) { this.result = result; }

    public ValidationEvidence getEvidence() { return evidence; }

    public void setEvidence(ValidationEvidence evidence) { this.evidence = evidence; }

    public String getDetail() { return detail; }

    public void setDetail(String detail) { this.detail = detail; }

    public int getSeriesCount() { return seriesCount; }

    public void setSeriesCount(int seriesCount) { this.seriesCount = seriesCount; }

    public String getSeriesFingerprint() { return seriesFingerprint; }

    public void setSeriesFingerprint(String seriesFingerprint) { this.seriesFingerprint = seriesFingerprint; }

    public Instant getEvaluatedAt() { return evaluatedAt; }

    public void setEvaluatedAt(Instant evaluatedAt) { this.evaluatedAt = evaluatedAt; }

    public String getEvaluatedBy() { return evaluatedBy; }

    public void setEvaluatedBy(String evaluatedBy) { this.evaluatedBy = evaluatedBy; }

    public String getOverrideBy() { return overrideBy; }

    public void setOverrideBy(String overrideBy) { this.overrideBy = overrideBy; }

    public Instant getOverrideAt() { return overrideAt; }

    public void setOverrideAt(Instant overrideAt) { this.overrideAt = overrideAt; }

    public String getOverrideReason() { return overrideReason; }

    public void setOverrideReason(String overrideReason) { this.overrideReason = overrideReason; }

    public String getOverrideFingerprint() { return overrideFingerprint; }

    public void setOverrideFingerprint(String overrideFingerprint) { this.overrideFingerprint = overrideFingerprint; }

    public Long getCaseIssueId() { return caseIssueId; }

    public void setCaseIssueId(Long caseIssueId) { this.caseIssueId = caseIssueId; }
}
