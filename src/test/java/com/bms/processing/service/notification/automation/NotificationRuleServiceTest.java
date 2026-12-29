package com.bms.processing.service.notification.automation;

import com.bms.processing.config.AccessPolicy;
import com.bms.processing.entity.EmailOutboxEntity;
import com.bms.processing.entity.NotificationRuleEntity;
import com.bms.processing.entity.NotificationTemplateEntity;
import com.bms.processing.entity.SiteEntity;
import com.bms.processing.model.EmailOutboxStatus;
import com.bms.processing.repository.AppUserRepository;
import com.bms.processing.repository.AuditEventRepository;
import com.bms.processing.repository.EmailOutboxRepository;
import com.bms.processing.repository.NotificationRuleRepository;
import com.bms.processing.repository.NotificationTemplateRepository;
import com.bms.processing.repository.RecipientRefRepository;
import com.bms.processing.repository.SiteRepository;
import com.bms.processing.service.AuditEventService;
import com.bms.processing.service.CurrentUserService;
import com.bms.processing.service.notification.EmailOutboxService;
import com.bms.processing.service.notification.automation.NotificationRuleService.Draft;
import com.bms.processing.service.notification.automation.NotificationRuleService.Filter;
import com.bms.processing.support.MutableClock;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.test.context.support.WithAnonymousUser;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

import static com.bms.processing.service.notification.automation.AutomationFixtures.T0;
import static com.bms.processing.service.notification.automation.AutomationFixtures.generic;
import static com.bms.processing.service.notification.automation.AutomationFixtures.template;
import static com.bms.processing.service.notification.automation.AutomationFixtures.user;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Creating, editing, switching, duplicating and deleting automation rules: who may, what is checked before a rule can be switched on,
 * what switching it off or deleting it does to emails it already queued, and what the audit trail records. Driven through the real
 * method-security interceptors.
 */
@DataJpaTest(properties = "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({NotificationRuleService.class, AutomationRuleEngine.class, RuleRecipientResolver.class, EmailOutboxService.class, AuditEventService.class,
        CurrentUserService.class, AccessPolicy.class, NotificationRuleServiceTest.Config.class})
class NotificationRuleServiceTest {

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

    @Autowired NotificationRuleService service;
    @Autowired NotificationRuleRepository rules;
    @Autowired NotificationTemplateRepository templates;
    @Autowired RecipientRefRepository refs;
    @Autowired EmailOutboxRepository outbox;
    @Autowired AuditEventRepository audit;
    @Autowired SiteRepository sites;
    @Autowired AppUserRepository users;
    @Autowired JdbcTemplate jdbc;

    private NotificationTemplateEntity generic;

    @BeforeEach
    void setUp() {
        user(users, "alice", "USER", "PRISM", "alice@example.test");
        user(users, "bob", "USER", "BMS", "bob@example.test");
        user(users, "sysadmin", "SYSTEM_ADMIN", "", "sysadmin@example.test");

        SiteEntity site = new SiteEntity();
        site.setFacilityName("North Clinic");
        sites.save(site);

        generic = generic(templates);
    }

    @AfterEach
    void tearDown() {
        for (String table : new String[] {"email_outbox", "notification_rule_hit", "notification_recipient_ref", "notification_rule", "notification_recipient_group",
                "notification_template", "audit_event", "site", "app_user_directory"}) {
            jdbc.update("delete from " + table);
        }
    }

    private Draft draft(String name, NotificationTrigger trigger, RecipientRef... who) {
        return new Draft(null, name, "For tests", trigger, false, List.of(), null, null, null, true, false, null, List.of(who), null, List.of(), null);
    }

    private Draft with(Draft d, java.util.function.UnaryOperator<DraftBuilder> change) {
        return change.apply(new DraftBuilder(d)).build();
    }

    /** A small copy-with helper so each test says only what differs. */
    private static final class DraftBuilder {
        Draft d;

        DraftBuilder(Draft d) {
            this.d = d;
        }

