package com.bms.processing.service.task;

import com.bms.processing.entity.AppUserEntity;
import com.bms.processing.entity.CaseIssueEntity;
import com.bms.processing.entity.CaseRecordEntity;
import com.bms.processing.entity.CaseTaskEntity;
import com.bms.processing.entity.CaseTaskEventEntity;
import com.bms.processing.model.TaskPriority;
import com.bms.processing.model.TaskScope;
import com.bms.processing.model.TaskSource;
import com.bms.processing.model.TaskStatus;
import com.bms.processing.repository.AppUserRepository;
import com.bms.processing.repository.CaseIssueRepository;
import com.bms.processing.repository.CaseRecordRepository;
import com.bms.processing.repository.CaseTaskEventRepository;
import com.bms.processing.repository.CaseTaskRepository;
import com.bms.processing.service.AuditEventService;
import com.bms.processing.service.CaseRecordService;
import com.bms.processing.service.CurrentUserService;
import com.bms.processing.service.InvalidWorkflowTransitionException;
import com.bms.processing.service.task.TaskEvents.TaskAssigned;
import jakarta.persistence.criteria.Predicate;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Tasks: work that needs doing, optionally on a case. Separate from case issues (blockers) and from notifications
 * (messages). Every rule is enforced here, not in the screens:
 *
 * <ul>
 *   <li><b>Who may create:</b> anyone who may edit cases (ADMIN, USER) or complete them (BMS). VIEWERs cannot.</li>
 *   <li><b>Who may assign:</b> an administrator any task; the creator or current assignee their own; anyone who may
 *       work tasks can take or hand out an UNASSIGNED task. The assignee must be a known user who can work tasks.</li>
 *   <li><b>Who may edit, start, block or complete:</b> the creator, the assignee or an administrator. Unassigned tasks:
 *       creator or administrator. Cancelling: creator or administrator (the reason is required).</li>
 *   <li><b>Closed tasks</b> are read-only until reopened by someone allowed to.</li>
 *   <li>Every change writes an audit line; stale edits are refused (optimistic lock + expected version).</li>
 * </ul>
 */
@Service
public class TaskService {

    /** What a new task needs. {@code assigneeUserId}, {@code caseId}, {@code dueAt} and {@code relatedIssueId} are optional. */
    public record NewTask(
            String title,
            String description,
            Long caseId,
            String assigneeUserId,
            Instant dueAt,
            TaskPriority priority,
            Long relatedIssueId,
            TaskSource source,
            String sourceRef,
            TaskScope scope,
            String assignedTeam
    ) {
        /** An individual task, as before Phase 2.1. */
        public NewTask(String title, String description, Long caseId, String assigneeUserId, Instant dueAt, TaskPriority priority,
                       Long relatedIssueId, TaskSource source, String sourceRef) {
            this(title, description, caseId, assigneeUserId, dueAt, priority, relatedIssueId, source, sourceRef, TaskScope.INDIVIDUAL, null);
        }
    }

    public record TaskEdit(String title, String description, TaskPriority priority, Instant dueAt) {
    }

    /**
     * @param scope  only individual or only team tasks; null for both
     * @param teams  only tasks of these teams (a TEAM task's {@code assignedTeam}); null or empty for any
     */
    public record TaskFilter(
            String assigneeUserId,
            boolean unassignedOnly,
            String siteName,
            TaskPriority priority,
            Set<TaskStatus> statuses,
            Instant dueFrom,
            Instant dueTo,
            boolean overdueOnly,
            Long caseId,
            String text,
            TaskScope scope,
            Set<String> teams
    ) {
        public TaskFilter(String assigneeUserId, boolean unassignedOnly, String siteName, TaskPriority priority, Set<TaskStatus> statuses,
                          Instant dueFrom, Instant dueTo, boolean overdueOnly, Long caseId, String text) {
            this(assigneeUserId, unassignedOnly, siteName, priority, statuses, dueFrom, dueTo, overdueOnly, caseId, text, null, null);
        }

        public static TaskFilter active() {
            return new TaskFilter(null, false, null, null, EnumSet.of(TaskStatus.OPEN, TaskStatus.IN_PROGRESS, TaskStatus.BLOCKED),
                    null, null, false, null, null);
        }
    }

