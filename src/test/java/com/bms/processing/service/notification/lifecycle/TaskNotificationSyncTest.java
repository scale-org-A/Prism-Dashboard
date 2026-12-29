package com.bms.processing.service.notification.lifecycle;

import com.bms.processing.entity.CaseTaskEntity;
import com.bms.processing.entity.NotificationEntity;
import com.bms.processing.entity.UserNotificationEntity;
import com.bms.processing.model.NotificationCategory;
import com.bms.processing.model.NotificationLifecycle;
import com.bms.processing.model.NotificationSeverity;
import com.bms.processing.model.ResolutionReason;
import com.bms.processing.model.TaskStatus;
import com.bms.processing.repository.AppUserRepository;
import com.bms.processing.repository.CaseTaskRepository;
import com.bms.processing.repository.NotificationRepository;
import com.bms.processing.repository.UserNotificationRepository;
import com.bms.processing.service.JobRunRecorder;
import com.bms.processing.service.notification.EmailOutboxService;
import com.bms.processing.service.notification.NotificationBroadcaster;
import com.bms.processing.service.notification.NotificationPublisher;
import com.bms.processing.service.notification.NotificationRequest;
import com.bms.processing.service.notification.NotificationTriggers;
import com.bms.processing.service.sla.CaseTurnaroundService;
import com.bms.processing.service.sla.SlaDashboardService;
import com.bms.processing.service.task.TaskEvents.DeadlineKind;
import com.bms.processing.service.task.TaskEvents.TaskChanged;
import com.bms.processing.service.task.TaskEvents.TaskDeadline;
import com.bms.processing.support.MutableClock;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tasks, My Notifications and Alerts stay three separate systems. The one place a task reaches a notification is its deadline alert
 * ("approaching its deadline", "overdue"): it describes work still to be done, so it ends with that work. These tests pin both halves:
 * completing, cancelling or re-dating a task ends exactly that task's deadline alerts, and nothing else (no other task, no case alert,
 * no assignment notice, no hidden-by-me state, no deleted history).
 */
@DataJpaTest(properties = "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({LifecycleTestConfig.class, NotificationResolutionTriggers.class, NotificationReconciliationJob.class, NotificationTriggers.class,
        NotificationPublisher.class, EmailOutboxService.class, NotificationBroadcaster.class, JobRunRecorder.class,
        com.bms.processing.service.notification.EscalationService.class, TaskNotificationSyncTest.Config.class})
class TaskNotificationSyncTest {

    @TestConfiguration
    static class Config {
        @Bean
        MutableClock clock() {
            return new MutableClock(T0);
        }
    }

    private static final Instant T0 = Instant.parse("2026-10-01T12:00:00Z");
    private static final Instant DUE = Instant.parse("2026-10-01T10:00:00Z");

    @Autowired NotificationResolutionTriggers triggers;
    @Autowired NotificationReconciler reconciler;
    @Autowired NotificationReconciliationJob reconciliationJob;
    @Autowired NotificationPublisher publisher;
    @Autowired ApplicationEventPublisher events;
    @Autowired PlatformTransactionManager transactionManager;
    @Autowired NotificationRepository notifications;
    @Autowired UserNotificationRepository userNotifications;
    @Autowired CaseTaskRepository tasks;
    @Autowired AppUserRepository users;
    @Autowired JdbcTemplate jdbc;

    @MockitoBean CaseTurnaroundService turnaround;
    @MockitoBean SlaDashboardService dashboard;

    @BeforeEach
    void setUp() {
        user("alice");
        user("bob");
    }

    private void user(String subject) {
        com.bms.processing.entity.AppUserEntity u = new com.bms.processing.entity.AppUserEntity();
        u.setSubject(subject);
        u.setUsername(subject);
        u.setDisplayName(subject.toUpperCase());
        u.setEmail(subject + "@example.test");
        u.setRoleNames("USER");
        u.setGroupNames("PRISM");
        u.setFirstSeenAt(T0);
        u.setLastLoginAt(T0);
        users.save(u);
    }

