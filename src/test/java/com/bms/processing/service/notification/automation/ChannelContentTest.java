package com.bms.processing.service.notification.automation;

import com.bms.processing.config.AccessPolicy;
import com.bms.processing.entity.EmailOutboxEntity;
import com.bms.processing.entity.NotificationEntity;
import com.bms.processing.entity.NotificationRuleEntity;
import com.bms.processing.entity.NotificationTemplateEntity;
import com.bms.processing.model.NotificationCategory;
import com.bms.processing.model.NotificationSeverity;
import com.bms.processing.model.TemplateChannel;
import com.bms.processing.repository.AppUserRepository;
import com.bms.processing.repository.EmailOutboxRepository;
import com.bms.processing.repository.NotificationRepository;
import com.bms.processing.repository.NotificationRuleRepository;
import com.bms.processing.repository.NotificationTemplateRepository;
import com.bms.processing.repository.RecipientRefRepository;
import com.bms.processing.repository.UserNotificationRepository;
import com.bms.processing.service.AuditEventService;
import com.bms.processing.service.CurrentUserService;
import com.bms.processing.service.notification.EmailOutboxService;
import com.bms.processing.service.notification.NotificationBroadcaster;
import com.bms.processing.service.notification.NotificationPublisher;
import com.bms.processing.service.notification.NotificationRequest;
import com.bms.processing.service.notification.automation.NotificationRuleService.ContentPreview;
import com.bms.processing.service.notification.automation.NotificationRuleService.Draft;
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
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

import static com.bms.processing.service.notification.automation.AutomationFixtures.T0;
import static com.bms.processing.service.notification.automation.AutomationFixtures.rule;
import static com.bms.processing.service.notification.automation.AutomationFixtures.template;
import static com.bms.processing.service.notification.automation.AutomationFixtures.user;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 10202026 Separate content for the two delivery channels: an email template and an in-app template are different things with different
 * limits; a rule that uses both says something different on each and never copies one to the other; what was already delivered is never
 * rewritten; a removed or switched-off template can never break a rule; and nothing a template contains can inject markup, reach a patient,
 * or be delivered twice. Driven through the real services and the real publisher.
 */
@DataJpaTest(properties = "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({NotificationTemplateService.class, NotificationRuleService.class, AutomationRuleEngine.class, RuleRecipientResolver.class, NotificationPublisher.class,
        EmailOutboxService.class, NotificationBroadcaster.class, AuditEventService.class, CurrentUserService.class, AccessPolicy.class,
        ChannelContentTest.Config.class})
@WithMockUser(username = "boss", authorities = {"ROLE_ADMIN", "GROUP_PRISM"})
class ChannelContentTest {

    @TestConfiguration
    @EnableMethodSecurity
    static class Config {
        @Bean
        MutableClock clock() {
            return new MutableClock(T0);
        }
    }

    private static final String EMAIL_SUBJECT = "New imaging study received";
    private static final String EMAIL_BODY = "A new imaging study has arrived and is awaiting review. Sign in to Prism Dashboard to review the incoming study.";
    private static final String APP_TITLE = "Study received";
    private static final String APP_MESSAGE = "A new study is awaiting intake review.";

    @Autowired NotificationTemplateService templateService;
    @Autowired NotificationRuleService ruleService;
    @Autowired NotificationPublisher publisher;
    @Autowired NotificationTemplateRepository templates;
    @Autowired NotificationRuleRepository rules;
    @Autowired RecipientRefRepository refs;
    @Autowired NotificationRepository notifications;
    @Autowired UserNotificationRepository userNotifications;
    @Autowired EmailOutboxRepository outbox;
    @Autowired AppUserRepository users;
    @Autowired JdbcTemplate jdbc;

    @BeforeEach
    void setUp() {
        user(users, "boss", "ADMIN,USER", "PRISM", "boss@example.test");
        user(users, "alice", "USER", "PRISM", "alice@example.test");
        user(users, "bob", "USER", "BMS", "bob@example.test");
    }

    @AfterEach
    void tearDown() {
        for (String table : new String[] {"email_delivery_attempt", "email_outbox", "notification_rule_hit", "user_notification", "notification", "notification_recipient_ref",
                "notification_rule", "notification_recipient_group", "notification_template", "audit_event", "app_user_directory"}) {
            jdbc.update("delete from " + table);
        }
    }

