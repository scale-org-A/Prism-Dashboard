package com.bms.processing.service.notification;

import com.bms.processing.entity.CaseAssignmentEntity;
import com.bms.processing.entity.CaseRecordEntity;
import com.bms.processing.entity.NotificationEntity;
import com.bms.processing.model.NotificationCategory;
import com.bms.processing.model.PatientStatus;
import com.bms.processing.repository.AppUserRepository;
import com.bms.processing.repository.CaseAssignmentRepository;
import com.bms.processing.repository.CaseRecordRepository;
import com.bms.processing.repository.NotificationRepository;
import com.bms.processing.repository.UserNotificationRepository;
import com.bms.processing.service.JobRunRecorder;
import com.bms.processing.service.notification.lifecycle.LifecycleTestConfig;
import com.bms.processing.service.sla.CaseTurnaround.Phase;
import com.bms.processing.service.sla.CaseTurnaround.Result;
import com.bms.processing.service.sla.CaseTurnaroundService;
import com.bms.processing.support.MutableClock;
import com.bms.processing.support.SyntheticData;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static com.bms.processing.service.notification.NotificationFixtures.T0;
import static com.bms.processing.service.notification.NotificationFixtures.user;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The processing-turnaround notification: one per case whose rules-based turnaround is exceeded, never for a case that is
 * blocked right now, finished, deleted or not judgeable. The turnaround rules themselves are tested in CaseTurnaroundTest;
 * here they are replaced by fixed answers so that only the notification behaviour is under test.
 */
@DataJpaTest(properties = "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({LifecycleTestConfig.class, TurnaroundNotificationJob.class, NotificationPublisher.class, EmailOutboxService.class, NotificationBroadcaster.class,
        JobRunRecorder.class, TurnaroundNotificationJobTest.Config.class})
class TurnaroundNotificationJobTest {

    @TestConfiguration
    static class Config {
        @Bean
        MutableClock clock() {
            return new MutableClock(T0);
        }
    }

    private static final Instant DEADLINE = Instant.parse("2026-10-01T10:00:00Z");

    @Autowired TurnaroundNotificationJob job;
    @Autowired CaseRecordRepository cases;
    @Autowired CaseAssignmentRepository assignments;
    @Autowired AppUserRepository users;
    @Autowired NotificationRepository notifications;
    @Autowired UserNotificationRepository userNotifications;
    @Autowired JdbcTemplate jdbc;

    @MockitoBean CaseTurnaroundService turnaround;
    @MockitoBean com.bms.processing.service.sla.SlaDashboardService dashboardForLifecycle;

    private final Map<Long, Result> answers = new HashMap<>();

    @BeforeEach
    void setUp() {
        user(users, "admin1", "ADMIN,USER", "PRISM", "admin1@example.test");
        user(users, "owner1", "USER", "PRISM", "owner1@example.test");
        user(users, "viewer1", "VIEWER", "", "viewer1@example.test");

        when(turnaround.forCases(any())).thenAnswer(invocation -> {
            Collection<CaseRecordEntity> asked = invocation.getArgument(0);
            Map<Long, Result> out = new HashMap<>();

            asked.forEach(c -> out.put(c.getId(), answers.getOrDefault(c.getId(), result(false, false, DEADLINE))));

            return out;
        });
    }

    @AfterEach
    void tearDown() {
        jdbc.update("delete from user_notification");
        jdbc.update("delete from notification");
        jdbc.update("delete from scheduled_job_run");
        jdbc.update("delete from case_assignment");
        jdbc.update("delete from app_user_directory");
        jdbc.update("delete from case_record");
    }

    private static Result result(boolean overdue, boolean blockedNow, Instant deadline) {
        return new Result(Phase.RUNNING, deadline == null ? null : deadline.minus(Duration.ofHours(30)), null, Duration.ofHours(31), Duration.ZERO,
                Duration.ofHours(31), deadline, blockedNow, overdue, null, false);
    }

    private CaseRecordEntity inState(String suffix, PatientStatus status) {
        CaseRecordEntity c = SyntheticData.adultCase(suffix);

        c.setPatientStatus(status);

        return cases.save(c);
    }

    private List<NotificationEntity> sent() {
        return notifications.findAll().stream().filter(n -> n.getCategory() == NotificationCategory.TURNAROUND_EXCEEDED).toList();
    }

