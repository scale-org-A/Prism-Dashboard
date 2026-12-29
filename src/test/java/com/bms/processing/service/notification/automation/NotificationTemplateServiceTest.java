package com.bms.processing.service.notification.automation;

import com.bms.processing.config.AccessPolicy;
import com.bms.processing.entity.EmailOutboxEntity;
import com.bms.processing.entity.NotificationRuleEntity;
import com.bms.processing.entity.NotificationTemplateEntity;
import com.bms.processing.repository.AppUserRepository;
import com.bms.processing.repository.AuditEventRepository;
import com.bms.processing.repository.EmailOutboxRepository;
import com.bms.processing.repository.NotificationRuleRepository;
import com.bms.processing.repository.NotificationTemplateRepository;
import com.bms.processing.repository.RecipientRefRepository;
import com.bms.processing.service.AuditEventService;
import com.bms.processing.service.CurrentUserService;
import com.bms.processing.service.notification.EmailOutboxService;
import com.bms.processing.service.notification.automation.NotificationTemplateService.Draft;
import com.bms.processing.service.notification.automation.NotificationTemplateService.Preview;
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
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

import static com.bms.processing.service.notification.automation.AutomationFixtures.T0;
import static com.bms.processing.service.notification.automation.AutomationFixtures.generic;
import static com.bms.processing.service.notification.automation.AutomationFixtures.rule;
import static com.bms.processing.service.notification.automation.AutomationFixtures.template;
import static com.bms.processing.service.notification.automation.AutomationFixtures.user;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Email templates: what may be saved, the preview built from sample data, the safeguards on switching off and deleting a template that
 * rules use, and the strict limits on test emails. Driven through the real method-security interceptors.
 */
@DataJpaTest(properties = "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({NotificationTemplateService.class, AutomationRuleEngine.class, RuleRecipientResolver.class, EmailOutboxService.class, AuditEventService.class,
        CurrentUserService.class, AccessPolicy.class, NotificationTemplateServiceTest.Config.class})
@TestPropertySource(properties = "prism.notifications.test-email-addresses=Approved@Example.test, qa@example.test")
class NotificationTemplateServiceTest {

    @TestConfiguration
    @EnableMethodSecurity
    static class Config {
        @Bean
        MutableClock clock() {
            return new MutableClock(T0);
        }
    }

    private static final String ADMIN = "ROLE_ADMIN";
    private static final String PRISM = "GROUP_PRISM";

    @Autowired NotificationTemplateService service;
    @Autowired NotificationTemplateRepository templates;
    @Autowired NotificationRuleRepository rules;
    @Autowired RecipientRefRepository refs;
    @Autowired EmailOutboxRepository outbox;
    @Autowired AuditEventRepository audit;
    @Autowired AppUserRepository users;
    @Autowired JdbcTemplate jdbc;

    @BeforeEach
    void setUp() {
        // the signed-in administrator, as the directory knows them: the subject is the login name in these tests
        user(users, "boss", "ADMIN,USER", "PRISM", "boss@example.test");
    }

    @AfterEach
    void tearDown() {
        for (String table : new String[] {"email_outbox", "notification_recipient_ref", "notification_rule", "notification_template", "audit_event", "app_user_directory"}) {
            jdbc.update("delete from " + table);
        }
    }

    private static Draft draft(String name, String subject, String body) {
        return new Draft(null, name, "For tests", subject, body, true);
    }

    // ------------------------------------------------------------ authorization

    @Test
    @WithMockUser(username = "u", authorities = {"ROLE_USER", PRISM})
    void anOrdinaryUserCannotReadOrChangeTemplatesOrSendTests() {
        assertThrows(AccessDeniedException.class, () -> service.list());
        assertThrows(AccessDeniedException.class, () -> service.get(1L));
        assertThrows(AccessDeniedException.class, () -> service.save(draft("x", "Prism: {{event}}", "Body")));
        assertThrows(AccessDeniedException.class, () -> service.duplicate(1L));
        assertThrows(AccessDeniedException.class, () -> service.setActive(1L, false));
        assertThrows(AccessDeniedException.class, () -> service.delete(1L, null));
        assertThrows(AccessDeniedException.class, () -> service.preview("s", "b", null));
        assertThrows(AccessDeniedException.class, () -> service.sendTest(1L, "boss@example.test"));
        assertThrows(AccessDeniedException.class, () -> service.rulesUsing(1L));
        assertEquals(0, templates.count());
        assertEquals(0, outbox.count());
    }

    @Test
    @WithMockUser(username = "plain", authorities = {ADMIN})
    void anAdministratorOutsideThePrismOrganizationIsRefused() {
        assertThrows(AccessDeniedException.class, () -> service.list());
        assertThrows(AccessDeniedException.class, () -> service.save(draft("x", "Prism: {{event}}", "Body")));
    }

    // ------------------------------------------------------------ saving

