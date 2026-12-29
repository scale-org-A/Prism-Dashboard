package com.bms.processing.service.notification;

import com.bms.processing.config.AccessPolicy;
import com.bms.processing.entity.EmailOutboxEntity;
import com.bms.processing.entity.EscalationRuleEntity;
import com.bms.processing.entity.NotificationRouteEntity;
import com.bms.processing.model.EmailOutboxStatus;
import com.bms.processing.model.EscalationChannel;
import com.bms.processing.model.NotificationCategory;
import com.bms.processing.model.NotificationSeverity;
import com.bms.processing.model.RouteTargetType;
import com.bms.processing.repository.AppUserRepository;
import com.bms.processing.repository.EmailOutboxRepository;
import com.bms.processing.repository.EscalationRuleRepository;
import com.bms.processing.repository.NotificationRouteRepository;
import com.bms.processing.service.AuditEventService;
import com.bms.processing.service.CurrentUserService;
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

import static com.bms.processing.service.notification.NotificationFixtures.T0;
import static com.bms.processing.service.notification.NotificationFixtures.user;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Routing, escalation rules and the outbox: who may touch them, validation, and audit. */
@DataJpaTest(properties = "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({NotificationAdminService.class, AuditEventService.class, CurrentUserService.class, AccessPolicy.class,
        NotificationAdminServiceTest.Config.class})
class NotificationAdminServiceTest {

    @TestConfiguration
    @EnableMethodSecurity
    static class Config {
        @Bean
        MutableClock clock() {
            return new MutableClock(T0);
        }
    }

    @Autowired NotificationAdminService service;
    @Autowired NotificationRouteRepository routes;
    @Autowired EscalationRuleRepository escalationRules;
    @Autowired EmailOutboxRepository outbox;
    @Autowired AppUserRepository users;
    @Autowired JdbcTemplate jdbc;

    @BeforeEach
    void setUp() {
        user(users, "carol", "USER", "", "carol@example.test");
    }

    @AfterEach
    void tearDown() {
        jdbc.update("delete from notification_route");
        jdbc.update("delete from notification_escalation_rule");
        jdbc.update("delete from email_outbox");
        jdbc.update("delete from audit_event");
        jdbc.update("delete from app_user_directory");
    }

    private static NotificationRouteEntity route(RouteTargetType type, String value) {
        NotificationRouteEntity r = new NotificationRouteEntity();
        r.setCategory(NotificationCategory.INCOMING_STUDY_REVIEW);
        r.setTargetType(type);
        r.setTargetValue(value);
        return r;
    }

    private static EscalationRuleEntity rule(int minutes) {
        EscalationRuleEntity r = new EscalationRuleEntity();
        r.setName(" Escalate ");
        r.setCategory(NotificationCategory.INCOMING_STUDY_REVIEW);
        r.setMinSeverity(NotificationSeverity.HIGH);
        r.setChannel(EscalationChannel.IN_APP);
        r.setTargetType(RouteTargetType.ROLE);
        r.setTargetValue("system_admin");
        r.setAfterMinutes(minutes);
        r.setEnabled(true);
        return r;
    }

    private Long outboxRow(EmailOutboxStatus status) {
        EmailOutboxEntity e = new EmailOutboxEntity();
        e.setToAddresses("secret.person@example.test");
        e.setSubject("Subject");
        e.setBody("Body");
        e.setStatus(status);
        e.setAttempts(8);
        e.setNextAttemptAt(T0);
        e.setCreatedAt(T0);
        return outbox.save(e).getId();
    }

    // ------------------------------------------------------------ routing

    @Test
    @WithMockUser(username = "boss", roles = {"ADMIN", "PRISM"})
    void notificationManagersMayChangeRoutingAndTheRoleIsNormalised() {
        var saved = service.saveRoute(route(RouteTargetType.ROLE, " user "));

        assertEquals("USER", saved.getTargetValue());
        assertEquals(1, service.routes().size());

        service.deleteRoute(saved.getId());
        assertEquals(0, routes.count());
    }