    @Test
    void anOverdueCaseIsAnnouncedOnceToItsOwnerAndTheAdministrators() {
        CaseRecordEntity late = inState("T1", PatientStatus.PROCESSING);
        answers.put(late.getId(), result(true, false, DEADLINE));

        CaseAssignmentEntity owner = new CaseAssignmentEntity();
        owner.setCaseRecordId(late.getId());
        owner.setOwnerUserId("owner1");
        owner.setOwnerName("Owner One");
        owner.setAssignedAt(T0);
        owner.setAssignedBy("admin1");
        assignments.save(owner);

        assertEquals(1, job.runOnce());
        assertEquals(0, job.runOnce(), "the same overdue turnaround is announced once");

        NotificationEntity n = sent().get(0);

        assertEquals(late.getId(), n.getCaseRecordId());
        assertEquals(List.of("admin1", "owner1"),
                userNotifications.findByNotificationId(n.getId()).stream().map(r -> r.getRecipientUserId()).sorted().toList(),
                "the case owner and the administrators, not a viewer");
    }

    @Test
    void aNewTurnaroundOfTheSameCaseIsAnnouncedAgain() {
        CaseRecordEntity late = inState("T2", PatientStatus.PROCESSING);

        answers.put(late.getId(), result(true, false, DEADLINE));
        assertEquals(1, job.runOnce());

        answers.put(late.getId(), result(true, false, DEADLINE.plus(Duration.ofDays(5)))); // acquired again, overdue again
        assertEquals(1, job.runOnce());
        assertEquals(2, sent().size());
    }

    @Test
    void caseThatAreNotOverdueBlockedOrWithoutAClockAreNeverAnnounced() {
        CaseRecordEntity fine = inState("T3", PatientStatus.ACQUIRED);
        CaseRecordEntity blocked = inState("T4", PatientStatus.PROCESSING);
        CaseRecordEntity unknown = inState("T5", PatientStatus.PROCESSING);

        answers.put(fine.getId(), result(false, false, DEADLINE));
        answers.put(blocked.getId(), result(false, true, DEADLINE)); // late but paused: the rules say not overdue
        answers.put(unknown.getId(), new Result(Phase.UNKNOWN, null, null, Duration.ZERO, Duration.ZERO, Duration.ZERO, null, false, false, null, false));

        assertEquals(0, job.runOnce());
        assertEquals(0, notifications.count());
    }

    @Test
    void anOverdueResultWithoutADeadlineIsIgnoredRatherThanGuessed() {
        CaseRecordEntity odd = inState("T6", PatientStatus.PROCESSING);

        answers.put(odd.getId(), result(true, false, null));

        assertEquals(0, job.runOnce());
    }

    @Test
    @SuppressWarnings("unchecked")
    void onlyActiveCasesBeingProcessedAreEvaluated() {
        CaseRecordEntity processing = inState("T7", PatientStatus.PROCESSING);
        CaseRecordEntity acquired = inState("T8", PatientStatus.ACQUIRED);
        inState("T9", PatientStatus.PROCESSED);
        inState("T10", PatientStatus.UPCOMING);
        inState("T11", PatientStatus.COMPLETED);
        CaseRecordEntity pending = inState("T12", PatientStatus.PROCESSING);
        pending.setDeletionStatus(CaseRecordEntity.DELETION_PENDING);
        cases.save(pending);

        job.runOnce();

        ArgumentCaptor<Collection<CaseRecordEntity>> asked = ArgumentCaptor.forClass(Collection.class);
        verify(turnaround).forCases(asked.capture());

        assertEquals(List.of(acquired.getId(), processing.getId()).stream().sorted().toList(),
                asked.getValue().stream().map(CaseRecordEntity::getId).sorted().toList(),
                "finished, not yet acquired and pending-deletion cases are never evaluated");
    }

    @Test
    void theTextIsGenericAndTheScheduledRunIsRecordedWithACountOnly() {
        CaseRecordEntity late = inState("T13", PatientStatus.PROCESSING);
        answers.put(late.getId(), result(true, false, DEADLINE));

        job.run();

        NotificationEntity n = sent().get(0);
        String text = n.getTitle() + " " + n.getBody();

        assertFalse(text.contains("Testpatient") || text.contains("TEST-T13") || text.contains(String.valueOf(late.getId())), text);
        assertTrue(n.getDedupeKey().startsWith("TURNAROUND:" + late.getId() + ":"));
        assertEquals("1 new turnaround notifications",
                jdbc.queryForObject("select detail from scheduled_job_run where job_name = ?", String.class, TurnaroundNotificationJob.JOB_NAME));
    }
}