        DraftBuilder enabled(boolean v) {
            d = new Draft(d.id(), d.name(), d.description(), d.trigger(), v, d.sites(), d.orderType(), d.vendor(), d.approachingHours(), d.inApp(), d.email(), d.templateId(),
                    d.recipients(), d.escalateAfterMinutes(), d.escalationRecipients(), d.expectedVersion());
            return this;
        }

        DraftBuilder channels(boolean inApp, boolean email, Long templateId) {
            d = new Draft(d.id(), d.name(), d.description(), d.trigger(), d.enabled(), d.sites(), d.orderType(), d.vendor(), d.approachingHours(), inApp, email, templateId,
                    d.recipients(), d.escalateAfterMinutes(), d.escalationRecipients(), d.expectedVersion());
            return this;
        }

        DraftBuilder filters(List<String> sites, String orderType, String vendor, Integer hours) {
            d = new Draft(d.id(), d.name(), d.description(), d.trigger(), d.enabled(), sites, orderType, vendor, hours, d.inApp(), d.email(), d.templateId(),
                    d.recipients(), d.escalateAfterMinutes(), d.escalationRecipients(), d.expectedVersion());
            return this;
        }

        DraftBuilder escalation(Integer minutes, RecipientRef... who) {
            d = new Draft(d.id(), d.name(), d.description(), d.trigger(), d.enabled(), d.sites(), d.orderType(), d.vendor(), d.approachingHours(), d.inApp(), d.email(), d.templateId(),
                    d.recipients(), minutes, List.of(who), d.expectedVersion());
            return this;
        }

        DraftBuilder version(Long v) {
            d = new Draft(d.id(), d.name(), d.description(), d.trigger(), d.enabled(), d.sites(), d.orderType(), d.vendor(), d.approachingHours(), d.inApp(), d.email(), d.templateId(),
                    d.recipients(), d.escalateAfterMinutes(), d.escalationRecipients(), v);
            return this;
        }

        DraftBuilder id(Long v) {
            d = new Draft(v, d.name(), d.description(), d.trigger(), d.enabled(), d.sites(), d.orderType(), d.vendor(), d.approachingHours(), d.inApp(), d.email(), d.templateId(),
                    d.recipients(), d.escalateAfterMinutes(), d.escalationRecipients(), d.expectedVersion());
            return this;
        }

        Draft build() {
            return d;
        }
    }

    private List<String> problems(Draft d, boolean forActivation) {
        return service.validate(d, forActivation);
    }

    private static boolean mentions(List<String> problems, String text) {
        return problems.stream().anyMatch(p -> p.contains(text));
    }

    // ------------------------------------------------------------ authorization

    @Test
    @WithMockUser(username = "boss", authorities = {ADMIN, PRISM})
    void anAdministratorInThePrismOrganizationMayManageRules() {
        NotificationRuleEntity saved = service.save(draft("Tell Alice", NotificationTrigger.CASE_COMPLETED, RecipientRef.user("alice")));

        assertTrue(saved.getId() != null);
        assertEquals(1, service.list(Filter.none()).size());
    }

    @Test
    @WithMockUser(username = "sys", authorities = {"ROLE_SYSTEM_ADMIN"})
    void aSystemAdministratorMayManageRules() {
        assertEquals(0, service.list(Filter.none()).size());
        service.save(draft("Tell Alice", NotificationTrigger.CASE_COMPLETED, RecipientRef.user("alice")));
        assertEquals(1, service.list(Filter.none()).size());
    }

    @Test
    @WithMockUser(username = "plain", authorities = {ADMIN})
    void anAdministratorOutsideThePrismOrganizationIsRefusedEvenOnReads() {
        refuseEverything();
    }

    @Test
    @WithMockUser(username = "u", authorities = {"ROLE_USER", PRISM})
    void anOrdinaryUserCannotEditOrganizationWideRules() {
        refuseEverything();
    }

    @Test
    @WithMockUser(username = "v", authorities = {"ROLE_VIEWER"})
    void aViewerCannotEditOrganizationWideRules() {
        refuseEverything();
    }

