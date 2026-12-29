package com.bms.processing.service.notification;

import com.bms.processing.entity.CaseRecordEntity;
import com.bms.processing.entity.EmailOutboxEntity;
import com.bms.processing.model.EmailOutboxStatus;
import com.bms.processing.model.NotificationCategory;
import com.bms.processing.model.NotificationSeverity;
import com.bms.processing.repository.AppUserRepository;
import com.bms.processing.repository.CaseRecordRepository;
import com.bms.processing.repository.EmailOutboxRepository;
import com.bms.processing.repository.NotificationRepository;
import com.bms.processing.repository.UserNotificationRepository;
import com.bms.processing.support.MutableClock;
import com.bms.processing.support.ScratchPostgres;
import com.bms.processing.support.SyntheticData;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static com.bms.processing.service.notification.NotificationFixtures.T0;
import static com.bms.processing.service.notification.NotificationFixtures.user;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The notification tables on real PostgreSQL, on a schema built only by the migrations (V6). */
@EnabledIfEnvironmentVariable(named = "PRISM_TEST_PG_ADMIN_URL", matches = ".+")
@DataJpaTest(properties = {"spring.jpa.hibernate.ddl-auto=validate", "spring.jpa.show-sql=false"})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({NotificationPublisher.class, EmailOutboxService.class, NotificationBroadcaster.class, NotificationCasePurger.class,
        NotificationPostgresTest.Config.class})
class NotificationPostgresTest {

    @TestConfiguration
    static class Config {
        @Bean
        MutableClock clock() {
            return new MutableClock(T0);
        }
    }

    private static String database;

    @DynamicPropertySource
    static void migratedDatabase(DynamicPropertyRegistry registry) throws Exception {
        database = ScratchPostgres.createMigrated("prism_notif_");

        registry.add("spring.datasource.url", () -> ScratchPostgres.url(database));
        registry.add("spring.datasource.username", () -> ScratchPostgres.USER);
        registry.add("spring.datasource.password", () -> ScratchPostgres.PASSWORD);
    }

    @AfterAll
    static void drop() {
        ScratchPostgres.drop(database);
    }

    @Autowired NotificationPublisher publisher;
    @Autowired NotificationCasePurger purger;
    @Autowired EmailOutboxRepository outbox;
    @Autowired NotificationRepository notifications;
    @Autowired UserNotificationRepository userNotifications;
    @Autowired CaseRecordRepository cases;
    @Autowired AppUserRepository users;
    @Autowired PlatformTransactionManager transactionManager;
    @Autowired JdbcTemplate jdbc;

    @BeforeEach
    void setUp() {
        user(users, "admin1", "ADMIN,USER", "PRISM", "admin1@example.test");
        user(users, "user1", "USER", "", "user1@example.test");
        user(users, "user2", "USER", "", "user2@example.test");
    }

    @AfterEach
    void tearDown() {
        jdbc.update("delete from email_outbox");
        jdbc.update("delete from notification_escalation");
        jdbc.update("delete from user_notification");
        jdbc.update("delete from notification");
        jdbc.update("delete from case_record");
        jdbc.update("delete from app_user_directory");
    }

    private Long queue(int minutesAgo) {
        EmailOutboxEntity e = new EmailOutboxEntity();
        e.setToAddresses("a@example.test");
        e.setSubject("S");
        e.setBody("B");
        e.setStatus(EmailOutboxStatus.PENDING);
        e.setAttempts(0);
        e.setNextAttemptAt(T0.minusSeconds(60L * minutesAgo));
        e.setCreatedAt(T0.minusSeconds(60L * minutesAgo));

        return outbox.save(e).getId();
    }