    @AfterEach
    void tearDown() {
        for (String table : new String[] {"email_outbox", "notification_escalation", "notification_escalation_rule", "user_notification",
                "notification", "scheduled_job_run", "case_task_event", "case_task", "app_user_directory"}) {
            jdbc.update("delete from " + table);
        }
    }

    // ------------------------------------------------------------------ fixtures

    private CaseTaskEntity task(String title, TaskStatus status, Instant due) {
        CaseTaskEntity t = new CaseTaskEntity();
        t.setTitle(title);
        t.setStatus(status);
        t.setDueAt(due);
        t.setAssigneeUserId("alice");
        t.setAssigneeName("Alice");
        t.setCreatedByUserId("bob");
        t.setCreatedByName("Bob");
        t.setCreatedAt(T0);
        t.setUpdatedAt(T0);

        return tasks.save(t);
    }

    private Long deadlineAlert(CaseTaskEntity t, DeadlineKind kind) {
        String key = "TASKDL:" + kind + ":" + t.getId() + ":" + (t.getDueAt() == null ? 0 : t.getDueAt().getEpochSecond());
        NotificationCategory category = kind == DeadlineKind.OVERDUE ? NotificationCategory.TASK_OVERDUE : NotificationCategory.TASK_DUE_SOON;

        return publisher.publish(NotificationRequest.of(category, NotificationSeverity.HIGH, key)
                .withText("A task is overdue", "Open Tasks to see it.").withTask(t.getId(), "alice").withRecipients(Set.of("alice"))).orElseThrow();
    }

    private Long assignedNotice(CaseTaskEntity t) {
        return publisher.publish(NotificationRequest.of(NotificationCategory.TASK_ASSIGNED, NotificationSeverity.INFO,
                        "TASKASSIGN:" + t.getId() + ":alice:1")
                .withText("A task was assigned to you", "Open Tasks to see it.").withTask(t.getId(), "alice").withRecipients(Set.of("alice"))).orElseThrow();
    }

    private NotificationEntity fresh(Long id) {
        return notifications.findById(id).orElseThrow();
    }

    private void change(CaseTaskEntity t, TaskStatus status) {
        CaseTaskEntity current = tasks.findById(t.getId()).orElseThrow();
        current.setStatus(status);
        tasks.save(current);
        triggers.onTaskChanged(new TaskChanged(t.getId()));
    }

    // ------------------------------------------------------------------ completion and cancellation

    @Test
    void completingATaskEndsItsDeadlineAlertsAndNothingElse() {
        CaseTaskEntity t = task("t1", TaskStatus.OPEN, DUE);
        CaseTaskEntity other = task("t2", TaskStatus.OPEN, DUE);
        Long overdue = deadlineAlert(t, DeadlineKind.OVERDUE);
        Long soon = deadlineAlert(t, DeadlineKind.DUE_SOON);
        Long assigned = assignedNotice(t);
        Long othersOverdue = deadlineAlert(other, DeadlineKind.OVERDUE);

        long notificationsBefore = notifications.count();
        long recipientRowsBefore = userNotifications.count();

        change(t, TaskStatus.COMPLETED);

        assertEquals(NotificationLifecycle.RESOLVED, fresh(overdue).getState());
        assertEquals(ResolutionReason.TASK_COMPLETED.name(), fresh(overdue).getResolvedReason());
        assertEquals(NotificationLifecycle.RESOLVED, fresh(soon).getState());
        assertEquals(NotificationLifecycle.ACTIVE, fresh(assigned).getState(), "an assignment notice describes what happened; it is not a condition");
        assertEquals(NotificationLifecycle.ACTIVE, fresh(othersOverdue).getState(), "another task's alert is not touched");

        assertEquals(notificationsBefore, notifications.count(), "history is kept: nothing is deleted");
        assertEquals(recipientRowsBefore, userNotifications.count());
    }

