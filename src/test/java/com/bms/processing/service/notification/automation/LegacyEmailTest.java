package com.bms.processing.service.notification.automation;

import com.bms.processing.config.AccessPolicy;
import com.bms.processing.entity.CaseRecordEntity;
import com.bms.processing.entity.EmailOutboxEntity;
import com.bms.processing.entity.NotificationRecipientEntity;
import com.bms.processing.entity.NotificationRuleEntity;
import com.bms.processing.repository.AppUserRepository;
import com.bms.processing.repository.AuditEventRepository;
import com.bms.processing.repository.EmailOutboxRepository;
import com.bms.processing.repository.NotificationRecipientRepository;
import com.bms.processing.repository.NotificationRuleRepository;
import com.bms.processing.repository.NotificationTemplateRepository;
import com.bms.processing.repository.RecipientRefRepository;
import com.bms.processing.service.AuditEventService;
import com.bms.processing.service.CaseIssueService;
import com.bms.processing.service.CurrentUserService;
import com.bms.processing.service.EmailService;
import com.bms.processing.service.EmailTemplateService;
import com.bms.processing.service.NotificationService;
import com.bms.processing.service.notification.EmailOutboxService;
import com.bms.processing.service.notification.legacy.LegacyEmailCoverage;
import com.bms.processing.service.notification.legacy.LegacyEmailService;
import com.bms.processing.service.notification.legacy.LegacyEvent;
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
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static com.bms.processing.service.notification.automation.AutomationFixtures.T0;
import static com.bms.processing.service.notification.automation.AutomationFixtures.rule;
import static com.bms.processing.service.notification.automation.AutomationFixtures.template;
import static com.bms.processing.service.notification.automation.AutomationFixtures.user;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;

/**
 * 10202026 Retiring the earlier email pages without breaking the earlier emails or sending anybody two: they keep sending exactly as before
 * until an automation rule emails the same person about the same event, and then that person gets the rule's email only. Converting an event
 * to a rule makes a switched-off rule; stopping an event switches its recipients off; no address is ever shown or audited.
 */
@DataJpaTest(properties = "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({LegacyEmailService.class, LegacyEmailCoverage.class, NotificationService.class, EmailTemplateService.class, NotificationRuleService.class,
        AutomationRuleEngine.class, RuleRecipientResolver.class, EmailOutboxService.class, AuditEventService.class, CurrentUserService.class, AccessPolicy.class,
        LegacyEmailTest.Config.class})
@WithMockUser(username = "boss", authorities = {"ROLE_ADMIN", "GROUP_PRISM"})
class LegacyEmailTest {

    @TestConfiguration
    @EnableMethodSecurity
    static class Config {
        @Bean
        MutableClock clock() {
            return new MutableClock(T0);
        }
    }

    @MockitoBean EmailService emailService;
    @MockitoBean CaseIssueService caseIssues;

    @Autowired LegacyEmailService service;
    @Autowired NotificationService legacy;
    @Autowired NotificationRecipientRepository recipients;
    @Autowired NotificationRuleRepository rules;
    @Autowired RecipientRefRepository refs;
    @Autowired NotificationTemplateRepository templates;
    @Autowired EmailOutboxRepository outbox;
    @Autowired AuditEventRepository audit;
    @Autowired AppUserRepository users;
    @Autowired JdbcTemplate jdbc;

    @BeforeEach
    void setUp() {
        user(users, "boss", "ADMIN,USER", "PRISM", "boss@example.test");
        user(users, "alice", "USER", "PRISM", "alice@example.test");
        when(caseIssues.buildActiveIssueSummary(org.mockito.ArgumentMatchers.any())).thenReturn("");
    }

    @AfterEach
    void tearDown() {
        for (String table : new String[] {"email_delivery_attempt", "email_outbox", "notification_rule_hit", "user_notification", "notification", "notification_recipient_ref",
                "notification_rule", "notification_template", "notification_recipient", "audit_event", "app_user_directory"}) {
            jdbc.update("delete from " + table);
        }
    }

    // ------------------------------------------------------------ helpers

    private void recipient(String group, String address, String type, boolean enabled) {
        NotificationRecipientEntity r = new NotificationRecipientEntity();
        r.setGroupName(group);
        r.setEmailAddress(address);
        r.setRecipientType(type);
        r.setEnabled(enabled);
        recipients.save(r);
    }

    private CaseRecordEntity aCase() {
        CaseRecordEntity c = SyntheticData.adultCase("LG1");
        c.setSiteName("North Clinic");

        return c;
    }

    private Set<String> sentTo() {
        return outbox.findAll().stream().flatMap(m -> java.util.stream.Stream.of(m.getToAddresses().split("[,;]"), m.getCcAddresses() == null ? new String[0] : m.getCcAddresses().split("[,;]"))
                .flatMap(java.util.Arrays::stream)).map(String::trim).filter(s -> !s.isEmpty()).collect(Collectors.toSet());
    }

    private NotificationRuleEntity emailRule(String name, NotificationTrigger trigger, RecipientRef... who) {
        NotificationRuleEntity r = rule(rules, refs, name, trigger, who);
        r.setDeliverEmail(true);
        r.setDeliverInApp(false);

        return rules.save(r);
    }

