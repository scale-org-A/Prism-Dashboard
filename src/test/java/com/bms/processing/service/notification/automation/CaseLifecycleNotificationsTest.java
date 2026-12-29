package com.bms.processing.service.notification.automation;

import com.bms.processing.entity.CaseRecordEntity;
import com.bms.processing.entity.NotificationEntity;
import com.bms.processing.model.NotificationCategory;
import com.bms.processing.model.PatientStatus;
import com.bms.processing.repository.AppUserRepository;
import com.bms.processing.repository.CaseAssignmentRepository;
import com.bms.processing.repository.CaseRecordRepository;
import com.bms.processing.repository.NotificationRepository;
import com.bms.processing.repository.NotificationRuleRepository;
import com.bms.processing.repository.RecipientRefRepository;
import com.bms.processing.repository.UserNotificationRepository;
import com.bms.processing.service.DomainEvents.CaseCreated;
import com.bms.processing.service.DomainEvents.CaseStatusChanged;
import com.bms.processing.service.notification.EmailOutboxService;
import com.bms.processing.service.notification.NotificationBroadcaster;
import com.bms.processing.service.notification.NotificationPublisher;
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
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static com.bms.processing.service.notification.automation.AutomationFixtures.T0;
import static com.bms.processing.service.notification.automation.AutomationFixtures.rule;
import static com.bms.processing.service.notification.automation.AutomationFixtures.user;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The workflow moments rules can subscribe to: which status moves are announced, once each, and only when a rule wants them. */
@DataJpaTest(properties = "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({CaseLifecycleNotifications.class, AutomationRuleEngine.class, RuleRecipientResolver.class, NotificationPublisher.class, EmailOutboxService.class,
        NotificationBroadcaster.class, CaseLifecycleNotificationsTest.Config.class})
class CaseLifecycleNotificationsTest {

    @TestConfiguration
    static class Config {
        @Bean
        MutableClock clock() {
            return new MutableClock(T0);
        }
    }

    @Autowired CaseLifecycleNotifications listener;
    @Autowired NotificationRepository notifications;
    @Autowired UserNotificationRepository userNotifications;
    @Autowired NotificationRuleRepository rules;
    @Autowired RecipientRefRepository refs;
    @Autowired CaseRecordRepository cases;
    @Autowired CaseAssignmentRepository assignments;
    @Autowired AppUserRepository users;
    @Autowired JdbcTemplate jdbc;

    private CaseRecordEntity c;

    @BeforeEach
    void setUp() {
        user(users, "alice", "USER", "PRISM", "alice@example.test");

        c = SyntheticData.adultCase("LC");
        c.setPatientStatus(PatientStatus.UPCOMING);
        c.setSiteName("North Clinic");
        c = cases.save(c);
    }

    @AfterEach
    void tearDown() {
        for (String table : new String[] {"notification_rule_hit", "user_notification", "notification", "notification_recipient_ref", "notification_rule", "app_user_directory",
                "case_assignment", "case_record"}) {
            jdbc.update("delete from " + table);
        }
    }

    private void subscribe(NotificationTrigger trigger) {
        rule(rules, refs, "Rule for " + trigger, trigger, RecipientRef.user("alice"));
    }

    private Map<NotificationCategory, Long> counts() {
        return notifications.findAll().stream().collect(Collectors.groupingBy(NotificationEntity::getCategory, Collectors.counting()));
    }

    @Test
    void withNoRuleSubscribedNothingIsStoredForAnyMove() {
        listener.onCreated(new CaseCreated(c.getId(), PatientStatus.UPCOMING, T0));

        for (PatientStatus to : PatientStatus.values()) {
            listener.onStatusChanged(new CaseStatusChanged(c.getId(), PatientStatus.UPCOMING, to, T0));
        }

        assertEquals(0, notifications.count());
    }

