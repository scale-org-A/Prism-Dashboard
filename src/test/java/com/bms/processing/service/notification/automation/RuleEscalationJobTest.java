package com.bms.processing.service.notification.automation;

import com.bms.processing.entity.EmailOutboxEntity;
import com.bms.processing.entity.NotificationRuleEntity;
import com.bms.processing.entity.RecipientRefEntity;
import com.bms.processing.entity.RecipientRefEntity.Owner;
import com.bms.processing.entity.UserNotificationEntity;
import com.bms.processing.model.NotificationCategory;
import com.bms.processing.model.NotificationSeverity;
import com.bms.processing.model.ResolutionReason;
import com.bms.processing.repository.AppUserRepository;
import com.bms.processing.repository.EmailOutboxRepository;
import com.bms.processing.repository.NotificationRepository;
import com.bms.processing.repository.NotificationRuleRepository;
import com.bms.processing.repository.NotificationTemplateRepository;
import com.bms.processing.repository.RecipientRefRepository;
import com.bms.processing.repository.RuleHitRepository;
import com.bms.processing.repository.UserNotificationRepository;
import com.bms.processing.service.JobRunRecorder;
import com.bms.processing.service.notification.EmailOutboxService;
import com.bms.processing.service.notification.NotificationBroadcaster;
import com.bms.processing.service.notification.NotificationPublisher;
import com.bms.processing.service.notification.NotificationRequest;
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
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import static com.bms.processing.service.notification.automation.AutomationFixtures.T0;
import static com.bms.processing.service.notification.automation.AutomationFixtures.generic;
import static com.bms.processing.service.notification.automation.AutomationFixtures.rule;
import static com.bms.processing.service.notification.automation.AutomationFixtures.user;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * "If nobody acknowledges it in time, also tell ...": the wait, the conditions that stop it (acknowledged, resolved, rule off), the
 * once-only guarantee when two instances run at once, and the escalation email built from the same facts as the first one.
 */
@DataJpaTest(properties = "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({RuleEscalationJob.class, AutomationRuleEngine.class, RuleRecipientResolver.class, NotificationPublisher.class, EmailOutboxService.class,
        NotificationBroadcaster.class, JobRunRecorder.class, RuleEscalationJobTest.Config.class})
class RuleEscalationJobTest {

    @TestConfiguration
    static class Config {
        @Bean
        MutableClock clock() {
            return new MutableClock(T0);
        }
    }

    @Autowired RuleEscalationJob job;
    @Autowired NotificationPublisher publisher;
    @Autowired NotificationRepository notifications;
    @Autowired UserNotificationRepository userNotifications;
    @Autowired NotificationRuleRepository rules;
    @Autowired RecipientRefRepository refs;
    @Autowired NotificationTemplateRepository templates;
    @Autowired RuleHitRepository hits;
    @Autowired EmailOutboxRepository outbox;
    @Autowired AppUserRepository users;
    @Autowired MutableClock clock;
    @Autowired JdbcTemplate jdbc;

    private NotificationRuleEntity rule;
    private Long notificationId;

    @BeforeEach
    void setUp() {
        clock.set(T0);
        user(users, "alice", "USER", "PRISM", "alice@example.test");
        user(users, "bob", "ADMIN,USER", "BMS", "bob@example.test"); // not in the Prism team that order notices reach by default

        rule = rule(rules, refs, "Escalating", NotificationTrigger.ORDER_CREATED, RecipientRef.user("alice"));
        rule.setDeliverEmail(true);
        rule.setTemplateId(generic(templates).getId());
        rule.setEscalateAfterMinutes(30);
        rule = rules.save(rule);
        refs.save(new RecipientRefEntity(Owner.ESCALATION, rule.getId(), RecipientKind.USER, "bob"));

        notificationId = publisher.publish(NotificationRequest.of(NotificationCategory.ORDER_CREATED, NotificationSeverity.CRITICAL, "esc1")
                .withCase(null, "North Clinic", null).withAttribute(NotificationRequest.ORDER_TYPE, "LINKS")).orElseThrow();
    }

