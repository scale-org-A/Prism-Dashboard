package com.bms.processing.service;

import com.bms.processing.config.AccessPolicy;
import com.bms.processing.repository.AuditEventRepository;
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
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Audit text can contain patient names, so reading it needs the same right as reading patient work. The reads used to be
 * protected only by the pages that showed them. A system administrator who reads no patient data is refused too.
 */
@DataJpaTest(properties = "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({AuditEventService.class, CurrentUserService.class, AccessPolicy.class, AuditReadAuthorizationTest.Config.class})
class AuditReadAuthorizationTest {

    @TestConfiguration
    @EnableMethodSecurity
    static class Config {
        @Bean
        MutableClock clock() {
            return new MutableClock(Instant.parse("2026-10-01T12:00:00Z"));
        }
    }

    @Autowired AuditEventService audit;
    @Autowired AuditEventRepository events;
    @Autowired JdbcTemplate jdbc;

    @AfterEach
    void tearDown() {
        jdbc.update("delete from audit_event");
    }

    @Test
    @WithMockUser(username = "viewer", roles = "VIEWER")
    void aViewerMayReadTheRecentActivityAndACasesTimeline() {
        audit.logEvent(5L, "TEST", "synthetic", null, null, "tester", true);

        assertEquals(1, audit.getRecentEvents().size());
        assertEquals(1, audit.getCaseEvents(5L).size());
    }

    @Test
    @WithMockUser(username = "stranger", roles = "SOMETHING_ELSE")
    void anAccountWithNoApplicationRoleCannotReadAudit() {
        assertThrows(AccessDeniedException.class, () -> audit.getRecentEvents());
        assertThrows(AccessDeniedException.class, () -> audit.getCaseEvents(5L));
    }

    @Test
    @WithMockUser(username = "sys", roles = "SYSTEM_ADMIN")
    void aSystemAdministratorWhoReadsNoPatientDataCannotReadAuditEither() {
        assertThrows(AccessDeniedException.class, () -> audit.getRecentEvents());
        assertThrows(AccessDeniedException.class, () -> audit.getCaseEvents(5L));
        assertThrows(AccessDeniedException.class, () -> audit.getRecentAuditEvents());
    }

    @Test
    @WithAnonymousUser
    void anAnonymousCallerCannotReadAudit() {
        assertThrows(AccessDeniedException.class, () -> audit.getRecentEvents());
        assertThrows(AccessDeniedException.class, () -> audit.getCaseEvents(5L));
    }

    @Test
    @WithMockUser(username = "user", roles = "USER")
    void theFullAuditLogRemainsForAdministratorsOnly() {
        assertThrows(AccessDeniedException.class, () -> audit.getRecentAuditEvents());
    }

    @Test
    @WithMockUser(username = "sys", roles = "SYSTEM_ADMIN")
    void aSystemAdministratorReadsOnlyTheEventsThatBelongToNoCase() {
        audit.logEvent(null, "CONFIG_CHANGED", "synthetic configuration change", null, null, "tester", false);
        audit.logEvent(7L, "PATIENT_EVENT", "synthetic patient event", null, null, "tester", false);

        var visible = audit.getRecentAdministrativeAuditEvents();

        assertEquals(1, visible.size());
        assertEquals("CONFIG_CHANGED", visible.get(0).getEventType());
        assertThrows(AccessDeniedException.class, () -> audit.getRecentAuditEvents(), "events tied to a case stay with administrators");
    }

    @Test
    @WithMockUser(username = "boss", roles = "ADMIN")
    void anAdministratorReadsBothTheFullLogAndTheAdministrativeSubset() {
        audit.logEvent(null, "CONFIG_CHANGED", "synthetic configuration change", null, null, "tester", false);
        audit.logEvent(7L, "PATIENT_EVENT", "synthetic patient event", null, null, "tester", false);

        assertEquals(2, audit.getRecentAuditEvents().size());
        assertEquals(1, audit.getRecentAdministrativeAuditEvents().size());
    }

    @Test
    @WithMockUser(username = "user", roles = {"USER", "VIEWER"})
    void clinicalRolesCannotReadTheAdministrativeLogEither() {
        assertThrows(AccessDeniedException.class, () -> audit.getRecentAdministrativeAuditEvents());
    }

    @Test
    @WithAnonymousUser
    void anAnonymousCallerCannotReadTheAdministrativeLog() {
        assertThrows(AccessDeniedException.class, () -> audit.getRecentAdministrativeAuditEvents());
    }

    @Test
    void writingAnAuditRecordStillWorksWithoutAUserSoBackgroundJobsCanRecord() {
        audit.logEvent(null, "JOB", "synthetic job event", null, null, "SYSTEM", false);

        assertEquals(1, events.count());
    }
}