    static final int MAX_TITLE = 200;
    static final int MIN_NOTE = 3;
    private static final int LIMIT = 500;

    private static final Map<TaskStatus, Set<TaskStatus>> TRANSITIONS = Map.of(
            TaskStatus.OPEN, EnumSet.of(TaskStatus.IN_PROGRESS, TaskStatus.BLOCKED, TaskStatus.COMPLETED, TaskStatus.CANCELED),
            TaskStatus.IN_PROGRESS, EnumSet.of(TaskStatus.OPEN, TaskStatus.BLOCKED, TaskStatus.COMPLETED, TaskStatus.CANCELED),
            TaskStatus.BLOCKED, EnumSet.of(TaskStatus.OPEN, TaskStatus.IN_PROGRESS, TaskStatus.COMPLETED, TaskStatus.CANCELED),
            TaskStatus.COMPLETED, EnumSet.of(TaskStatus.OPEN),
            TaskStatus.CANCELED, EnumSet.of(TaskStatus.OPEN));

    private final CaseTaskRepository tasks;
    private final CaseTaskEventRepository events;
    private final AppUserRepository users;
    private final CaseRecordRepository cases;
    private final CaseIssueRepository issues;
    private final CaseRecordService caseRecordService;
    private final CurrentUserService currentUser;
    private final AuditEventService audit;
    private final ApplicationEventPublisher publisher;
    private final Clock clock;

    public TaskService(
            CaseTaskRepository tasks,
            CaseTaskEventRepository events,
            AppUserRepository users,
            CaseRecordRepository cases,
            CaseIssueRepository issues,
            CaseRecordService caseRecordService,
            CurrentUserService currentUser,
            AuditEventService audit,
            ApplicationEventPublisher publisher,
            Clock clock
    ) {
        this.tasks = tasks;
        this.events = events;
        this.users = users;
        this.cases = cases;
        this.issues = issues;
        this.caseRecordService = caseRecordService;
        this.currentUser = currentUser;
        this.audit = audit;
        this.publisher = publisher;
        this.clock = clock;
    }

    // ------------------------------------------------------------------ reading

    @PreAuthorize("@access.canRead(authentication)")
    public Optional<CaseTaskEntity> get(Long id) {
        return tasks.findById(id);
    }

    @PreAuthorize("@access.canRead(authentication)")
    public List<CaseTaskEventEntity> history(Long taskId) {
        return events.findByTaskIdOrderByCreatedAtAsc(taskId);
    }

    @PreAuthorize("@access.canRead(authentication)")
    public List<CaseTaskEntity> forCase(Long caseId) {
        return tasks.findByCaseRecordIdOrderByCreatedAtDesc(caseId);
    }

    @PreAuthorize("@access.canRead(authentication)")
    public List<CaseTaskEntity> forIssue(Long issueId) {
        return tasks.findByRelatedIssueIdOrderByCreatedAtDesc(issueId);
    }

    @PreAuthorize("@access.canRead(authentication)")
    public List<CaseTaskEntity> search(TaskFilter filter) {
        Instant now = clock.instant();

        // Ordered in memory: the database disagrees about where NULL due dates sort (H2 first, PostgreSQL last).
        List<CaseTaskEntity> found = new ArrayList<>(tasks.findAll(specification(filter, now),
                PageRequest.of(0, LIMIT, Sort.by(Sort.Order.asc("id")))).getContent());

        found.sort(java.util.Comparator
                .comparing(CaseTaskEntity::getDueAt, java.util.Comparator.nullsLast(java.util.Comparator.<Instant>naturalOrder()))
                .thenComparing(t -> t.getPriority().ordinal(), java.util.Comparator.reverseOrder())
                .thenComparing(CaseTaskEntity::getId));

        return found;
    }

