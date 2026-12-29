package com.bms.processing.service.notification;

import com.bms.processing.config.AccessPolicy;
import com.bms.processing.model.NotificationCategory;
import com.bms.processing.model.NotificationSeverity;
import com.bms.processing.repository.AppUserRepository;
import com.bms.processing.repository.UserNotificationRepository;
import com.bms.processing.service.CurrentUserService;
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
import org.springframework.security.test.context.support.WithAnonymousUser;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.util.Set;

import static com.bms.processing.service.notification.NotificationFixtures.T0;
import static com.bms.processing.service.notification.NotificationFixtures.user;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A person sees and changes only their own notifications; checked through the real method-security interceptors. */
@DataJpaTest(properties = "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({NotificationQueryService.class, NotificationPublisher.class, EmailOutboxService.class, NotificationBroadcaster.class,
        CurrentUserService.class, AccessPolicy.class, NotificationQueryServiceTest.Config.class})
class NotificationQueryServiceTest {

    @TestConfiguration
    @EnableMethodSecurity
    static class Config {
        @Bean
        MutableClock clock() {
            return new MutableClock(T0);
        }
    }

    @Autowired NotificationQueryService service;
    @Autowired NotificationPublisher publisher;
    @Autowired UserNotificationRepository userNotifications;
    @Autowired com.bms.processing.repository.NotificationRepository notificationRepository;
    @Autowired AppUserRepository users;
    @Autowired MutableClock clock;
    @Autowired JdbcTemplate jdbc;

    @BeforeEach
    void setUp() {
        clock.set(T0);
        user(users, "alice", "USER", "", "alice@example.test");
        user(users, "bob", "USER", "", "bob@example.test");
    }

    @AfterEach
    void tearDown() {
        jdbc.update("delete from user_notification");
        jdbc.update("delete from notification");
        jdbc.update("delete from app_user_directory");
    }

    private void send(NotificationCategory category, NotificationSeverity severity, String key, String... to) {
        publisher.publish(NotificationRequest.of(category, severity, key).withRecipients(Set.of(to)));
    }

    private Long aliceRowId() {
        return userNotifications.findByRecipientUserIdOrderByDeliveredAtDesc("alice").get(0).getId();
    }

    @Test
    @WithMockUser(username = "alice", roles = "USER")
    void aPersonSeesOnlyNotificationsAddressedToThem() {
        send(NotificationCategory.TASK_ASSIGNED, NotificationSeverity.INFO, "a", "alice");
        send(NotificationCategory.TASK_ASSIGNED, NotificationSeverity.INFO, "b", "bob");
        send(NotificationCategory.TASK_ASSIGNED, NotificationSeverity.INFO, "ab", "alice", "bob");

        assertEquals(2, service.list(NotificationQueryService.Filter.all()).size());
        assertEquals(2, service.unreadCount());
    }

    @Test
    @WithMockUser(username = "alice", roles = "USER")
    void someoneElsesNotificationCannotBeReadAcknowledgedOrProbed() {
        send(NotificationCategory.THIRD_PARTY_FAILURE, NotificationSeverity.CRITICAL, "b", "bob");
        Long bobsRow = userNotifications.findByRecipientUserIdOrderByDeliveredAtDesc("bob").get(0).getId();

        assertThrows(IllegalArgumentException.class, () -> service.markRead(bobsRow));
        assertThrows(IllegalArgumentException.class, () -> service.acknowledge(bobsRow));
        assertThrows(IllegalArgumentException.class, () -> service.markRead(-1L), "a missing id looks the same as someone else's");

        assertEquals(null, userNotifications.findById(bobsRow).orElseThrow().getReadAt());
        assertEquals(null, userNotifications.findById(bobsRow).orElseThrow().getAcknowledgedAt());
    }

    @Test
    @WithMockUser(username = "alice", roles = "USER")
    void readingChangesOnlyTheirOwnRowAndKeepsTheOthersUnread() {
        send(NotificationCategory.TASK_ASSIGNED, NotificationSeverity.INFO, "ab", "alice", "bob");

        service.markRead(aliceRowId());

        assertEquals(0, service.unreadCount());
        assertEquals(T0, userNotifications.findByRecipientUserIdOrderByDeliveredAtDesc("alice").get(0).getReadAt());
        assertEquals(1, userNotifications.countByRecipientUserIdAndReadAtIsNull("bob"));
    }

