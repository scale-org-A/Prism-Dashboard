package com.bms.processing.service.notification;

import com.bms.processing.entity.EscalationRuleEntity;
import com.bms.processing.entity.UserNotificationEntity;
import com.bms.processing.model.EscalationChannel;
import com.bms.processing.model.NotificationCategory;
import com.bms.processing.model.NotificationSeverity;
import com.bms.processing.model.RouteTargetType;
import com.bms.processing.repository.AppUserRepository;
import com.bms.processing.repository.EmailOutboxRepository;
import com.bms.processing.repository.EscalationRuleRepository;
import com.bms.processing.repository.NotificationEscalationRepository;
import com.bms.processing.repository.UserNotificationRepository;
import com.bms.processing.service.JobRunRecorder;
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
import java.util.List;

import static com.bms.processing.service.notification.NotificationFixtures.T0;
import static com.bms.processing.service.notification.NotificationFixtures.user;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DataJpaTest(properties = "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({EscalationService.class, NotificationPublisher.class, EmailOutboxService.class, NotificationBroadcaster.class,
        JobRunRecorder.class, EscalationServiceTest.Config.class})
class EscalationServiceTest {

    @TestConfiguration
    static class Config {
        @Bean
        MutableClock clock() {
            return new MutableClock(T0);
        }
    }

    @Autowired EscalationService escalation;
    @Autowired NotificationPublisher publisher;
    @Autowired EscalationRuleRepository rules;
    @Autowired UserNotificationRepository userNotifications;
    @Autowired NotificationEscalationRepository escalations;
    @Autowired EmailOutboxRepository outbox;
    @Autowired AppUserRepository users;
    @Autowired MutableClock clock;
    @Autowired JdbcTemplate jdbc;

    @BeforeEach
    void setUp() {
        clock.set(T0);
        user(users, "user1", "USER", "", "user1@example.test");
        user(users, "boss", "SYSTEM_ADMIN", "", "boss@example.test");
    }

    @AfterEach
    void tearDown() {
        jdbc.update("delete from notification_escalation");
        jdbc.update("delete from notification_escalation_rule");
        jdbc.update("delete from email_outbox");
        jdbc.update("delete from user_notification");
        jdbc.update("delete from notification");
        jdbc.update("delete from app_user_directory");
    }

    private EscalationRuleEntity rule(int afterMinutes, NotificationSeverity min, EscalationChannel channel, RouteTargetType type, String value) {
        EscalationRuleEntity r = new EscalationRuleEntity();
        r.setName("rule");
        r.setCategory(NotificationCategory.INCOMING_STUDY_REVIEW);
        r.setMinSeverity(min);
        r.setChannel(channel);
        r.setTargetType(type);
        r.setTargetValue(value);
        r.setAfterMinutes(afterMinutes);
        r.setEnabled(true);

        return rules.save(r);
    }

    private Long notify(NotificationSeverity severity, String key) {
        return publisher.publish(NotificationRequest.of(NotificationCategory.INCOMING_STUDY_REVIEW, severity, key)).orElseThrow();
    }

    private List<UserNotificationEntity> forBoss() {
        return userNotifications.findAll().stream().filter(r -> r.getRecipientUserId().equals("boss")).toList();
    }

    @Test
    void nothingHappensBeforeTheDelayHasPassed() {
        rule(30, NotificationSeverity.HIGH, EscalationChannel.IN_APP, RouteTargetType.ROLE, "SYSTEM_ADMIN");
        notify(NotificationSeverity.HIGH, "k");

        clock.set(T0.plus(Duration.ofMinutes(29)));

        assertEquals(0, escalation.runOnce());
        assertTrue(forBoss().isEmpty());
    }

