package com.bms.processing.service.notification.automation;

import com.bms.processing.entity.CaseAssignmentEntity;
import com.bms.processing.entity.CaseRecordEntity;
import com.bms.processing.entity.EmailOutboxEntity;
import com.bms.processing.entity.NotificationEntity;
import com.bms.processing.entity.NotificationPreferenceEntity;
import com.bms.processing.entity.NotificationRuleEntity;
import com.bms.processing.entity.NotificationTemplateEntity;
import com.bms.processing.entity.RuleHitEntity;
import com.bms.processing.entity.SiteContactEntity;
import com.bms.processing.entity.SiteEntity;
import com.bms.processing.model.EmailOutboxStatus;
import com.bms.processing.model.NotificationCategory;
import com.bms.processing.model.NotificationSeverity;
import com.bms.processing.model.OwningTeam;
import com.bms.processing.model.PatientStatus;
import com.bms.processing.repository.AppUserRepository;
import com.bms.processing.repository.CaseAssignmentRepository;
import com.bms.processing.repository.CaseRecordRepository;
import com.bms.processing.repository.EmailOutboxRepository;
import com.bms.processing.repository.NotificationPreferenceRepository;
import com.bms.processing.repository.NotificationRepository;
import com.bms.processing.repository.NotificationRuleRepository;
import com.bms.processing.repository.NotificationTemplateRepository;
import com.bms.processing.repository.RecipientGroupRepository;
import com.bms.processing.repository.RecipientRefRepository;
import com.bms.processing.repository.RuleHitRepository;
import com.bms.processing.repository.SiteContactRepository;
import com.bms.processing.repository.SiteRepository;
import com.bms.processing.repository.UserNotificationRepository;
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
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static com.bms.processing.service.notification.automation.AutomationFixtures.T0;
import static com.bms.processing.service.notification.automation.AutomationFixtures.generic;
import static com.bms.processing.service.notification.automation.AutomationFixtures.group;
import static com.bms.processing.service.notification.automation.AutomationFixtures.rule;
import static com.bms.processing.service.notification.automation.AutomationFixtures.user;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The rule engine inside the real publisher: one event is one notification however many rules subscribe to it; people are worked out
 * when the event happens; nobody receives two emails for it; a repeated event, a restart or a second job instance sends nothing twice; and
 * what is sent carries no patient information.
 */
@DataJpaTest(properties = "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({AutomationRuleEngine.class, RuleRecipientResolver.class, NotificationPublisher.class, EmailOutboxService.class, NotificationBroadcaster.class,
        AutomationEngineTest.Config.class})
class AutomationEngineTest {

    @TestConfiguration
    static class Config {
        @Bean
        MutableClock clock() {
            return new MutableClock(T0);
        }
    }

    @Autowired NotificationPublisher publisher;
    @Autowired AutomationRuleEngine engine;
    @Autowired NotificationRepository notifications;
    @Autowired UserNotificationRepository userNotifications;
    @Autowired NotificationRuleRepository rules;
    @Autowired RecipientRefRepository refs;
    @Autowired RecipientGroupRepository groups;
    @Autowired NotificationTemplateRepository templates;
    @Autowired RuleHitRepository hits;
    @Autowired EmailOutboxRepository outbox;
    @Autowired NotificationPreferenceRepository preferences;
    @Autowired CaseRecordRepository cases;
    @Autowired CaseAssignmentRepository assignments;
    @Autowired SiteRepository sites;
    @Autowired SiteContactRepository siteContacts;
    @Autowired AppUserRepository users;
    @Autowired JdbcTemplate jdbc;

    @BeforeEach
    void setUp() {
        user(users, "alice", "USER", "PRISM", "alice@example.test");
        user(users, "bob", "USER", "BMS", "bob@example.test");
        user(users, "carol", "ADMIN,USER", "PRISM", "carol@example.test");
        user(users, "sysadmin", "SYSTEM_ADMIN", "", "sysadmin@example.test");
        user(users, "noemail", "USER", "PRISM", null);
    }