    /** Active tasks assigned to the signed-in user. */
    @PreAuthorize("@access.canRead(authentication)")
    public List<CaseTaskEntity> mine() {
        return tasks.findByAssigneeUserIdAndStatusInOrderByDueAtAsc(
                currentUser.getActorId(), EnumSet.of(TaskStatus.OPEN, TaskStatus.IN_PROGRESS, TaskStatus.BLOCKED));
    }

    /** The teams the signed-in user belongs to: their organization groups (PRISM, BMS) as the application sees them. */
    @PreAuthorize("@access.canRead(authentication)")
    public Set<String> myTeams() {
        return teamsOfCurrentUser();
    }

    private Set<String> teamsOfCurrentUser() {
        Set<String> teams = new java.util.TreeSet<>(currentUser.getOrganizationGroups());

        if (currentUser.isPrism()) {
            teams.add("PRISM");
        }

        if (currentUser.isBms()) {
            teams.add("BMS");
        }

        return teams;
    }

    @PreAuthorize("@access.canRead(authentication)")
    public long countMine() {
        return tasks.countByAssigneeUserIdAndStatusIn(
                currentUser.getActorId(), EnumSet.of(TaskStatus.OPEN, TaskStatus.IN_PROGRESS, TaskStatus.BLOCKED));
    }

    public static Specification<CaseTaskEntity> specification(TaskFilter f, Instant now) {
        return (root, query, cb) -> {
            List<Predicate> p = new ArrayList<>();

            if (f.assigneeUserId() != null && !f.assigneeUserId().isBlank()) {
                p.add(cb.equal(root.get("assigneeUserId"), f.assigneeUserId()));
            }

            if (f.unassignedOnly()) {
                p.add(cb.isNull(root.get("assigneeUserId")));
            }

            if (f.siteName() != null && !f.siteName().isBlank()) {
                p.add(cb.equal(cb.lower(root.get("siteName")), f.siteName().trim().toLowerCase(Locale.ROOT)));
            }

            if (f.priority() != null) {
                p.add(cb.equal(root.get("priority"), f.priority()));
            }

            if (f.statuses() != null && !f.statuses().isEmpty()) {
                p.add(root.get("status").in(f.statuses()));
            }

            if (f.dueFrom() != null) {
                p.add(cb.greaterThanOrEqualTo(root.get("dueAt"), f.dueFrom()));
            }

            if (f.dueTo() != null) {
                p.add(cb.lessThanOrEqualTo(root.get("dueAt"), f.dueTo()));
            }

            if (f.scope() != null) {
                p.add(cb.equal(root.get("scope"), f.scope()));
            }

            if (f.teams() != null && !f.teams().isEmpty()) {
                p.add(root.get("assignedTeam").in(f.teams()));
            }

            if (f.overdueOnly()) {
                // a BLOCKED task cannot be acted on, so it is never counted as overdue (it still shows in its own lists)
                p.add(root.get("status").in(TaskStatus.OPEN, TaskStatus.IN_PROGRESS));
                p.add(cb.lessThan(root.get("dueAt"), now));
            }

            if (f.caseId() != null) {
                p.add(cb.equal(root.get("caseRecordId"), f.caseId()));
            }

            if (f.text() != null && !f.text().isBlank()) {
                String like = "%" + f.text().trim().toLowerCase(Locale.ROOT) + "%";
                p.add(cb.or(cb.like(cb.lower(root.get("title")), like), cb.like(cb.lower(cb.coalesce(root.<String>get("description"), "")), like)));
            }

            return cb.and(p.toArray(Predicate[]::new));
        };
    }

    // ------------------------------------------------------------------ creating