    @Test
    @WithMockUser(username = "sys", roles = "SYSTEM_ADMIN")
    void aSystemAdministratorMayChangeRouting() {
        service.saveRoute(route(RouteTargetType.GROUP, "bms"));

        assertEquals("BMS", routes.findAll().get(0).getTargetValue());
    }

    @Test
    @WithMockUser(username = "plain", roles = "ADMIN")
    void anAdministratorOutsideThePrismGroupMayNotChangeRouting() {
        assertThrows(AccessDeniedException.class, () -> service.saveRoute(route(RouteTargetType.ROLE, "USER")));
        assertThrows(AccessDeniedException.class, () -> service.routes());
        assertThrows(AccessDeniedException.class, () -> service.deleteRoute(1L));
    }

    @Test
    @WithMockUser(username = "u", roles = "USER")
    void anOrdinaryUserMayNotChangeRoutingOrSeeTheOutbox() {
        assertThrows(AccessDeniedException.class, () -> service.saveRoute(route(RouteTargetType.ROLE, "USER")));
        assertThrows(AccessDeniedException.class, () -> service.outboxCounts());
        assertThrows(AccessDeniedException.class, () -> service.outbox(EmailOutboxStatus.FAILED, 10));
        assertThrows(AccessDeniedException.class, () -> service.retry(1L));
        assertThrows(AccessDeniedException.class, () -> service.discard(1L));
    }

    @Test
    @WithMockUser(username = "boss", roles = {"ADMIN", "PRISM"})
    void routeTargetsAreValidated() {
        assertThrows(IllegalArgumentException.class, () -> service.saveRoute(route(RouteTargetType.ROLE, "ROOT")));
        assertThrows(IllegalArgumentException.class, () -> service.saveRoute(route(RouteTargetType.GROUP, "bad name!")));
        assertThrows(IllegalArgumentException.class, () -> service.saveRoute(route(RouteTargetType.USER, "ghost")));
        assertThrows(IllegalArgumentException.class, () -> service.saveRoute(route(RouteTargetType.USER, "")));

        service.saveRoute(route(RouteTargetType.USER, "carol"));
        service.saveRoute(route(RouteTargetType.CASE_OWNER, "ignored"));

        assertEquals(2, routes.count());
        assertEquals(null, routes.findAll().stream().filter(r -> r.getTargetType() == RouteTargetType.CASE_OWNER).findFirst().orElseThrow().getTargetValue());
    }

    @Test
    @WithMockUser(username = "boss", roles = {"ADMIN", "PRISM"})
    void aRouteWithoutASeverityMeansAnySeverity() {
        NotificationRouteEntity r = route(RouteTargetType.ROLE, "USER");
        r.setMinSeverity(null); // what the form sends for "Any"; the column is NOT NULL (found by a browser test on PostgreSQL)

        assertEquals(NotificationSeverity.INFO, service.saveRoute(r).getMinSeverity());
    }

    @Test
    @WithMockUser(username = "boss", roles = {"ADMIN", "PRISM"})
    void routingChangesAreAudited() {
        service.saveRoute(route(RouteTargetType.ROLE, "USER"));

        assertEquals(1, jdbc.queryForObject("select count(*) from audit_event where event_type = 'CONFIG_CHANGED'", Integer.class));
    }

    // ------------------------------------------------------------ escalation rules

    @Test
    @WithMockUser(username = "boss", roles = {"ADMIN", "PRISM"})
    void escalationRulesAreForSystemAdministratorsOnly() {
        assertThrows(AccessDeniedException.class, () -> service.saveEscalationRule(rule(30)));
        assertThrows(AccessDeniedException.class, () -> service.escalationRules());
        assertThrows(AccessDeniedException.class, () -> service.deleteEscalationRule(1L));
    }

