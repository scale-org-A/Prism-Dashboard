package com.bms.processing.entity;

import com.bms.processing.model.TaskPriority;
import com.bms.processing.model.TaskScope;
import com.bms.processing.model.TaskSource;
import com.bms.processing.model.TaskStatus;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import java.time.Instant;

/**
 * Work that needs to be done, optionally tied to a case. Not a {@link CaseIssueEntity}: an issue says "this case is
 * blocked", a task says "someone must do this". A task may reference one issue; the reverse reference is found by
 * querying tasks by issue, so saving an issue from a stale dialog can never erase the link.
 *
 * Users are identified by their stable Keycloak subject; the names are copies for display and history.
 */
@Entity
@Table(name = "case_task", indexes = {
        @Index(name = "idx_case_task_assignee", columnList = "assignee_user_id, status"),
        @Index(name = "idx_case_task_case", columnList = "case_record_id"),
        @Index(name = "idx_case_task_due", columnList = "status, due_at")
})
public class CaseTaskEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** Optimistic lock: two people editing one task cannot silently overwrite each other. */
    @Version
    private long version;

    @Column(nullable = false, length = 200)
    private String title;

    @Column(columnDefinition = "TEXT")
    private String description;

    @Column(name = "case_record_id")
    private Long caseRecordId;

    /** Copied from the case when the task is created, so the site filter works for tasks without a case too. */
    @Column(name = "site_name")
    private String siteName;

    @Column(name = "assignee_user_id", length = 100)
    private String assigneeUserId;

    @Column(name = "assignee_name")
    private String assigneeName;

    @Column(name = "created_by_user_id", length = 100)
    private String createdByUserId;

    @Column(name = "created_by_name", nullable = false)
    private String createdByName;

    @Column(name = "due_at")
    private Instant dueAt;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10)
    private TaskPriority priority = TaskPriority.NORMAL;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 15)
    private TaskStatus status = TaskStatus.OPEN;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Column(name = "completed_at")
    private Instant completedAt;

    @Column(name = "completion_notes", columnDefinition = "TEXT")
    private String completionNotes;

    @Column(name = "related_issue_id")
    private Long relatedIssueId;

    @Enumerated(EnumType.STRING)
    @Column(name = "source_type", nullable = false, length = 25)
    private TaskSource sourceType = TaskSource.MANUAL;

    /** Opaque reference to the origin, for example {@code study:55}; contains no patient data. */
    @Column(name = "source_ref", length = 100)
    private String sourceRef;

    /** 10162026 Phase 2.1: Individual (one person) or Team (any member of {@link #assignedTeam} may claim it). */
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10)
    private TaskScope scope = TaskScope.INDIVIDUAL;

    /** The organization group a TEAM task belongs to, for example PRISM. Null for an individual task. */
    @Column(name = "assigned_team", length = 100)
    private String assignedTeam;

    /** Past its due time while still actionable. A blocked task cannot be acted on, so it is not overdue. */
    public boolean isOverdue(Instant now) {
        return status.isActionable() && dueAt != null && dueAt.isBefore(now);
    }

    public Long getId() {
        return id;
    }

    public long getVersion() {
        return version;
    }

    public String getTitle() {
        return title;
    }

    public void setTitle(String title) {
        this.title = title;
    }

    public String getDescription() {
        return description;
    }

    public void setDescription(String description) {
        this.description = description;
    }

    public Long getCaseRecordId() {
        return caseRecordId;
    }

    public void setCaseRecordId(Long caseRecordId) {
        this.caseRecordId = caseRecordId;
    }

    public String getSiteName() {
        return siteName;
    }

    public void setSiteName(String siteName) {
        this.siteName = siteName;
    }

    public String getAssigneeUserId() {
        return assigneeUserId;
    }

    public void setAssigneeUserId(String assigneeUserId) {
        this.assigneeUserId = assigneeUserId;
    }

    public String getAssigneeName() {
        return assigneeName;
    }

    public void setAssigneeName(String assigneeName) {
        this.assigneeName = assigneeName;
    }

    public String getCreatedByUserId() {
        return createdByUserId;
    }

    public void setCreatedByUserId(String createdByUserId) {
        this.createdByUserId = createdByUserId;
    }

    public String getCreatedByName() {
        return createdByName;
    }

    public void setCreatedByName(String createdByName) {
        this.createdByName = createdByName;
    }

    public Instant getDueAt() {
        return dueAt;
    }

    public void setDueAt(Instant dueAt) {
        this.dueAt = dueAt;
    }

    public TaskPriority getPriority() {
        return priority;
    }

    public void setPriority(TaskPriority priority) {
        this.priority = priority;
    }

    public TaskStatus getStatus() {
        return status;
    }

    public void setStatus(TaskStatus status) {
        this.status = status;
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

    public Instant getCompletedAt() {
        return completedAt;
    }

    public void setCompletedAt(Instant completedAt) {
        this.completedAt = completedAt;
    }

    public String getCompletionNotes() {
        return completionNotes;
    }

    public void setCompletionNotes(String completionNotes) {
        this.completionNotes = completionNotes;
    }

    public Long getRelatedIssueId() {
        return relatedIssueId;
    }

    public void setRelatedIssueId(Long relatedIssueId) {
        this.relatedIssueId = relatedIssueId;
    }

    public TaskSource getSourceType() {
        return sourceType;
    }

    public void setSourceType(TaskSource sourceType) {
        this.sourceType = sourceType;
    }

    public String getSourceRef() {
        return sourceRef;
    }

    public void setSourceRef(String sourceRef) {
        this.sourceRef = sourceRef;
    }

    public TaskScope getScope() {
        return scope;
    }

    public void setScope(TaskScope scope) {
        this.scope = scope == null ? TaskScope.INDIVIDUAL : scope;
    }

    public String getAssignedTeam() {
        return assignedTeam;
    }

    public void setAssignedTeam(String assignedTeam) {
        this.assignedTeam = assignedTeam;
    }
}