    // ------------------------------------------------------------ the earlier emails are unchanged

    @Test
    void withoutAnyRuleTheEarlierEmailGoesToEveryEnabledRecipientExactlyAsBefore() {
        recipient("CASE_COMPLETED", "one@example.test", "TO", true);
        recipient("CASE_COMPLETED", "two@example.test", "CC", true);
        recipient("CASE_COMPLETED", "off@example.test", "TO", false);

        legacy.notifyCaseCompleted(aCase());

        assertEquals(Set.of("one@example.test", "two@example.test"), sentTo());
        assertEquals(1, outbox.count(), "one email, with the CC on it");
    }

    @Test
    void anAddressAnAutomationRuleAlreadyEmailsForTheSameEventIsLeftOutOfTheEarlierEmailAndEveryoneElseStillGetsIt() {
        recipient("CASE_COMPLETED", "alice@example.test", "TO", true);
        recipient("CASE_COMPLETED", "partner@example.test", "TO", true);
        recipient("CASE_COMPLETED", "other@example.test", "TO", true);
        emailRule("Completed mail", NotificationTrigger.CASE_COMPLETED, RecipientRef.user("alice"), RecipientRef.external("Partner@Example.test"));

        legacy.notifyCaseCompleted(aCase());

        assertEquals(Set.of("other@example.test"), sentTo(), "alice and the partner get the rule's email instead; nobody is sent two");
    }

    @Test
    void whenEveryRecipientIsCoveredNoEarlierEmailIsQueuedAtAll() {
        recipient("CASE_COMPLETED", "alice@example.test", "TO", true);
        emailRule("Completed mail", NotificationTrigger.CASE_COMPLETED, RecipientRef.user("alice"));

        legacy.notifyCaseCompleted(aCase());

        assertEquals(0, outbox.count());
    }

    @Test
    void aRuleThatIsOffInAppOnlyForAnotherEventOrForAnotherSiteDoesNotSuppressTheEarlierEmail() {
        recipient("CASE_COMPLETED", "alice@example.test", "TO", true);

        NotificationRuleEntity off = emailRule("Off", NotificationTrigger.CASE_COMPLETED, RecipientRef.user("alice"));
        off.setEnabled(false);
        rules.save(off);
        NotificationRuleEntity inAppOnly = rule(rules, refs, "In app only", NotificationTrigger.CASE_COMPLETED, RecipientRef.user("alice"));
        inAppOnly.setDeliverEmail(false);
        rules.save(inAppOnly);
        emailRule("Other event", NotificationTrigger.PATIENT_CREATED, RecipientRef.user("alice"));
        NotificationRuleEntity elsewhere = emailRule("Elsewhere", NotificationTrigger.CASE_COMPLETED, RecipientRef.user("alice"));
        elsewhere.setSiteNames("Some Other Clinic");
        rules.save(elsewhere);

        legacy.notifyCaseCompleted(aCase());

        assertEquals(Set.of("alice@example.test"), sentTo(), "sending twice is better than sending to nobody");
    }

    @Test
    void recipientsThatDependOnTheCaseNeverCountAsCoveringAnybody() {
        recipient("CASE_COMPLETED", "alice@example.test", "TO", true);
        emailRule("By organization", NotificationTrigger.CASE_COMPLETED, RecipientRef.of(new com.bms.processing.entity.RecipientRefEntity(
                com.bms.processing.entity.RecipientRefEntity.Owner.RULE, 1L, com.bms.processing.service.notification.automation.RecipientKind.RESPONSIBLE_ORGANIZATION, null)));

        legacy.notifyCaseCompleted(aCase());

        assertEquals(Set.of("alice@example.test"), sentTo());
    }

    @Test
    void errorEmailsHaveNoAutomationCounterpartSoTheyAreNeverSuppressed() {
        recipient("CASE_ERROR", "alice@example.test", "TO", true);
        emailRule("Any rule", NotificationTrigger.BLOCKING_ISSUE_CREATED, RecipientRef.user("alice"));

        legacy.notifyCaseError("Test Patient", "Synthetic error");

        assertEquals(Set.of("alice@example.test"), sentTo());
    }

    // ------------------------------------------------------------ the page's view and actions

    @Test
    void theListSaysHowManyPeopleEachEventReachesAndWhetherARuleNowEmailsIt() {
        recipient("CASE_COMPLETED", "one@example.test", "TO", true);
        recipient("CASE_COMPLETED", "two@example.test", "TO", false);
        emailRule("Completed mail", NotificationTrigger.CASE_COMPLETED, RecipientRef.user("alice"));

        var completed = service.list().stream().filter(r -> r.event() == LegacyEvent.CASE_COMPLETED).findFirst().orElseThrow();

        assertEquals(2, completed.recipients());
        assertEquals(1, completed.enabledRecipients());
        assertEquals(1, completed.rulesOn());
        assertTrue(completed.sending());
        assertEquals(4, service.list().size(), "all four events are listed, even those nobody receives");
    }