    @Test
    @WithAnonymousUser
    void anAnonymousCallerIsRefused() {
        refuseEverything();
    }

    private void refuseEverything() {
        Draft d = draft("x", NotificationTrigger.CASE_COMPLETED, RecipientRef.user("alice"));

        assertThrows(AccessDeniedException.class, () -> service.list(Filter.none()));
        assertThrows(AccessDeniedException.class, () -> service.get(1L));
        assertThrows(AccessDeniedException.class, () -> service.draftOf(1L));
        assertThrows(AccessDeniedException.class, () -> service.validate(d, false));
        assertThrows(AccessDeniedException.class, () -> service.preview(d));
        assertThrows(AccessDeniedException.class, () -> service.save(d));
        assertThrows(AccessDeniedException.class, () -> service.setEnabled(1L, true));
        assertThrows(AccessDeniedException.class, () -> service.duplicate(1L));
        assertThrows(AccessDeniedException.class, () -> service.delete(1L));
        assertThrows(AccessDeniedException.class, () -> service.history(1L, 5));
        assertThrows(AccessDeniedException.class, () -> service.delivery(1L));
        assertThrows(AccessDeniedException.class, () -> service.emails(1L, 5));
        assertThrows(AccessDeniedException.class, () -> service.sites());
        assertEquals(0, rules.count(), "nothing was written");
    }

    // ------------------------------------------------------------ the life of a rule

    @Test
    @WithMockUser(username = "boss", authorities = {ADMIN, PRISM})
    void aRuleIsCreatedEditedSwitchedOnAndOffAndDeletedAndEveryStepIsAudited() {
        NotificationRuleEntity created = service.save(draft("Order ready", NotificationTrigger.ORDER_READY_FOR_BMS, RecipientRef.group("BMS")));
        assertFalse(created.isEnabled(), "a new rule is off until someone switches it on");
        assertEquals("boss", created.getCreatedBy());

        NotificationRuleEntity edited = service.save(with(service.draftOf(created.getId()).orElseThrow(), b -> b.filters(List.of("North Clinic"), "CD", null, null)));
        assertEquals("North Clinic", edited.getSiteNames());
        assertEquals("CD", edited.getOrderType());

        assertTrue(service.setEnabled(created.getId(), true).isEnabled());
        assertFalse(service.setEnabled(created.getId(), false).isEnabled());

        service.delete(created.getId());
        assertEquals(0, rules.count());
        assertEquals(0, refs.count(), "its recipients went with it");

        List<String> messages = audit.findAll().stream().map(e -> e.getMessage()).toList();
        assertEquals(5, messages.size(), messages.toString());
        assertTrue(audit.findAll().stream().allMatch(e -> "NOTIFICATION_RULE_CHANGED".equals(e.getEventType()) && e.getCaseRecordId() == null));
        assertTrue(messages.stream().noneMatch(m -> m.contains("@")), "no address in the audit trail");
    }

    @Test
    @WithMockUser(username = "boss", authorities = {ADMIN, PRISM})
    void aHalfFinishedRuleCanBeSavedOffButNotSwitchedOnUntilItIsComplete() {
        NotificationRuleEntity half = service.save(draft("Draft", NotificationTrigger.CASE_COMPLETED));

        AutomationValidationException refused = assertThrows(AutomationValidationException.class, () -> service.setEnabled(half.getId(), true));
        assertTrue(mentions(refused.problems(), "Choose who receives it"), refused.problems().toString());
        assertFalse(rules.findById(half.getId()).orElseThrow().isEnabled());

        assertThrows(AutomationValidationException.class, () -> service.save(with(draft("Draft", NotificationTrigger.CASE_COMPLETED), b -> b.enabled(true).id(half.getId()))),
                "saving it switched on is held to the same standard");
    }