    // ------------------------------------------------------------ helpers

    private NotificationTemplateEntity emailTemplate(String name, String subject, String body) {
        return template(templates, name, subject, body, true);
    }

    private NotificationTemplateEntity inAppTemplate(String name, String title, String message) {
        NotificationTemplateEntity t = template(templates, name, title, message, true);
        t.setChannel(TemplateChannel.IN_APP);

        return templates.save(t);
    }

    /** An enabled rule for new orders that tells bob in the app and by email, with the given templates. */
    private NotificationRuleEntity bothChannelsRule(NotificationTemplateEntity email, NotificationTemplateEntity inApp) {
        NotificationRuleEntity r = rule(rules, refs, "Study intake", NotificationTrigger.ORDER_CREATED, RecipientRef.user("bob"));
        r.setDeliverInApp(true);
        r.setDeliverEmail(true);
        r.setTemplateId(email == null ? null : email.getId());
        r.setInAppTemplateId(inApp == null ? null : inApp.getId());

        return rules.save(r);
    }

    private NotificationEntity publishOrder(String key) {
        Long id = publisher.publish(NotificationRequest.of(NotificationCategory.ORDER_CREATED, key).withText("Urgent patient order received", "The generic text of the event.")
                .withCase(null, "North Clinic", null)).orElseThrow();

        return notifications.findById(id).orElseThrow();
    }

    private static NotificationTemplateService.Draft draft(String name, String subject, String body, TemplateChannel channel) {
        return new NotificationTemplateService.Draft(null, name, "For tests", subject, body, true, channel);
    }

    // ------------------------------------------------------------ the two channels say different things

    @Test
    void bothChannelsSelectedEachDeliversItsOwnWordsAndTheyAreNeverCopied() {
        bothChannelsRule(emailTemplate("Email", EMAIL_SUBJECT, EMAIL_BODY), inAppTemplate("In-app", APP_TITLE, APP_MESSAGE));

        NotificationEntity n = publishOrder("both1");

        assertEquals(APP_TITLE, n.getTitle());
        assertEquals(APP_MESSAGE, n.getBody());

        EmailOutboxEntity mail = outbox.findAll().get(0);
        assertEquals(EMAIL_SUBJECT, mail.getSubject());
        assertEquals(EMAIL_BODY, mail.getBody());
        assertNotEquals(n.getTitle(), mail.getSubject());
        assertNotEquals(n.getBody(), mail.getBody());
    }

    @Test
    void wordsWrittenOnTheRuleReplaceTheTemplateForThatChannelOnlyAndEachChannelIndependently() {
        NotificationRuleEntity r = bothChannelsRule(emailTemplate("Email", EMAIL_SUBJECT, EMAIL_BODY), inAppTemplate("In-app", APP_TITLE, APP_MESSAGE));
        r.setInAppTitleOverride("Rule-specific title");
        r.setInAppMessageOverride("Rule-specific message at {{site}}.");
        r = rules.save(r);

        NotificationEntity n = publishOrder("own1");

        assertEquals("Rule-specific title", n.getTitle());
        assertEquals("Rule-specific message at North Clinic.", n.getBody());
        assertEquals(EMAIL_SUBJECT, outbox.findAll().get(0).getSubject(), "the email still uses its template: the in-app words are not borrowed");

        // and the other way round: email words of its own, the in-app notification keeps its template
        r.setInAppTitleOverride(null);
        r.setInAppMessageOverride(null);
        r.setEmailSubjectOverride("Email-only subject");
        r = rules.save(r);
        outbox.deleteAll();

        NotificationEntity second = publishOrder("own2");

        assertEquals(APP_TITLE, second.getTitle());
        assertEquals("Email-only subject", outbox.findAll().get(0).getSubject());
        assertEquals(EMAIL_BODY, outbox.findAll().get(0).getBody(), "the part the rule did not write comes from the template");
    }

    @Test
    void aRuleWithoutInAppContentKeepsTheTextTheEventCarriesExactlyAsBefore() {
        bothChannelsRule(emailTemplate("Email", EMAIL_SUBJECT, EMAIL_BODY), null);

        NotificationEntity n = publishOrder("plain1");

        assertEquals("Urgent patient order received", n.getTitle());
        assertEquals("The generic text of the event.", n.getBody());
        assertEquals(EMAIL_SUBJECT, outbox.findAll().get(0).getSubject());
    }