    @Test
    @WithMockUser(username = "boss", authorities = {ADMIN, PRISM})
    void aValidTemplateIsSavedTrimmedAndAudited() {
        NotificationTemplateEntity saved = service.save(draft("  Plain notice ", "Prism: {{event}} ", "  {{event}} at {{site}}. Open {{link}}\n"));

        assertEquals("Plain notice", saved.getName());
        assertEquals("Prism: {{event}}", saved.getSubject());
        assertEquals("{{event}} at {{site}}. Open {{link}}", saved.getBody());
        assertEquals("boss", saved.getCreatedBy());
        assertEquals(1, audit.count());
        assertEquals("NOTIFICATION_TEMPLATE_CHANGED", audit.findAll().get(0).getEventType());
    }

    @Test
    @WithMockUser(username = "boss", authorities = {ADMIN, PRISM})
    void aTemplateWithAnUnknownPlaceholderPatientDataInTheSubjectOrHtmlIsRefusedWithEveryProblem() {
        AutomationValidationException ex = assertThrows(AutomationValidationException.class,
                () -> service.save(draft("Bad", "Result for {{patientName}} {{nope}}", "<b>Hi</b> {{patientId}} {{site")));

        String all = String.join(" | ", ex.problems());
        assertTrue(all.contains("cannot be used in a subject"), all);
        assertTrue(all.contains("{{nope}} is not a known placeholder"), all);
        assertTrue(all.contains("contains HTML"), all);
        assertTrue(all.contains("does not allow in email"), all);
        assertTrue(all.contains("unfinished placeholder"), all);
        assertEquals(0, templates.count());
    }

    @Test
    @WithMockUser(username = "boss", authorities = {ADMIN, PRISM})
    void aNameMustBeUniqueIgnoringCaseAndEditingKeepsYourOwnName() {
        NotificationTemplateEntity first = service.save(draft("Notice", "Prism: {{event}}", "Body {{site}}"));

        assertThrows(AutomationValidationException.class, () -> service.save(draft("NOTICE", "Prism: {{event}}", "Body")));

        service.save(new Draft(first.getId(), "Notice", "Changed", "Prism: {{event}}", "New body {{site}}", true));
        assertEquals("New body {{site}}", templates.findById(first.getId()).orElseThrow().getBody());
    }

    @Test
    @WithMockUser(username = "boss", authorities = {ADMIN, PRISM})
    void aCopyIsSwitchedOffAndNamedUniquely() {
        NotificationTemplateEntity original = service.save(draft("Notice", "Prism: {{event}}", "Body {{site}}"));

        NotificationTemplateEntity copy = service.duplicate(original.getId());
        NotificationTemplateEntity second = service.duplicate(original.getId());

        assertEquals("Copy of Notice", copy.getName());
        assertEquals("Copy 2 of Notice", second.getName());
        assertFalse(copy.isActive());
        assertEquals(original.getBody(), copy.getBody());
        assertTrue(templates.findById(original.getId()).orElseThrow().isActive());
    }

    // ------------------------------------------------------------ preview

    @Test
    @WithMockUser(username = "boss", authorities = {ADMIN, PRISM})
    void thePreviewUsesSampleDataOnlyAndNamesWhatWillBeBlankForTheChosenEvent() {
        Preview any = service.preview("Prism: {{event}}", "{{event}} at {{site}} due {{deadline}} type {{orderType}} open {{link}}", null);

        assertEquals("Prism: Case completed", any.subject());
        assertTrue(any.body().contains("Example Imaging Center") && any.body().contains("CD") && any.body().contains("https://prism.example.test"), any.body());
        assertTrue(any.problems().isEmpty());
        assertTrue(any.willBeBlank().isEmpty());

        Preview forCompleted = service.preview("Prism: {{event}}", "{{event}} due {{deadline}} type {{orderType}}", NotificationTrigger.CASE_COMPLETED);

        assertEquals(List.of("{{deadline}}", "{{orderType}}"), forCompleted.willBeBlank());
        assertFalse(forCompleted.body().contains("CD"), "no value for an event that has none");
    }

    @Test
    @WithMockUser(username = "boss", authorities = {ADMIN, PRISM})
    void thePreviewNeverContainsPatientTextAndKeepsMarkupAsText() {
        Preview p = service.preview("Prism: {{event}}", "{{patientName}} {{patientId}} <script>alert(1)</script>", null);

        assertFalse(p.body().contains("Sample Patient") || p.body().contains("SAMPLE-0001"), "patient placeholders are not filled in when the installation does not allow them");
        assertTrue(p.problems().stream().anyMatch(x -> x.contains("patient information")));
        assertTrue(p.body().contains("<script>"), "the preview shows the text as typed; the page draws it as text, never as markup");
    }

    // ------------------------------------------------------------ safeguards