    @Test
    @WithMockUser(username = "boss", authorities = {ADMIN, PRISM})
    void aCopyIsCreatedSwitchedOffWithAnUniqueNameAndTheSameRecipients() {
        NotificationRuleEntity original = service.save(with(draft("Original", NotificationTrigger.CASE_COMPLETED, RecipientRef.user("alice")), b -> b.enabled(true)));

        NotificationRuleEntity copy = service.duplicate(original.getId());
        NotificationRuleEntity second = service.duplicate(original.getId());

        assertEquals("Copy of Original", copy.getName());
        assertEquals("Copy 2 of Original", second.getName());
        assertFalse(copy.isEnabled(), "nothing starts sending until someone has read the copy");
        assertEquals(service.get(original.getId()).orElseThrow().recipients(), service.get(copy.getId()).orElseThrow().recipients());
        assertTrue(rules.findById(original.getId()).orElseThrow().isEnabled(), "the original is untouched");
    }

    @Test
    @WithMockUser(username = "boss", authorities = {ADMIN, PRISM})
    void switchingARuleOffOrDeletingItCancelsItsUnsentEmailsAndOnlyThose() {
        NotificationRuleEntity r = service.save(with(draft("Mail", NotificationTrigger.ORDER_CREATED, RecipientRef.user("alice")),
                b -> b.enabled(true).channels(true, true, generic.getId())));
        NotificationRuleEntity other = service.save(with(draft("Other", NotificationTrigger.ORDER_CREATED, RecipientRef.user("alice")),
                b -> b.enabled(true).channels(true, true, generic.getId())));

        Long waiting = mail(r.getId(), EmailOutboxStatus.PENDING);
        Long sending = mail(r.getId(), EmailOutboxStatus.SENDING);
        Long sent = mail(r.getId(), EmailOutboxStatus.SENT);
        Long othersMail = mail(other.getId(), EmailOutboxStatus.PENDING);

        service.setEnabled(r.getId(), false);

        assertEquals(EmailOutboxStatus.DISCARDED, outbox.findById(waiting).orElseThrow().getStatus());
        assertEquals(EmailOutboxStatus.SENDING, outbox.findById(sending).orElseThrow().getStatus(), "one being sent right now is left alone");
        assertEquals(EmailOutboxStatus.SENT, outbox.findById(sent).orElseThrow().getStatus(), "history is kept");
        assertEquals(EmailOutboxStatus.PENDING, outbox.findById(othersMail).orElseThrow().getStatus(), "another rule's email is not touched");

        Long again = mail(other.getId(), EmailOutboxStatus.PENDING);
        service.delete(other.getId());

        assertEquals(EmailOutboxStatus.DISCARDED, outbox.findById(again).orElseThrow().getStatus());
        assertEquals(EmailOutboxStatus.DISCARDED, outbox.findById(othersMail).orElseThrow().getStatus());
    }

    @Test
    @WithMockUser(username = "boss", authorities = {ADMIN, PRISM})
    void savingAnEnabledRuleAsOffFromTheEditorCancelsItsUnsentEmailsJustLikeTheSwitch() {
        NotificationRuleEntity r = service.save(with(draft("Edited off", NotificationTrigger.ORDER_CREATED, RecipientRef.user("alice")),
                b -> b.enabled(true).channels(true, true, generic.getId())));

        Long waiting = mail(r.getId(), EmailOutboxStatus.PENDING);
        Long sent = mail(r.getId(), EmailOutboxStatus.SENT);

        // the editor saves the whole rule; leaving "switch on" unticked turns it off
        service.save(with(service.draftOf(r.getId()).orElseThrow(), b -> b.enabled(false)));

        assertFalse(rules.findById(r.getId()).orElseThrow().isEnabled());
        assertEquals(EmailOutboxStatus.DISCARDED, outbox.findById(waiting).orElseThrow().getStatus(), "an off rule must not send what it had queued");
        assertEquals(EmailOutboxStatus.SENT, outbox.findById(sent).orElseThrow().getStatus());
    }