    @Test
    void aRemovedOrSwitchedOffTemplateNeverBreaksARuleItFallsBackToTheSafeDefaults() {
        NotificationTemplateEntity email = emailTemplate("Email", EMAIL_SUBJECT, EMAIL_BODY);
        NotificationTemplateEntity inApp = inAppTemplate("In-app", APP_TITLE, APP_MESSAGE);
        bothChannelsRule(email, inApp);

        inApp.setActive(false);
        templates.save(inApp);
        templates.deleteById(email.getId());

        NotificationEntity n = publishOrder("gone1");

        assertEquals("Urgent patient order received", n.getTitle(), "a switched-off in-app template means the event's own text");
        assertEquals(DefaultTemplates.FALLBACK_SUBJECT.replace("{{event}}", "CD or download-links order created"), outbox.findAll().get(0).getSubject(),
                "a removed email template means the generic email, with no patient information");
    }

    @Test
    void aTemplateOfTheWrongChannelIsNeverUsed() {
        // an email template wrongly named as the in-app template (a bad import, a hand-edited row): ignored, not delivered as a notification
        NotificationTemplateEntity email = emailTemplate("Email", EMAIL_SUBJECT, EMAIL_BODY);
        NotificationRuleEntity r = bothChannelsRule(email, null);
        r.setInAppTemplateId(email.getId());
        rules.save(r);

        assertEquals("Urgent patient order received", publishOrder("wrong1").getTitle());
    }

    @Test
    void editingATemplateOrARuleLaterNeverRewritesWhatWasAlreadyDelivered() {
        NotificationTemplateEntity inApp = inAppTemplate("In-app", APP_TITLE, APP_MESSAGE);
        bothChannelsRule(emailTemplate("Email", EMAIL_SUBJECT, EMAIL_BODY), inApp);

        Long id = publishOrder("hist1").getId();

        inApp.setSubject("Changed title");
        inApp.setBody("Changed message.");
        templates.save(inApp);
        templates.deleteById(inApp.getId());

        NotificationEntity delivered = notifications.findById(id).orElseThrow();

        assertEquals(APP_TITLE, delivered.getTitle());
        assertEquals(APP_MESSAGE, delivered.getBody());
    }

    @Test
    void aPatientPlaceholderInAnInAppTemplateNeverGetsAValueAndMarkupStaysAsPlainText() {
        // saved around the validation on purpose (an old row, a manual edit): the rendering is the last line of defence
        NotificationTemplateEntity sneaky = inAppTemplate("Sneaky", "Study for {{patientName}} <b>now</b>", "ID {{patientId}} at {{site}}");
        bothChannelsRule(null, sneaky);

        NotificationEntity n = publishOrder("phi1");

        assertFalse(n.getTitle().contains("Sample Patient"), n.getTitle());
        assertEquals("Study for <b>now</b>", n.getTitle(), "no patient value, and the tag is kept as the plain text it is (the screens show text, never markup)");
        assertFalse(n.getBody().contains("SAMPLE-0001"));
        assertTrue(n.getBody().endsWith("at North Clinic"), n.getBody());
    }

    @Test
    void whenSeveralRulesWriteInAppWordsTheLowestIdWinsSoTheResultNeverDependsOnOrder() {
        NotificationRuleEntity first = bothChannelsRule(null, inAppTemplate("One", "First rule", "First message."));
        NotificationRuleEntity second = rule(rules, refs, "Second", NotificationTrigger.ORDER_CREATED, RecipientRef.user("alice"));
        second.setInAppTitleOverride("Second rule");
        rules.save(second);

        assertTrue(first.getId() < second.getId());
        assertEquals("First rule", publishOrder("two1").getTitle());
    }

