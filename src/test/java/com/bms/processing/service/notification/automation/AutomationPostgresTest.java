package com.bms.processing.service.notification.automation;

import com.bms.processing.entity.NotificationRuleEntity;
import com.bms.processing.entity.NotificationTemplateEntity;
import com.bms.processing.model.NotificationCategory;
import com.bms.processing.model.NotificationSeverity;
import com.bms.processing.repository.AppUserRepository;
import com.bms.processing.repository.EmailOutboxRepository;
import com.bms.processing.repository.NotificationRepository;
import com.bms.processing.repository.NotificationRuleRepository;
import com.bms.processing.repository.NotificationTemplateRepository;
import com.bms.processing.repository.RecipientRefRepository;
import com.bms.processing.repository.RuleHitRepository;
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

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static com.bms.processing.service.notification.automation.AutomationFixtures.T0;
import static com.bms.processing.service.notification.automation.AutomationFixtures.generic;
import static com.bms.processing.service.notification.automation.AutomationFixtures.rule;
import static com.bms.processing.service.notification.automation.AutomationFixtures.user;
import static org.junit.jupiter.api.Assertions.assertEquals;

/** The rule engine and its tables on real PostgreSQL, on a schema built only by the migrations (V6, V13 and V14). */
@EnabledIfEnvironmentVariable(named = "PRISM_TEST_PG_ADMIN_URL", matches = ".+")
@DataJpaTest(properties = {"spring.jpa.hibernate.ddl-auto=validate", "spring.jpa.show-sql=false"})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({AutomationRuleEngine.class, RuleRecipientResolver.class, NotificationPublisher.class, EmailOutboxService.class, NotificationBroadcaster.class,
        AutomationPostgresTest.Config.class})
class AutomationPostgresTest {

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
        database = ScratchPostgres.createMigrated("prism_auto_");

        registry.add("spring.datasource.url", () -> ScratchPostgres.url(database));
        registry.add("spring.datasource.username", () -> ScratchPostgres.USER);
        registry.add("spring.datasource.password", () -> ScratchPostgres.PASSWORD);
    }

    @AfterAll
    static void drop() {
        ScratchPostgres.drop(database);
    }

    @Autowired NotificationPublisher publisher;
    @Autowired NotificationRepository notifications;
    @Autowired NotificationRuleRepository rules;
    @Autowired RecipientRefRepository refs;
    @Autowired NotificationTemplateRepository templates;
    @Autowired RuleHitRepository hits;
    @Autowired EmailOutboxRepository outbox;
    @Autowired AppUserRepository users;
    @Autowired JdbcTemplate jdbc;

    @BeforeEach
    void setUp() {
        user(users, "alice", "USER", "PRISM", "alice@example.test");
        user(users, "bob", "USER", "BMS", "bob@example.test");
    }

    @AfterEach
    void tearDown() {
        for (String table : new String[] {"email_delivery_attempt", "email_outbox", "notification_rule_hit", "user_notification", "notification", "notification_recipient_ref",
                "notification_rule", "notification_template", "app_user_directory"}) {
            jdbc.update("delete from " + table);
        }
    }

    private NotificationRequest completed(String key) {
        return NotificationRequest.of(NotificationCategory.CASE_COMPLETED, NotificationSeverity.INFO, key).withCase(null, "North Clinic", null)
                .withAttribute(NotificationRequest.DEADLINE, "1790000000");
    }

    @Test
    void manyConnectionsPublishingTheSameEventCreateOneNotificationOneHitAndOneEmailPerAddress() throws Exception {
        NotificationTemplateEntity template = generic(templates);
        NotificationRuleEntity a = rule(rules, refs, "First", NotificationTrigger.CASE_COMPLETED, RecipientRef.user("alice"), RecipientRef.user("bob"));
        a.setDeliverEmail(true);
        a.setTemplateId(template.getId());
        rules.save(a);
        NotificationRuleEntity b = rule(rules, refs, "Second", NotificationTrigger.CASE_COMPLETED, RecipientRef.role("USER"));
        b.setDeliverEmail(true);
        b.setTemplateId(template.getId());
        rules.save(b);

        ExecutorService pool = Executors.newFixedThreadPool(8);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<?>> futures = new ArrayList<>();

        for (int i = 0; i < 8; i++) {
            futures.add(pool.submit(() -> {
                go.await();

                return publisher.publish(completed("pg-race"));
            }));
        }

        go.countDown();

        for (Future<?> f : futures) {
            f.get();
        }

        pool.shutdown();

        assertEquals(1, notifications.count());
        assertEquals(2, hits.count(), "each rule acted once");
        assertEquals(2, outbox.count(), "alice and bob, each once, though three rule entries name them");
        assertEquals(2, outbox.findAll().stream().map(e -> e.getDedupeKey()).distinct().count());
        assertEquals(1, jdbc.queryForObject("select count(*) from notification_rule_hit where rule_id = ? and facts like '%deadline%'", Integer.class, a.getId()),
                "the facts of the event are kept for an escalation");
    }

    @Test
    void theRuleRowKeepsItsVersionWhenItFiresAndRecordsWhenItLastDid() {
        NotificationRuleEntity r = rule(rules, refs, "Quiet", NotificationTrigger.CASE_COMPLETED, RecipientRef.user("alice"));
        long before = rules.findById(r.getId()).orElseThrow().getVersion();

        publisher.publish(completed("pg-version")).orElseThrow();

        NotificationRuleEntity after = rules.findById(r.getId()).orElseThrow();
        assertEquals(before, after.getVersion());
        assertEquals(T0, after.getLastTriggeredAt());
    }
}
