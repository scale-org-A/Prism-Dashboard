package com.bms.processing.service.notification.automation;

import com.bms.processing.entity.CaseRecordEntity;
import com.bms.processing.entity.NotificationEntity;
import com.bms.processing.entity.NotificationRuleEntity;
import com.bms.processing.model.NotificationCategory;
import com.bms.processing.model.NotificationLifecycle;
import com.bms.processing.model.PatientStatus;
import com.bms.processing.repository.AppUserRepository;
import com.bms.processing.repository.CaseRecordRepository;
import com.bms.processing.repository.NotificationRepository;
import com.bms.processing.repository.NotificationRuleRepository;
import com.bms.processing.repository.RecipientRefRepository;
import com.bms.processing.service.JobRunRecorder;
import com.bms.processing.service.notification.EmailOutboxService;
import com.bms.processing.service.notification.NotificationBroadcaster;
import com.bms.processing.service.notification.NotificationPublisher;
import com.bms.processing.service.notification.lifecycle.LifecycleTestConfig;
import com.bms.processing.service.notification.lifecycle.NotificationReconciler;
import com.bms.processing.service.sla.CaseTurnaround.Phase;
import com.bms.processing.service.sla.CaseTurnaround.Result;
import com.bms.processing.service.sla.CaseTurnaroundService;
import com.bms.processing.service.sla.SlaDashboardService;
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
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static com.bms.processing.service.notification.automation.AutomationFixtures.T0;
import static com.bms.processing.service.notification.automation.AutomationFixtures.rule;
import static com.bms.processing.service.notification.automation.AutomationFixtures.user;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The approaching-deadline warning: one notification per case, deadline and warning time; only for a case whose clock is running; nothing
 * at all (not even a look at the cases) when no rule asks for it; and it ends by itself when the case is overdue or leaves processing.
 */
@DataJpaTest(properties = "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({LifecycleTestConfig.class, TurnaroundApproachingJob.class, AutomationRuleEngine.class, RuleRecipientResolver.class, NotificationPublisher.class,
        EmailOutboxService.class, NotificationBroadcaster.class, JobRunRecorder.class, TurnaroundApproachingJobTest.Config.class})
class TurnaroundApproachingJobTest {

    @TestConfiguration
    static class Config {
        @Bean
        MutableClock clock() {
            return new MutableClock(T0);
        }
    }

    private static final Instant DEADLINE = T0.plus(Duration.ofHours(8));

    @Autowired TurnaroundApproachingJob job;
    @Autowired NotificationReconciler reconciler;
    @Autowired CaseRecordRepository cases;
    @Autowired NotificationRepository notifications;
    @Autowired NotificationRuleRepository rules;
    @Autowired RecipientRefRepository refs;
    @Autowired AppUserRepository users;
    @Autowired JdbcTemplate jdbc;

    @MockitoBean CaseTurnaroundService turnaround;
    @MockitoBean SlaDashboardService dashboard;

    private final Map<Long, Result> answers = new HashMap<>();

    @BeforeEach
    void setUp() {
        user(users, "alice", "USER", "PRISM", "alice@example.test");

        when(turnaround.forCases(any())).thenAnswer(invocation -> {
            Collection<CaseRecordEntity> asked = invocation.getArgument(0);
            Map<Long, Result> out = new HashMap<>();

            asked.forEach(c -> out.put(c.getId(), answers.get(c.getId())));

            return out;
        });
    }

    @AfterEach
    void tearDown() {
        for (String table : new String[] {"notification_rule_hit", "user_notification", "notification", "notification_recipient_ref", "notification_rule", "scheduled_job_run",
                "app_user_directory", "case_record"}) {
            jdbc.update("delete from " + table);
        }
    }

    private void warnAt(int hours) {
        NotificationRuleEntity r = rule(rules, refs, "Warn " + hours, NotificationTrigger.SLA_APPROACHING, RecipientRef.user("alice"));
        r.setApproachingHours(hours);
        rules.save(r);
    }