    @Test
    @WithMockUser(username = "alice", roles = "USER")
    void acknowledgingAlsoMarksReadAndRecordsWhen() {
        send(NotificationCategory.THIRD_PARTY_FAILURE, NotificationSeverity.CRITICAL, "c", "alice");
        assertTrue(service.list(NotificationQueryService.Filter.all()).get(0).needsAcknowledgment());

        clock.set(T0.plus(Duration.ofMinutes(5)));
        service.acknowledge(aliceRowId());

        var row = userNotifications.findByRecipientUserIdOrderByDeliveredAtDesc("alice").get(0);
        assertEquals(T0.plus(Duration.ofMinutes(5)), row.getAcknowledgedAt());
        assertEquals(T0.plus(Duration.ofMinutes(5)), row.getReadAt());
        assertFalse(service.list(NotificationQueryService.Filter.all()).get(0).needsAcknowledgment());
    }

    @Test
    @WithMockUser(username = "alice", roles = "USER")
    void infoNotificationsNeverAskForAcknowledgement() {
        send(NotificationCategory.TASK_ASSIGNED, NotificationSeverity.INFO, "i", "alice");
        send(NotificationCategory.TASK_ASSIGNED, NotificationSeverity.HIGH, "w", "alice");

        var needing = service.list(new NotificationQueryService.Filter(false, true, null, null, null));

        assertEquals(1, needing.size());
        assertEquals(NotificationSeverity.HIGH, needing.get(0).notification().getSeverity());
    }

    @Test
    @WithMockUser(username = "alice", roles = "USER")
    void filtersNarrowTheListAndMarkAllReadOnlyAffectsTheCaller() {
        send(NotificationCategory.TASK_ASSIGNED, NotificationSeverity.INFO, "t", "alice", "bob");
        send(NotificationCategory.THIRD_PARTY_FAILURE, NotificationSeverity.CRITICAL, "f", "alice", "bob");

        assertEquals(1, service.list(new NotificationQueryService.Filter(false, false, NotificationCategory.THIRD_PARTY_FAILURE, null, null)).size());
        assertEquals(1, service.list(new NotificationQueryService.Filter(false, false, null, NotificationSeverity.CRITICAL, null)).size());

        assertEquals(2, service.markAllRead());

        assertEquals(0, service.list(new NotificationQueryService.Filter(true, false, null, null, null)).size());
        assertEquals(2, userNotifications.countByRecipientUserIdAndReadAtIsNull("bob"));
        assertNotNull(service.latest(1).get(0));
        assertEquals(1, service.latest(1).size());
    }

    @Test
    @WithMockUser(username = "viewer", roles = "VIEWER")
    void aViewerMayReadTheirOwnNotifications() {
        user(users, "viewer", "VIEWER", "", "viewer@example.test");
        send(NotificationCategory.TASK_ASSIGNED, NotificationSeverity.INFO, "v", "viewer");

        assertEquals(1, service.unreadCount());
    }

    @Test
    @WithMockUser(username = "sys", roles = "SYSTEM_ADMIN")
    void aSystemAdministratorMayReadTheirOwnSystemNotifications() {
        user(users, "sys", "SYSTEM_ADMIN", "", "sys@example.test");
        send(NotificationCategory.EMAIL_DELIVERY_FAILED, NotificationSeverity.CRITICAL, "s", "sys");

        assertEquals(1, service.list(NotificationQueryService.Filter.all()).size());
    }

    @Test
    @WithMockUser(username = "nobody", roles = "SOMETHING_ELSE")
    void anAccountWithoutAnApplicationRoleIsRefused() {
        assertThrows(AccessDeniedException.class, () -> service.unreadCount());
        assertThrows(AccessDeniedException.class, () -> service.list(NotificationQueryService.Filter.all()));
        assertThrows(AccessDeniedException.class, () -> service.markAllRead());
        assertThrows(AccessDeniedException.class, () -> service.acknowledge(1L));
    }

    @Test
    @WithAnonymousUser
    void anAnonymousCallerIsRefused() {
        assertThrows(AccessDeniedException.class, () -> service.unreadCount());
    }

    // ------------------------------------------------------------ lifecycle and dismissal (10182026)

    private Long idOf(NotificationCategory category, String key) {
        return notificationRepository.findAll().stream().filter(n -> key.equals(n.getDedupeKey())).findFirst().orElseThrow().getId();
    }