    @AfterEach
    void tearDown() {
        for (String table : new String[] {"email_delivery_attempt", "email_outbox", "notification_rule_hit", "user_notification", "notification", "notification_recipient_ref",
                "notification_rule", "notification_recipient_group", "notification_template", "notification_preference", "case_assignment", "site_contact",
                "site", "app_user_directory", "case_record"}) {
            jdbc.update("delete from " + table);
        }
    }

    private NotificationRequest completed(String key) {
        return NotificationRequest.of(NotificationCategory.CASE_COMPLETED, NotificationSeverity.INFO, key).withText("A case was completed", "Open the dashboard.")
                .withCase(null, "North Clinic", null);
    }

    private NotificationRuleEntity emailRule(String name, NotificationTrigger trigger, NotificationTemplateEntity template, RecipientRef... who) {
        NotificationRuleEntity r = rule(rules, refs, name, trigger, who);
        r.setDeliverEmail(true);
        r.setTemplateId(template.getId());

        return rules.save(r);
    }

    private List<String> recipients(Long notificationId) {
        return userNotifications.findByNotificationId(notificationId).stream().map(r -> r.getRecipientUserId()).sorted().toList();
    }

    private List<String> emailedTo() {
        return outbox.findAll().stream().map(EmailOutboxEntity::getToAddresses).sorted().toList();
    }

    // ------------------------------------------------------------ in the app

    @Test
    void aMatchingRuleTellsItsPeopleInTheAppAndLeavesARecordOfWhenItActed() {
        NotificationRuleEntity r = rule(rules, refs, "Tell Alice", NotificationTrigger.CASE_COMPLETED, RecipientRef.user("alice"));
        long versionBefore = rules.findById(r.getId()).orElseThrow().getVersion();

        Long id = publisher.publish(completed("k1")).orElseThrow();

        assertEquals(versionBefore, rules.findById(r.getId()).orElseThrow().getVersion(), "firing must not change the rule, or an editor saving at that moment would be refused");

        assertEquals(List.of("alice"), recipients(id));

        RuleHitEntity hit = hits.findAll().get(0);
        assertEquals(r.getId(), hit.getRuleId());
        assertEquals(id, hit.getNotificationId());
        assertEquals(T0, hit.getMatchedAt());
        assertEquals(0, hit.getUnreachedCount());
        assertEquals(T0, rules.findById(r.getId()).orElseThrow().getLastTriggeredAt(), "the rule list can show when it last fired");
    }

    @Test
    void anEventNoRuleSubscribesToCreatesNothingAndADisabledRuleDoesNothing() {
        assertTrue(publisher.publish(completed("none")).isEmpty(), "a rule-only event has no audience of its own");

        NotificationRuleEntity r = rule(rules, refs, "Off", NotificationTrigger.CASE_COMPLETED, RecipientRef.user("alice"));
        r.setEnabled(false);
        rules.save(r);

        assertTrue(publisher.publish(completed("off")).isEmpty());
        assertEquals(0, notifications.count());
        assertEquals(0, hits.count());
    }

    @Test
    void aRuleForAnotherEventDoesNotFire() {
        rule(rules, refs, "Processed only", NotificationTrigger.CASE_PROCESSED, RecipientRef.user("alice"));

        assertTrue(publisher.publish(completed("other")).isEmpty());
    }

    @Test
    void theSiteFilterMatchesTheCaseOfTheNameAndNothingElse() {
        NotificationRuleEntity r = rule(rules, refs, "North only", NotificationTrigger.CASE_COMPLETED, RecipientRef.user("alice"));
        r.setSiteNames("north clinic|Somewhere Else");
        rules.save(r);

        assertTrue(publisher.publish(completed("k-north")).isPresent(), "case-insensitive, any of the listed sites");
        assertTrue(publisher.publish(completed("k-south").withCase(null, "South Clinic", null)).isEmpty());
        assertTrue(publisher.publish(completed("k-none").withCase(null, null, null)).isEmpty(), "an event without a site never matches a site-limited rule");
    }