    @Test
    void cancellingATaskEndsItsDeadlineAlertWithItsOwnReason() {
        CaseTaskEntity t = task("t", TaskStatus.OPEN, DUE);
        Long overdue = deadlineAlert(t, DeadlineKind.OVERDUE);

        change(t, TaskStatus.CANCELED);

        assertEquals(NotificationLifecycle.RESOLVED, fresh(overdue).getState());
        assertEquals(ResolutionReason.TASK_CANCELLED.name(), fresh(overdue).getResolvedReason());
    }

    @Test
    void aTaskThatStillNeedsWorkKeepsItsAlerts() {
        CaseTaskEntity t = task("t", TaskStatus.OPEN, DUE);
        Long overdue = deadlineAlert(t, DeadlineKind.OVERDUE);

        change(t, TaskStatus.IN_PROGRESS);
        assertEquals(NotificationLifecycle.ACTIVE, fresh(overdue).getState());

        change(t, TaskStatus.BLOCKED);
        assertEquals(NotificationLifecycle.ACTIVE, fresh(overdue).getState(), "blocked is not finished: the alert is not closed on a guess");
    }

    @Test
    void aNewDueTimeEndsTheAlertsAboutTheOldOneOnly() {
        CaseTaskEntity t = task("t", TaskStatus.OPEN, DUE);
        Long overdue = deadlineAlert(t, DeadlineKind.OVERDUE);

        // an edit that leaves the due time alone changes nothing
        triggers.onTaskChanged(new TaskChanged(t.getId()));
        assertEquals(NotificationLifecycle.ACTIVE, fresh(overdue).getState());

        CaseTaskEntity edited = tasks.findById(t.getId()).orElseThrow();
        edited.setDueAt(T0.plus(Duration.ofDays(2)));
        tasks.save(edited);
        triggers.onTaskChanged(new TaskChanged(t.getId()));

        assertEquals(NotificationLifecycle.RESOLVED, fresh(overdue).getState());
        assertEquals(ResolutionReason.TASK_DEADLINE_CHANGED.name(), fresh(overdue).getResolvedReason());
    }

    @Test
    void aDeletedTaskEndsItsAlert() {
        CaseTaskEntity t = task("t", TaskStatus.OPEN, DUE);
        Long overdue = deadlineAlert(t, DeadlineKind.OVERDUE);

        tasks.deleteById(t.getId());
        triggers.onTaskChanged(new TaskChanged(t.getId()));

        assertEquals(ResolutionReason.CONDITION_ENDED.name(), fresh(overdue).getResolvedReason());
    }

    @Test
    void anAlertWhoseKeyIsNotUnderstoodIsNeverClosed() {
        CaseTaskEntity t = task("t", TaskStatus.COMPLETED, DUE);
        Long garbled = publisher.publish(NotificationRequest.of(NotificationCategory.TASK_OVERDUE, NotificationSeverity.HIGH, "TASKDL:OVERDUE:abc:1")
                .withText("A task is overdue", "Open Tasks to see it.").withTask(t.getId(), "alice").withRecipients(Set.of("alice"))).orElseThrow();
        Long mismatched = publisher.publish(NotificationRequest.of(NotificationCategory.TASK_OVERDUE, NotificationSeverity.HIGH,
                        "TASKDL:OVERDUE:" + (t.getId() + 1000) + ":" + DUE.getEpochSecond())
                .withText("A task is overdue", "Open Tasks to see it.").withTask(t.getId(), "alice").withRecipients(Set.of("alice"))).orElseThrow();

        reconciler.reconcileAll();

        assertEquals(NotificationLifecycle.ACTIVE, fresh(garbled).getState());
        assertEquals(NotificationLifecycle.ACTIVE, fresh(mismatched).getState(), "a key that disagrees with the notification's own task is not trusted");
    }

    // ------------------------------------------------------------------ recipients, catch-up, reopening

