package com.bms.processing.service.notification.lifecycle;

import com.bms.processing.entity.AppUserEntity;
import com.bms.processing.model.NotificationCategory;
import com.bms.processing.model.NotificationLifecycle;
import com.bms.processing.model.NotificationSeverity;
import com.bms.processing.model.ResolutionReason;
import com.bms.processing.repository.AppUserRepository;
import com.bms.processing.repository.NotificationRepository;
import com.bms.processing.repository.UserNotificationRepository;
import com.bms.processing.service.notification.EmailOutboxService;
import com.bms.processing.service.notification.NotificationBroadcaster;
import com.bms.processing.service.notification.NotificationPublisher;
import com.bms.processing.service.notification.NotificationRequest;
import com.bms.processing.support.MutableClock;
import com.bms.processing.support.ScratchPostgres;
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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The notification lifecycle statements on real PostgreSQL, on a schema built only by the migrations (V6 and V13). */
@EnabledIfEnvironmentVariable(named = "PRISM_TEST_PG_ADMIN_URL", matches = ".+")
@DataJpaTest(properties = {"spring.jpa.hibernate.ddl-auto=validate", "spring.jpa.show-sql=false"})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({NotificationResolver.class, NotificationPublisher.class, EmailOutboxService.class, NotificationBroadcaster.class,
        NotificationLifecyclePostgresTest.Config.class})
class NotificationLifecyclePostgresTest {

    @TestConfiguration
    static class Config {
        @Bean
        MutableClock clock() {
            return new MutableClock(Instant.parse("2026-10-01T12:00:00Z"));
        }
    }

    private static String database;

    @DynamicPropertySource
    static void migratedDatabase(DynamicPropertyRegistry registry) throws Exception {
        database = ScratchPostgres.createMigrated("prism_nlife_");

        registry.add("spring.datasource.url", () -> ScratchPostgres.url(database));
        registry.add("spring.datasource.username", () -> ScratchPostgres.USER);
        registry.add("spring.datasource.password", () -> ScratchPostgres.PASSWORD);
    }

    @AfterAll
    static void drop() {
        ScratchPostgres.drop(database);
    }

    @Autowired NotificationPublisher publisher;
    @Autowired NotificationResolver resolver;
    @Autowired NotificationRepository notifications;
    @Autowired UserNotificationRepository userNotifications;
    @Autowired AppUserRepository users;
    @Autowired JdbcTemplate jdbc;

    @BeforeEach
    void setUp() {
        AppUserEntity u = new AppUserEntity();
        u.setSubject("admin1");
        u.setUsername("admin1");
        u.setDisplayName("ADMIN1");
        u.setEmail("admin1@example.test");
        u.setRoleNames("ADMIN,USER");
        u.setGroupNames("PRISM");
        u.setFirstSeenAt(Instant.parse("2026-10-01T12:00:00Z"));
        u.setLastLoginAt(Instant.parse("2026-10-01T12:00:00Z"));
        users.save(u);
    }

    @AfterEach
    void tearDown() {
        jdbc.update("delete from email_outbox");
        jdbc.update("delete from user_notification");
        jdbc.update("delete from notification");
        jdbc.update("delete from app_user_directory");
    }

    private Long publish(String key) {
        return publisher.publishCycle(NotificationRequest.of(NotificationCategory.TURNAROUND_EXCEEDED, NotificationSeverity.HIGH, key)
                .withRecipients(Set.of("admin1"))).orElseThrow();
    }

    @Test
    void manyConnectionsResolvingTheSameRowsResolveEachExactlyOnce() throws Exception {
        List<Long> ids = new ArrayList<>();

        for (int i = 0; i < 12; i++) {
            ids.add(publish("TURNAROUND:" + i + ":1"));
        }

        ExecutorService pool = Executors.newFixedThreadPool(8);
        CountDownLatch go = new CountDownLatch(1);
        AtomicInteger total = new AtomicInteger();
        List<Future<?>> futures = new ArrayList<>();

        for (int t = 0; t < 8; t++) {
            ResolutionReason reason = t % 2 == 0 ? ResolutionReason.CASE_PROCESSED : ResolutionReason.CASE_COMPLETED;
            futures.add(pool.submit(() -> {
                go.await();
                total.addAndGet(resolver.resolve(ids, reason));

                return null;
            }));
        }

        go.countDown();

        for (Future<?> f : futures) {
            f.get();
        }

        pool.shutdown();

        assertEquals(12, total.get(), "each notification was resolved by exactly one of the eight callers");
        assertEquals(12, notifications.findAll().stream().filter(n -> n.getState() == NotificationLifecycle.RESOLVED && n.getResolvedAt() != null).count());
        assertEquals(0, userNotifications.countUnreadActive("admin1"), "the bell count query agrees on PostgreSQL");
    }

    @Test
    void aLaterOccurrenceOfAConditionGetsItsOwnKeyAndTheLikeQueryDoesNotConfuseNeighbouringKeys() {
        Long first = publish("TURNAROUND:5:100");

        assertTrue(publisher.publishCycle(NotificationRequest.of(NotificationCategory.TURNAROUND_EXCEEDED, NotificationSeverity.HIGH, "TURNAROUND:5:100")
                .withRecipients(Set.of("admin1"))).isEmpty(), "an active occurrence is not repeated");

        publish("TURNAROUND:5:1000"); // a different deadline whose digits start the same
        resolver.resolve(List.of(first), ResolutionReason.CASE_PROCESSED);

        Long second = publish("TURNAROUND:5:100");

        assertEquals("TURNAROUND:5:100:1", notifications.findById(second).orElseThrow().getDedupeKey());
        assertEquals(2, notifications.findOfCondition("TURNAROUND:5:100").size(), "TURNAROUND:5:1000 is another condition");
        assertEquals(NotificationLifecycle.RESOLVED, notifications.findById(first).orElseThrow().getState());
    }
}