    @Test
    void theOrderTypeVendorAndWarningTimeFiltersMatchTheFactsOfTheEvent() {
        // these events also have built-in audiences, so the rule's own person is one the built-in routes do not reach
        NotificationRuleEntity cd = rule(rules, refs, "CD orders", NotificationTrigger.ORDER_CREATED, RecipientRef.user("bob"));
        cd.setOrderType("CD");
        rules.save(cd);

        NotificationRequest order = NotificationRequest.of(NotificationCategory.ORDER_CREATED, NotificationSeverity.CRITICAL, "o1");

        Long links = publisher.publish(order.withAttribute(NotificationRequest.ORDER_TYPE, "LINKS")).orElseThrow();
        assertFalse(recipients(links).contains("bob"), "a links order is not a CD order");
        Long disc = publisher.publish(order.withDedupeKey("o2").withAttribute(NotificationRequest.ORDER_TYPE, "CD")).orElseThrow();
        assertTrue(recipients(disc).contains("bob"));

        user(users, "viewer1", "VIEWER", "", "viewer1@example.test");
        NotificationRuleEntity ima = rule(rules, refs, "IMEKA", NotificationTrigger.THIRD_PARTY_FAILURE, RecipientRef.user("viewer1"));
        ima.setVendor("IMEKA");
        rules.save(ima);

        NotificationRequest vendor = NotificationRequest.of(NotificationCategory.THIRD_PARTY_FAILURE, NotificationSeverity.CRITICAL, "v1");

        Long duramap = publisher.publish(vendor.withAttribute(NotificationRequest.VENDOR, "DURAMAP")).orElseThrow();
        assertFalse(recipients(duramap).contains("viewer1"));
        Long imeka = publisher.publish(vendor.withDedupeKey("v2").withAttribute(NotificationRequest.VENDOR, "IMEKA")).orElseThrow();
        assertTrue(recipients(imeka).contains("viewer1"));

        NotificationRuleEntity near = rule(rules, refs, "6h", NotificationTrigger.SLA_APPROACHING, RecipientRef.user("alice"));
        near.setApproachingHours(6);
        rules.save(near);

        NotificationRequest approaching = NotificationRequest.of(NotificationCategory.TURNAROUND_APPROACHING, NotificationSeverity.HIGH, "a1");

        assertTrue(publisher.publish(approaching.withAttribute(NotificationRequest.THRESHOLD_HOURS, "12")).isEmpty(), "another rule's warning time");
        assertTrue(publisher.publish(approaching.withDedupeKey("a2").withAttribute(NotificationRequest.THRESHOLD_HOURS, "6")).isPresent());
    }

    @Test
    void thePersonWhoCausedTheEventIsNotToldAboutTheirOwnAction() {
        rule(rules, refs, "Everyone in Prism", NotificationTrigger.CASE_COMPLETED, RecipientRef.group("PRISM"));

        Long id = publisher.publish(completed("self").withActor("alice")).orElseThrow();

        assertEquals(List.of("carol", "noemail"), recipients(id));
    }

    @Test
    void anAccountThatCannotSeePatientWorkIsNeverToldAboutCasesEvenIfNamed() {
        rule(rules, refs, "Named", NotificationTrigger.CASE_COMPLETED, RecipientRef.user("sysadmin"), RecipientRef.user("alice"));

        Long id = publisher.publish(completed("sys")).orElseThrow();

        assertEquals(List.of("alice"), recipients(id));
        assertEquals(1, hits.findAll().get(0).getUnreachedCount(), "and the rule's history says someone could not be reached");
    }

    // ------------------------------------------------------------ dynamic and group recipients

    @Test
    void theResponsibleOrganizationIsWorkedOutFromTheCaseWhenTheEventHappensNotWhenTheRuleWasSaved() {
        rule(rules, refs, "Whoever owns it", NotificationTrigger.CASE_COMPLETED, RecipientRef.RESPONSIBLE_ORGANIZATION);

        CaseRecordEntity processing = cases.save(withStatus("RO1", PatientStatus.PROCESSING));
        CaseRecordEntity processed = cases.save(withStatus("RO2", PatientStatus.PROCESSED));

        Long prism = publisher.publish(completed("own1").withCase(processing.getId(), "North Clinic", null)).orElseThrow();
        Long bms = publisher.publish(completed("own2").withCase(processed.getId(), "North Clinic", null)).orElseThrow();

        assertEquals(List.of("alice", "carol", "noemail"), recipients(prism), "Prism owns a case in processing");
        assertEquals(List.of("bob"), recipients(bms), "BMS owns a processed case");
    }