    @Test
    @WithMockUser(username = "boss", authorities = {ADMIN, PRISM})
    void editingARuleThatSomeoneElseChangedIsRefusedInsteadOfOverwritingTheirWork() {
        NotificationRuleEntity r = service.save(draft("Shared", NotificationTrigger.CASE_COMPLETED, RecipientRef.user("alice")));
        Draft mine = service.draftOf(r.getId()).orElseThrow();

        service.save(with(mine, b -> b.filters(List.of("North Clinic"), null, null, null))); // someone else saves first

        assertThrows(OptimisticLockingFailureException.class, () -> service.save(with(mine, b -> b.channels(true, false, null))));
        assertEquals("North Clinic", rules.findById(r.getId()).orElseThrow().getSiteNames());
    }

    private Long mail(Long ruleId, EmailOutboxStatus status) {
        EmailOutboxEntity e = new EmailOutboxEntity();
        e.setToAddresses("alice@example.test");
        e.setSubject("Prism: test");
        e.setBody("Generic");
        e.setStatus(status);
        e.setNextAttemptAt(T0);
        e.setCreatedAt(T0);
        e.setRuleId(ruleId);

        return outbox.save(e).getId();
    }

    // ------------------------------------------------------------ validation

    @Test
    @WithMockUser(username = "boss", authorities = {ADMIN, PRISM})
    void nameTriggerAndUniquenessAreChecked() {
        assertTrue(mentions(problems(draft(" ", NotificationTrigger.CASE_COMPLETED), false), "name"));
        assertTrue(mentions(problems(draft("x".repeat(101), NotificationTrigger.CASE_COMPLETED), false), "longer than"));
        assertTrue(mentions(problems(draft("No trigger", null), false), "what causes"));

        service.save(draft("Unique", NotificationTrigger.CASE_COMPLETED));

        assertTrue(mentions(problems(draft("UNIQUE", NotificationTrigger.CASE_COMPLETED), false), "already called"), "case-insensitive");
    }

    @Test
    @WithMockUser(username = "boss", authorities = {ADMIN, PRISM})
    void filtersThatDoNotFitTheEventAreRefusedSoNoOptionIsDecoration() {
        Draft completed = draft("c", NotificationTrigger.CASE_COMPLETED, RecipientRef.user("alice"));

        assertTrue(mentions(problems(with(completed, b -> b.filters(List.of(), "CD", null, null)), false), "order type"));
        assertTrue(mentions(problems(with(completed, b -> b.filters(List.of(), null, "IMEKA", null)), false), "vendor"));
        assertTrue(mentions(problems(with(completed, b -> b.filters(List.of(), null, null, 6)), false), "warning time"));
        assertTrue(problems(with(completed, b -> b.filters(List.of("North Clinic"), null, null, null)), false).isEmpty(), "sites fit every case event");

        Draft order = draft("o", NotificationTrigger.ORDER_CREATED, RecipientRef.user("alice"));

        assertTrue(mentions(problems(with(order, b -> b.filters(List.of(), "DVD", null, null)), false), "CD or Links"));
        assertTrue(problems(with(order, b -> b.filters(List.of(), "links", null, null)), false).isEmpty());

        Draft vendor = draft("v", NotificationTrigger.THIRD_PARTY_FAILURE, RecipientRef.user("alice"));

        assertTrue(mentions(problems(with(vendor, b -> b.filters(List.of(), null, "ACME", null)), false), "vendor must be"));

        assertTrue(mentions(problems(with(completed, b -> b.filters(List.of("Not A Site"), null, null, null)), false), "not a known site"));

        Draft near = draft("n", NotificationTrigger.SLA_APPROACHING, RecipientRef.user("alice"));

        assertTrue(mentions(problems(with(near, b -> b.filters(List.of(), null, null, 30)), false), "between 1 and 29"));
        assertTrue(mentions(problems(near, true), "how many operating hours"), "a warning needs its time before it can be switched on");
        assertFalse(mentions(problems(with(near, b -> b.filters(List.of(), null, null, 6)), true), "operating hours"));
    }