    private static Result running(Duration actionable, boolean overdue, boolean blockedNow, Phase phase) {
        return new Result(phase, DEADLINE.minus(Duration.ofHours(30)), null, actionable, Duration.ZERO, actionable, DEADLINE, blockedNow, overdue, null, false);
    }

    private CaseRecordEntity processing(String suffix) {
        CaseRecordEntity c = SyntheticData.adultCase(suffix);
        c.setPatientStatus(PatientStatus.PROCESSING);
        c.setSiteName("North Clinic");

        return cases.save(c);
    }

    private List<NotificationEntity> warnings() {
        return notifications.findAll().stream().filter(n -> n.getCategory() == NotificationCategory.TURNAROUND_APPROACHING).toList();
    }

    @Test
    void withNoRuleForItTheJobDoesNothingAndDoesNotEvenAskForTheCases() {
        processing("A1");

        assertEquals(0, job.runOnce());
        verify(turnaround, never()).forCases(any());
    }

    @Test
    void aCaseInsideTheWarningTimeIsAnnouncedOnceForEachWarningTimeItHasReached() {
        warnAt(6);
        warnAt(3);
        CaseRecordEntity c = processing("A2");

        answers.put(c.getId(), running(Duration.ofHours(20), false, false, Phase.RUNNING)); // 10 hours left
        assertEquals(0, job.runOnce(), "10 hours left is outside both");

        answers.put(c.getId(), running(Duration.ofHours(25), false, false, Phase.RUNNING)); // 5 hours left
        assertEquals(1, job.runOnce(), "inside the 6 hour warning only");
        assertEquals(0, job.runOnce(), "and only once");

        answers.put(c.getId(), running(Duration.ofHours(28), false, false, Phase.RUNNING)); // 2 hours left
        assertEquals(1, job.runOnce(), "now the 3 hour warning too");

        assertEquals(2, warnings().size());
        assertTrue(warnings().stream().allMatch(n -> n.getDedupeKey().startsWith("TURNAROUNDNEAR:" + c.getId() + ":" + DEADLINE.getEpochSecond() + ":")));
    }

    @Test
    void aCasePausedOverdueOrWhoseClockCannotBeJudgedIsNeverWarnedAbout() {
        warnAt(6);
        CaseRecordEntity paused = processing("A3");
        CaseRecordEntity late = processing("A4");
        CaseRecordEntity unknown = processing("A5");
        CaseRecordEntity none = processing("A6");

        answers.put(paused.getId(), running(Duration.ofHours(27), false, true, Phase.PAUSED));
        answers.put(late.getId(), running(Duration.ofHours(31), true, false, Phase.RUNNING));
        answers.put(unknown.getId(), new Result(Phase.UNKNOWN, null, null, Duration.ZERO, Duration.ZERO, Duration.ZERO, null, false, false, null, false));
        // no answer at all for the last one

        assertEquals(0, job.runOnce());
        assertEquals(0, notifications.count());
        assertTrue(none.getId() != null);
    }

    @Test
    void theWarningEndsWhenTheCaseBecomesOverdueOrLeavesProcessingAndAReturnGetsAFreshOne() {
        warnAt(6);
        CaseRecordEntity c = processing("A7");
        answers.put(c.getId(), running(Duration.ofHours(25), false, false, Phase.RUNNING));
        assertEquals(1, job.runOnce());

        // the deadline passes: the exceeded notice takes over and the warning is no longer current
        answers.put(c.getId(), running(Duration.ofHours(31), true, false, Phase.RUNNING));
        assertEquals(1, reconciler.reconcileAll().resolved());
        assertEquals(NotificationLifecycle.RESOLVED, warnings().get(0).getState());

        // the case goes back and is inside the warning time again: a new occurrence, the old one stays resolved
        answers.put(c.getId(), running(Duration.ofHours(25), false, false, Phase.RUNNING));
        assertEquals(1, job.runOnce());
        assertEquals(2, warnings().size());
        assertEquals(1, warnings().stream().filter(n -> n.getState() == NotificationLifecycle.ACTIVE).count());
    }
}