    @Test
    void theCaseOperatorIsOnlyTheAssignedPersonOfTheTeamThatOwnsTheCaseNow() {
        rule(rules, refs, "Operator", NotificationTrigger.CASE_COMPLETED, RecipientRef.CASE_OPERATOR);

        CaseRecordEntity mine = cases.save(withStatus("OP1", PatientStatus.PROCESSING));
        CaseRecordEntity handedOver = cases.save(withStatus("OP2", PatientStatus.PROCESSED));
        assign(mine.getId(), "alice", OwningTeam.PRISM);
        assign(handedOver.getId(), "alice", OwningTeam.PRISM); // Prism's assignment on a case BMS owns now: not the operator

        Long one = publisher.publish(completed("op1").withCase(mine.getId(), "North Clinic", null)).orElseThrow();
        assertEquals(List.of("alice"), recipients(one));

        assertTrue(publisher.publish(completed("op2").withCase(handedOver.getId(), "North Clinic", null)).isPresent(), "the rule matched");
        assertEquals(List.of(), recipients(notifications.findAll().stream().filter(n -> "op2".equals(n.getDedupeKey())).findFirst().orElseThrow().getId()));
        assertEquals(1, hits.findAll().stream().filter(h -> h.getUnreachedCount() == 1).count(), "nobody to tell is recorded, not skipped quietly");
    }

    @Test
    void aSavedGroupIsExpandedAndSomeoneInTwoPlacesIsToldOnce() {
        group(groups, refs, "Leads", true, RecipientRef.user("alice"), RecipientRef.role("ADMIN"));
        Long leads = groups.findAll().get(0).getId();

        rule(rules, refs, "Group and person", NotificationTrigger.CASE_COMPLETED, RecipientRef.savedGroup(leads), RecipientRef.user("alice"), RecipientRef.group("PRISM"));

        Long id = publisher.publish(completed("g1")).orElseThrow();

        assertEquals(List.of("alice", "carol", "noemail"), recipients(id), "alice is named three ways and appears once");
    }

    @Test
    void aSwitchedOffOrMissingGroupAndAnEmptyRoleAreReportedAsUnreachedNeverIgnoredQuietly() {
        group(groups, refs, "Paused", false, RecipientRef.user("alice"));
        Long paused = groups.findAll().get(0).getId();

        rule(rules, refs, "Broken", NotificationTrigger.CASE_COMPLETED, RecipientRef.savedGroup(paused), RecipientRef.savedGroup(99999L),
                RecipientRef.group("NOBODYS"), RecipientRef.user("carol"));

        Long id = publisher.publish(completed("broken")).orElseThrow();

        assertEquals(List.of("carol"), recipients(id));
        assertEquals(3, hits.findAll().get(0).getUnreachedCount());
    }

    // ------------------------------------------------------------ email

    @Test
    void anEmailRuleQueuesOneEmailPerPersonWithTheTemplateFilledFromTheEventAndRecordsTheRule() {
        NotificationTemplateEntity template = generic(templates);
        NotificationRuleEntity r = emailRule("Mail", NotificationTrigger.ORDER_CREATED, template, RecipientRef.user("alice"), RecipientRef.user("bob"));
        r.setDeliverInApp(false);
        rules.save(r);

        long due = T0.plusSeconds(86_400).getEpochSecond();
        Long id = publisher.publish(NotificationRequest.of(NotificationCategory.ORDER_CREATED, NotificationSeverity.CRITICAL, "mail1")
                .withCase(null, "North Clinic", null).withAttribute(NotificationRequest.ORDER_TYPE, "LINKS").withAttribute(NotificationRequest.DEADLINE, String.valueOf(due))).orElseThrow();

        assertFalse(recipients(id).contains("bob"), "email only: bob has no in-app notification (the Prism team does, by the built-in route)");
        assertEquals(List.of("alice@example.test", "bob@example.test"), emailedTo());

        EmailOutboxEntity mail = outbox.findAll().get(0);
        assertEquals(r.getId(), mail.getRuleId());
        assertEquals(id, mail.getNotificationId());
        assertEquals(EmailOutboxStatus.PENDING, mail.getStatus());
        assertEquals("Prism: CD or download-links order created", mail.getSubject());
        assertTrue(mail.getBody().contains("North Clinic") && mail.getBody().contains("Download links") && mail.getBody().contains("Oct 19, 2026"), mail.getBody());
        assertTrue(mail.getBody().contains("/notifications"), "internal readers are given the dashboard link");
    }