    @Test
    @WithMockUser(username = "boss", authorities = {ADMIN, PRISM})
    void activationNeedsRecipientsAChannelAndAReachableAudience() {
        Draft nobody = draft("n", NotificationTrigger.CASE_COMPLETED);

        assertTrue(mentions(problems(nobody, true), "Choose who receives it"));
        assertTrue(problems(nobody, false).isEmpty(), "but a draft may be saved");

        Draft noChannel = with(draft("c", NotificationTrigger.CASE_COMPLETED, RecipientRef.user("alice")), b -> b.channels(false, false, null));
        assertTrue(mentions(problems(noChannel, true), "how to deliver"));

        Draft unknownPerson = draft("u", NotificationTrigger.CASE_COMPLETED, RecipientRef.user("nobody-like-this"));
        assertTrue(mentions(problems(unknownPerson, false), "not a known, active user"));

        Draft badRole = draft("r", NotificationTrigger.CASE_COMPLETED, RecipientRef.role("SYSTEM_ADMIN"));
        assertTrue(mentions(problems(badRole, false), "not one of Admin, User or Viewer"));

        Draft badAddress = draft("a", NotificationTrigger.CASE_COMPLETED, RecipientRef.external("not-an-address"));
        assertTrue(mentions(problems(badAddress, false), "valid email address"));

        Draft emptyGroup = draft("g", NotificationTrigger.CASE_COMPLETED, RecipientRef.group("NOBODYS"));
        assertTrue(mentions(problems(emptyGroup, true), "No active person in the group NOBODYS"), "an empty audience is an error, not a silent skip");
    }

    @Test
    @WithMockUser(username = "boss", authorities = {ADMIN, PRISM})
    void anOutsideRecipientNeedsEmailAndNeverAPatientTemplate() {
        Draft outside = with(draft("o", NotificationTrigger.CASE_COMPLETED, RecipientRef.external("partner@example.test")), b -> b.channels(true, false, null));

        assertTrue(mentions(problems(outside, true), "only be reached by email"));

        NotificationTemplateEntity patientData = template(templates, "Has patient id", "Prism: {{event}}", "Patient {{patientId}} at {{site}}", true);
        Draft withPatientTemplate = with(outside, b -> b.channels(false, true, patientData.getId()));

        assertTrue(mentions(problems(withPatientTemplate, true), "patient information"), problems(withPatientTemplate, true).toString());
        Draft outsideOrder = with(draft("oo", NotificationTrigger.ORDER_CREATED, RecipientRef.external("partner@example.test")), b -> b.channels(false, true, generic.getId()));
        assertTrue(problems(outsideOrder, true).isEmpty(), "the generic template is fine for outside readers: " + problems(outsideOrder, true));
    }

    @Test
    @WithMockUser(username = "boss", authorities = {ADMIN, PRISM})
    void anEmailRuleNeedsAnActiveTemplateWhosePlaceholdersHaveValuesForTheEvent() {
        Draft mail = with(draft("m", NotificationTrigger.CASE_COMPLETED, RecipientRef.user("alice")), b -> b.channels(true, true, null));

        assertTrue(mentions(problems(mail, true), "Choose the email template"));
        assertTrue(problems(mail, false).isEmpty());

        NotificationTemplateEntity off = template(templates, "Off", "Prism: {{event}}", "Body {{site}}", false);
        assertTrue(mentions(problems(with(mail, b -> b.channels(true, true, off.getId())), true), "switched off"));

        // the generic template mentions {{orderType}} and {{deadline}}, which a case-completed event does not have
        List<String> blank = problems(with(mail, b -> b.channels(true, true, generic.getId())), true);
        assertTrue(mentions(blank, "{{orderType}}") && mentions(blank, "{{deadline}}"), blank.toString());

        Draft order = with(draft("o", NotificationTrigger.ORDER_CREATED, RecipientRef.user("alice")), b -> b.channels(true, true, generic.getId()));
        assertTrue(problems(order, true).isEmpty(), "the same template is fine for an order event, which has those values");

        assertTrue(mentions(problems(with(mail, b -> b.channels(true, true, 99999L)), false), "no longer exists"));
    }