    @Test
    void eachWorkflowMomentRaisesItsOwnNotificationForTheRuleThatWantsItAndNoOtherMoveDoes() {
        for (NotificationTrigger t : List.of(NotificationTrigger.PATIENT_CREATED, NotificationTrigger.IMAGES_RECEIVED, NotificationTrigger.PROCESSING_STARTED,
                NotificationTrigger.CASE_PROCESSED, NotificationTrigger.CASE_COMPLETED)) {
            subscribe(t);
        }

        listener.onCreated(new CaseCreated(c.getId(), PatientStatus.UPCOMING, T0));
        listener.onStatusChanged(new CaseStatusChanged(c.getId(), PatientStatus.UPCOMING, PatientStatus.ACQUIRED, T0.plusSeconds(1)));
        listener.onStatusChanged(new CaseStatusChanged(c.getId(), PatientStatus.ACQUIRED, PatientStatus.PROCESSING, T0.plusSeconds(2)));
        listener.onStatusChanged(new CaseStatusChanged(c.getId(), PatientStatus.PROCESSING, PatientStatus.PROCESSED, T0.plusSeconds(3)));
        listener.onStatusChanged(new CaseStatusChanged(c.getId(), PatientStatus.PROCESSED, PatientStatus.COMPLETED, T0.plusSeconds(4)));

        // moves that are not announced
        listener.onStatusChanged(new CaseStatusChanged(c.getId(), PatientStatus.UPCOMING, PatientStatus.VERIFYING, T0.plusSeconds(5)));
        listener.onStatusChanged(new CaseStatusChanged(c.getId(), PatientStatus.PROCESSING, PatientStatus.ON_HOLD, T0.plusSeconds(6)));
        listener.onStatusChanged(new CaseStatusChanged(c.getId(), PatientStatus.UPCOMING, PatientStatus.CANCELLED, T0.plusSeconds(7)));

        assertEquals(Map.of(NotificationCategory.PATIENT_CREATED, 1L, NotificationCategory.IMAGES_RECEIVED, 1L, NotificationCategory.PROCESSING_STARTED, 1L,
                NotificationCategory.CASE_PROCESSED, 1L, NotificationCategory.CASE_COMPLETED, 1L), counts());

        NotificationEntity first = notifications.findAll().get(0);
        assertEquals(c.getId(), first.getCaseRecordId());
        assertEquals("North Clinic", first.getSiteName());
        assertTrue(first.getBody() == null || !first.getBody().toLowerCase().contains("testpatient"), "generic text only");
        assertTrue(notifications.findAll().stream().allMatch(n -> n.getTitle() != null && !n.getTitle().contains(c.getPatientLastName())));
    }

    @Test
    void theSameEventDeliveredTwiceIsAnnouncedOnceAndACaseThatReallyMovesAgainIsAnnouncedAgain() {
        subscribe(NotificationTrigger.CASE_PROCESSED);

        CaseStatusChanged moved = new CaseStatusChanged(c.getId(), PatientStatus.PROCESSING, PatientStatus.PROCESSED, T0);

        listener.onStatusChanged(moved);
        listener.onStatusChanged(moved);
        assertEquals(1, notifications.count(), "a redelivered event is not announced twice");

        listener.onStatusChanged(new CaseStatusChanged(c.getId(), PatientStatus.PROCESSING, PatientStatus.PROCESSED, T0.plus(Duration.ofDays(1))));
        assertEquals(2, notifications.count(), "sent back and processed again: a second real event");
    }

    @Test
    void anEventWithoutATimeStillGetsAKeyAndIsDeduplicatedByTheClock() {
        subscribe(NotificationTrigger.CASE_COMPLETED);

        listener.onStatusChanged(new CaseStatusChanged(c.getId(), PatientStatus.PROCESSED, PatientStatus.COMPLETED));
        assertEquals(1, notifications.count());
        assertNull(new CaseStatusChanged(c.getId(), PatientStatus.PROCESSED, PatientStatus.COMPLETED).at());
    }
}