    @Test
    @WithMockUser(username = "alice", roles = "USER")
    void dismissingHidesItForTheDismissingPersonOnlyAndResolvesNothing() {
        send(NotificationCategory.THIRD_PARTY_FAILURE, NotificationSeverity.CRITICAL, "d1", "alice", "bob");
        Long id = idOf(NotificationCategory.THIRD_PARTY_FAILURE, "d1");

        service.dismiss(aliceRowId());

        assertEquals(0, service.list(NotificationQueryService.Filter.all()).size(), "gone from alice's active list");
        assertEquals(0, service.unreadCount(), "and from her bell");
        assertEquals(1, service.list(NotificationQueryService.Filter.all().withStateView(NotificationQueryService.StateView.DISMISSED)).size());
        assertEquals(com.bms.processing.model.NotificationState.DISMISSED,
                service.list(NotificationQueryService.Filter.all().withStateView(NotificationQueryService.StateView.ALL)).get(0).state());

        // the condition is untouched and bob still has it
        assertEquals(com.bms.processing.model.NotificationLifecycle.ACTIVE, notificationRepository.findById(id).orElseThrow().getState());
        assertEquals(1, userNotifications.countUnreadActive("bob"));
        assertEquals(null, userNotifications.findByRecipientUserIdOrderByDeliveredAtDesc("bob").get(0).getDismissedAt());
    }

    @Test
    @WithMockUser(username = "alice", roles = "USER")
    void aDismissedNotificationCanBeRestoredAndSomeoneElsesCannotBeDismissed() {
        send(NotificationCategory.TASK_ASSIGNED, NotificationSeverity.INFO, "d2", "alice", "bob");
        Long bobsRow = userNotifications.findByRecipientUserIdOrderByDeliveredAtDesc("bob").get(0).getId();

        assertThrows(IllegalArgumentException.class, () -> service.dismiss(bobsRow));
        assertThrows(IllegalArgumentException.class, () -> service.restore(bobsRow));

        service.dismiss(aliceRowId());
        assertEquals(0, service.list(NotificationQueryService.Filter.all()).size());

        service.restore(aliceRowId());
        assertEquals(1, service.list(NotificationQueryService.Filter.all()).size());
        assertEquals(1, service.unreadCount());
    }

    @Test
    @WithMockUser(username = "alice", roles = "USER")
    void aResolvedNotificationLeavesTheActiveListAndTheBellForEveryoneAndStaysAsHistory() {
        send(NotificationCategory.TURNAROUND_EXCEEDED, NotificationSeverity.HIGH, "r1", "alice", "bob");
        send(NotificationCategory.TASK_ASSIGNED, NotificationSeverity.INFO, "r2", "alice");
        assertEquals(2, service.unreadCount());

        notificationRepository.resolve(java.util.List.of(idOf(NotificationCategory.TURNAROUND_EXCEEDED, "r1")), T0, "CASE_PROCESSED");

        assertEquals(1, service.unreadCount(), "the bell counts only what still applies");
        assertEquals(0, userNotifications.countUnreadActive("bob"), "and so does bob's");
        assertEquals(1, service.list(NotificationQueryService.Filter.all()).size());
        assertEquals(NotificationCategory.TASK_ASSIGNED, service.list(NotificationQueryService.Filter.all()).get(0).notification().getCategory());

        var history = service.list(NotificationQueryService.Filter.all().withStateView(NotificationQueryService.StateView.RESOLVED));
        assertEquals(1, history.size());
        assertFalse(history.get(0).needsAcknowledgment(), "a resolved notification no longer asks to be acknowledged");
        assertEquals(2, service.list(NotificationQueryService.Filter.all().withStateView(NotificationQueryService.StateView.ALL)).size());
    }

    @Test
    @WithMockUser(username = "alice", roles = "USER")
    void resolvedWinsOverDismissedBecauseTheEndOfTheConditionIsWhatMatters() {
        send(NotificationCategory.TURNAROUND_EXCEEDED, NotificationSeverity.HIGH, "r3", "alice");
        service.dismiss(aliceRowId());
        notificationRepository.resolve(java.util.List.of(idOf(NotificationCategory.TURNAROUND_EXCEEDED, "r3")), T0, "CASE_PROCESSED");

        assertEquals(com.bms.processing.model.NotificationState.RESOLVED,
                service.list(NotificationQueryService.Filter.all().withStateView(NotificationQueryService.StateView.ALL)).get(0).state());
        assertEquals(0, service.list(NotificationQueryService.Filter.all().withStateView(NotificationQueryService.StateView.DISMISSED)).size());
    }

    @Test
    @WithMockUser(username = "nobody", roles = "SOMETHING_ELSE")
    void dismissingAndRestoringNeedAnApplicationRole() {
        assertThrows(AccessDeniedException.class, () -> service.dismiss(1L));
        assertThrows(AccessDeniedException.class, () -> service.restore(1L));
    }
}
