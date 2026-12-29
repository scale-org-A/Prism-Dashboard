package com.bms.processing.service.notification.automation;

import com.bms.processing.config.AccessPolicy;
import com.bms.processing.entity.NotificationRuleEntity;
import com.bms.processing.entity.RecipientGroupEntity;
import com.bms.processing.entity.RecipientRefEntity.Owner;
import com.bms.processing.repository.AppUserRepository;
import com.bms.processing.repository.AuditEventRepository;
import com.bms.processing.repository.NotificationRuleRepository;
import com.bms.processing.repository.RecipientGroupRepository;
import com.bms.processing.repository.RecipientRefRepository;
import com.bms.processing.service.AuditEventService;
import com.bms.processing.service.CurrentUserService;
import com.bms.processing.service.notification.automation.RecipientGroupService.Draft;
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
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

import static com.bms.processing.service.notification.automation.AutomationFixtures.T0;
import static com.bms.processing.service.notification.automation.AutomationFixtures.rule;
import static com.bms.processing.service.notification.automation.AutomationFixtures.user;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Reusable recipient groups: what they may contain, who may manage them, and the safeguards on groups that rules use. */
@DataJpaTest(properties = "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({RecipientGroupService.class, AuditEventService.class, CurrentUserService.class, AccessPolicy.class, RecipientGroupServiceTest.Config.class})
class RecipientGroupServiceTest {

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

    @Autowired RecipientGroupService service;
    @Autowired RecipientGroupRepository groups;
    @Autowired RecipientRefRepository refs;
    @Autowired NotificationRuleRepository rules;
    @Autowired AuditEventRepository audit;
    @Autowired AppUserRepository users;
    @Autowired JdbcTemplate jdbc;

    @BeforeEach
    void setUp() {
        user(users, "alice", "USER", "PRISM", "alice@example.test");
        user(users, "bob", "USER", "BMS", "bob@example.test");
    }

    @AfterEach
    void tearDown() {
        for (String table : new String[] {"notification_recipient_ref", "notification_rule", "notification_recipient_group", "audit_event", "app_user_directory"}) {
            jdbc.update("delete from " + table);
        }
    }

    private static Draft draft(String name, RecipientRef... members) {
        return new Draft(null, name, "For tests", true, List.of(members));
    }

    @Test
    @WithMockUser(username = "u", authorities = {"ROLE_USER", PRISM})
    void anOrdinaryUserCannotManageGroups() {
        assertThrows(AccessDeniedException.class, () -> service.list());
        assertThrows(AccessDeniedException.class, () -> service.get(1L));
        assertThrows(AccessDeniedException.class, () -> service.usedBy(1L));
        assertThrows(AccessDeniedException.class, () -> service.validate(draft("x")));
        assertThrows(AccessDeniedException.class, () -> service.save(draft("x", RecipientRef.user("alice"))));
        assertThrows(AccessDeniedException.class, () -> service.duplicate(1L));
        assertThrows(AccessDeniedException.class, () -> service.delete(1L, null));
        assertEquals(0, groups.count());
    }

    @Test
    @WithMockUser(username = "sys", authorities = {"ROLE_SYSTEM_ADMIN"})
    void aSystemAdministratorMayManageGroups() {
        service.save(draft("Leads", RecipientRef.user("alice")));

        assertEquals(1, service.list().size());
    }

    @Test
    @WithMockUser(username = "boss", authorities = {ADMIN, PRISM})
    void aGroupHoldsPeopleRolesOrganizationsOutsideAddressesAndCaseDependentKindsEachOnce() {
        RecipientGroupEntity g = service.save(draft("Mixed", RecipientRef.user("alice"), RecipientRef.user("alice"), RecipientRef.role("admin"),
                RecipientRef.group("prism"), RecipientRef.external("Partner@Example.test"), RecipientRef.external("partner@example.test"),
                RecipientRef.RESPONSIBLE_ORGANIZATION, RecipientRef.CASE_OPERATOR, RecipientRef.SITE_CONTACTS));

        List<RecipientRef> members = service.get(g.getId()).orElseThrow().members();

        assertEquals(7, members.size(), "duplicates collapse, values are normalised: " + members);
        assertTrue(members.contains(new RecipientRef(RecipientKind.ROLE, "ADMIN")));
        assertTrue(members.contains(new RecipientRef(RecipientKind.KEYCLOAK_GROUP, "PRISM")));
        assertTrue(members.contains(new RecipientRef(RecipientKind.EXTERNAL_EMAIL, "partner@example.test")));
        assertEquals("boss", g.getCreatedBy());
        assertTrue(audit.findAll().stream().allMatch(e -> "RECIPIENT_GROUP_CHANGED".equals(e.getEventType()) && !e.getMessage().contains("@")));
    }

    @Test
    @WithMockUser(username = "boss", authorities = {ADMIN, PRISM})
    void whatCannotBeResolvedIsRefusedInsteadOfSavedAndLaterSkipped() {
        assertTrue(service.validate(draft("")).stream().anyMatch(p -> p.contains("name")));
        assertTrue(service.validate(draft("g", RecipientRef.user("nobody"))).stream().anyMatch(p -> p.contains("not a known, active user")));
        assertTrue(service.validate(draft("g", RecipientRef.role("SYSTEM_ADMIN"))).stream().anyMatch(p -> p.contains("not one of Admin, User or Viewer")));
        assertTrue(service.validate(draft("g", RecipientRef.external("nope"))).stream().anyMatch(p -> p.contains("not a valid email address")));
        assertTrue(service.validate(draft("g", RecipientRef.group("bad name!"))).stream().anyMatch(p -> p.contains("not valid")));
        assertTrue(service.validate(draft("g", RecipientRef.savedGroup(1L))).stream().anyMatch(p -> p.contains("cannot contain another group")));
        assertTrue(service.validate(draft("g", new RecipientRef(RecipientKind.USER, " "))).stream().anyMatch(p -> p.contains("choose who")));
        assertThrows(AutomationValidationException.class, () -> service.save(draft("g", RecipientRef.user("nobody"))));
        assertEquals(0, groups.count());
    }

    @Test
    @WithMockUser(username = "boss", authorities = {ADMIN, PRISM})
    void aNameIsUniqueIgnoringCase() {
        service.save(draft("Leads", RecipientRef.user("alice")));

        assertTrue(service.validate(draft("LEADS", RecipientRef.user("bob"))).stream().anyMatch(p -> p.contains("already called")));
    }

    @Test
    @WithMockUser(username = "boss", authorities = {ADMIN, PRISM})
    void aCopyKeepsTheMembersUnderANewName() {
        RecipientGroupEntity g = service.save(draft("Leads", RecipientRef.user("alice"), RecipientRef.group("BMS")));

        RecipientGroupEntity copy = service.duplicate(g.getId());

        assertEquals("Copy of Leads", copy.getName());
        assertEquals(service.get(g.getId()).orElseThrow().members(), service.get(copy.getId()).orElseThrow().members());
    }

    @Test
    @WithMockUser(username = "boss", authorities = {ADMIN, PRISM})
    void aGroupThatRulesUseCannotBeDeletedOrSwitchedOffUntilTheyAreMoved() {
        RecipientGroupEntity used = service.save(draft("Used", RecipientRef.user("alice")));
        RecipientGroupEntity other = service.save(draft("Other", RecipientRef.user("bob")));
        NotificationRuleEntity r = rule(rules, refs, "Uses the group", NotificationTrigger.CASE_COMPLETED, RecipientRef.savedGroup(used.getId()));

        assertEquals(1, service.get(used.getId()).orElseThrow().rules());
        assertEquals(List.of("rule \"Uses the group\""), service.usedBy(used.getId()));

        AutomationValidationException refused = assertThrows(AutomationValidationException.class, () -> service.delete(used.getId(), null));
        assertTrue(refused.getMessage().contains("Uses the group"));

        assertThrows(AutomationValidationException.class, () -> service.save(new Draft(used.getId(), "Used", "x", false, List.of(RecipientRef.user("alice")))),
                "switching a group off while a rule uses it would silently drop its people");

        assertThrows(AutomationValidationException.class, () -> service.delete(used.getId(), used.getId()));

        service.delete(used.getId(), other.getId());

        assertTrue(groups.findById(used.getId()).isEmpty());
        assertEquals(0, refs.findByOwnerTypeAndOwnerIdOrderByIdAsc(Owner.GROUP, used.getId()).size(), "its members went with it");
        assertEquals(List.of(RecipientRef.savedGroup(other.getId())),
                refs.findByOwnerTypeAndOwnerIdOrderByIdAsc(Owner.RULE, r.getId()).stream().map(RecipientRef::of).toList(), "the rule now names the other group");
    }

    @Test
    @WithMockUser(username = "boss", authorities = {ADMIN, PRISM})
    void anUnusedGroupCanBeSwitchedOffAndDeletedFreely() {
        RecipientGroupEntity g = service.save(draft("Free", RecipientRef.user("alice")));

        service.save(new Draft(g.getId(), "Free", null, false, List.of(RecipientRef.user("alice"))));
        assertFalse(groups.findById(g.getId()).orElseThrow().isActive());

        service.delete(g.getId(), null);
        assertEquals(0, groups.count());
    }
}