    @Transactional
    @PreAuthorize("@access.canEditOrBms(authentication)")
    public CaseTaskEntity create(NewTask request) {
        String title = requireTitle(request.title());
        Instant now = clock.instant();

        CaseTaskEntity task = new CaseTaskEntity();
        task.setTitle(title);
        task.setDescription(blankToNull(request.description()));
        task.setPriority(request.priority() == null ? TaskPriority.NORMAL : request.priority());
        task.setDueAt(request.dueAt());
        task.setSourceType(request.source() == null ? TaskSource.MANUAL : request.source());
        task.setSourceRef(request.sourceRef() == null ? null : truncate(request.sourceRef().trim(), 100));
        task.setCreatedByUserId(currentUser.getActorId());
        task.setCreatedByName(displayNameOf(currentUser.getActorId(), currentUser.getUsername()));
        task.setCreatedAt(now);
        task.setUpdatedAt(now);
        task.setStatus(TaskStatus.OPEN);

        TaskScope scope = request.scope() == null ? TaskScope.INDIVIDUAL : request.scope();
        String team = normalizeTeam(request.assignedTeam());

        if (scope == TaskScope.TEAM && team == null) {
            throw new InvalidWorkflowTransitionException("Choose the team this task is for.");
        }

        task.setScope(scope);
        task.setAssignedTeam(scope == TaskScope.TEAM ? team : null);

        if (request.caseId() != null) {
            caseRecordService.requireActiveCase(request.caseId());
            CaseRecordEntity record = cases.findById(request.caseId())
                    .orElseThrow(() -> new InvalidWorkflowTransitionException("Patient not found."));
            task.setCaseRecordId(record.getId());
            task.setSiteName(record.getSiteName());
        }

        if (request.relatedIssueId() != null) {
            CaseIssueEntity issue = issues.findById(request.relatedIssueId())
                    .orElseThrow(() -> new InvalidWorkflowTransitionException("The issue to link was not found."));

            if (request.caseId() != null && !issue.getCaseRecord().getId().equals(request.caseId())) {
                throw new InvalidWorkflowTransitionException("The linked issue belongs to a different case.");
            }

            if (task.getCaseRecordId() == null) {
                task.setCaseRecordId(issue.getCaseRecord().getId());
                task.setSiteName(issue.getCaseRecord().getSiteName());
            }

            task.setRelatedIssueId(issue.getId());
        }

        AppUserEntity assignee = null;

        if (request.assigneeUserId() != null && !request.assigneeUserId().isBlank()) {
            assignee = requireAssignable(request.assigneeUserId());
            task.setAssigneeUserId(assignee.getSubject());
            task.setAssigneeName(assignee.label());
        }

        CaseTaskEntity saved = tasks.save(task);

        event(saved, "CREATED", null, saved.getPriority().name(), null);

        if (assignee != null) {
            event(saved, "ASSIGNED", null, assignee.label(), null);
            publisher.publishEvent(new TaskAssigned(saved.getId(), assignee.getSubject(), currentUser.getActorId()));
        }

        auditCase(saved, "TASK_CREATED", "Task #" + saved.getId() + " created");

        return saved;
    }

    // ------------------------------------------------------------------ editing

    @Transactional
    @PreAuthorize("@access.canEditOrBms(authentication)")
    public CaseTaskEntity update(Long id, long expectedVersion, TaskEdit edit) {
        CaseTaskEntity task = require(id, expectedVersion);
        requireOpen(task);
        requireWorker(task, "edit");

        String title = requireTitle(edit.title());

        if (!title.equals(task.getTitle()) || !java.util.Objects.equals(blankToNull(edit.description()), task.getDescription())) {
            event(task, "EDITED", null, null, null);
            task.setTitle(title);
            task.setDescription(blankToNull(edit.description()));
        }

        if (edit.priority() != null && edit.priority() != task.getPriority()) {
            event(task, "PRIORITY_CHANGED", task.getPriority().name(), edit.priority().name(), null);
            task.setPriority(edit.priority());
        }

        boolean dueChanged = !java.util.Objects.equals(edit.dueAt(), task.getDueAt());

        if (dueChanged) {
            event(task, "DUE_CHANGED", String.valueOf(task.getDueAt()), String.valueOf(edit.dueAt()), null);
            task.setDueAt(edit.dueAt());
        }

        task.setUpdatedAt(clock.instant());

        CaseTaskEntity saved = tasks.save(task);

        if (dueChanged) {
            // a new due time ends the alerts about the old one; the deadline job raises new ones if the new time is near or past
            publisher.publishEvent(new TaskEvents.TaskChanged(saved.getId()));
        }

        return saved;
    }

