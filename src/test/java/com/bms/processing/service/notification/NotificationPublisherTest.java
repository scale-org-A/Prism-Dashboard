package com.bms.processing.service.notification;

import com.bms.processing.entity.EmailOutboxEntity;
import com.bms.processing.entity.NotificationPreferenceEntity;
import com.bms.processing.entity.NotificationRouteEntity;
import com.bms.processing.entity.UserNotificationEntity;
import com.bms.processing.model.NotificationCategory;
import com.bms.processing.model.NotificationSeverity;
import com.bms.processing.model.RouteTargetType;
import com.bms.processing.repository.AppUserRepository;
import com.bms.processing.repository.EmailOutboxRepository;
import com.bms.processing.repository.NotificationPreferenceRepository;
import com.bms.processing.repository.NotificationRepository;
import com.bms.processing.repository.NotificationRouteRepository;
import com.bms.processing.repository.UserNotificationRepository;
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

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static com.bms.processing.service.notification.NotificationFixtures.T0;
import static com.bms.processing.service.notification.NotificationFixtures.user;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DataJpaTest(properties = "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({NotificationPublisher.class, EmailOutboxService.class, NotificationBroadcaster.class, NotificationPublisherTest.Config.class})
class NotificationPublisherTest {

    @TestConfiguration
    static class Config {
        @Bean
        MutableClock clock() {
            return new MutableClock(T0);
        }
    }

    @Autowired NotificationPublisher publisher;
    @Autowired NotificationBroadcaster broadcaster;
    @Autowired NotificationRepository notifications;
    @Autowired UserNotificationRepository userNotifications;
    @Autowired NotificationRouteRepository routes;
    @Autowired NotificationPreferenceRepository preferences;
    @Autowired EmailOutboxRepository outbox;
    @Autowired AppUserRepository users;
    @Autowired JdbcTemplate jdbc;

    @BeforeEach
    void setUp() {
        user(users, "admin1", "ADMIN,USER", "PRISM", "admin1@example.test");
        user(users, "user1", "USER", "BMS", "user1@example.test");
        user(users, "user2", "USER", "", "user2@example.test");
        user(users, "viewer1", "VIEWER", "", "viewer1@example.test");
    }

    @AfterEach
    void tearDown() {
        jdbc.update("delete from email_outbox");
        jdbc.update("delete from user_notification");
        jdbc.update("delete from notification");
        jdbc.update("delete from notification_preference");
        jdbc.update("delete from notification_route");
        jdbc.update("delete from app_user_directory");
    }

    private NotificationRequest review(String key) {
        return NotificationRequest.of(NotificationCategory.INCOMING_STUDY_REVIEW, NotificationSeverity.HIGH, key)
                .withText("An incoming study needs review", "Open Incoming Studies to review it.");
    }

    @Test
    void aNotificationReachesTheRoutedPeopleAndIsStoredOncePerRecipient() {
        var id = publisher.publish(review("k1")).orElseThrow();

        List<String> who = userNotifications.findByNotificationId(id).stream().map(UserNotificationEntity::getRecipientUserId).sorted().toList();
        assertEquals(List.of("admin1", "user1", "user2"), who, "the default route for incoming studies is ADMIN and USER; not viewers");
        assertTrue(userNotifications.findByNotificationId(id).stream().allMatch(r -> r.getReadAt() == null && r.getAcknowledgedAt() == null));
    }

    @Test
    void theSameEventPublishedTwiceCreatesOneNotification() {
        assertTrue(publisher.publish(review("same")).isPresent());
        assertTrue(publisher.publish(review("same")).isEmpty());
        assertTrue(publisher.publish(review("other")).isPresent());

        assertEquals(2, notifications.count());
        assertEquals(6, userNotifications.count());
    }

    @Test
    void nobodyToTellMeansNothingIsStored() {
        var routeNobody = new NotificationRouteEntity();
        routeNobody.setCategory(NotificationCategory.INCOMING_STUDY_REVIEW);
        routeNobody.setTargetType(RouteTargetType.USER);
        routeNobody.setTargetValue("not-a-user");
        routes.save(routeNobody);

        assertTrue(publisher.publish(review("k")).isEmpty());
        assertEquals(0, notifications.count());
    }

    @Test
    void emailIsSentOnlyToPeopleWhoAskedForItAndContainsNoPatientData() {
        pref("user1", NotificationCategory.INCOMING_STUDY_REVIEW, true, true);
        pref("user2", NotificationCategory.INCOMING_STUDY_REVIEW, true, false);

        publisher.publish(review("mail"));

        List<EmailOutboxEntity> mails = outbox.findAll();
        assertEquals(1, mails.size());
        assertEquals("user1@example.test", mails.get(0).getToAddresses());
        assertEquals("Prism: Incoming study needs review", mails.get(0).getSubject());
        assertFalse(mails.get(0).getBody().toLowerCase().contains("testpatient"));
        assertTrue(mails.get(0).getBody().contains("contains no patient information"));
    }

    @Test
    void anAddressIsNotUsedWhenTheUserHasNoneAndCriticalSubjectsAreFlagged() {
        user(users, "noemail", "USER", "", null);
        pref("noemail", NotificationCategory.THIRD_PARTY_FAILURE, true, true);
        pref("user1", NotificationCategory.THIRD_PARTY_FAILURE, true, true);

        publisher.publish(NotificationRequest.of(NotificationCategory.THIRD_PARTY_FAILURE, NotificationSeverity.CRITICAL, "crit"));

        List<EmailOutboxEntity> mails = outbox.findAll();
        assertEquals(1, mails.size(), "only the user with an address");
        assertTrue(mails.get(0).getSubject().startsWith("[Urgent] "));
    }

    @Test
    void turningInAppOffHidesInfoButNeverCriticalNotifications() {
        pref("user1", NotificationCategory.THIRD_PARTY_FAILURE, false, false);

        var info = publisher.publish(NotificationRequest.of(NotificationCategory.THIRD_PARTY_FAILURE, NotificationSeverity.INFO, "i")).orElseThrow();
        var critical = publisher.publish(NotificationRequest.of(NotificationCategory.THIRD_PARTY_FAILURE, NotificationSeverity.CRITICAL, "c")).orElseThrow();

        assertTrue(userNotifications.findByNotificationId(info).stream().noneMatch(r -> r.getRecipientUserId().equals("user1")));
        assertTrue(userNotifications.findByNotificationId(critical).stream().anyMatch(r -> r.getRecipientUserId().equals("user1")));
    }

    @Test
    void emailDeliveryFailuresNeverTriggerMoreEmail() {
        pref("admin1", NotificationCategory.EMAIL_DELIVERY_FAILED, true, true);
        user(users, "sys1", "SYSTEM_ADMIN", "", "sys1@example.test");
        pref("sys1", NotificationCategory.EMAIL_DELIVERY_FAILED, true, true);

        publisher.publish(NotificationRequest.of(NotificationCategory.EMAIL_DELIVERY_FAILED, NotificationSeverity.CRITICAL, "f"));

        assertEquals(0, outbox.count(), "reporting a failed email must not create another email");
        assertEquals(2, userNotifications.count());
    }

    @Test
    void openSessionsAreToldOnlyAfterTheNotificationExists() {
        List<String> pushed = new ArrayList<>();
        Runnable off1 = broadcaster.register("user1", () -> pushed.add("user1:" + userNotifications.countByRecipientUserIdAndReadAtIsNull("user1")));
        Runnable off2 = broadcaster.register("viewer1", () -> pushed.add("viewer1"));

        try {
            publisher.publish(review("push"));
        } finally {
            off1.run();
            off2.run();
        }

        assertEquals(List.of("user1:1"), pushed, "the session sees the committed row and viewers are not told");
    }

    @Test
    void aBrokenSessionListenerNeverBlocksPublishing() {
        int before = broadcaster.listenerCount();
        broadcaster.register("user1", () -> {
            throw new IllegalStateException("session gone");
        });

        assertTrue(publisher.publish(review("resilient")).isPresent());
        assertEquals(before, broadcaster.listenerCount(), "the dead listener was dropped");
    }

    @Test
    void explicitRecipientsAndTheActorRuleApply() {
        var req = NotificationRequest.of(NotificationCategory.TASK_ASSIGNED, NotificationSeverity.INFO, "t")
                .withRecipients(Set.of("user1", "user2")).withActor("user2");

        var id = publisher.publish(req).orElseThrow();

        assertEquals(List.of("user1"), userNotifications.findByNotificationId(id).stream().map(UserNotificationEntity::getRecipientUserId).toList());
    }

    private void pref(String user, NotificationCategory category, boolean inApp, boolean email) {
        NotificationPreferenceEntity p = new NotificationPreferenceEntity();
        p.setUserId(user);
        p.setCategory(category);
        p.setInApp(inApp);
        p.setEmail(email);
        preferences.save(p);
    }
}
