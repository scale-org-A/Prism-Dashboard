package com.bms.processing.service.order;

import com.bms.processing.entity.NotificationEntity;
import com.bms.processing.model.NotificationCategory;
import com.bms.processing.model.NotificationSeverity;
import com.bms.processing.repository.AppUserRepository;
import com.bms.processing.repository.NotificationRepository;
import com.bms.processing.repository.UserNotificationRepository;
import com.bms.processing.service.notification.EmailOutboxService;
import com.bms.processing.service.notification.NotificationBroadcaster;
import com.bms.processing.service.notification.NotificationPublisher;
import com.bms.processing.service.notification.NotificationRequest;
import com.bms.processing.service.order.OrderEvents.Kind;
import com.bms.processing.service.order.OrderEvents.OrderChanged;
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
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Order events become generic notifications to the right organization, once per change, and only after the commit. */
@DataJpaTest(properties = "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({OrderNotificationTriggers.class, NotificationPublisher.class, EmailOutboxService.class, NotificationBroadcaster.class,
        OrderNotificationTriggersTest.Config.class})
class OrderNotificationTriggersTest {

    private static final Instant T0 = Instant.parse("2026-10-19T15:00:00Z");

    @TestConfiguration
    static class Config {
        @Bean
        MutableClock clock() {
            return new MutableClock(T0);
        }
    }

    @Autowired ApplicationEventPublisher events;
    @Autowired PlatformTransactionManager transactionManager;
    @Autowired NotificationRepository notifications;
    @Autowired UserNotificationRepository userNotifications;
    @Autowired AppUserRepository users;
    @Autowired JdbcTemplate jdbc;

    TransactionTemplate tx;

    @BeforeEach
    void setUp() {
        tx = new TransactionTemplate(transactionManager);
        user("prism-lead", "ADMIN,USER", "PRISM");
        user("prism-one", "USER", "PRISM");
        user("bms-one", "", "BMS");
        user("bms-two", "", "BMS");
        user("viewer", "VIEWER", "");
    }

    @AfterEach
    void tearDown() {
        jdbc.update("delete from user_notification");
        jdbc.update("delete from notification");
        jdbc.update("delete from app_user_directory");
    }

    private void user(String subject, String roles, String groups) {
        var u = new com.bms.processing.entity.AppUserEntity();

        u.setSubject(subject);
        u.setUsername(subject);
        u.setDisplayName(subject);
        u.setEmail(subject + "@example.test");
        u.setRoleNames(roles);
        u.setGroupNames(groups);
        u.setFirstSeenAt(T0);
        u.setLastLoginAt(T0);
        users.save(u);
    }

    private void committed(OrderChanged event) {
        tx.executeWithoutResult(status -> events.publishEvent(event));
    }

    private List<String> recipientsOf(NotificationEntity n) {
        return userNotifications.findByNotificationId(n.getId()).stream().map(r -> r.getRecipientUserId()).sorted().toList();
    }

    private NotificationEntity only() {
        List<NotificationEntity> all = notifications.findAll();

        assertEquals(1, all.size());

        return all.get(0);
    }

    // ------------------------------------------------------------ who is told what

    @Test
    void aNewOrderIsNormalNotCriticalForPrismAndTheRequesterIsNotTold() {
        committed(new OrderChanged(7L, 3L, Kind.CREATED, "bms-one", 1));

        NotificationEntity n = only();

        assertEquals(NotificationCategory.ORDER_CREATED, n.getCategory());
        assertEquals(NotificationSeverity.NORMAL, n.getSeverity());
        assertEquals(3L, n.getCaseRecordId());
        assertEquals(List.of("prism-lead", "prism-one"), recipientsOf(n));
    }

    @Test
    void aClaimedOrderTellsBmsButNotTheClaimer() {
        committed(new OrderChanged(7L, 3L, Kind.CLAIMED, "prism-one", 2));

        assertEquals(NotificationCategory.ORDER_CLAIMED, only().getCategory());
        assertEquals(List.of("bms-one", "bms-two"), recipientsOf(only()));
    }

    @Test
    void aBlockedOrderTellsBothOrganizationsExceptTheOneWhoBlockedIt() {
        committed(new OrderChanged(7L, 3L, Kind.BLOCKED, "prism-one", 3));

        NotificationEntity n = only();

        assertEquals(NotificationCategory.ORDER_BLOCKED, n.getCategory());
        assertEquals(NotificationSeverity.HIGH, n.getSeverity());
        assertEquals(List.of("bms-one", "bms-two", "prism-lead"), recipientsOf(n));
    }