    @Test
    void eachPersonGetsOneBellEntryAndOneEmailEvenWithBothChannelsAndTwoRules() {
        bothChannelsRule(emailTemplate("Email", EMAIL_SUBJECT, EMAIL_BODY), inAppTemplate("In-app", APP_TITLE, APP_MESSAGE));
        NotificationRuleEntity second = rule(rules, refs, "Second", NotificationTrigger.ORDER_CREATED, RecipientRef.user("bob"));
        second.setDeliverEmail(true);
        rules.save(second);

        NotificationEntity n = publishOrder("dup1");

        assertEquals(1, userNotifications.findByNotificationId(n.getId()).stream().filter(r -> r.getRecipientUserId().equals("bob")).count());
        assertEquals(1, outbox.findAll().stream().filter(m -> m.getToAddresses().equals("bob@example.test")).count());

        // the same event again is a duplicate: nothing new is created
        assertTrue(publisher.publish(NotificationRequest.of(NotificationCategory.ORDER_CREATED, "dup1")).isEmpty());
        assertEquals(1, outbox.findAll().stream().filter(m -> m.getToAddresses().equals("bob@example.test")).count());
    }

    // ------------------------------------------------------------ in-app templates in the service

    @Test
    void anInAppTemplateIsSavedAsInAppWithItsOwnLimits() {
        NotificationTemplateEntity saved = templateService.save(draft("Study received", APP_TITLE, APP_MESSAGE, TemplateChannel.IN_APP));

        assertEquals(TemplateChannel.IN_APP, saved.getChannel());
        assertEquals(APP_TITLE, saved.getSubject());
        assertEquals(APP_MESSAGE, saved.getBody());

        // the email limits are much longer; the in-app ones are not
        String longTitle = "T".repeat(101);
        String longMessage = "M".repeat(301);

        List<String> problems = templateService.validate(draft("Too long", longTitle, longMessage, TemplateChannel.IN_APP));

        assertTrue(problems.stream().anyMatch(p -> p.contains("title is longer than 100")), problems.toString());
        assertTrue(problems.stream().anyMatch(p -> p.contains("message is longer than 300")), problems.toString());
        assertTrue(templateService.validate(draft("Fine as an email", longTitle.substring(0, 100), longMessage, TemplateChannel.EMAIL)).isEmpty(),
                "the same words are fine as an email");
    }

    @Test
    void anInAppTemplateRefusesPatientPlaceholdersTheSignInLinkHtmlUnknownPlaceholdersAndTooManyLines() {
        List<String> problems = templateService.validate(draft("Bad", "{{patientName}} {{link}} {{nope}} <i>x</i>", "1\n2\n3\n4\n5 {{patientId}}", TemplateChannel.IN_APP));

        assertTrue(problems.stream().anyMatch(p -> p.contains("{{patientName}}") && p.contains("patient information")), problems.toString());
        assertTrue(problems.stream().anyMatch(p -> p.contains("{{link}}") && p.contains("emails")), problems.toString());
        assertTrue(problems.stream().anyMatch(p -> p.contains("{{nope}}") && p.contains("not a known placeholder")), problems.toString());
        assertTrue(problems.stream().anyMatch(p -> p.contains("HTML")), problems.toString());
        assertTrue(problems.stream().anyMatch(p -> p.contains("at most 4 lines")), problems.toString());
        assertTrue(problems.stream().anyMatch(p -> p.contains("{{patientId}}")), problems.toString());

        assertThrows(AutomationValidationException.class, () -> templateService.save(draft("Bad", "{{patientName}}", "Fine", TemplateChannel.IN_APP)));
        assertEquals(0, templates.count());
    }

    @Test
    void aTemplatesChannelCannotBeChangedAndACopyKeepsItsChannelAndIsOff() {
        NotificationTemplateEntity saved = templateService.save(draft("Study received", APP_TITLE, APP_MESSAGE, TemplateChannel.IN_APP));

        List<String> problems = templateService.validate(new NotificationTemplateService.Draft(saved.getId(), "Study received", null, EMAIL_SUBJECT, EMAIL_BODY, true, TemplateChannel.EMAIL));

        assertTrue(problems.stream().anyMatch(p -> p.contains("channel cannot be changed")), problems.toString());

        NotificationTemplateEntity copy = templateService.duplicate(saved.getId());

        assertEquals(TemplateChannel.IN_APP, copy.getChannel());
        assertFalse(copy.isActive());
        assertEquals(APP_TITLE, copy.getSubject());
    }

