package com.bms.processing.entity;

import com.bms.processing.model.NotificationCategory;
import com.bms.processing.model.NotificationLifecycle;
import com.bms.processing.model.NotificationSeverity;
import jakarta.persistence.Column;
import jakarta.persistence.Convert;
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

/**
 * One operational event worth telling people about. Title and body are generic and carry no patient names or
 * identifiers: they may be shown in previews and emailed. The case, task or study it concerns is linked by id.
 * dedupeKey makes publishing idempotent: the same event never produces a second notification.
 */
@Entity
@Table(name = "notification",
        uniqueConstraints = @UniqueConstraint(name = "uk_notification_dedupe", columnNames = "dedupe_key"),
        indexes = @Index(name = "idx_notification_created", columnList = "created_at"))
public class NotificationEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 30)
    private NotificationCategory category;

    @Convert(converter = NotificationSeverityConverter.class)
    @Column(nullable = false, length = 10)
    private NotificationSeverity severity;

    @Column(nullable = false, length = 200)
    private String title;

    @Column(columnDefinition = "TEXT")
    private String body;

    @Column(name = "case_record_id")
    private Long caseRecordId;

    @Column(name = "task_id")
    private Long taskId;

    @Column(name = "study_id")
    private Long studyId;

    @Column(name = "order_id")
    private Long orderId;

    @Column(name = "issue_id")
    private Long issueId;

    @Column(name = "site_name")
    private String siteName;

    @Column(name = "dedupe_key", length = 200)
    private String dedupeKey;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    /** ACTIVE while the condition it reported still applies; RESOLVED afterwards (the row is kept as history). */
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10)
    private NotificationLifecycle state = NotificationLifecycle.ACTIVE;

    @Column(name = "resolved_at")
    private Instant resolvedAt;

    @Column(name = "resolved_reason", length = 40)
    private String resolvedReason;

    public Long getId() {
        return id;
    }

    public NotificationCategory getCategory() {
        return category;
    }

    public void setCategory(NotificationCategory category) {
        this.category = category;
    }

    public NotificationSeverity getSeverity() {
        return severity;
    }

    public void setSeverity(NotificationSeverity severity) {
        this.severity = severity;
    }

    public String getTitle() {
        return title;
    }

    public void setTitle(String title) {
        this.title = title;
    }

    public String getBody() {
        return body;
    }

    public void setBody(String body) {
        this.body = body;
    }

    public Long getCaseRecordId() {
        return caseRecordId;
    }

    public void setCaseRecordId(Long caseRecordId) {
        this.caseRecordId = caseRecordId;
    }

    public Long getTaskId() {
        return taskId;
    }

    public void setTaskId(Long taskId) {
        this.taskId = taskId;
    }

    public Long getStudyId() {
        return studyId;
    }

    public void setStudyId(Long studyId) {
        this.studyId = studyId;
    }

    public Long getOrderId() {
        return orderId;
    }

    public void setOrderId(Long orderId) {
        this.orderId = orderId;
    }

    public Long getIssueId() {
        return issueId;
    }

    public void setIssueId(Long issueId) {
        this.issueId = issueId;
    }

    public String getSiteName() {
        return siteName;
    }

    public void setSiteName(String siteName) {
        this.siteName = siteName;
    }

    public String getDedupeKey() {
        return dedupeKey;
    }

    public void setDedupeKey(String dedupeKey) {
        this.dedupeKey = dedupeKey;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(Instant createdAt) {
        this.createdAt = createdAt;
    }

    public NotificationLifecycle getState() {
        return state;
    }

    public void setState(NotificationLifecycle state) {
        this.state = state;
    }

    public boolean isResolved() {
        return state == NotificationLifecycle.RESOLVED;
    }

    public Instant getResolvedAt() {
        return resolvedAt;
    }

    public void setResolvedAt(Instant resolvedAt) {
        this.resolvedAt = resolvedAt;
    }

    public String getResolvedReason() {
        return resolvedReason;
    }

    public void setResolvedReason(String resolvedReason) {
        this.resolvedReason = resolvedReason;
    }
}