    /** Assigns, reassigns or (with null) releases a task. */
    @Transactional
    @PreAuthorize("@access.canEditOrBms(authentication)")
    public CaseTaskEntity assign(Long id, long expectedVersion, String assigneeUserId, String note) {
        CaseTaskEntity task = require(id, expectedVersion);
        requireOpen(task);

        String actor = currentUser.getActorId();
        boolean allowed = currentUser.isAdmin()
                || task.getAssigneeUserId() == null
                || actor.equals(task.getCreatedByUserId())
                || actor.equals(task.getAssigneeUserId());

        if (!allowed) {
            throw new InvalidWorkflowTransitionException(
                    "Only an administrator, the person who created the task or its current assignee can reassign it.");
        }

        String previous = task.getAssigneeName();

        if (assigneeUserId == null || assigneeUserId.isBlank()) {
            if (task.getAssigneeUserId() == null) {
                return task;
            }

            task.setAssigneeUserId(null);
            task.setAssigneeName(null);
            event(task, "REASSIGNED", previous, "(unassigned)", note);
        } else {
            AppUserEntity assignee = requireAssignable(assigneeUserId);

            if (assignee.getSubject().equals(task.getAssigneeUserId())) {
                return task;
            }

            task.setAssigneeUserId(assignee.getSubject());
            task.setAssigneeName(assignee.label());
            event(task, previous == null ? "ASSIGNED" : "REASSIGNED", previous, assignee.label(), note);
            publisher.publishEvent(new TaskAssigned(task.getId(), assignee.getSubject(), actor));
        }

        task.setUpdatedAt(clock.instant());
        auditCase(task, "TASK_ASSIGNED", "Task #" + task.getId() + " assigned");

        return tasks.save(task);
    }

    /**
     * Takes an unassigned task for the signed-in user. A TEAM task can be claimed by a member of its team (or an administrator);
     * an individual task that nobody holds can be taken by anyone who works tasks. A task someone already holds cannot be
     * taken: its holder releases it, or an administrator reassigns it.
     */
    @Transactional
    @PreAuthorize("@access.canEditOrBms(authentication)")
    public CaseTaskEntity claim(Long id, long expectedVersion) {
        CaseTaskEntity task = require(id, expectedVersion);
        requireOpen(task);

        if (task.getAssigneeUserId() != null) {
            throw new InvalidWorkflowTransitionException("This task is already held by " + task.getAssigneeName() + ".");
        }

        if (task.getScope() == TaskScope.TEAM && !currentUser.isAdmin() && !teamsOfCurrentUser().contains(task.getAssignedTeam())) {
            throw new InvalidWorkflowTransitionException("Only members of the " + task.getAssignedTeam() + " team can claim this task.");
        }

        String actor = currentUser.getActorId();
        String name = displayNameOf(actor, currentUser.getUsername());

        task.setAssigneeUserId(actor);
        task.setAssigneeName(name);
        task.setUpdatedAt(clock.instant());
        event(task, "CLAIMED", null, name, null);
        auditCase(task, "TASK_CLAIMED", "Task #" + task.getId() + " claimed");

        return tasks.save(task);
    }