    @Test
    @WithMockUser(username = "boss", authorities = {ADMIN, PRISM})
    void anEscalationNeedsAWaitRecipientsAndTheAppChannel() {
        Draft base = draft("e", NotificationTrigger.CASE_COMPLETED, RecipientRef.user("alice"));

        assertTrue(mentions(problems(with(base, b -> b.escalation(1, RecipientRef.user("bob"))), false), "between 5 minutes and 7 days"));
        assertTrue(mentions(problems(with(base, b -> b.escalation(20000, RecipientRef.user("bob"))), false), "between 5 minutes and 7 days"));
        assertTrue(mentions(problems(with(base, b -> b.escalation(30)), false), "Choose who to escalate to"));
        assertTrue(mentions(problems(with(base, b -> b.channels(false, true, generic.getId()).escalation(30, RecipientRef.user("bob"))), false), "app channel"));
        assertTrue(mentions(problems(with(base, b -> b.escalation(null, RecipientRef.user("bob"))), true), "after how many minutes"));
        assertTrue(problems(with(base, b -> b.escalation(30, RecipientRef.user("bob"))), true).isEmpty());
    }

    @Test
    @WithMockUser(username = "boss", authorities = {ADMIN, PRISM})
    void switchingOnReChecksTheRuleSoATemplateSwitchedOffLaterBlocksIt() {
        NotificationRuleEntity r = service.save(with(draft("Mail", NotificationTrigger.ORDER_CREATED, RecipientRef.user("alice")),
                b -> b.channels(true, true, generic.getId())));

        generic.setActive(false);
        templates.save(generic);

        AutomationValidationException refused = assertThrows(AutomationValidationException.class, () -> service.setEnabled(r.getId(), true));
        assertTrue(mentions(refused.problems(), "switched off"));
    }

    // ------------------------------------------------------------ reading

    @Test
    @WithMockUser(username = "boss", authorities = {ADMIN, PRISM})
    void thePreviewNamesWhoIsToldDescribesCaseDependentKindsAndFlagsWhatCannotBeResolved() {
        NotificationRuleService.Preview p = service.preview(draft("p", NotificationTrigger.CASE_COMPLETED, RecipientRef.user("alice"), RecipientRef.group("BMS"),
                RecipientRef.RESPONSIBLE_ORGANIZATION, RecipientRef.CASE_OPERATOR, RecipientRef.role("VIEWER"), RecipientRef.external("partner@example.test")));

        assertEquals(2, p.people(), "alice and bob (BMS group)");
        assertEquals(1, p.outside());
        assertTrue(p.lines().stream().anyMatch(l -> l.people().contains("Alice Example")));
        assertTrue(p.lines().stream().anyMatch(l -> l.text().contains("Whichever organization is responsible")));
        assertTrue(p.lines().stream().anyMatch(l -> l.text().contains("operator assigned")));
        assertTrue(mentions(p.problems(), "No active person with the role VIEWER"), p.problems().toString());
    }

    @Test
    @WithMockUser(username = "boss", authorities = {ADMIN, PRISM})
    void theListSearchesAndFiltersByEventStatusAndEmail() {
        service.save(with(draft("Order alert", NotificationTrigger.ORDER_CREATED, RecipientRef.user("alice")), b -> b.enabled(true)));
        service.save(with(draft("Mail on complete", NotificationTrigger.CASE_COMPLETED, RecipientRef.user("alice")), b -> b.channels(true, true, null)));

        assertEquals(2, service.list(Filter.none()).size());
        assertEquals(1, service.list(new Filter("order", null, null, null)).size());
        assertEquals(1, service.list(new Filter("completed", null, null, null)).size(), "the event name is searched too");
        assertEquals(1, service.list(new Filter(null, NotificationTrigger.CASE_COMPLETED, null, null)).size());
        assertEquals(1, service.list(new Filter(null, null, true, null)).size());
        assertEquals(1, service.list(new Filter(null, null, null, true)).size());
        assertEquals(0, service.list(new Filter("nothing like this", null, null, null)).size());
        assertEquals(List.of("North Clinic"), service.sites());
    }
}