    @Test
    void anOrderReadyForBmsTellsBms() {
        committed(new OrderChanged(7L, 3L, Kind.READY_FOR_BMS, "prism-one", 4));

        assertEquals(NotificationCategory.ORDER_READY_FOR_BMS, only().getCategory());
        assertEquals(List.of("bms-one", "bms-two"), recipientsOf(only()));
    }

    @Test
    void aCompletedOrderTellsPrismAndACancelledOneTellsBoth() {
        committed(new OrderChanged(7L, 3L, Kind.COMPLETED, "bms-one", 5));
        committed(new OrderChanged(8L, 3L, Kind.CANCELLED, "bms-one", 2));

        List<NotificationEntity> all = notifications.findAll();
        NotificationEntity completed = all.stream().filter(n -> n.getCategory() == NotificationCategory.ORDER_COMPLETED).findFirst().orElseThrow();
        NotificationEntity cancelled = all.stream().filter(n -> n.getCategory() == NotificationCategory.ORDER_CANCELLED).findFirst().orElseThrow();

        assertEquals(List.of("prism-lead", "prism-one"), recipientsOf(completed));
        assertEquals(List.of("bms-two", "prism-lead", "prism-one"), recipientsOf(cancelled));
    }

    @Test
    void liftingABlockSaysNothing() {
        committed(new OrderChanged(7L, 3L, Kind.UNBLOCKED, "prism-one", 6));

        assertEquals(0, notifications.count());
        assertNull(OrderNotificationTriggers.requestFor(new OrderChanged(7L, 3L, Kind.UNBLOCKED, "x", 1)));
    }

    // ------------------------------------------------------------ once per change, only after the commit

    @Test
    void theSameChangeDeliveredTwiceMakesOneNotification() {
        committed(new OrderChanged(7L, 3L, Kind.CREATED, "bms-one", 1));
        committed(new OrderChanged(7L, 3L, Kind.CREATED, "bms-one", 2));
        committed(new OrderChanged(7L, 3L, Kind.READY_FOR_BMS, "prism-one", 4));
        committed(new OrderChanged(7L, 3L, Kind.READY_FOR_BMS, "prism-one", 5));

        assertEquals(2, notifications.count(), "created and ready happen once per order, however often the event arrives");
    }

    @Test
    void aBlockThatIsLiftedAndRaisedAgainIsAnnouncedAgainButARetryOfOneBlockIsNot() {
        committed(new OrderChanged(7L, 3L, Kind.BLOCKED, "prism-one", 3));
        committed(new OrderChanged(7L, 3L, Kind.BLOCKED, "prism-one", 3));
        assertEquals(1, notifications.count(), "a redelivery of the same change");

        committed(new OrderChanged(7L, 3L, Kind.BLOCKED, "prism-one", 6));
        assertEquals(2, notifications.count(), "a new block is a new change");
    }

    @Test
    void differentOrdersAreSeparateNotifications() {
        committed(new OrderChanged(7L, 3L, Kind.CREATED, "bms-one", 1));
        committed(new OrderChanged(8L, 3L, Kind.CREATED, "bms-one", 1));

        assertEquals(2, notifications.count());
    }

    @Test
    void anOrderChangeFromARolledBackTransactionTellsNobody() {
        tx.executeWithoutResult(status -> {
            events.publishEvent(new OrderChanged(7L, 3L, Kind.CREATED, "bms-one", 1));
            status.setRollbackOnly();
        });

        assertEquals(0, notifications.count());
    }

    // ------------------------------------------------------------ text

    @Test
    void everyOrderNotificationIsGenericAndNamesNeitherThePatientNorTheOrder() {
        for (Kind kind : Kind.values()) {
            NotificationRequest request = OrderNotificationTriggers.requestFor(new OrderChanged(123456L, 987654L, kind, "x", 1));

            if (request == null) {
                continue;
            }

            String text = request.title() + " " + request.body();

            assertFalse(text.contains("123456") || text.contains("987654"), kind + ": no ids in the text: " + text);
            assertFalse(text.contains("#"), kind + ": " + text);
            assertTrue(request.title().toLowerCase().contains("order"), kind + ": " + request.title());
            assertTrue(request.dedupeKey().startsWith("ORDER:123456:" + kind), request.dedupeKey());
            assertNull(request.caseId(), "the case is attached by the listener, not baked into the text");
        }
    }
}