    /** Releases a task the signed-in user holds (or, for an administrator, anyone's) so that someone else can claim it. */
    @Transactional
    @PreAuthorize("@access.canEditOrBms(authentication)")
    public CaseTaskEntity unclaim(Long id, long expectedVersion) {
        CaseTaskEntity task = require(id, expectedVersion);
        requireOpen(task);

        if (task.getAssigneeUserId() == null) {
            throw new InvalidWorkflowTransitionException("This task is not held by anyone.");
        }

        if (!currentUser.isAdmin() && !currentUser.getActorId().equals(task.getAssigneeUserId())) {
            throw new InvalidWorkflowTransitionException("Only the person holding the task or an administrator can release it.");
        }

        String previous = task.getAssigneeName();

        task.setAssigneeUserId(null);
        task.setAssigneeName(null);

        if (task.getStatus() == TaskStatus.IN_PROGRESS) {
            task.setStatus(TaskStatus.OPEN); // nobody is working on it any more
        }

        task.setUpdatedAt(clock.instant());
        event(task, "UNCLAIMED", previous, "(unassigned)", null);
        auditCase(task, "TASK_UNCLAIMED", "Task #" + task.getId() + " released");

        return tasks.save(task);
    }

    @Transactional
    @PreAuthorize("@access.canEditOrBms(authentication)")
    public CaseTaskEntity changeStatus(Long id, long expectedVersion, TaskStatus newStatus, String note) {
        CaseTaskEntity task = require(id, expectedVersion);
        TaskStatus old = task.getStatus();

        if (old == newStatus) {
            return task;
        }

        if (!TRANSITIONS.get(old).contains(newStatus)) {
            throw new InvalidWorkflowTransitionException("A " + label(old) + " task cannot become " + label(newStatus) + ".");
        }

        String actor = currentUser.getActorId();
        boolean creator = actor.equals(task.getCreatedByUserId());

        switch (newStatus) {
            case CANCELED -> {
                if (!currentUser.isAdmin() && !creator) {
                    throw new InvalidWorkflowTransitionException("Only the person who created the task or an administrator can cancel it.");
                }

                requireNote(note, "A reason is required to cancel a task.");
            }
            case OPEN -> {
                if (old == TaskStatus.CANCELED) {
                    if (!currentUser.isAdmin() && !creator) {
                        throw new InvalidWorkflowTransitionException("Only the person who created the task or an administrator can reopen a canceled task.");
                    }
                } else {
                    requireWorker(task, "reopen");
                }
            }
            default -> requireWorker(task, "change");
        }

        if (newStatus == TaskStatus.BLOCKED) {
            requireNote(note, "Say what the task is blocked by.");
        }

        Instant now = clock.instant();

        task.setStatus(newStatus);
        task.setUpdatedAt(now);

        switch (newStatus) {
            case COMPLETED -> {
                task.setCompletedAt(now);
                task.setCompletionNotes(blankToNull(note));
                event(task, "COMPLETED", old.name(), newStatus.name(), note);
            }
            case CANCELED -> {
                task.setCompletedAt(now);
                task.setCompletionNotes(blankToNull(note));
                event(task, "CANCELED", old.name(), newStatus.name(), note);
            }
            case OPEN -> {
                if (old.isClosed()) {
                    task.setCompletedAt(null);
                    event(task, "REOPENED", old.name(), newStatus.name(), note);
                } else {
                    event(task, "STATUS_CHANGED", old.name(), newStatus.name(), note);
                }
            }
            default -> event(task, "STATUS_CHANGED", old.name(), newStatus.name(), note);
        }

        auditCase(task, "TASK_" + newStatus.name(), "Task #" + task.getId() + " " + label(newStatus));

        CaseTaskEntity saved = tasks.save(task);

        // 10192026 completing or cancelling a task ends its deadline alerts (after the commit; nothing is deleted)
        publisher.publishEvent(new TaskEvents.TaskChanged(saved.getId()));

        return saved;
    }

    // ------------------------------------------------------------------ rules