    @Test
    void convertingAnEventMakesASwitchedOffRuleWithTheSamePeopleAndLeavesTheEarlierEmailsAlone() {
        template(templates, "Generic alert (no patient information)", "Prism: {{event}}", "{{event}} {{link}}", true);
        recipient("CASE_COMPLETED", "alice@example.test", "TO", true); // a person in the directory
        recipient("CASE_COMPLETED", "Partner@Example.test", "CC", true); // an outside address
        recipient("CASE_COMPLETED", "off@example.test", "TO", false);

        NotificationRuleEntity rule = service.convertToRule("CASE_COMPLETED");

        assertFalse(rule.isEnabled(), "a converted rule starts off");
        assertEquals(NotificationTrigger.CASE_COMPLETED, rule.getTrigger());
        assertTrue(rule.isDeliverEmail());
        assertFalse(rule.isDeliverInApp());
        assertEquals("Earlier email setup: Case completed", rule.getName());
        assertTrue(rule.getTemplateId() != null, "the starter template without patient information");

        var kinds = refs.findByOwnerTypeAndOwnerIdOrderByIdAsc(com.bms.processing.entity.RecipientRefEntity.Owner.RULE, rule.getId()).stream()
                .map(r -> r.getKind() + ":" + r.getValue()).sorted().toList();

        assertEquals(List.of("EXTERNAL_EMAIL:partner@example.test", "USER:alice"), kinds);
        assertEquals(2, recipients.findAll().stream().filter(r -> Boolean.TRUE.equals(r.getEnabled())).count(), "the earlier setup is untouched");

        assertThrows(AutomationValidationException.class, () -> service.convertToRule("CASE_COMPLETED"), "converting twice is refused");
        assertTrue(service.list().stream().filter(r -> r.event() == LegacyEvent.CASE_COMPLETED).findFirst().orElseThrow().converted());

        // no address in the audit trail
        assertTrue(audit.findAll().stream().noneMatch(a -> a.getMessage() != null && a.getMessage().contains("example.test")));
        assertTrue(audit.findAll().stream().anyMatch(a -> "LEGACY_EMAIL_CONVERTED".equals(a.getEventType())));
    }

    @Test
    void theConvertedRuleTakesOverOnlyOnceItIsSwitchedOn() {
        template(templates, "Generic alert (no patient information)", "Prism: {{event}}", "{{event}} {{link}}", true);
        recipient("CASE_COMPLETED", "alice@example.test", "TO", true);

        NotificationRuleEntity rule = service.convertToRule("CASE_COMPLETED");

        legacy.notifyCaseCompleted(aCase());
        assertEquals(Set.of("alice@example.test"), sentTo(), "still off: the earlier email goes out");
        outbox.deleteAll();

        rule.setEnabled(true);
        rules.save(rule);

        legacy.notifyCaseCompleted(aCase());
        assertEquals(0, outbox.count(), "on: the rule's email replaces it, so alice gets one, not two");
    }

    @Test
    void anEventWithNoTriggerNothingToConvertAndAnUnknownEventAreRefusedInWords() {
        recipient("CASE_ERROR", "alice@example.test", "TO", true);

        assertTrue(assertThrows(AutomationValidationException.class, () -> service.convertToRule("CASE_ERROR")).getMessage().contains("no automation trigger"));
        assertTrue(assertThrows(AutomationValidationException.class, () -> service.convertToRule("PATIENT_CREATED")).getMessage().contains("Nobody is set up"));
        assertThrows(IllegalArgumentException.class, () -> service.convertToRule("SOMETHING_ELSE"));
    }

    @Test
    void stoppingAnEventSwitchesItsRecipientsOffKeepsTheirAddressesAndIsAudited() {
        recipient("CASE_ERROR", "alice@example.test", "TO", true);
        recipient("CASE_ERROR", "bob@example.test", "TO", true);
        recipient("CASE_COMPLETED", "carol@example.test", "TO", true);

        assertEquals(2, service.switchOff("CASE_ERROR"));

        assertEquals(2, recipients.findAll().stream().filter(r -> "CASE_ERROR".equals(r.getGroupName()) && Boolean.FALSE.equals(r.getEnabled())).count());
        assertEquals(1, recipients.findAll().stream().filter(r -> "CASE_COMPLETED".equals(r.getGroupName()) && Boolean.TRUE.equals(r.getEnabled())).count(), "other events are untouched");

        legacy.notifyCaseError("Test Patient", "Synthetic");
        assertEquals(0, outbox.count());
        assertTrue(audit.findAll().stream().anyMatch(a -> "LEGACY_EMAIL_SWITCHED_OFF".equals(a.getEventType()) && a.getMessage().contains("2 recipient")));
    }

    @Test
    @WithMockUser(username = "plain", authorities = {"ROLE_USER", "GROUP_PRISM"})
    void onlyPeopleWhoManageAutomationMayLookAtOrChangeTheEarlierSetup() {
        assertThrows(AccessDeniedException.class, () -> service.list());
        assertThrows(AccessDeniedException.class, () -> service.convertToRule("CASE_COMPLETED"));
        assertThrows(AccessDeniedException.class, () -> service.switchOff("CASE_COMPLETED"));
    }
}
