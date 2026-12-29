package com.bms.processing.service.task;

import com.bms.processing.config.AccessPolicy;
import com.bms.processing.entity.AppUserEntity;
import com.bms.processing.entity.CaseAssignmentEntity;
import com.bms.processing.entity.CaseRecordEntity;
import com.bms.processing.model.PatientStatus;
import com.bms.processing.repository.AppUserRepository;
import com.bms.processing.repository.CaseAssignmentEventRepository;
import com.bms.processing.repository.CaseAssignmentRepository;
import com.bms.processing.repository.CaseRecordRepository;
import com.bms.processing.service.AuditEventService;
import com.bms.processing.service.CaseIssueService;
import com.bms.processing.service.CaseRecordService;
import com.bms.processing.service.CurrentUserService;
import com.bms.processing.service.InvalidWorkflowTransitionException;
import com.bms.processing.service.NotificationService;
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
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;

@DataJpaTest(properties = "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@RecordApplicationEvents
@Import({CaseOwnershipService.class, CaseTeamOwnership.class, WorkManagementCasePurger.class, CaseRecordService.class, CaseIssueService.class, AuditEventService.class,
        CurrentUserService.class, AccessPolicy.class, CaseOwnershipServiceTest.Config.class})
class CaseOwnershipServiceTest {

    @TestConfiguration
    @EnableMethodSecurity
    static class Config {
        @Bean
        MutableClock clock() {
            return new MutableClock(Instant.parse("2026-10-01T12:00:00Z"));
        }
    }

    @Autowired CaseOwnershipService ownership;
    @Autowired WorkManagementCasePurger purger;
    @Autowired CaseAssignmentRepository assignments;
    @Autowired CaseAssignmentEventRepository history;
    @Autowired AppUserRepository users;
    @Autowired CaseRecordRepository cases;
    @Autowired JdbcTemplate jdbc;
    @Autowired ApplicationEvents events;

    @MockitoBean NotificationService notificationService;

    private Long caseId;

    @BeforeEach
    void setUp() {
        user("alice", "USER", "PRISM");
        user("bob", "USER", "PRISM");
        user("boss", "ADMIN", "PRISM");
        user("viewer", "VIEWER", "PRISM");

        CaseRecordEntity c = SyntheticData.adultCase("1");
        c.setPatientStatus(PatientStatus.UPCOMING);
        caseId = cases.save(c).getId();
    }

    @AfterEach
    void tearDown() {
        jdbc.update("delete from case_assignment_event");
        jdbc.update("delete from case_assignment");
        jdbc.update("delete from audit_event");
        jdbc.update("delete from case_record");
        jdbc.update("delete from app_user_directory");
    }

    private void user(String name, String role, String group) {
        AppUserEntity u = new AppUserEntity();
        u.setSubject(name);
        u.setUsername(name);
        u.setDisplayName(name.toUpperCase());
        u.setRoleNames(role);
        u.setGroupNames(group);
        u.setFirstSeenAt(Instant.parse("2026-10-01T12:00:00Z"));
        u.setLastLoginAt(Instant.parse("2026-10-01T12:00:00Z"));
        users.save(u);
    }

    @Test
    @WithMockUser(username = "alice", authorities = {"ROLE_USER", "GROUP_PRISM"})
    void anUnownedCaseCanBeTakenAndTheChangeIsRecordedAndAnnounced() {
        CaseAssignmentEntity owner = ownership.assign(caseId, "alice", "taking this one").orElseThrow();

        assertEquals("alice", owner.getOwnerUserId());
        assertEquals("ALICE", owner.getOwnerName());
        assertEquals("alice", owner.getAssignedBy());
        assertEquals(1, history.findByCaseRecordIdOrderByCreatedAtDesc(caseId).size());
        assertEquals(1, events.stream(TaskEvents.CaseAssigned.class).count());
        assertEquals("ALICE", ownership.ownerOf(caseId).orElseThrow().getOwnerName());
    }

    @Test
    @WithMockUser(username = "bob", authorities = {"ROLE_USER", "GROUP_PRISM"})
    void anOwnedCaseCannotBeTakenOverByAnotherUser() {
        asAdmin(() -> ownership.assign(caseId, "alice", null));

        var ex = assertThrows(InvalidWorkflowTransitionException.class, () -> ownership.assign(caseId, "bob", null));

        assertTrue(ex.getMessage().contains("assigned to ALICE"));
        assertEquals("alice", assignments.findByCaseRecordId(caseId).orElseThrow().getOwnerUserId());
    }

    @Test
    @WithMockUser(username = "alice", authorities = {"ROLE_USER", "GROUP_PRISM"})
    void theOwnerCanHandTheCaseOnOrReleaseIt() {
        ownership.assign(caseId, "alice", null);

        ownership.assign(caseId, "bob", "handing over");
        assertEquals("bob", assignments.findByCaseRecordId(caseId).orElseThrow().getOwnerUserId());

        // alice no longer owns it, so she cannot release it
        assertThrows(InvalidWorkflowTransitionException.class, () -> ownership.assign(caseId, null, null));
    }

    @Test
    @WithMockUser(username = "boss", authorities = {"ROLE_ADMIN", "ROLE_USER", "GROUP_PRISM"})
    void anAdministratorCanReassignAndReleaseAnyCaseWithFullHistory() {
        ownership.assign(caseId, "alice", null);
        ownership.assign(caseId, "bob", "rebalancing");
        assertTrue(ownership.assign(caseId, null, "no longer needed").isEmpty());

        assertTrue(ownership.ownerOf(caseId).isEmpty());
        assertEquals(3, history.findByCaseRecordIdOrderByCreatedAtDesc(caseId).size());
        assertEquals("ALICE", history.findByCaseRecordIdOrderByCreatedAtDesc(caseId).get(1).getFromName());
    }

    @Test
    @WithMockUser(username = "alice", authorities = {"ROLE_USER", "GROUP_PRISM"})
    void theNewOwnerMustBeAKnownUserWhoCanWorkCases() {
        assertThrows(InvalidWorkflowTransitionException.class, () -> ownership.assign(caseId, "ghost", null));
        var ex = assertThrows(InvalidWorkflowTransitionException.class, () -> ownership.assign(caseId, "viewer", null));
        assertTrue(ex.getMessage().contains("read-only"));
        assertTrue(assignments.findByCaseRecordId(caseId).isEmpty());
    }

    @Test
    @WithMockUser(username = "alice", authorities = {"ROLE_USER", "GROUP_PRISM"})
    void aPatientPendingDeletionCannotBeAssignedAndAssigningTwiceIsHarmless() {
        ownership.assign(caseId, "alice", null);
        ownership.assign(caseId, "alice", null);
        assertEquals(1, history.findByCaseRecordIdOrderByCreatedAtDesc(caseId).size(), "re-assigning the same owner adds no history");

        CaseRecordEntity c = cases.findById(caseId).orElseThrow();
        c.setDeletionStatus(CaseRecordEntity.DELETION_PENDING);
        cases.save(c);

        assertThrows(InvalidWorkflowTransitionException.class, () -> ownership.assign(caseId, "bob", null));
    }

    @Test
    @WithMockUser(username = "viewer", roles = "VIEWER")
    void viewersCanSeeOwnersButCannotAssign() {
        asAdmin(() -> ownership.assign(caseId, "alice", null));

        assertEquals("alice", ownership.ownerOf(caseId).orElseThrow().getOwnerUserId());
        assertThrows(AccessDeniedException.class, () -> ownership.assign(caseId, "viewer", null));
    }

    @Test
    @WithMockUser(username = "boss", authorities = {"ROLE_ADMIN", "ROLE_USER", "GROUP_PRISM"})
    void permanentDeletionRemovesOwnershipAndItsHistory() {
        ownership.assign(caseId, "alice", null);

        purger.purge(caseId);

        assertTrue(assignments.findByCaseRecordId(caseId).isEmpty());
        assertTrue(history.findByCaseRecordIdOrderByCreatedAtDesc(caseId).isEmpty());
    }

    private void asAdmin(Runnable action) {
        var original = org.springframework.security.core.context.SecurityContextHolder.getContext();
        var context = org.springframework.security.core.context.SecurityContextHolder.createEmptyContext();
        context.setAuthentication(new org.springframework.security.authentication.TestingAuthenticationToken("boss", "n/a", "ROLE_ADMIN", "ROLE_USER", "GROUP_PRISM"));
        org.springframework.security.core.context.SecurityContextHolder.setContext(context);

        try {
            action.run();
        } finally {
            org.springframework.security.core.context.SecurityContextHolder.setContext(original);
        }
    }
}