    private AppUserEntity requireAssignable(String subject) {
        AppUserEntity user = users.findBySubject(subject)
                .filter(AppUserEntity::isActive)
                .orElseThrow(() -> new InvalidWorkflowTransitionException(
                        "That person is not a known user. They appear here after their first sign-in."));

        if (!(user.hasRole("ADMIN") || user.hasRole("USER") || user.inGroup("BMS"))) {
            throw new InvalidWorkflowTransitionException(user.label() + " has a read-only account and cannot be given tasks.");
        }

        return user;
    }

    private void requireWorker(CaseTaskEntity task, String verb) {
        String actor = currentUser.getActorId();

        boolean allowed = currentUser.isAdmin()
                || actor.equals(task.getCreatedByUserId())
                || actor.equals(task.getAssigneeUserId());

        if (!allowed) {
            throw new InvalidWorkflowTransitionException(
                    "Only an administrator, the person who created the task or its assignee can " + verb + " it.");
        }
    }

    private static void requireOpen(CaseTaskEntity task) {
        if (task.getStatus().isClosed()) {
            throw new InvalidWorkflowTransitionException("This task is " + label(task.getStatus()) + ". Reopen it to change it.");
        }
    }

    private CaseTaskEntity require(Long id, long expectedVersion) {
        CaseTaskEntity task = tasks.findById(id).orElseThrow(() -> new InvalidWorkflowTransitionException("Task not found."));

        if (task.getVersion() != expectedVersion) {
            throw new InvalidWorkflowTransitionException("This task was changed by someone else. Reload it and try again.");
        }

        // 10162026 a task generated by a patient order is moved only by its order, so the two can never disagree
        if (task.getSourceType() == com.bms.processing.model.TaskSource.ORDER) {
            throw new InvalidWorkflowTransitionException("This task follows its patient order. Open the order from the patient to work on it.");
        }

        return task;
    }

    private static String requireTitle(String title) {
        String t = title == null ? "" : title.trim();

        if (t.isEmpty()) {
            throw new InvalidWorkflowTransitionException("A title is required.");
        }

        if (t.length() > MAX_TITLE) {
            throw new InvalidWorkflowTransitionException("The title can be at most " + MAX_TITLE + " characters.");
        }

        return t;
    }

    /** A team is an organization group name: upper case, no more than 100 characters, or null when blank. */
    private static String normalizeTeam(String team) {
        String t = blankToNull(team);

        return t == null ? null : truncate(t.toUpperCase(Locale.ROOT), 100);
    }

    private static void requireNote(String note, String message) {
        if (note == null || note.trim().length() < MIN_NOTE) {
            throw new InvalidWorkflowTransitionException(message);
        }
    }

    // ------------------------------------------------------------------ history

    private void event(CaseTaskEntity task, String type, String oldValue, String newValue, String note) {
        CaseTaskEventEntity e = new CaseTaskEventEntity();
        e.setTaskId(task.getId());
        e.setEventType(type);
        e.setOldValue(truncate(oldValue, 500));
        e.setNewValue(truncate(newValue, 500));
        e.setNote(blankToNull(note));
        e.setActor(currentUser.getUsername());
        e.setActorUserId(currentUser.getActorId());
        e.setCreatedAt(clock.instant());
        events.save(e);
    }

    /** Case-level audit line without the task title (titles are free text and may contain patient details). */
    private void auditCase(CaseTaskEntity task, String type, String message) {
        audit.logEvent(task.getCaseRecordId(), type, message, null, null, currentUser.getUsername(), task.getCaseRecordId() != null);
    }

    private String displayNameOf(String actorId, String fallback) {
        return users.findBySubject(actorId).map(AppUserEntity::label).orElse(fallback);
    }

    private static String label(TaskStatus status) {
        return status.name().toLowerCase(Locale.ROOT).replace('_', ' ');
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static String truncate(String value, int max) {
        return value == null ? null : value.length() <= max ? value : value.substring(0, max);
    }
}