    @Test
    void twoRulesOnOneEventShareOneNotificationAndEachAddressReceivesExactlyOneEmail() {
        NotificationTemplateEntity template = generic(templates);
        emailRule("First", NotificationTrigger.CASE_COMPLETED, template, RecipientRef.user("alice"), RecipientRef.group("PRISM"));
        emailRule("Second", NotificationTrigger.CASE_COMPLETED, template, RecipientRef.user("alice"), RecipientRef.role("USER"), RecipientRef.external("Partner@Example.test"));

        publisher.publish(completed("shared")).orElseThrow();

        assertEquals(1, notifications.count(), "one event, one notification");
        assertEquals(2, hits.count(), "both rules acted on it");
        // alice, carol, bob and the outside address; noemail has no address and so is counted as unreached, not emailed
        assertEquals(List.of("alice@example.test", "bob@example.test", "carol@example.test", "partner@example.test"), emailedTo());
        assertEquals(4, outbox.count());
    }

    @Test
    void repeatingTheEventOrRunningItTwiceAtOnceSendsNothingTwice() throws Exception {
        NotificationTemplateEntity template = generic(templates);
        emailRule("Mail", NotificationTrigger.CASE_COMPLETED, template, RecipientRef.user("alice"));

        assertTrue(publisher.publish(completed("again")).isPresent());
        assertTrue(publisher.publish(completed("again")).isEmpty());
        assertTrue(publisher.publish(completed("again")).isEmpty());

        assertEquals(1, outbox.count());
        assertEquals(1, hits.count());

        // two instances racing on a new event: the unique keys let one win
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(4);
        java.util.List<java.util.concurrent.Future<?>> futures = new java.util.ArrayList<>();

        for (int i = 0; i < 4; i++) {
            futures.add(pool.submit(() -> publisher.publish(completed("race"))));
        }

        for (java.util.concurrent.Future<?> f : futures) {
            f.get();
        }

        pool.shutdown();

        assertEquals(2, notifications.count());
        assertEquals(2, outbox.count(), "one email for the first event and one for the raced event");
    }

    @Test
    void aRuleEmailReplacesTheGenericPreferenceEmailForTheSamePerson() {
        NotificationPreferenceEntity pref = new NotificationPreferenceEntity();
        pref.setUserId("alice");
        pref.setCategory(NotificationCategory.CASE_COMPLETED);
        pref.setInApp(true);
        pref.setEmail(true);
        preferences.save(pref);

        emailRule("Mail", NotificationTrigger.CASE_COMPLETED, generic(templates), RecipientRef.user("alice"));

        publisher.publish(completed("pref")).orElseThrow();

        assertEquals(1, outbox.count(), "one email, not the rule's and the preference's");
        assertEquals(hits.findAll().get(0).getRuleId(), outbox.findAll().get(0).getRuleId());
    }

    @Test
    void anInactiveOrRemovedTemplateFallsBackToTheGenericMessageInsteadOfLosingTheEmail() {
        NotificationTemplateEntity template = generic(templates);
        emailRule("Mail", NotificationTrigger.CASE_COMPLETED, template, RecipientRef.user("alice"));
        template.setActive(false);
        templates.save(template);

        publisher.publish(completed("fallback")).orElseThrow();

        EmailOutboxEntity mail = outbox.findAll().get(0);
        assertEquals("Prism: Case completed", mail.getSubject());
        assertTrue(mail.getBody().contains("This message contains no patient information."));
    }

