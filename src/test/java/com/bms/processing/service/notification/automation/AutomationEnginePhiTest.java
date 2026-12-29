package com.bms.processing.service.notification.automation;

import com.bms.processing.entity.CaseRecordEntity;
import com.bms.processing.entity.EmailOutboxEntity;
import com.bms.processing.entity.NotificationRuleEntity;
import com.bms.processing.entity.NotificationTemplateEntity;
import com.bms.processing.model.NotificationCategory;
import com.bms.processing.model.NotificationSeverity;
import com.bms.processing.model.PatientStatus;
import com.bms.processing.repository.AppUserRepository;
import com.bms.processing.repository.CaseRecordRepository;
import com.bms.processing.repository.EmailOutboxRepository;
import com.bms.processing.repository.NotificationRuleRepository;
import com.bms.processing.repository.NotificationTemplateRepository;
import com.bms.processing.repository.RecipientRefRepository;
import com.bms.processing.service.notification.EmailOutboxService;
import com.bms.processing.service.notification.NotificationBroadcaster;
import com.bms.processing.service.notification.NotificationPublisher;
import com.bms.processing.service.notification.NotificationRequest;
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
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import static com.bms.processing.service.notification.automation.AutomationFixtures.T0;
import static com.bms.processing.service.notification.automation.AutomationFixtures.rule;
import static com.bms.processing.service.notification.automation.AutomationFixtures.template;
import static com.bms.processing.service.notification.automation.AutomationFixtures.user;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The one installation setting that lets patient placeholders into an email body ({@code prism.notifications.phi-in-email-enabled=true}):
 * even then they are filled in only for people who sign in to Prism, never for an outside address and never in a subject.
 */
@DataJpaTest(properties = "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({AutomationRuleEngine.class, RuleRecipientResolver.class, NotificationPublisher.class, EmailOutboxService.class, NotificationBroadcaster.class,
        AutomationEnginePhiTest.Config.class})
@TestPropertySource(properties = "prism.notifications.phi-in-email-enabled=true")
class AutomationEnginePhiTest {

    @TestConfiguration
    static class Config {
        @Bean
        MutableClock clock() {
            return new MutableClock(T0);
        }
    }

    @Autowired NotificationPublisher publisher;
    @Autowired AutomationRuleEngine engine;
    @Autowired NotificationRuleRepository rules;
    @Autowired RecipientRefRepository refs;
    @Autowired NotificationTemplateRepository templates;
    @Autowired EmailOutboxRepository outbox;
    @Autowired CaseRecordRepository cases;
    @Autowired AppUserRepository users;
    @Autowired JdbcTemplate jdbc;

    @BeforeEach
    void setUp() {
        user(users, "alice", "USER", "PRISM", "alice@example.test");
    }

    @AfterEach
    void tearDown() {
        for (String table : new String[] {"email_outbox", "notification_rule_hit", "user_notification", "notification", "notification_recipient_ref", "notification_rule",
                "notification_template", "app_user_directory", "case_record"}) {
            jdbc.update("delete from " + table);
        }
    }

    @Test
    void whenAllowedPatientPlaceholdersAreFilledInForPeopleWhoSignInAndNeverForAnOutsideAddress() {
        assertTrue(engine.phiInEmailEnabled());

        CaseRecordEntity c = SyntheticData.adultCase("PHI1");
        c.setPatientStatus(PatientStatus.PROCESSED);
        c = cases.save(c);

        NotificationTemplateEntity t = template(templates, "With patient", "Prism: {{event}}", "Patient {{patientName}} ({{patientId}}) at {{site}}", true);
        NotificationRuleEntity r = rule(rules, refs, "Both", NotificationTrigger.CASE_COMPLETED, RecipientRef.user("alice"), RecipientRef.external("partner@example.test"));
        r.setDeliverEmail(true);
        r.setTemplateId(t.getId());
        rules.save(r);

        publisher.publish(NotificationRequest.of(NotificationCategory.CASE_COMPLETED, NotificationSeverity.INFO, "phi1").withCase(c.getId(), "North Clinic", null)).orElseThrow();

        EmailOutboxEntity internal = outbox.findAll().stream().filter(e -> e.getToAddresses().equals("alice@example.test")).findFirst().orElseThrow();
        EmailOutboxEntity outside = outbox.findAll().stream().filter(e -> e.getToAddresses().equals("partner@example.test")).findFirst().orElseThrow();

        assertTrue(internal.getBody().contains("Synthetic " + c.getPatientLastName()) && internal.getBody().contains(c.getPatientId()), internal.getBody());
        assertFalse(outside.getBody().contains(c.getPatientLastName()) || outside.getBody().contains(c.getPatientId()),
                "an outside address never receives patient text: " + outside.getBody());
        assertFalse(internal.getSubject().contains(c.getPatientLastName()), "and never in a subject");
    }
}