    @AfterEach
    void tearDown() {
        for (String table : new String[] {"email_outbox", "notification_rule_hit", "user_notification", "notification", "notification_recipient_ref", "notification_rule",
                "notification_template", "scheduled_job_run", "app_user_directory"}) {
            jdbc.update("delete from " + table);
        }
    }

    private List<String> told() {
        return userNotifications.findByNotificationId(notificationId).stream().map(UserNotificationEntity::getRecipientUserId).sorted().toList();
    }

    @Test
    void nothingHappensBeforeTheWaitIsOverThenTheEscalationRecipientsAreToldOnceInTheAppAndByEmail() {
        assertEquals(List.of("alice"), told());

        clock.set(T0.plus(Duration.ofMinutes(29)));
        assertEquals(0, job.runOnce());
        assertEquals(List.of("alice"), told());

        clock.set(T0.plus(Duration.ofMinutes(31)));
        assertEquals(1, job.runOnce());
        assertEquals(List.of("alice", "bob"), told());

        UserNotificationEntity escalated = userNotifications.findByNotificationIdAndRecipientUserId(notificationId, "bob").orElseThrow();
        assertEquals(-rule.getId(), escalated.getEscalationId(), "marked as an escalation so the app can say so");
        assertNotNull(hits.findAll().get(0).getEscalatedAt());

        List<EmailOutboxEntity> mail = outbox.findAll();
        assertEquals(2, mail.size(), "the first email to alice and the escalation email to bob");
        EmailOutboxEntity escalation = mail.stream().filter(e -> e.getToAddresses().equals("bob@example.test")).findFirst().orElseThrow();
        assertTrue(escalation.getSubject().startsWith("[Escalated] "), escalation.getSubject());
        assertTrue(escalation.getBody().contains("Download links"), "filled from the same facts as the first email: " + escalation.getBody());

        assertEquals(0, job.runOnce(), "running again escalates nothing more");
        assertEquals(2, outbox.count());
    }

    @Test
    void anAcknowledgedNotificationIsNotEscalated() {
        UserNotificationEntity row = userNotifications.findByNotificationIdAndRecipientUserId(notificationId, "alice").orElseThrow();
        row.setAcknowledgedAt(T0.plusSeconds(60));
        userNotifications.save(row);

        clock.set(T0.plus(Duration.ofHours(2)));

        assertEquals(0, job.runOnce());
        assertEquals(List.of("alice"), told());
    }

    @Test
    void aResolvedNotificationIsNotEscalatedBecauseTheSituationHasEnded() {
        notifications.resolve(List.of(notificationId), T0.plusSeconds(120), ResolutionReason.ORDER_READY.name());

        clock.set(T0.plus(Duration.ofHours(2)));

        assertEquals(0, job.runOnce());
        assertEquals(List.of("alice"), told());
    }

    @Test
    void aRuleThatIsSwitchedOffOrHasNoEscalationDoesNotEscalate() {
        rule.setEnabled(false);
        rule = rules.save(rule);
        clock.set(T0.plus(Duration.ofHours(2)));

        assertEquals(0, job.runOnce());

        rule.setEnabled(true);
        rule.setEscalateAfterMinutes(null);
        rule = rules.save(rule);

        assertEquals(0, job.runOnce());
        assertEquals(List.of("alice"), told());
    }

    @Test
    void severalInstancesRunningAtOnceEscalateExactlyOnce() throws Exception {
        clock.set(T0.plus(Duration.ofMinutes(45)));

        ExecutorService pool = Executors.newFixedThreadPool(6);
        CountDownLatch go = new CountDownLatch(1);
        AtomicInteger escalations = new AtomicInteger();
        List<Future<?>> futures = new ArrayList<>();

        for (int i = 0; i < 6; i++) {
            futures.add(pool.submit(() -> {
                go.await();
                escalations.addAndGet(job.runOnce());

                return null;
            }));
        }

        go.countDown();

        for (Future<?> f : futures) {
            f.get();
        }

        pool.shutdown();

        assertEquals(1, escalations.get());
        assertEquals(List.of("alice", "bob"), told());
        assertEquals(2, outbox.count());
        assertFalse(hits.findAll().isEmpty());
    }
}