    @Test
    void hidingAnAlertIsPersonalAndSurvivesItsResolution() {
        CaseTaskEntity t = task("t", TaskStatus.OPEN, DUE);
        Long overdue = publisher.publish(NotificationRequest.of(NotificationCategory.TASK_OVERDUE, NotificationSeverity.HIGH,
                        "TASKDL:OVERDUE:" + t.getId() + ":" + DUE.getEpochSecond())
                .withText("A task is overdue", "Open Tasks to see it.").withTask(t.getId(), "alice").withRecipients(Set.of("alice", "bob"))).orElseThrow();

        jdbc.update("update user_notification set dismissed_at = ? where notification_id = ? and recipient_user_id = 'alice'",
                java.sql.Timestamp.from(T0), overdue);

        change(t, TaskStatus.COMPLETED);

        List<UserNotificationEntity> rows = userNotifications.findByNotificationId(overdue);
        assertEquals(2, rows.size(), "both recipients keep their record");
        assertNotNull(rows.stream().filter(r -> r.getRecipientUserId().equals("alice")).findFirst().orElseThrow().getDismissedAt(),
                "what alice hid stays hidden");
        assertNull(rows.stream().filter(r -> r.getRecipientUserId().equals("bob")).findFirst().orElseThrow().getDismissedAt(),
                "bob's own state is untouched");
        assertEquals(NotificationLifecycle.RESOLVED, fresh(overdue).getState());
    }

    @Test
    void theScheduledCatchUpEndsAlertsOfTasksThatWereClosedWhileNobodyWasListening() {
        CaseTaskEntity done = task("done", TaskStatus.COMPLETED, DUE);
        CaseTaskEntity open = task("open", TaskStatus.OPEN, DUE);
        Long stale = deadlineAlert(done, DeadlineKind.OVERDUE);
        Long current = deadlineAlert(open, DeadlineKind.OVERDUE);

        NotificationReconciler.Summary first = reconciliationJob.runOnce();

        assertEquals(1, first.resolved());
        assertEquals(NotificationLifecycle.RESOLVED, fresh(stale).getState());
        assertEquals(NotificationLifecycle.ACTIVE, fresh(current).getState());
        assertEquals(0, reconciliationJob.runOnce().resolved(), "running it again changes nothing");
    }

    @Test
    void reopeningATaskThatIsStillOverdueRaisesAFreshAlertAndTheOldOneStaysAsHistory() {
        CaseTaskEntity t = task("t", TaskStatus.OPEN, DUE);
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        TaskDeadline overdue = new TaskDeadline(t.getId(), DeadlineKind.OVERDUE, DUE, "alice", "bob");

        tx.executeWithoutResult(s -> events.publishEvent(overdue));
        tx.executeWithoutResult(s -> events.publishEvent(overdue)); // the deadline job repeats itself
        assertEquals(1, notifications.count(), "while the alert is active the repeats add nothing");

        change(t, TaskStatus.COMPLETED);
        assertEquals(1, notifications.findAll().stream().filter(n -> n.getState() == NotificationLifecycle.RESOLVED).count());

        tx.executeWithoutResult(s -> events.publishEvent(overdue)); // closed: nothing to tell, even if a late event arrives
        assertEquals(1, notifications.count());
        change(t, TaskStatus.OPEN);
        tx.executeWithoutResult(s -> events.publishEvent(overdue));
        tx.executeWithoutResult(s -> events.publishEvent(overdue));

        List<NotificationEntity> all = notifications.findAll();
        assertEquals(2, all.size(), "one resolved (history) and one new active alert");
        assertEquals(1, all.stream().filter(n -> n.getState() == NotificationLifecycle.ACTIVE).count());
        assertTrue(all.stream().anyMatch(n -> n.getDedupeKey().endsWith(":1")), "the new occurrence has its own key");
        assertFalse(all.stream().anyMatch(n -> n.getState() == NotificationLifecycle.ACTIVE && !n.getDedupeKey().endsWith(":1")));
    }
}