    @Test
    @WithMockUser(username = "sys", roles = "SYSTEM_ADMIN")
    void aSystemAdministratorMaySaveAValidEscalationRule() {
        var saved = service.saveEscalationRule(rule(30));

        assertEquals("Escalate", saved.getName());
        assertEquals("SYSTEM_ADMIN", saved.getTargetValue());
        assertEquals(1, service.escalationRules().size());

        service.deleteEscalationRule(saved.getId());
        assertEquals(0, escalationRules.count());
    }

    @Test
    @WithMockUser(username = "sys", roles = "SYSTEM_ADMIN")
    void escalationRulesRejectNonsense() {
        assertThrows(IllegalArgumentException.class, () -> service.saveEscalationRule(rule(0)));
        assertThrows(IllegalArgumentException.class, () -> service.saveEscalationRule(rule(60 * 24 * 7 + 1)));

        EscalationRuleEntity unnamed = rule(30);
        unnamed.setName("  ");
        assertThrows(IllegalArgumentException.class, () -> service.saveEscalationRule(unnamed));

        EscalationRuleEntity noChannel = rule(30);
        noChannel.setChannel(null);
        assertThrows(IllegalArgumentException.class, () -> service.saveEscalationRule(noChannel));
    }

    // ------------------------------------------------------------ outbox

    @Test
    @WithMockUser(username = "sys", roles = "SYSTEM_ADMIN")
    void aFailedEmailCanBeRetriedWithAFreshSetOfAttempts() {
        Long id = outboxRow(EmailOutboxStatus.FAILED);

        service.retry(id);

        var row = outbox.findById(id).orElseThrow();
        assertEquals(EmailOutboxStatus.PENDING, row.getStatus());
        assertEquals(0, row.getAttempts());
        assertEquals(1, jdbc.queryForObject("select count(*) from audit_event where event_type = 'EMAIL_OUTBOX_RETRY'", Integer.class));
    }

    @Test
    @WithMockUser(username = "sys", roles = "SYSTEM_ADMIN")
    void onlyFailedEmailsCanBeRetriedAndSentOrDiscardedOnesCannotBeDiscardedAgain() {
        assertThrows(IllegalArgumentException.class, () -> service.retry(outboxRow(EmailOutboxStatus.SENT)));
        assertThrows(IllegalArgumentException.class, () -> service.retry(outboxRow(EmailOutboxStatus.PENDING)));
        assertThrows(IllegalArgumentException.class, () -> service.discard(outboxRow(EmailOutboxStatus.SENT)));
        assertThrows(IllegalArgumentException.class, () -> service.discard(outboxRow(EmailOutboxStatus.DISCARDED)));
        assertThrows(IllegalArgumentException.class, () -> service.retry(-5L));
    }

    @Test
    @WithMockUser(username = "boss", roles = {"ADMIN", "PRISM"})
    void discardingIsAuditedWithoutTheRecipientAddress() {
        Long id = outboxRow(EmailOutboxStatus.FAILED);

        service.discard(id);

        assertEquals(EmailOutboxStatus.DISCARDED, outbox.findById(id).orElseThrow().getStatus());

        List<String> texts = jdbc.queryForList("select message from audit_event", String.class);
        assertFalse(texts.isEmpty());
        assertTrue(texts.stream().noneMatch(t -> t != null && t.contains("example.test")));
    }

    @Test
    @WithMockUser(username = "boss", roles = {"ADMIN", "PRISM"})
    void outboxCountsCoverEveryStatus() {
        outboxRow(EmailOutboxStatus.FAILED);
        outboxRow(EmailOutboxStatus.FAILED);
        outboxRow(EmailOutboxStatus.PENDING);

        var counts = service.outboxCounts();

        assertEquals(2L, counts.get(EmailOutboxStatus.FAILED));
        assertEquals(1L, counts.get(EmailOutboxStatus.PENDING));
        assertEquals(0L, counts.get(EmailOutboxStatus.SENT));
        assertEquals(2, service.outbox(EmailOutboxStatus.FAILED, 10).size());
        assertEquals(1, service.outbox(EmailOutboxStatus.FAILED, 1).size());
    }
}
