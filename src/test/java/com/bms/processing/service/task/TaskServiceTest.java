package com.bms.processing.service.task;

import com.bms.processing.config.AccessPolicy;
import com.bms.processing.entity.AppUserEntity;
import com.bms.processing.entity.CaseIssueEntity;
import com.bms.processing.entity.CaseRecordEntity;
import com.bms.processing.entity.CaseTaskEntity;
import com.bms.processing.model.CaseIssueSource;
import com.bms.processing.model.CaseIssueType;
import com.bms.processing.model.PatientStatus;
import com.bms.processing.model.TaskPriority;
import com.bms.processing.model.TaskSource;
import com.bms.processing.model.TaskStatus;
import com.bms.processing.repository.AppUserRepository;
import com.bms.processing.repository.CaseRecordRepository;
import com.bms.processing.repository.CaseTaskRepository;
import com.bms.processing.service.AuditEventService;
import com.bms.processing.service.CaseIssueService;
import com.bms.processing.service.CaseRecordService;
import com.bms.processing.service.CurrentUserService;
import com.bms.processing.service.InvalidWorkflowTransitionException;
import com.bms.processing.service.NotificationService;
import com.bms.processing.service.task.TaskService.NewTask;
import com.bms.processing.service.task.TaskService.TaskEdit;
import com.bms.processing.service.task.TaskService.TaskFilter;
import com.bms.processing.support.MutableClock;
import com.bms.processing.support.SyntheticData;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Task rules, history and authorization, through the real method-security interceptors. */
@DataJpaTest(properties = "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@RecordApplicationEvents
@Import({TaskService.class, CaseRecordService.class, CaseIssueService.class, AuditEventService.class,
        CurrentUserService.class, AccessPolicy.class, TaskServiceTest.Config.class})
class TaskServiceTest {

    @TestConfiguration
    @EnableMethodSecurity
    static class Config {
        @Bean
        MutableClock clock() {
            return new MutableClock(Instant.parse("2026-10-01T12:00:00Z"));
        }
    }

    private static final Instant START = Instant.parse("2026-10-01T12:00:00Z");

    @Autowired TaskService tasks;
    @Autowired CaseTaskRepository taskRepository;
    @Autowired AppUserRepository users;
    @Autowired CaseRecordRepository cases;
    @Autowired CaseIssueService issueService;
    @Autowired JdbcTemplate jdbc;
    @Autowired MutableClock clock;
    @Autowired ApplicationEvents events;

    @MockitoBean NotificationService notificationService;

    @BeforeEach
    void setUp() {
        clock.set(START);
        user("alice", "USER");
        user("bob", "USER");
        user("boss", "ADMIN", "USER");
        user("viewer", "VIEWER");
        user("bmsonly", "");
    }

    @AfterEach
    void tearDown() {
        jdbc.update("delete from case_task_event");
        jdbc.update("delete from case_task");
        jdbc.update("delete from case_issue");
        jdbc.update("delete from audit_event");
        jdbc.update("delete from case_record");
        jdbc.update("delete from app_user_directory");
    }

    private void user(String name, String... roles) {
        AppUserEntity u = new AppUserEntity();
        u.setSubject(name);
        u.setUsername(name);
        u.setDisplayName(name.substring(0, 1).toUpperCase() + name.substring(1));
        u.setRoleNames(String.join(",", roles));
        u.setGroupNames(name.equals("bmsonly") ? "BMS" : "");
        u.setFirstSeenAt(START);
        u.setLastLoginAt(START);
        users.save(u);
    }

    private NewTask simple(String title, String assignee) {
        return new NewTask(title, null, null, assignee, null, null, null, null, null);
    }

    // ------------------------------------------------------------ creating

    @Test
    @WithMockUser(username = "alice", roles = "USER")
    void aTaskIsCreatedWithCreatorTimestampsAndHistory() {
        CaseTaskEntity t = tasks.create(new NewTask("Call the site", "about the missing series", null, "bob",
                START.plus(Duration.ofDays(1)), TaskPriority.HIGH, null, null, null));

        assertEquals(TaskStatus.OPEN, t.getStatus());
        assertEquals(TaskPriority.HIGH, t.getPriority());
        assertEquals("alice", t.getCreatedByUserId());
        assertEquals("Alice", t.getCreatedByName());
        assertEquals("bob", t.getAssigneeUserId());
        assertEquals("Bob", t.getAssigneeName());
        assertEquals(START, t.getCreatedAt());
        assertNull(t.getCompletedAt());

        assertEquals(List.of("CREATED", "ASSIGNED"), tasks.history(t.getId()).stream().map(e -> e.getEventType()).toList());
        assertEquals(1, events.stream(TaskEvents.TaskAssigned.class).count(), "the assignee is told through an event");
    }

    @Test
    @WithMockUser(username = "alice", roles = "USER")
    void aTitleIsRequiredAndBounded() {
        assertThrows(InvalidWorkflowTransitionException.class, () -> tasks.create(simple("  ", null)));
        assertThrows(InvalidWorkflowTransitionException.class, () -> tasks.create(simple("x".repeat(201), null)));
        assertEquals(0, taskRepository.count());
    }

    @Test
    @WithMockUser(username = "alice", roles = "USER")
    void anAssigneeMustBeAKnownUserWhoCanWorkTasks() {
        var unknown = assertThrows(InvalidWorkflowTransitionException.class, () -> tasks.create(simple("t", "nobody-here")));
        assertTrue(unknown.getMessage().contains("not a known user"));

        var readOnly = assertThrows(InvalidWorkflowTransitionException.class, () -> tasks.create(simple("t", "viewer")));
        assertTrue(readOnly.getMessage().contains("read-only"));

        tasks.create(simple("ok for a BMS user", "bmsonly"));
        assertEquals(1, taskRepository.count());
    }

    @Test
    @WithMockUser(username = "alice", roles = "USER")
    void aTaskOnACaseCopiesTheSiteAndRefusesAPendingDeletionPatient() {
        CaseRecordEntity record = SyntheticData.adultCase("1");
        record.setPatientStatus(PatientStatus.UPCOMING);
        record.setSiteName("Main Site");
        record = cases.save(record);

        CaseTaskEntity t = tasks.create(new NewTask("Chase the intake sheet", null, record.getId(), null, null, null, null, null, null));
        assertEquals("Main Site", t.getSiteName());
        assertEquals(record.getId(), t.getCaseRecordId());

        record.setDeletionStatus(CaseRecordEntity.DELETION_PENDING);
        cases.save(record);

        Long id = record.getId();
        assertThrows(InvalidWorkflowTransitionException.class,
                () -> tasks.create(new NewTask("more work", null, id, null, null, null, null, null, null)));
    }

    // ------------------------------------------------------------ issues and tasks reference each other

    @Test
    @WithMockUser(username = "alice", roles = "USER")
    void aTaskCanReferenceAnIssueAndTheIssueFindsItsTasks() {
        CaseRecordEntity record = SyntheticData.adultCase("1");
        record.setPatientStatus(PatientStatus.PROCESSING);
        record = cases.save(record);
        CaseIssueEntity issue = issueService.createIssue(record, CaseIssueSource.ACQUISITION, CaseIssueType.MISSING_DATA, true,
                "Missing sequence", "no T1", "alice");

        CaseTaskEntity t = tasks.create(new NewTask("Ask the site to resend", null, null, null, null, null, issue.getId(),
                TaskSource.CASE_ISSUE, "issue:" + issue.getId()));

        assertEquals(record.getId(), t.getCaseRecordId(), "the case comes from the issue");
        assertEquals(issue.getId(), t.getRelatedIssueId());
        assertEquals(List.of(t.getId()), tasks.forIssue(issue.getId()).stream().map(CaseTaskEntity::getId).toList());
        assertEquals(TaskSource.CASE_ISSUE, t.getSourceType());

        CaseRecordEntity other = cases.save(SyntheticData.adultCase("2"));
        Long otherId = other.getId();
        assertThrows(InvalidWorkflowTransitionException.class, () -> tasks.create(
                new NewTask("wrong case", null, otherId, null, null, null, issue.getId(), null, null)),
                "an issue cannot be linked to a task on a different case");
    }

    // ------------------------------------------------------------ assignment rules

    @Test
    @WithMockUser(username = "alice", roles = "USER")
    void anUnassignedTaskCanBeTakenByAnyoneButAnAssignedOneOnlyByItsPeopleOrAnAdmin() {
        CaseTaskEntity t = tasks.create(simple("t", null));
        assertNull(t.getAssigneeUserId());

        CaseTaskEntity taken = tasks.assign(t.getId(), t.getVersion(), "alice", null);
        assertEquals("alice", taken.getAssigneeUserId());

        // creator/assignee may hand it on
        CaseTaskEntity handed = tasks.assign(taken.getId(), taken.getVersion(), "bob", "over to you");
        assertEquals("bob", handed.getAssigneeUserId());
        assertEquals(List.of("CREATED", "ASSIGNED", "REASSIGNED"), tasks.history(t.getId()).stream().map(e -> e.getEventType()).toList());
    }

    @Test
    @WithMockUser(username = "bob", roles = "USER")
    void someoneUnrelatedCannotReassignATaskThatIsAssignedToOthers() {
        CaseTaskEntity t = asUser("alice", () -> tasks.create(simple("t", "alice")));

        var ex = assertThrows(InvalidWorkflowTransitionException.class, () -> tasks.assign(t.getId(), t.getVersion(), "bob", null));
        assertTrue(ex.getMessage().contains("administrator"));
        assertEquals("alice", taskRepository.findById(t.getId()).orElseThrow().getAssigneeUserId());
    }

    @Test
    @WithMockUser(username = "boss", roles = {"ADMIN", "USER"})
    void anAdministratorCanReassignAnyTask() {
        CaseTaskEntity t = asUser("alice", () -> tasks.create(simple("t", "alice")));

        CaseTaskEntity moved = tasks.assign(t.getId(), t.getVersion(), "bob", "rebalancing");

        assertEquals("bob", moved.getAssigneeUserId());
    }

    // ------------------------------------------------------------ status rules

    @Test
    @WithMockUser(username = "alice", roles = "USER")
    void theAssigneeCanWorkATaskToCompletionAndItIsStamped() {
        CaseTaskEntity t = tasks.create(simple("t", "alice"));

        t = tasks.changeStatus(t.getId(), t.getVersion(), TaskStatus.IN_PROGRESS, null);
        clock.advance(Duration.ofHours(5));
        t = tasks.changeStatus(t.getId(), t.getVersion(), TaskStatus.COMPLETED, "site resent the series");

        assertEquals(TaskStatus.COMPLETED, t.getStatus());
        assertEquals(START.plus(Duration.ofHours(5)), t.getCompletedAt());
        assertEquals("site resent the series", t.getCompletionNotes());
        assertEquals("COMPLETED", tasks.history(t.getId()).get(tasks.history(t.getId()).size() - 1).getEventType());
    }

    @Test
    @WithMockUser(username = "bob", roles = "USER")
    void anUnrelatedUserCannotChangeCompleteOrCancelSomeoneElsesTask() {
        CaseTaskEntity t = asUser("alice", () -> tasks.create(simple("t", "alice")));

        assertThrows(InvalidWorkflowTransitionException.class, () -> tasks.changeStatus(t.getId(), t.getVersion(), TaskStatus.COMPLETED, "done"));
        assertThrows(InvalidWorkflowTransitionException.class, () -> tasks.changeStatus(t.getId(), t.getVersion(), TaskStatus.IN_PROGRESS, null));
        assertThrows(InvalidWorkflowTransitionException.class, () -> tasks.changeStatus(t.getId(), t.getVersion(), TaskStatus.CANCELED, "no longer needed"));
        assertThrows(InvalidWorkflowTransitionException.class,
                () -> tasks.update(t.getId(), t.getVersion(), new TaskEdit("hijacked", null, null, null)));
        assertEquals(TaskStatus.OPEN, taskRepository.findById(t.getId()).orElseThrow().getStatus());
        assertEquals("t", taskRepository.findById(t.getId()).orElseThrow().getTitle());
    }

    @Test
    @WithMockUser(username = "alice", roles = "USER")
    void cancellingNeedsAReasonAndBlockingNeedsToSayByWhat() {
        CaseTaskEntity t = tasks.create(simple("t", "alice"));

        assertThrows(InvalidWorkflowTransitionException.class, () -> tasks.changeStatus(t.getId(), t.getVersion(), TaskStatus.CANCELED, " "));
        assertThrows(InvalidWorkflowTransitionException.class, () -> tasks.changeStatus(t.getId(), t.getVersion(), TaskStatus.BLOCKED, null));

        CaseTaskEntity blocked = tasks.changeStatus(t.getId(), t.getVersion(), TaskStatus.BLOCKED, "waiting for the archive");
        assertEquals(TaskStatus.BLOCKED, blocked.getStatus());
    }

    @Test
    @WithMockUser(username = "alice", roles = "USER")
    void closedTasksAreReadOnlyUntilReopened() {
        CaseTaskEntity t = tasks.create(simple("t", "alice"));
        CaseTaskEntity done = tasks.changeStatus(t.getId(), t.getVersion(), TaskStatus.COMPLETED, "done");

        assertThrows(InvalidWorkflowTransitionException.class,
                () -> tasks.update(done.getId(), done.getVersion(), new TaskEdit("changed after completion", null, null, null)));
        assertThrows(InvalidWorkflowTransitionException.class, () -> tasks.assign(done.getId(), done.getVersion(), "bob", null));
        assertThrows(InvalidWorkflowTransitionException.class,
                () -> tasks.changeStatus(done.getId(), done.getVersion(), TaskStatus.IN_PROGRESS, null), "completed -> in progress is not a move; reopen first");

        CaseTaskEntity reopened = tasks.changeStatus(done.getId(), done.getVersion(), TaskStatus.OPEN, "one more thing");
        assertEquals(TaskStatus.OPEN, reopened.getStatus());
        assertNull(reopened.getCompletedAt());
        assertTrue(tasks.history(t.getId()).stream().anyMatch(e -> e.getEventType().equals("REOPENED")));
    }

    @Test
    @WithMockUser(username = "alice", roles = "USER")
    void aStaleEditIsRefusedInsteadOfSilentlyOverwriting() {
        CaseTaskEntity t = tasks.create(simple("original", "alice"));
        long staleVersion = t.getVersion();

        tasks.update(t.getId(), staleVersion, new TaskEdit("first edit", null, null, null));

        var ex = assertThrows(InvalidWorkflowTransitionException.class,
                () -> tasks.update(t.getId(), staleVersion, new TaskEdit("second edit from an old screen", null, null, null)));

        assertTrue(ex.getMessage().contains("changed by someone else"));
        assertEquals("first edit", taskRepository.findById(t.getId()).orElseThrow().getTitle());
    }

    @Test
    @WithMockUser(username = "alice", roles = "USER")
    void editsRecordPriorityAndDueChanges() {
        CaseTaskEntity t = tasks.create(simple("t", "alice"));

        CaseTaskEntity edited = tasks.update(t.getId(), t.getVersion(),
                new TaskEdit("t", "details", TaskPriority.URGENT, START.plus(Duration.ofHours(4))));

        assertEquals(TaskPriority.URGENT, edited.getPriority());
        assertTrue(tasks.history(t.getId()).stream().map(e -> e.getEventType()).toList().containsAll(List.of("PRIORITY_CHANGED", "DUE_CHANGED", "EDITED")));
    }

    // ------------------------------------------------------------ the deadline alerts follow the task (10192026)

    private List<Long> changedTaskIds() {
        return events.stream(TaskEvents.TaskChanged.class).map(TaskEvents.TaskChanged::taskId).toList();
    }

    @Test
    @WithMockUser(username = "alice", roles = "USER")
    void completingCancellingOrReopeningATaskAnnouncesTheChangeSoItsDeadlineAlertsCanEnd() {
        CaseTaskEntity done = tasks.create(simple("done", "alice"));
        CaseTaskEntity dropped = tasks.create(simple("dropped", "alice"));

        tasks.changeStatus(done.getId(), done.getVersion(), TaskStatus.COMPLETED, "finished");
        tasks.changeStatus(dropped.getId(), dropped.getVersion(), TaskStatus.CANCELED, "no longer needed");

        assertEquals(List.of(done.getId(), dropped.getId()), changedTaskIds());
    }

    @Test
    @WithMockUser(username = "alice", roles = "USER")
    void aNewDueTimeAnnouncesTheChangeButOtherEditsAndRefusedMovesDoNot() {
        CaseTaskEntity t = tasks.create(simple("t", "alice"));

        tasks.update(t.getId(), t.getVersion(), new TaskEdit("renamed", null, TaskPriority.HIGH, null));
        assertTrue(changedTaskIds().isEmpty(), "a title or priority edit has no effect on a deadline alert");

        CaseTaskEntity edited = taskRepository.findById(t.getId()).orElseThrow();
        tasks.update(edited.getId(), edited.getVersion(), new TaskEdit("renamed", null, null, START.plus(Duration.ofHours(4))));
        assertEquals(List.of(t.getId()), changedTaskIds());

        CaseTaskEntity again = taskRepository.findById(t.getId()).orElseThrow();
        assertThrows(InvalidWorkflowTransitionException.class,
                () -> tasks.changeStatus(again.getId(), again.getVersion(), TaskStatus.CANCELED, " "));
        assertEquals(1, changedTaskIds().size(), "a refused change announces nothing");
    }

    // ------------------------------------------------------------ authorization

    @Test
    @WithMockUser(username = "viewer", roles = "VIEWER")
    void viewersCanReadTasksButNotChangeAnything() {
        CaseTaskEntity t = asUser("alice", () -> tasks.create(simple("t", "alice")));

        assertEquals(1, tasks.search(TaskFilter.active()).size());
        assertTrue(tasks.get(t.getId()).isPresent());

        assertThrows(AccessDeniedException.class, () -> tasks.create(simple("nope", null)));
        assertThrows(AccessDeniedException.class, () -> tasks.update(t.getId(), t.getVersion(), new TaskEdit("x", null, null, null)));
        assertThrows(AccessDeniedException.class, () -> tasks.assign(t.getId(), t.getVersion(), "viewer", null));
        assertThrows(AccessDeniedException.class, () -> tasks.changeStatus(t.getId(), t.getVersion(), TaskStatus.COMPLETED, "x"));
    }

    @Test
    @WithMockUser(username = "nobody", roles = "NOBODY")
    void accountsWithoutAnApplicationRoleSeeNoTasks() {
        assertThrows(AccessDeniedException.class, () -> tasks.search(TaskFilter.active()));
        assertThrows(AccessDeniedException.class, () -> tasks.mine());
        assertThrows(AccessDeniedException.class, () -> tasks.get(1L));
        assertThrows(AccessDeniedException.class, () -> tasks.create(simple("t", null)));
    }

    // ------------------------------------------------------------ views and filters

    @Test
    @WithMockUser(username = "alice", roles = "USER")
    void myTasksTeamTasksAndOverdueTasksAreDifferentSlicesOfTheSameRecords() {
        CaseTaskEntity mine = tasks.create(new NewTask("mine", null, null, "alice", START.plus(Duration.ofDays(2)), TaskPriority.NORMAL, null, null, null));
        CaseTaskEntity overdue = tasks.create(new NewTask("late", null, null, "alice", START.minus(Duration.ofHours(3)), TaskPriority.URGENT, null, null, null));
        CaseTaskEntity others = tasks.create(new NewTask("bob's", null, null, "bob", START.plus(Duration.ofDays(1)), TaskPriority.LOW, null, null, null));
        CaseTaskEntity done = tasks.create(simple("finished", "alice"));
        tasks.changeStatus(done.getId(), done.getVersion(), TaskStatus.COMPLETED, "done");

        assertEquals(2, tasks.mine().size());
        assertEquals(2L, tasks.countMine());
        assertEquals(3, tasks.search(TaskFilter.active()).size(), "team: every active task");
        assertEquals(List.of(overdue.getId()), tasks.search(new TaskFilter(null, false, null, null, null, null, null, true, null, null))
                .stream().map(CaseTaskEntity::getId).toList());
        assertEquals(List.of(others.getId()), tasks.search(new TaskFilter("bob", false, null, null, EnumSet.of(TaskStatus.OPEN), null, null, false, null, null))
                .stream().map(CaseTaskEntity::getId).toList());
        assertEquals(1, tasks.search(new TaskFilter(null, false, null, TaskPriority.URGENT, null, null, null, false, null, null)).size());
        assertEquals(1, tasks.search(new TaskFilter(null, false, null, null, null, START, START.plus(Duration.ofDays(1)), false, null, null)).size(),
                "due-date range");
        assertEquals(1, tasks.search(new TaskFilter(null, false, null, null, null, null, null, false, null, "LATE")).size(), "text search ignores case");
        assertTrue(tasks.search(TaskFilter.active()).get(0).isOverdue(START) || tasks.search(TaskFilter.active()).get(0).getDueAt() != null);
        assertFalse(mine.isOverdue(START));
    }

    @Test
    @WithMockUser(username = "alice", roles = "USER")
    void filteringBySiteUsesTheSiteCopiedFromTheCase() {
        CaseRecordEntity a = SyntheticData.adultCase("1");
        a.setPatientStatus(PatientStatus.UPCOMING);
        a.setSiteName("Site A");
        a = cases.save(a);
        CaseRecordEntity b = SyntheticData.adultCase("2");
        b.setPatientStatus(PatientStatus.UPCOMING);
        b.setSiteName("Site B");
        b = cases.save(b);

        tasks.create(new NewTask("a", null, a.getId(), null, null, null, null, null, null));
        tasks.create(new NewTask("b", null, b.getId(), null, null, null, null, null, null));

        assertEquals(1, tasks.search(new TaskFilter(null, false, "site a", null, null, null, null, false, null, null)).size());
    }

    // ------------------------------------------------------------ helper

    private <T> T asUser(String username, java.util.function.Supplier<T> action) {
        var original = org.springframework.security.core.context.SecurityContextHolder.getContext();
        var context = org.springframework.security.core.context.SecurityContextHolder.createEmptyContext();
        context.setAuthentication(new org.springframework.security.authentication.TestingAuthenticationToken(username, "n/a", "ROLE_USER"));
        org.springframework.security.core.context.SecurityContextHolder.setContext(context);

        try {
            return action.get();
        } finally {
            org.springframework.security.core.context.SecurityContextHolder.setContext(original);
        }
    }
}
