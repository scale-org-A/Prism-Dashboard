package com.bms.processing.service.protocol;

import com.bms.processing.config.AccessPolicy;
import com.bms.processing.entity.ProtocolRequirementEntity;
import com.bms.processing.entity.ProtocolRuleEntity;
import com.bms.processing.model.ProtocolAttribute;
import com.bms.processing.model.RequirementSeverity;
import com.bms.processing.repository.AuditEventRepository;
import com.bms.processing.repository.ProtocolRequirementRepository;
import com.bms.processing.repository.ProtocolRuleRepository;
import com.bms.processing.service.AuditEventService;
import com.bms.processing.service.CurrentUserService;
import com.bms.processing.support.MutableClock;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.test.context.support.WithAnonymousUser;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Who may change protocol rules, what is accepted, and the version trail. Real method-security interceptors. */
@DataJpaTest(properties = "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({ProtocolRuleService.class, AuditEventService.class, CurrentUserService.class, AccessPolicy.class, ProtocolRuleServiceTest.Config.class})
class ProtocolRuleServiceTest {

    private static final Instant T0 = Instant.parse("2026-10-01T12:00:00Z");

    @TestConfiguration
    @EnableMethodSecurity
    static class Config {
        @Bean
        MutableClock clock() {
            return new MutableClock(T0);
        }
    }

    @Autowired ProtocolRuleService service;
    @Autowired ProtocolRuleRepository rules;
    @Autowired ProtocolRequirementRepository requirements;
    @Autowired AuditEventRepository audits;
    @Autowired MutableClock clock;
    @Autowired JdbcTemplate jdbc;

    @AfterEach
    void tearDown() {
        jdbc.update("delete from protocol_requirement");
        jdbc.update("delete from protocol_rule");
        jdbc.update("delete from audit_event");
    }

    private static ProtocolRuleEntity rule(String name, String site) {
        ProtocolRuleEntity r = new ProtocolRuleEntity();
        r.setName(name);
        r.setSiteName(site);

        return r;
    }

    private static ProtocolRequirementEntity requirement(Long ruleId, String name, String pattern) {
        ProtocolRequirementEntity r = new ProtocolRequirementEntity();
        r.setRuleId(ruleId);
        r.setName(name);
        r.setPattern(pattern);
        r.setAttribute(ProtocolAttribute.SERIES_DESCRIPTION);
        r.setSeverity(RequirementSeverity.BLOCKING);

        return r;
    }

    /** Saved straight to the repository: the permission tests need a rule that already exists, whoever is signed in. */
    private ProtocolRuleEntity saveAsRole(String name, String site) {
        ProtocolRuleEntity r = rule(name, site);
        r.setCreatedAt(T0);
        r.setUpdatedAt(T0);

        return rules.save(r);
    }

    // ------------------------------------------------------------ scope

    @Test
    @WithMockUser(username = "boss", roles = "ADMIN")
    void anAdministratorManagesRulesForASiteButNotForEverySite() {
        service.saveRule(rule("Main site brain", "Main"));

        AccessDeniedException denied = assertThrows(AccessDeniedException.class, () -> service.saveRule(rule("Everywhere", null)));
        assertTrue(denied.getMessage().contains("system administrator"));
        assertThrows(AccessDeniedException.class, () -> service.saveRule(rule("Blank site", "   ")));

        assertEquals(1, rules.count());
    }

    @Test
    @WithMockUser(username = "sys", roles = "SYSTEM_ADMIN")
    void aSystemAdministratorManagesEveryRule() {
        ProtocolRuleEntity global = service.saveRule(rule("Everywhere", null));
        service.saveRule(rule("Main", "Main"));
        service.saveRequirement(requirement(global.getId(), "T1", "*MPRAGE*"));

        service.deleteRule(global.getId());

        assertEquals(1, rules.count());
        assertEquals(0, requirements.count(), "a deleted rule takes its requirements with it");
    }

    @Test
    @WithMockUser(username = "boss", roles = "ADMIN")
    void anAdministratorCannotGetAroundTheRuleByEditingNarrowingOrDeletingAGlobalRule() {
        ProtocolRuleEntity global = saveAsRole("Everywhere", null);
        ProtocolRequirementEntity line = requirements.save(requirement(global.getId(), "T1", "*MPRAGE*"));

        ProtocolRuleEntity narrowed = rules.findById(global.getId()).orElseThrow();
        narrowed.setSiteName("Main");

        assertThrows(AccessDeniedException.class, () -> service.saveRule(narrowed));
        assertThrows(AccessDeniedException.class, () -> service.deleteRule(global.getId()));
        assertThrows(AccessDeniedException.class, () -> service.saveRequirement(requirement(global.getId(), "New", "*x*")));
        assertThrows(AccessDeniedException.class, () -> service.deleteRequirement(line.getId()));

        assertNull(rules.findById(global.getId()).orElseThrow().getSiteName(), "the global rule is unchanged");
        assertEquals(1, requirements.count());
    }

    @Test
    @WithMockUser(username = "boss", roles = "ADMIN")
    void anAdministratorCannotWidenASiteRuleIntoAGlobalOne() {
        ProtocolRuleEntity site = service.saveRule(rule("Main", "Main"));
        site.setSiteName(null);

        assertThrows(AccessDeniedException.class, () -> service.saveRule(site));
    }

    // ------------------------------------------------------------ who may do anything

    @Test
    @WithMockUser(username = "nurse", roles = "USER")
    void anOrdinaryUserReadsRulesButCannotChangeThem() {
        ProtocolRuleEntity r = saveAsRole("Main", "Main");

        assertEquals(1, service.rules().size());
        assertEquals(0, service.requirements(r.getId()).size());
        assertThrows(AccessDeniedException.class, () -> service.saveRule(rule("x", "Main")));
        assertThrows(AccessDeniedException.class, () -> service.deleteRule(r.getId()));
        assertThrows(AccessDeniedException.class, () -> service.saveRequirement(requirement(r.getId(), "x", "*")));
        assertThrows(AccessDeniedException.class, () -> service.deleteRequirement(1L));
    }

    @Test
    @WithMockUser(username = "viewer", roles = "VIEWER")
    void aViewerReadsRulesButCannotChangeThem() {
        saveAsRole("Main", "Main");

        assertEquals(1, service.rules().size());
        assertThrows(AccessDeniedException.class, () -> service.saveRule(rule("x", "Main")));
    }

    @Test
    @WithMockUser(username = "stranger", roles = "SOMETHING_ELSE")
    void anAccountWithoutAnApplicationRoleCannotReadOrChange() {
        assertThrows(AccessDeniedException.class, () -> service.rules());
        assertThrows(AccessDeniedException.class, () -> service.saveRule(rule("x", "Main")));
    }

    @Test
    @WithAnonymousUser
    void anAnonymousCallerIsRefused() {
        assertThrows(AccessDeniedException.class, () -> service.rules());
        assertThrows(AccessDeniedException.class, () -> service.saveRule(rule("x", "Main")));
    }

    // ------------------------------------------------------------ validation

    @Test
    @WithMockUser(username = "boss", roles = "ADMIN")
    void aRuleIsValidatedAndNormalised() {
        assertThrows(IllegalArgumentException.class, () -> service.saveRule(rule("  ", "Main")));
        assertThrows(IllegalArgumentException.class, () -> service.saveRule(rule("x".repeat(121), "Main")));

        ProtocolRuleEntity badModality = rule("Bad", "Main");
        badModality.setModality("M R");
        assertThrows(IllegalArgumentException.class, () -> service.saveRule(badModality));

        ProtocolRuleEntity inverted = rule("Inverted", "Main");
        inverted.setMinSeries(5);
        inverted.setMaxSeries(2);
        assertThrows(IllegalArgumentException.class, () -> service.saveRule(inverted));

        ProtocolRuleEntity negative = rule("Negative", "Main");
        negative.setMinSeries(-1);
        assertThrows(IllegalArgumentException.class, () -> service.saveRule(negative));

        ProtocolRuleEntity longPattern = rule("Long", "Main");
        longPattern.setStudyDescriptionPattern("x".repeat(201));
        assertThrows(IllegalArgumentException.class, () -> service.saveRule(longPattern));

        ProtocolRuleEntity good = rule("  Brain MRI  ", "  Main  ");
        good.setModality("mr");
        good.setStudyDescriptionPattern("   ");
        ProtocolRuleEntity saved = service.saveRule(good);

        assertEquals("Brain MRI", saved.getName());
        assertEquals("Main", saved.getSiteName());
        assertEquals("MR", saved.getModality());
        assertNull(saved.getStudyDescriptionPattern(), "a blank pattern means no restriction");
    }

    @Test
    @WithMockUser(username = "boss", roles = "ADMIN")
    void aRequirementIsValidated() {
        Long rule = service.saveRule(rule("Main", "Main")).getId();

        assertThrows(IllegalArgumentException.class, () -> service.saveRequirement(requirement(rule, " ", "*x*")));
        assertThrows(IllegalArgumentException.class, () -> service.saveRequirement(requirement(rule, "x", "  ")));
        assertThrows(IllegalArgumentException.class, () -> service.saveRequirement(requirement(rule, "x", "p".repeat(201))));
        assertThrows(IllegalArgumentException.class, () -> service.saveRequirement(requirement(-1L, "x", "*x*")));

        ProtocolRequirementEntity negative = requirement(rule, "x", "*x*");
        negative.setMinCount(-1);
        assertThrows(IllegalArgumentException.class, () -> service.saveRequirement(negative));

        ProtocolRequirementEntity inverted = requirement(rule, "x", "*x*");
        inverted.setMinCount(3);
        inverted.setMaxCount(2);
        assertThrows(IllegalArgumentException.class, () -> service.saveRequirement(inverted));

        ProtocolRequirementEntity noAttribute = requirement(rule, "x", "*x*");
        noAttribute.setAttribute(null);
        assertThrows(IllegalArgumentException.class, () -> service.saveRequirement(noAttribute));

        assertEquals(0, requirements.count());
    }

    @Test
    @WithMockUser(username = "boss", roles = {"ADMIN", "SYSTEM_ADMIN"})
    void aRequirementCannotBeMovedToAnotherRule() {
        Long a = service.saveRule(rule("A", "Main")).getId();
        Long b = service.saveRule(rule("B", "Main")).getId();
        ProtocolRequirementEntity line = service.saveRequirement(requirement(a, "T1", "*MPRAGE*"));

        line.setRuleId(b);

        assertThrows(IllegalArgumentException.class, () -> service.saveRequirement(line));
    }

    // ------------------------------------------------------------ version trail

    @Test
    @WithMockUser(username = "boss", roles = "ADMIN")
    void everyChangeRaisesTheVersionAndRecordsWhoAndWhen() {
        ProtocolRuleEntity created = service.saveRule(rule("Brain", "Main"));
        assertEquals(1, created.getVersion());
        assertEquals("boss", created.getCreatedBy());
        assertEquals(T0, created.getUpdatedAt());

        clock.set(T0.plusSeconds(60));
        ProtocolRequirementEntity line = service.saveRequirement(requirement(created.getId(), "T1", "*MPRAGE*"));
        assertEquals(2, rules.findById(created.getId()).orElseThrow().getVersion());
        assertEquals(T0.plusSeconds(60), rules.findById(created.getId()).orElseThrow().getUpdatedAt());

        clock.set(T0.plusSeconds(120));
        service.deleteRequirement(line.getId());
        assertEquals(3, rules.findById(created.getId()).orElseThrow().getVersion());

        clock.set(T0.plusSeconds(180));
        ProtocolRuleEntity edited = rules.findById(created.getId()).orElseThrow();
        edited.setModality("MR");
        ProtocolRuleEntity saved = service.saveRule(edited);

        assertEquals(4, saved.getVersion());
        assertEquals(T0, saved.getCreatedAt(), "creation is not rewritten");
        assertEquals("boss", saved.getCreatedBy());
        assertEquals(T0.plusSeconds(180), saved.getUpdatedAt());
        assertEquals(4, audits.findAll().stream().filter(a -> "CONFIG_CHANGED".equals(a.getEventType())).count());
    }

    @Test
    @WithMockUser(username = "boss", roles = "ADMIN")
    void theAuditTrailNamesTheRuleAndNeverAPatient() {
        service.saveRule(rule("Brain", "Main"));

        assertTrue(audits.findAll().stream().anyMatch(a -> a.getMessage().contains("Protocol rule 'Brain' saved (version 1)")));
    }
}