    @Test
    void twoDispatchersNeverClaimTheSameEmail() throws Exception {
        List<Long> all = new ArrayList<>(List.of(queue(5), queue(4), queue(3)));
        TransactionTemplate first = new TransactionTemplate(transactionManager);
        TransactionTemplate second = new TransactionTemplate(transactionManager);
        ExecutorService pool = Executors.newFixedThreadPool(1);

        try {
            Set<Long> claimedByFirst = new HashSet<>();
            Set<Long> claimedBySecond = new HashSet<>();

            first.executeWithoutResult(status -> {
                outbox.lockDue(T0, PageRequest.of(0, 2)).forEach(row -> claimedByFirst.add(row.getId()));

                // while the first dispatcher still holds its rows, a second one must neither wait nor receive them
                Future<?> other = pool.submit(() -> second.executeWithoutResult(s2 ->
                        outbox.lockDue(T0, PageRequest.of(0, 10)).forEach(row -> claimedBySecond.add(row.getId()))));

                try {
                    other.get(15, TimeUnit.SECONDS);
                } catch (Exception ex) {
                    throw new IllegalStateException("the second dispatcher blocked or failed: " + ex.getClass().getSimpleName(), ex);
                }
            });

            assertEquals(2, claimedByFirst.size());
            assertEquals(1, claimedBySecond.size(), "only the row nobody else holds");
            assertTrue(claimedByFirst.stream().noneMatch(claimedBySecond::contains));

            Set<Long> union = new HashSet<>(claimedByFirst);
            union.addAll(claimedBySecond);
            assertEquals(new HashSet<>(all), union);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void manyConcurrentPublishersOfTheSameEventProduceOneNotification() throws Exception {
        int threads = 8;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);

        try {
            List<Future<Optional<Long>>> futures = new ArrayList<>();

            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    start.await();

                    return publisher.publish(NotificationRequest.of(NotificationCategory.INCOMING_STUDY_REVIEW,
                            NotificationSeverity.HIGH, "race-key"));
                }));
            }

            start.countDown();

            int created = 0;

            for (Future<Optional<Long>> f : futures) {
                if (f.get(30, TimeUnit.SECONDS).isPresent()) {
                    created++;
                }
            }

            assertEquals(1, created, "exactly one publisher wins; the others see the unique key and stand down");
            assertEquals(1, notifications.count());
            assertEquals(3, userNotifications.count(), "one delivery per recipient, none duplicated");
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void deletingACaseRemovesItsNotificationsAndDeliveriesButKeepsOthers() {
        CaseRecordEntity a = cases.save(SyntheticData.adultCase("pg-a"));
        CaseRecordEntity b = cases.save(SyntheticData.adultCase("pg-b"));

        publisher.publish(NotificationRequest.of(NotificationCategory.THIRD_PARTY_FAILURE, NotificationSeverity.CRITICAL, "a").withCase(a.getId(), null, null));
        publisher.publish(NotificationRequest.of(NotificationCategory.THIRD_PARTY_FAILURE, NotificationSeverity.CRITICAL, "b").withCase(b.getId(), null, null));
        publisher.publish(NotificationRequest.of(NotificationCategory.SYSTEM_HEALTH, NotificationSeverity.INFO, "none")
                .withRecipients(Set.of("user1")));

        new TransactionTemplate(transactionManager).executeWithoutResult(status -> purger.purge(a.getId()));

        assertEquals(2, notifications.count());
        assertEquals(0, notifications.findAll().stream().filter(n -> a.getId().equals(n.getCaseRecordId())).count());
        assertEquals(0, jdbc.queryForObject(
                "select count(*) from user_notification u left join notification n on n.id = u.notification_id where n.id is null", Integer.class),
                "no orphaned deliveries");
        assertTrue(notifications.findAll().stream().anyMatch(n -> b.getId().equals(n.getCaseRecordId())));
    }

    @Test
    void aQueuedEmailSurvivesTheDeletionOfTheNotificationThatCreatedIt() {
        Long notificationId = publisher.publish(NotificationRequest.of(NotificationCategory.SYSTEM_HEALTH, NotificationSeverity.INFO, "m")
                .withRecipients(Set.of("user1"))).orElseThrow();
        Long mail = queue(1);
        jdbc.update("update email_outbox set notification_id = ? where id = ?", notificationId, mail);

        jdbc.update("delete from notification where id = ?", notificationId);

        assertEquals(1, outbox.count());
        assertNull(jdbc.queryForObject("select notification_id from email_outbox where id = ?", Long.class, mail));
        assertEquals(0, userNotifications.count());
    }

    @Test
    void theDatabaseItselfRefusesTwoNotificationsWithTheSameKey() {
        jdbc.update("insert into notification (category, severity, title, body, dedupe_key, created_at) values ('SYSTEM_HEALTH','INFO','t','b','dup', now())");

        boolean refused = false;

        try {
            jdbc.update("insert into notification (category, severity, title, body, dedupe_key, created_at) values ('SYSTEM_HEALTH','INFO','t','b','dup', now())");
        } catch (org.springframework.dao.DataIntegrityViolationException ex) {
            refused = true;
        }

        assertTrue(refused);
    }

    /**
     * Notification failures are logged and swallowed by design, so a category that PostgreSQL could not store would just
     * never be delivered. Every category, including each one added by a later phase, must publish, route and be stored.
     */
    @Test
    void everyNotificationCategoryCanBePublishedRoutedAndStoredOnPostgres() {
        user(users, "prism-lead", "ADMIN,USER", "PRISM", "lead@example.test");
        user(users, "bms-one", "", "BMS", "bms@example.test");
        user(users, "sys1", "SYSTEM_ADMIN", "", "sys@example.test");

        for (NotificationCategory category : NotificationCategory.values()) {
            // every category reaches someone by its default route; a category with an empty default is addressed explicitly
            NotificationRequest request = NotificationRequest.of(category, NotificationSeverity.HIGH, "ALLCATS:" + category)
                    .withText("Generic title", "Generic body")
                    .withRecipients(Set.of("admin1"));

            assertTrue(publisher.publish(request).isPresent(), category + " could not be published");
        }

        assertEquals(NotificationCategory.values().length, notifications.count());
        assertEquals(NotificationCategory.values().length,
                jdbc.queryForObject("select count(distinct category) from notification", Integer.class), "each category is stored under its own name");
        assertEquals(0, jdbc.queryForObject("select count(*) from notification where length(category) > 30", Integer.class));
    }
}
