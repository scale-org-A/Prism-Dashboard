package com.bms.processing.service.task;

import com.bms.processing.config.AccessPolicy;
import com.bms.processing.entity.AppUserEntity;
import com.bms.processing.entity.CaseTaskEntity;
import com.bms.processing.model.TaskPriority;
import com.bms.processing.model.TaskScope;
import com.bms.processing.model.TaskSource;
import com.bms.processing.model.TaskStatus;
import com.bms.processing.repository.AppUserRepository;
import com.bms.processing.repository.CaseTaskRepository;
import com.bms.processing.service.AuditEventService;
import com.bms.processing.service.CaseIssueService;
import com.bms.processing.service.CaseRecordService;
import com.bms.processing.service.CurrentUserService;
import com.bms.processing.service.InvalidWorkflowTransitionException;
import com.bms.processing.service.NotificationService;
import com.bms.processing.service.task.TaskService.NewTask;
import com.bms.processing.service.task.TaskService.TaskFilter;
import com.bms.processing.support.MutableClock;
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
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Individual and team tasks, claim and unclaim, and blocked tasks never counting as overdue. */
@DataJpaTest(properties = "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@RecordApplicationEvents
@Import({TaskService.class, CaseRecordService.class, CaseIssueService.class, AuditEventService.class,
        CurrentUserService.class, AccessPolicy.class, TaskClaimTest.Config.class})
class TaskClaimTest {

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
    @Autowired JdbcTemplate jdbc;
    @Autowired MutableClock clock;
    @Autowired ApplicationEvents events;

    @MockitoBean NotificationService notificationService;

    @BeforeEach
    void setUp() {
        clock.set(START);
        user("prismer", "USER");
        user("prismer2", "USER");
        user("bmsuser", "");
        user("boss", "ADMIN", "USER");
    }

    @AfterEach
    void tearDown() {
        jdbc.update("delete from case_task_event");
        jdbc.update("delete from case_task");
        jdbc.update("delete from audit_event");
        jdbc.update("delete from app_user_directory");
    }

    private void user(String name, String... roles) {
        AppUserEntity u = new AppUserEntity();
        u.setSubject(name);
        u.setUsername(name);
        u.setDisplayName(name.substring(0, 1).toUpperCase() + name.substring(1));
        u.setRoleNames(String.join(",", roles));
        u.setGroupNames(name.startsWith("prismer") ? "PRISM" : name.equals("bmsuser") ? "BMS" : "");
        u.setFirstSeenAt(START);
        u.setLastLoginAt(START);
        users.save(u);
    }

    private NewTask team(String title, String team) {
        return new NewTask(title, null, null, null, null, TaskPriority.NORMAL, null, TaskSource.MANUAL, null, TaskScope.TEAM, team);
    }

    private List<String> history(CaseTaskEntity t) {
        return tasks.history(t.getId()).stream().map(e -> e.getEventType()).toList();
    }

    // ------------------------------------------------------------ scope

    @Test
    @WithMockUser(username = "prismer", authorities = {"ROLE_USER", "GROUP_PRISM"})
    void aTeamTaskNeedsATeamAndStoresItInUpperCase() {
        assertThrows(InvalidWorkflowTransitionException.class, () -> tasks.create(team("Shared work", " ")));

        CaseTaskEntity t = tasks.create(team("Shared work", "prism"));

        assertEquals(TaskScope.TEAM, t.getScope());
        assertEquals("PRISM", t.getAssignedTeam());
        assertNull(t.getAssigneeUserId(), "a team task starts unclaimed");
    }

    @Test
    @WithMockUser(username = "prismer", roles = "USER")
    void anIndividualTaskNeverCarriesATeamAndAnOldStyleRequestIsIndividual() {
        CaseTaskEntity viaOldConstructor = tasks.create(new NewTask("Mine", null, null, null, null, null, null, null, null));
        CaseTaskEntity withTeamGiven = tasks.create(new NewTask("Also mine", null, null, null, null, null, null, null, null,
                TaskScope.INDIVIDUAL, "PRISM"));

        assertEquals(TaskScope.INDIVIDUAL, viaOldConstructor.getScope());
        assertNull(withTeamGiven.getAssignedTeam());
    }

    // ------------------------------------------------------------ claim

    @Test
    @WithMockUser(username = "prismer", authorities = {"ROLE_USER", "GROUP_PRISM"})
    void aMemberOfTheTeamCanClaimItsTaskAndItIsRecorded() {
        CaseTaskEntity t = tasks.create(team("Shared work", "PRISM"));
        clock.advance(Duration.ofMinutes(5));

        CaseTaskEntity claimed = tasks.claim(t.getId(), t.getVersion());

        assertEquals("prismer", claimed.getAssigneeUserId());
        assertEquals("Prismer", claimed.getAssigneeName());
        assertEquals(TaskScope.TEAM, claimed.getScope(), "it stays a team task, now held by one person");
        assertEquals(START.plus(Duration.ofMinutes(5)), claimed.getUpdatedAt());
        assertEquals(List.of("CREATED", "CLAIMED"), history(claimed));
        assertEquals(1, jdbc.queryForObject("select count(*) from audit_event where event_type = 'TASK_CLAIMED'", Integer.class), "claiming is audited");
    }

    @Test
    @WithMockUser(username = "prismer", authorities = {"ROLE_USER", "GROUP_PRISM"})
    void claimingYourOwnTaskNotifiesNobody() {
        CaseTaskEntity t = tasks.create(team("Shared work", "PRISM"));

        tasks.claim(t.getId(), t.getVersion());

        assertEquals(0, events.stream(TaskEvents.TaskAssigned.class).count(), "you are not told about what you just did");
    }

    @Test
    @WithMockUser(username = "bmsuser", authorities = {"GROUP_BMS"})
    void aPersonOutsideTheTeamCannotClaimItsTask() {
        CaseTaskEntity t = createAs("prismer", team("Prism only", "PRISM"));

        var ex = assertThrows(InvalidWorkflowTransitionException.class, () -> tasks.claim(t.getId(), t.getVersion()));

        assertTrue(ex.getMessage().contains("PRISM"));
        assertNull(taskRepository.findById(t.getId()).orElseThrow().getAssigneeUserId());
    }

    @Test
    @WithMockUser(username = "bmsuser", authorities = {"GROUP_BMS"})
    void aBmsUserCanClaimABmsTeamTask() {
        CaseTaskEntity t = createAs("bmsuser", team("For BMS", "BMS"));

        assertEquals("bmsuser", tasks.claim(t.getId(), t.getVersion()).getAssigneeUserId());
    }

    @Test
    @WithMockUser(username = "boss", roles = {"ADMIN", "USER"})
    void anAdministratorCanClaimAnyTeamsTask() {
        CaseTaskEntity t = createAs("prismer", team("Prism only", "PRISM"));

        assertEquals("boss", tasks.claim(t.getId(), t.getVersion()).getAssigneeUserId());
    }

    @Test
    @WithMockUser(username = "prismer2", authorities = {"ROLE_USER", "GROUP_PRISM"})
    void aTaskThatSomeoneHoldsCannotBeTaken() {
        CaseTaskEntity t = createAs("prismer", team("Shared work", "PRISM"));
        CaseTaskEntity held = claimAs("prismer", t);

        var ex = assertThrows(InvalidWorkflowTransitionException.class, () -> tasks.claim(held.getId(), held.getVersion()));

        assertTrue(ex.getMessage().contains("already held by Prismer"));
    }

    @Test
    @WithMockUser(username = "prismer", authorities = {"ROLE_USER", "GROUP_PRISM"})
    void aStaleClaimIsRefusedSoTwoPeopleCannotBothWin() {
        CaseTaskEntity t = tasks.create(team("Shared work", "PRISM"));
        long staleVersion = t.getVersion();
        tasks.claim(t.getId(), staleVersion);

        assertThrows(InvalidWorkflowTransitionException.class, () -> tasks.claim(t.getId(), staleVersion));
    }

    @Test
    @WithMockUser(username = "prismer", authorities = {"ROLE_USER", "GROUP_PRISM"})
    void aClosedTaskCannotBeClaimed() {
        CaseTaskEntity t = tasks.create(team("Shared work", "PRISM"));
        CaseTaskEntity done = tasks.changeStatus(t.getId(), t.getVersion(), TaskStatus.CANCELED, "no longer needed");

        assertThrows(InvalidWorkflowTransitionException.class, () -> tasks.claim(done.getId(), done.getVersion()));
    }

    @Test
    @WithMockUser(username = "prismer2", roles = "USER")
    void anyoneWhoWorksTasksCanTakeAnUnheldIndividualTask() {
        CaseTaskEntity t = createAs("prismer", new NewTask("Unheld", null, null, null, null, null, null, null, null));

        assertEquals("prismer2", tasks.claim(t.getId(), t.getVersion()).getAssigneeUserId());
    }

    @Test
    @WithMockUser(username = "watcher", roles = "VIEWER")
    void aViewerCannotClaimOrUnclaim() {
        CaseTaskEntity t = createAs("prismer", team("Shared work", "PRISM"));

        assertThrows(AccessDeniedException.class, () -> tasks.claim(t.getId(), t.getVersion()));
        assertThrows(AccessDeniedException.class, () -> tasks.unclaim(t.getId(), t.getVersion()));
    }

    // ------------------------------------------------------------ unclaim

    @Test
    @WithMockUser(username = "prismer", authorities = {"ROLE_USER", "GROUP_PRISM"})
    void theHolderCanReleaseATaskAndItGoesBackToOpen() {
        CaseTaskEntity t = tasks.create(team("Shared work", "PRISM"));
        CaseTaskEntity held = tasks.claim(t.getId(), t.getVersion());
        CaseTaskEntity working = tasks.changeStatus(held.getId(), held.getVersion(), TaskStatus.IN_PROGRESS, null);

        CaseTaskEntity released = tasks.unclaim(working.getId(), working.getVersion());

        assertNull(released.getAssigneeUserId());
        assertNull(released.getAssigneeName());
        assertEquals(TaskStatus.OPEN, released.getStatus(), "nobody is working on it any more");
        assertEquals("CLAIMED", history(released).get(1));
        assertTrue(history(released).contains("UNCLAIMED"));
    }

    @Test
    @WithMockUser(username = "prismer2", authorities = {"ROLE_USER", "GROUP_PRISM"})
    void someoneElseCannotReleaseATaskYouHold() {
        CaseTaskEntity held = claimAs("prismer", createAs("prismer", team("Shared work", "PRISM")));

        var ex = assertThrows(InvalidWorkflowTransitionException.class, () -> tasks.unclaim(held.getId(), held.getVersion()));

        assertTrue(ex.getMessage().contains("holding the task"));
        assertEquals("prismer", taskRepository.findById(held.getId()).orElseThrow().getAssigneeUserId());
    }

    @Test
    @WithMockUser(username = "boss", roles = {"ADMIN", "USER"})
    void anAdministratorCanReleaseAnyonesTask() {
        CaseTaskEntity held = claimAs("prismer", createAs("prismer", team("Shared work", "PRISM")));

        assertNull(tasks.unclaim(held.getId(), held.getVersion()).getAssigneeUserId());
    }

    @Test
    @WithMockUser(username = "prismer", authorities = {"ROLE_USER", "GROUP_PRISM"})
    void aTaskNobodyHoldsCannotBeReleased() {
        CaseTaskEntity t = tasks.create(team("Shared work", "PRISM"));

        assertThrows(InvalidWorkflowTransitionException.class, () -> tasks.unclaim(t.getId(), t.getVersion()));
    }

    // ------------------------------------------------------------ teams of the signed-in user

    @Test
    @WithMockUser(username = "prismer", authorities = {"ROLE_USER", "GROUP_PRISM", "GROUP_BMS"})
    void aPersonsTeamsAreTheirOrganizationGroups() {
        assertEquals(Set.of("BMS", "PRISM"), tasks.myTeams());
    }

    @Test
    @WithMockUser(username = "prismer", authorities = {"ROLE_USER", "ROLE_PRISM"})
    void thePrismRoleCountsAsMembershipOfThePrismTeamToo() {
        assertEquals(Set.of("PRISM"), tasks.myTeams());
    }

    // ------------------------------------------------------------ blocked tasks are never overdue

    private CaseTaskEntity overdueTask(String title, TaskStatus status) {
        CaseTaskEntity t = tasks.create(new NewTask(title, null, null, null, START.minus(Duration.ofDays(2)), null, null, null, null));

        return status == TaskStatus.OPEN ? t : tasks.changeStatus(t.getId(), t.getVersion(), status, status == TaskStatus.BLOCKED ? "waiting on the site" : null);
    }

    @Test
    @WithMockUser(username = "prismer", roles = "USER")
    void aBlockedTaskIsNotOverdueButAnActionableOneIs() {
        CaseTaskEntity open = overdueTask("Open and late", TaskStatus.OPEN);
        CaseTaskEntity working = overdueTask("Working and late", TaskStatus.IN_PROGRESS);
        CaseTaskEntity blocked = overdueTask("Blocked and late", TaskStatus.BLOCKED);

        assertTrue(open.isOverdue(START));
        assertTrue(taskRepository.findById(working.getId()).orElseThrow().isOverdue(START));
        assertFalse(taskRepository.findById(blocked.getId()).orElseThrow().isOverdue(START), "it cannot be acted on");

        List<Long> overdue = tasks.search(new TaskFilter(null, false, null, null, null, null, null, true, null, null)).stream()
                .map(CaseTaskEntity::getId).toList();

        assertTrue(overdue.contains(open.getId()));
        assertTrue(overdue.contains(working.getId()));
        assertFalse(overdue.contains(blocked.getId()), "excluded from the overdue list and its count");

        assertTrue(tasks.search(TaskFilter.active()).stream().anyMatch(t -> t.getId().equals(blocked.getId())),
                "but it is still listed among the active tasks");
    }

    @Test
    @WithMockUser(username = "prismer", roles = "USER")
    void theDeadlineJobDoesNotReportABlockedTaskOverdueOrDueSoon() {
        overdueTask("Open and late", TaskStatus.OPEN);
        overdueTask("Blocked and late", TaskStatus.BLOCKED);
        tasks.create(new NewTask("Soon", null, null, null, START.plus(Duration.ofHours(2)), null, null, null, null));
        CaseTaskEntity soonBlocked = tasks.create(new NewTask("Soon but blocked", null, null, null, START.plus(Duration.ofHours(3)), null, null, null, null));
        tasks.changeStatus(soonBlocked.getId(), soonBlocked.getVersion(), TaskStatus.BLOCKED, "waiting on the site");

        var published = new java.util.ArrayList<TaskEvents.TaskDeadline>();
        TaskDeadlineJob job = new TaskDeadlineJob(taskRepository, e -> published.add((TaskEvents.TaskDeadline) e),
                org.mockito.Mockito.mock(com.bms.processing.service.JobRunRecorder.class), clock, 24, 300);

        String summary = job.publishDeadlines();

        assertEquals("1 overdue, 1 due soon", summary);
        assertEquals(2, published.size());
    }

    @Test
    @WithMockUser(username = "prismer", roles = "USER")
    void theDeadlineJobLeavesTheTasksOfPatientOrdersToTheOrderDeadlineRules() {
        overdueTask("Manual and late", TaskStatus.OPEN);
        tasks.create(new NewTask("Manual and soon", null, null, null, START.plus(Duration.ofHours(2)), null, null, null, null));

        for (Instant due : List.of(START.minus(Duration.ofDays(2)), START.plus(Duration.ofHours(2)))) {
            CaseTaskEntity order = new CaseTaskEntity();

            order.setTitle("Prepare order");
            order.setSourceType(TaskSource.ORDER);
            order.setSourceRef("order:" + due.getEpochSecond() + ":fulfil");
            order.setScope(TaskScope.TEAM);
            order.setAssignedTeam("PRISM");
            order.setStatus(TaskStatus.OPEN);
            order.setPriority(TaskPriority.URGENT);
            order.setCreatedByName("tester");
            order.setCreatedAt(START);
            order.setUpdatedAt(START);
            order.setDueAt(due);
            taskRepository.save(order);
        }

        var published = new java.util.ArrayList<TaskEvents.TaskDeadline>();
        TaskDeadlineJob job = new TaskDeadlineJob(taskRepository, e -> published.add((TaskEvents.TaskDeadline) e),
                org.mockito.Mockito.mock(com.bms.processing.service.JobRunRecorder.class), clock, 24, 300);

        assertEquals("1 overdue, 1 due soon", job.publishDeadlines(), "an order's task is neither overdue nor due soon here");
        assertEquals(2, published.size(), "so its recipients are never chosen by the generic rule (the requester at BMS)");
    }

    // ------------------------------------------------------------ filters

    @Test
    @WithMockUser(username = "prismer", authorities = {"ROLE_USER", "GROUP_PRISM"})
    void tasksCanBeFilteredByScopeAndTeam() {
        tasks.create(team("For PRISM", "PRISM"));
        tasks.create(team("For BMS", "BMS"));
        tasks.create(new NewTask("Individual", null, null, null, null, null, null, null, null));

        var prism = tasks.search(new TaskFilter(null, false, null, null, EnumSet.of(TaskStatus.OPEN), null, null, false, null, null,
                TaskScope.TEAM, Set.of("PRISM")));
        var allTeam = tasks.search(new TaskFilter(null, false, null, null, EnumSet.of(TaskStatus.OPEN), null, null, false, null, null,
                TaskScope.TEAM, null));
        var individual = tasks.search(new TaskFilter(null, false, null, null, EnumSet.of(TaskStatus.OPEN), null, null, false, null, null,
                TaskScope.INDIVIDUAL, null));

        assertEquals(List.of("For PRISM"), prism.stream().map(CaseTaskEntity::getTitle).toList());
        assertEquals(2, allTeam.size());
        assertEquals(List.of("Individual"), individual.stream().map(CaseTaskEntity::getTitle).toList());
    }

    // ------------------------------------------------------------ tasks generated by a patient order

    @Test
    @WithMockUser(username = "boss", authorities = {"ROLE_ADMIN", "ROLE_USER", "GROUP_PRISM"})
    void aTaskGeneratedByAnOrderCanOnlyBeMovedByItsOrderNotFromTheTaskList() {
        CaseTaskEntity task = new CaseTaskEntity();

        task.setTitle("Prepare CD order #1");
        task.setSourceType(TaskSource.ORDER);
        task.setSourceRef("order:1:fulfil");
        task.setScope(TaskScope.TEAM);
        task.setAssignedTeam("PRISM");
        task.setStatus(TaskStatus.OPEN);
        task.setPriority(TaskPriority.URGENT);
        task.setCreatedByName("tester");
        task.setCreatedAt(START);
        task.setUpdatedAt(START);

        CaseTaskEntity saved = taskRepository.save(task);
        long version = saved.getVersion();

        assertThrows(InvalidWorkflowTransitionException.class, () -> tasks.claim(saved.getId(), version), "even an administrator");
        assertThrows(InvalidWorkflowTransitionException.class, () -> tasks.changeStatus(saved.getId(), version, TaskStatus.COMPLETED, "done"));
        assertThrows(InvalidWorkflowTransitionException.class, () -> tasks.changeStatus(saved.getId(), version, TaskStatus.CANCELED, "no longer needed"));
        assertThrows(InvalidWorkflowTransitionException.class, () -> tasks.unclaim(saved.getId(), version));
        assertThrows(InvalidWorkflowTransitionException.class, () -> tasks.assign(saved.getId(), version, "prismer", null));
        assertEquals(TaskStatus.OPEN, taskRepository.findById(saved.getId()).orElseThrow().getStatus());
        assertNull(taskRepository.findById(saved.getId()).orElseThrow().getAssigneeUserId());

        // reading them is unchanged: they appear in the task lists like any other task
        assertEquals(1, tasks.search(TaskFilter.active()).stream().filter(t -> t.getId().equals(saved.getId())).count());
    }

    // ------------------------------------------------------------ helpers acting as another user

    private CaseTaskEntity createAs(String username, NewTask request) {
        return asUser(username, () -> tasks.create(request));
    }

    private CaseTaskEntity claimAs(String username, CaseTaskEntity task) {
        return asUser(username, () -> tasks.claim(task.getId(), taskRepository.findById(task.getId()).orElseThrow().getVersion()));
    }

    private <T> T asUser(String username, java.util.function.Supplier<T> action) {
        var previous = org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
        var authorities = username.startsWith("prismer") ? new String[] {"ROLE_USER", "GROUP_PRISM"}
                : username.equals("bmsuser") ? new String[] {"GROUP_BMS"} : new String[] {"ROLE_USER"};

        org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(
                new org.springframework.security.authentication.TestingAuthenticationToken(username, "n/a", authorities));

        try {
            return action.get();
        } finally {
            org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(previous);
        }
    }
}