    @Test
    void anInAppTemplateThatRulesUseIsMovedOnlyToAnotherInAppTemplate() {
        NotificationTemplateEntity used = inAppTemplate("Used", APP_TITLE, APP_MESSAGE);
        NotificationTemplateEntity otherInApp = inAppTemplate("Other in-app", "Other", "Other message.");
        NotificationTemplateEntity anEmail = emailTemplate("An email", EMAIL_SUBJECT, EMAIL_BODY);
        NotificationRuleEntity r = bothChannelsRule(anEmail, used);

        assertEquals(1, templateService.rulesUsing(used.getId()).size());

        AutomationValidationException refused = assertThrows(AutomationValidationException.class, () -> templateService.delete(used.getId(), null));
        assertTrue(refused.getMessage().contains("Study intake"), refused.getMessage());
        assertThrows(AutomationValidationException.class, () -> templateService.delete(used.getId(), anEmail.getId()), "an email template cannot take over an in-app slot");
        assertThrows(AutomationValidationException.class, () -> templateService.setActive(used.getId(), false), "and it cannot be switched off while a rule that is on uses it");

        templateService.delete(used.getId(), otherInApp.getId());

        NotificationRuleEntity moved = rules.findById(r.getId()).orElseThrow();

        assertEquals(otherInApp.getId(), moved.getInAppTemplateId());
        assertEquals(anEmail.getId(), moved.getTemplateId(), "the email side is untouched");
        assertTrue(templates.findById(used.getId()).isEmpty());
    }

    @Test
    void theInAppPreviewUsesSampleDataAndRefusesWhatANotificationCanNeverShow() {
        var preview = templateService.previewInApp("{{event}} at {{site}}", "Due {{deadline}} for {{patientName}}", NotificationTrigger.ORDER_CREATED);

        assertEquals("CD or download-links order created at Example Imaging Center", preview.subject());
        assertTrue(preview.body().startsWith("Due Oct 20, 2026"), preview.body());
        assertFalse(preview.body().contains("Sample Patient"), "a patient value is never filled in");
        assertTrue(preview.problems().stream().anyMatch(p -> p.contains("{{patientName}}")), preview.problems().toString());
    }

    // ------------------------------------------------------------ the rule editor's content

    @Test
    void aRuleKeepsItsContentForEachChannelThroughSaveEditAndDuplicate() {
        NotificationTemplateEntity email = emailTemplate("Email", EMAIL_SUBJECT, EMAIL_BODY);
        NotificationTemplateEntity inApp = inAppTemplate("In-app", APP_TITLE, APP_MESSAGE);

        Draft d = new Draft(null, "Both", "For tests", NotificationTrigger.ORDER_CREATED, false, List.of(), null, null, null, true, true, email.getId(),
                List.of(RecipientRef.user("bob")), null, List.of(), null, inApp.getId(), "Email words", null, "App title", "App message");

        NotificationRuleEntity saved = ruleService.save(d);

        assertEquals(inApp.getId(), saved.getInAppTemplateId());
        assertEquals("Email words", saved.getEmailSubjectOverride());
        assertNull(saved.getEmailBodyOverride());
        assertEquals("App title", saved.getInAppTitleOverride());
        assertEquals("App message", saved.getInAppMessageOverride());

        Draft reopened = ruleService.draftOf(saved.getId()).orElseThrow();

        assertEquals(inApp.getId(), reopened.inAppTemplateId());
        assertEquals("Email words", reopened.emailSubjectOverride());
        assertEquals("App title", reopened.inAppTitleOverride());

        NotificationRuleEntity copy = ruleService.duplicate(saved.getId());

        assertFalse(copy.isEnabled());
        assertEquals(inApp.getId(), copy.getInAppTemplateId());
        assertEquals("Email words", copy.getEmailSubjectOverride());
        assertEquals("App message", copy.getInAppMessageOverride());
        assertEquals(email.getId(), copy.getTemplateId());

        // turning a channel off drops that channel's content, never the other channel's
        Draft inAppOnly = new Draft(saved.getId(), "Both", "For tests", NotificationTrigger.ORDER_CREATED, false, List.of(), null, null, null, true, false, null,
                List.of(RecipientRef.user("bob")), null, List.of(), saved.getVersion(), inApp.getId(), "Email words", null, "App title", "App message");
        NotificationRuleEntity afterwards = ruleService.save(inAppOnly);

        assertNull(afterwards.getTemplateId());
        assertNull(afterwards.getEmailSubjectOverride());
        assertEquals("App title", afterwards.getInAppTitleOverride());
    }