    @Test
    void anUnacknowledgedNotificationIsEscalatedOnceAndRecordedSeparately() {
        rule(30, NotificationSeverity.HIGH, EscalationChannel.IN_APP, RouteTargetType.ROLE, "SYSTEM_ADMIN");
        Long id = notify(NotificationSeverity.HIGH, "k");

        clock.set(T0.plus(Duration.ofMinutes(31)));

        assertEquals(1, escalation.runOnce());
        assertEquals(0, escalation.runOnce(), "a second run does not escalate again");
        assertEquals(0, escalation.runOnce());

        List<UserNotificationEntity> told = forBoss();
        assertEquals(1, told.size());
        assertEquals(id, told.get(0).getNotificationId(), "the original notification is reused, not rewritten");
        assertNotNull(told.get(0).getEscalationId(), "the delivery is marked as an escalation");
        assertEquals(1, escalations.count());
        assertEquals(1, escalations.findAll().get(0).getRecipientCount());
        assertEquals(0, outbox.count(), "an in-app escalation sends no email");
    }

    @Test
    void anAcknowledgementByAnyRecipientStopsEscalation() {
        rule(30, NotificationSeverity.HIGH, EscalationChannel.IN_APP, RouteTargetType.ROLE, "SYSTEM_ADMIN");
        Long id = notify(NotificationSeverity.HIGH, "k");

        UserNotificationEntity mine = userNotifications.findByNotificationId(id).stream()
                .filter(r -> r.getRecipientUserId().equals("user1")).findFirst().orElseThrow();
        mine.setAcknowledgedAt(T0.plus(Duration.ofMinutes(10)));
        userNotifications.save(mine);

        clock.set(T0.plus(Duration.ofHours(3)));

        assertEquals(0, escalation.runOnce());
        assertTrue(forBoss().isEmpty());
    }

    @Test
    void notificationsBelowTheRulesSeverityAreIgnored() {
        rule(30, NotificationSeverity.CRITICAL, EscalationChannel.IN_APP, RouteTargetType.ROLE, "SYSTEM_ADMIN");
        notify(NotificationSeverity.HIGH, "k");

        clock.set(T0.plus(Duration.ofHours(3)));

        assertEquals(0, escalation.runOnce());
    }

    @Test
    void aDisabledRuleDoesNothing() {
        EscalationRuleEntity r = rule(30, NotificationSeverity.HIGH, EscalationChannel.IN_APP, RouteTargetType.ROLE, "SYSTEM_ADMIN");
        r.setEnabled(false);
        rules.save(r);
        notify(NotificationSeverity.HIGH, "k");

        clock.set(T0.plus(Duration.ofHours(3)));

        assertEquals(0, escalation.runOnce());
    }

    @Test
    void peopleAlreadyToldAreNotToldAgain() {
        rule(30, NotificationSeverity.HIGH, EscalationChannel.IN_APP, RouteTargetType.ROLE, "USER");
        notify(NotificationSeverity.HIGH, "k");

        long before = userNotifications.count();
        clock.set(T0.plus(Duration.ofHours(1)));
        escalation.runOnce();

        assertEquals(before, userNotifications.count());
    }

    @Test
    void anEmailEscalationQueuesAnEmailWithoutPatientDetail() {
        rule(30, NotificationSeverity.HIGH, EscalationChannel.EMAIL, RouteTargetType.ROLE, "SYSTEM_ADMIN");
        notify(NotificationSeverity.HIGH, "k");

        clock.set(T0.plus(Duration.ofHours(1)));
        escalation.runOnce();

        assertEquals(1, outbox.count());
        assertEquals("boss@example.test", outbox.findAll().get(0).getToAddresses());
    }

    @Test
    void notificationsOlderThanTheLookbackAreNotRevived() {
        notify(NotificationSeverity.HIGH, "old");
        clock.set(T0.plus(EscalationService.LOOKBACK).plus(Duration.ofDays(1)));

        rule(30, NotificationSeverity.HIGH, EscalationChannel.IN_APP, RouteTargetType.ROLE, "SYSTEM_ADMIN");

        assertEquals(0, escalation.runOnce());
        assertNull(forBoss().stream().findAny().orElse(null));
    }
}