    @Test
    void anAddressWithNoEmailIsCountedAsUnreachedAndNeverGuessed() {
        NotificationRuleEntity r = emailRule("Mail", NotificationTrigger.CASE_COMPLETED, generic(templates), RecipientRef.user("noemail"), RecipientRef.user("alice"));
        r.setDeliverInApp(false);
        rules.save(r);

        publisher.publish(completed("noaddr")).orElseThrow();

        assertEquals(List.of("alice@example.test"), emailedTo());
        assertEquals(1, hits.findAll().get(0).getUnreachedCount());
    }

    @Test
    void anOutsideRecipientGetsEmailOnlyWithTheSignInPageAndNeverTheInternalLinkOrPatientText() {
        NotificationRuleEntity r = emailRule("Outside", NotificationTrigger.CASE_COMPLETED, generic(templates), RecipientRef.external("Partner@Example.test"));
        r.setDeliverInApp(true);
        rules.save(r);

        Long id = publisher.publish(completed("outside")).orElseThrow();

        assertEquals(List.of(), recipients(id), "an outside person has no in-app notification");
        EmailOutboxEntity mail = outbox.findAll().get(0);
        assertEquals("partner@example.test", mail.getToAddresses());
        assertFalse(mail.getBody().contains("/notifications"), "no deeper link than the sign-in page: " + mail.getBody());
        assertFalse(mail.getBody().toLowerCase().contains("patient name"));
    }

    @Test
    void siteContactsAreOutsideRecipientsReachedByEmailOnly() {
        SiteEntity site = new SiteEntity();
        site.setFacilityName("North Clinic");
        site = sites.save(site);

        SiteContactEntity good = new SiteContactEntity();
        good.setSite(site);
        good.setContactName("Front Desk");
        good.setEmail("desk@example.test");
        siteContacts.save(good);

        SiteContactEntity bad = new SiteContactEntity();
        bad.setSite(site);
        bad.setContactName("No Address");
        bad.setEmail("not-an-address");
        siteContacts.save(bad);

        NotificationRuleEntity r = emailRule("Site", NotificationTrigger.CASE_COMPLETED, generic(templates), RecipientRef.SITE_CONTACTS);
        r.setDeliverInApp(false);
        rules.save(r);

        publisher.publish(completed("contacts")).orElseThrow();

        assertEquals(List.of("desk@example.test"), emailedTo());
    }

    @Test
    void theEmailsOfTwoNotificationsToTheSameAddressAreIndependentButEachIsKeyedByRuleNotificationAndAddress() {
        emailRule("Mail", NotificationTrigger.CASE_COMPLETED, generic(templates), RecipientRef.user("alice"));

        publisher.publish(completed("e1"));
        publisher.publish(completed("e2"));

        List<String> keys = outbox.findAll().stream().map(EmailOutboxEntity::getDedupeKey).toList();

        assertEquals(2, keys.stream().distinct().count());
        assertTrue(keys.stream().allMatch(k -> k.startsWith("rule:") && !k.contains("@")), "the key never contains the address: " + keys);
    }

    // ------------------------------------------------------------ helpers

    private CaseRecordEntity withStatus(String suffix, PatientStatus status) {
        CaseRecordEntity c = SyntheticData.adultCase(suffix);
        c.setPatientStatus(status);
        c.setSiteName("North Clinic");

        return c;
    }

    private void assign(Long caseId, String owner, OwningTeam team) {
        CaseAssignmentEntity a = new CaseAssignmentEntity();
        a.setCaseRecordId(caseId);
        a.setOwnerUserId(owner);
        a.setOwnerName(owner);
        a.setAssignedAt(T0);
        a.setAssignedBy("tester");
        a.setTeam(team);
        assignments.save(a);
    }

    @SuppressWarnings("unused")
    private Set<String> subjects(List<NotificationEntity> list) {
        return list.stream().map(NotificationEntity::getDedupeKey).collect(Collectors.toSet());
    }
}