    @Test
    void theRuleChecksEachChannelsContentBeforeItCanBeSwitchedOn() {
        NotificationTemplateEntity email = emailTemplate("Email", EMAIL_SUBJECT, EMAIL_BODY);
        NotificationTemplateEntity inApp = inAppTemplate("In-app", APP_TITLE, APP_MESSAGE);

        Draft wrongSlots = new Draft(null, "Wrong", null, NotificationTrigger.ORDER_CREATED, true, List.of(), null, null, null, true, true, inApp.getId(),
                List.of(RecipientRef.user("bob")), null, List.of(), null, email.getId(), null, null, null, null);
        List<String> problems = ruleService.validate(wrongSlots, true);

        assertTrue(problems.stream().anyMatch(p -> p.contains("is an in-app template")), problems.toString());
        assertTrue(problems.stream().anyMatch(p -> p.contains("is an email template")), problems.toString());

        Draft badWords = new Draft(null, "Bad words", null, NotificationTrigger.ORDER_CREATED, true, List.of(), null, null, null, true, true, email.getId(),
                List.of(RecipientRef.user("bob")), null, List.of(), null, null, "<b>x</b>", "Hello {{patientName}}", "{{nope}}", "x".repeat(301));
        List<String> wordProblems = ruleService.validate(badWords, true);

        assertTrue(wordProblems.stream().anyMatch(p -> p.contains("email subject") && p.contains("HTML")), wordProblems.toString());
        assertTrue(wordProblems.stream().anyMatch(p -> p.contains("email message") && p.contains("patient information")), wordProblems.toString());
        assertTrue(wordProblems.stream().anyMatch(p -> p.contains("notification title") && p.contains("not a known placeholder")), wordProblems.toString());
        assertTrue(wordProblems.stream().anyMatch(p -> p.contains("notification message") && p.contains("longer than 300")), wordProblems.toString());
    }

    @Test
    void anEmailRuleNeedsATemplateOrBothOfItsOwnWordsAndTheInAppContentIsOptional() {
        List<String> none = ruleService.validate(new Draft(null, "None", null, NotificationTrigger.ORDER_CREATED, true, List.of(), null, null, null, false, true, null,
                List.of(RecipientRef.user("bob")), null, List.of(), null, null, null, null, null, null), true);

        assertTrue(none.stream().anyMatch(p -> p.contains("Choose the email template")), none.toString());

        List<String> ownWords = ruleService.validate(new Draft(null, "Own", null, NotificationTrigger.ORDER_CREATED, true, List.of(), null, null, null, true, true, null,
                List.of(RecipientRef.user("bob")), null, List.of(), null, null, "Subject {{event}}", "Body {{site}}", null, null), true);

        assertTrue(ownWords.isEmpty(), ownWords.toString());
    }

    @Test
    void thePreviewBuildsTheTwoChannelsSeparatelyFromSampleData() {
        NotificationTemplateEntity email = emailTemplate("Email", EMAIL_SUBJECT, EMAIL_BODY);
        NotificationTemplateEntity inApp = inAppTemplate("In-app", APP_TITLE, APP_MESSAGE);

        ContentPreview p = ruleService.previewContent(new Draft(null, "Both", null, NotificationTrigger.ORDER_CREATED, false, List.of(), null, null, null, true, true,
                email.getId(), List.of(RecipientRef.user("bob")), null, List.of(), null, inApp.getId(), null, null, null, null));

        assertEquals(EMAIL_SUBJECT, p.emailSubject());
        assertEquals(EMAIL_BODY, p.emailBody());
        assertEquals(APP_TITLE, p.inAppTitle());
        assertEquals(APP_MESSAGE, p.inAppMessage());
        assertFalse(p.inAppIsDefault());

        ContentPreview emailOnly = ruleService.previewContent(new Draft(null, "Mail", null, NotificationTrigger.ORDER_CREATED, false, List.of(), null, null, null, true, true,
                email.getId(), List.of(RecipientRef.user("bob")), null, List.of(), null, null, null, null, null, null));

        assertTrue(emailOnly.inAppIsDefault(), "no in-app words: the notification keeps the event's own text");
        assertNull(emailOnly.inAppTitle());
    }
}