    @Test
    @WithMockUser(username = "boss", authorities = {ADMIN, PRISM})
    void aTemplateThatRulesUseCannotBeDeletedOrSwitchedOffUntilTheRulesAreMoved() {
        NotificationTemplateEntity used = generic(templates);
        NotificationTemplateEntity other = template(templates, "Other", "Prism: {{event}}", "Body {{site}}", true);
        NotificationRuleEntity r = rule(rules, refs, "Uses it", NotificationTrigger.ORDER_CREATED, RecipientRef.user("boss"));
        r.setDeliverEmail(true);
        r.setTemplateId(used.getId());
        rules.save(r);

        AutomationValidationException deleteRefused = assertThrows(AutomationValidationException.class, () -> service.delete(used.getId(), null));
        assertTrue(deleteRefused.getMessage().contains("Uses it"), deleteRefused.getMessage());
        assertTrue(templates.findById(used.getId()).isPresent());

        AutomationValidationException offRefused = assertThrows(AutomationValidationException.class, () -> service.setActive(used.getId(), false));
        assertTrue(offRefused.getMessage().contains("Uses it"));
        assertTrue(templates.findById(used.getId()).orElseThrow().isActive());

        assertThrows(AutomationValidationException.class, () -> service.delete(used.getId(), used.getId()), "cannot move the rules to the template being deleted");

        NotificationTemplateEntity off = template(templates, "Off", "Prism: {{event}}", "Body", false);
        assertThrows(AutomationValidationException.class, () -> service.delete(used.getId(), off.getId()), "nor to a template that is switched off");

        service.delete(used.getId(), other.getId());

        assertTrue(templates.findById(used.getId()).isEmpty());
        assertEquals(other.getId(), rules.findById(r.getId()).orElseThrow().getTemplateId(), "the rule now uses the other template, in the same step");
    }

    @Test
    @WithMockUser(username = "boss", authorities = {ADMIN, PRISM})
    void aTemplateNoRuleUsesCanBeDeletedOrSwitchedOffFreely() {
        NotificationTemplateEntity t = template(templates, "Unused", "Prism: {{event}}", "Body", true);

        service.setActive(t.getId(), false);
        assertFalse(templates.findById(t.getId()).orElseThrow().isActive());

        service.delete(t.getId(), null);
        assertEquals(0, templates.count());
    }

    @Test
    @WithMockUser(username = "boss", authorities = {ADMIN, PRISM})
    void aTemplateUsedOnlyByARuleThatIsOffMayBeSwitchedOff() {
        NotificationTemplateEntity t = generic(templates);
        NotificationRuleEntity r = rule(rules, refs, "Off rule", NotificationTrigger.ORDER_CREATED, RecipientRef.user("boss"));
        r.setEnabled(false);
        r.setTemplateId(t.getId());
        rules.save(r);

        service.setActive(t.getId(), false);

        assertFalse(templates.findById(t.getId()).orElseThrow().isActive());
    }

    // ------------------------------------------------------------ test emails

    @Test
    @WithMockUser(username = "boss", authorities = {ADMIN, PRISM})
    void aTestEmailGoesOnlyToTheAdministratorsOwnAddressOrAnApprovedOneAndCarriesSampleDataOnly() {
        NotificationTemplateEntity t = service.save(draft("Notice", "Prism: {{event}}", "{{event}} at {{site}}. Open {{link}}"));

        service.sendTest(t.getId(), "Boss@Example.test");
        service.sendTest(t.getId(), "approved@example.test");
        service.sendTest(t.getId(), "qa@example.test");

        List<EmailOutboxEntity> sent = outbox.findAll();
        assertEquals(3, sent.size());
        assertTrue(sent.stream().allMatch(e -> e.getSubject().startsWith("[TEST] ")));
        assertTrue(sent.stream().allMatch(e -> e.getBody().contains("Example Imaging Center") && e.getBody().contains("sample data")));
        assertEquals(List.of("approved@example.test", "boss@example.test", "qa@example.test"), sent.stream().map(EmailOutboxEntity::getToAddresses).sorted().toList());
        assertTrue(audit.findAll().stream().filter(e -> "NOTIFICATION_TEMPLATE_TEST".equals(e.getEventType())).noneMatch(e -> e.getMessage().contains("@")),
                "the audit record names no address");
    }

    @Test
    @WithMockUser(username = "boss", authorities = {ADMIN, PRISM})
    void aTestEmailToAnyoneElseIsRefusedSoATemplateCannotBeUsedToMailAStranger() {
        NotificationTemplateEntity t = service.save(draft("Notice", "Prism: {{event}}", "Body {{site}}"));

        for (String stranger : new String[] {"someone.else@example.test", "boss@example.test.evil.test", "partner@example.test", "", "not an address", "a@b"}) {
            assertThrows(AutomationValidationException.class, () -> service.sendTest(t.getId(), stranger), stranger);
        }

        assertEquals(0, outbox.count());
    }

    @Test
    @WithMockUser(username = "boss", authorities = {ADMIN, PRISM})
    void aTemplateWithProblemsCannotBeUsedForATestEmail() {
        NotificationTemplateEntity broken = template(templates, "Broken", "Prism: {{event}}", "Hello {{nope}}", true);

        assertThrows(AutomationValidationException.class, () -> service.sendTest(broken.getId(), "boss@example.test"));
        assertEquals(0, outbox.count());
    }
}
