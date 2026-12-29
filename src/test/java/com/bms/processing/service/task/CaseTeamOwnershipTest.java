package com.bms.processing.service.task;

import com.bms.processing.config.AccessPolicy;
import com.bms.processing.entity.AppUserEntity;
import com.bms.processing.entity.CaseAssignmentEntity;
import com.bms.processing.entity.CaseAssignmentEventEntity;
import com.bms.processing.entity.CaseRecordEntity;
import com.bms.processing.model.OwningTeam;
import com.bms.processing.model.PatientStatus;
import com.bms.processing.model.ThirdPartyStatus;
import com.bms.processing.repository.AppUserRepository;
import com.bms.processing.repository.AuditEventRepository;
import com.bms.processing.repository.CaseAssignmentEventRepository;
import com.bms.processing.repository.CaseAssignmentRepository;
import com.bms.processing.repository.CaseRecordRepository;
import com.bms.processing.service.AuditEventService;
import com.bms.processing.service.CaseIssueService;
import com.bms.processing.service.CaseRecordService;
import com.bms.processing.service.CaseStatusEventListener;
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
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Who is responsible for a case as it moves through the real workflow methods. The organization follows the status; the
 * operator is picked by the person who moves the case, cleared when responsibility passes to the other organization, and
 * every hand-over stays in the history and the audit trail.
 */
@DataJpaTest(properties = "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({CaseOwnershipService.class, CaseTeamOwnership.class, CaseRecordService.class, CaseIssueService.class, AuditEventService.class,
        CurrentUserService.class, AccessPolicy.class, CaseStatusEventListener.class, CaseTeamOwnershipTest.Config.class})
class CaseTeamOwnershipTest {

    @TestConfiguration
    @EnableMethodSecurity
    static class Config {
        @Bean
        MutableClock clock() {
            return new MutableClock(Instant.parse("2026-10-19T15:00:00Z"));
        }
    }

    @Autowired CaseOwnershipService ownership;
    @Autowired CaseRecordService workflow;
    @Autowired CaseRecordRepository cases;
    @Autowired CaseAssignmentRepository assignments;
    @Autowired CaseAssignmentEventRepository history;
    @Autowired AuditEventRepository audit;
    @Autowired AppUserRepository users;
    @Autowired JdbcTemplate jdbc;

    @MockitoBean NotificationService notificationService;

    @BeforeEach
    void people() {
        user("alice", "USER", "PRISM");
        user("carol", "USER", "PRISM");
        user("pat", "ADMIN,USER", "PRISM");
        user("watcher", "VIEWER", "PRISM");
        user("bea", "", "BMS");
        user("ben", "", "BMS");
        user("stray", "USER", "");
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
        jdbc.update("delete from case_assignment_event");
        jdbc.update("delete from case_assignment");
        jdbc.update("delete from case_status_event");
        jdbc.update("delete from vendor_status_event");
        jdbc.update("delete from audit_event");
        jdbc.update("delete from case_issue");
        jdbc.update("delete from case_record");
        jdbc.update("delete from app_user_directory");
    }

    // ------------------------------------------------------------ people and cases

    private void user(String name, String roles, String groups) {
        AppUserEntity u = new AppUserEntity();
        u.setSubject(name);
        u.setUsername(name);
        u.setDisplayName(name.toUpperCase());
        u.setRoleNames(roles);
        u.setGroupNames(groups);
        u.setFirstSeenAt(Instant.parse("2026-10-01T12:00:00Z"));
        u.setLastLoginAt(Instant.parse("2026-10-01T12:00:00Z"));
        users.save(u);
    }

    private static void as(String name, String... authorities) {
        SecurityContextHolder.getContext().setAuthentication(new TestingAuthenticationToken(name, "n/a", authorities));
    }

    private static void alice() {
        as("alice", "ROLE_USER", "GROUP_PRISM");
    }

    private static void carol() {
        as("carol", "ROLE_USER", "GROUP_PRISM");
    }

    private static void pat() {
        as("pat", "ROLE_ADMIN", "ROLE_USER", "GROUP_PRISM");
    }

    private static void bea() {
        as("bea", "GROUP_BMS");
    }

    private Long upcoming() {
        CaseRecordEntity c = SyntheticData.minorCase("OWN");
        c.setPatientStatus(PatientStatus.UPCOMING);

        return cases.save(c).getId();
    }

    private CaseRecordEntity fresh(Long id) {
        return cases.findById(id).orElseThrow();
    }

    private void received(Long id) {
        workflow.markImagesReceived(fresh(id));
    }

    private void processing(Long id) {
        workflow.startProcessing(fresh(id));
    }

    /** A minor in PROCESSING with Neuroreader done is ready to finalize. */
    private void processed(Long id) {
        CaseRecordEntity c = fresh(id);
        c.setNeuroreaderStatus(ThirdPartyStatus.COMPLETED);
        c.setNeuroreaderSentDate(java.time.LocalDate.of(2026, 10, 1));
        c = cases.save(c);

        workflow.finalizeCase(c, true);
    }

    private OwningTeam team(Long id) {
        return ownership.teamOf(id).orElse(null);
    }

    private String operator(Long id) {
        return ownership.ownerOf(id).map(CaseAssignmentEntity::getOwnerUserId).orElse(null);
    }

    private List<CaseAssignmentEventEntity> events(Long id) {
        return history.findByCaseRecordIdOrderByCreatedAtDescIdDesc(id);
    }

    // ------------------------------------------------------------ the organization follows the status

    @Test
    void theResponsibleOrganizationFollowsTheWorkflowStatusAutomatically() {
        Long id = upcoming();
        alice();

        assertEquals(OwningTeam.PRISM, team(id));
        assertNull(operator(id), "nobody is assigned at first");

        received(id);
        assertEquals(OwningTeam.PRISM, team(id));

        processing(id);
        assertEquals(OwningTeam.PRISM, team(id));

        processed(id);
        assertEquals(OwningTeam.BMS, team(id));

        bea();
        workflow.markCompleted(fresh(id));
        assertEquals(OwningTeam.BMS, team(id));
        assertEquals(PatientStatus.COMPLETED, fresh(id).getPatientStatus());
    }

    // ------------------------------------------------------------ operators are picked by whoever moves the case

    @Test
    void markReceivedAssignsThePrismUserWhoClickedIt() {
        Long id = upcoming();
        alice();

        received(id);

        CaseAssignmentEntity row = assignments.findByCaseRecordId(id).orElseThrow();
        assertEquals("alice", row.getOwnerUserId());
        assertEquals("ALICE", row.getOwnerName());
        assertEquals(OwningTeam.PRISM, row.getTeam());

        CaseAssignmentEventEntity entry = events(id).get(0);
        assertEquals("AUTO_ASSIGNED", entry.getEventType());
        assertEquals("Images marked received", entry.getNote());
        assertEquals("alice", entry.getActor());
        assertTrue(audit.findAll().stream().anyMatch(a -> "CASE_ASSIGNED".equals(a.getEventType())), "it is on the timeline too");
    }

    @Test
    void movingACaseIntoProcessingAssignsThePrismUserWhoDidItAndReplacesTheEarlierOperator() {
        Long id = upcoming();
        alice();
        received(id);
        assertEquals("alice", operator(id));

        carol();
        processing(id);

        assertEquals("carol", operator(id));
        assertEquals(2, events(id).size());
        assertEquals("ALICE", events(id).get(0).getFromName(), "who held it before is kept");
    }

    @Test
    void doingTheSameStepAgainDoesNotAddHistory() {
        Long id = upcoming();
        alice();
        received(id);
        int before = events(id).size();

        // returning from a blocked state into processing by the person who already holds the case changes nothing
        CaseRecordEntity c = fresh(id);
        c.setPatientStatus(PatientStatus.ON_HOLD);
        c.setNotes("blocked for the test");
        cases.save(c);

        workflow.returnToProcessing(fresh(id));

        assertEquals("alice", operator(id));
        assertEquals(before, events(id).size(), "same person, same case: no new assignment");
    }

    @Test
    void aPersonWhoIsNotPrismIsNeverMadeTheOperator() {
        Long id = upcoming();
        as("stray", "ROLE_USER");

        received(id);

        assertEquals(PatientStatus.ACQUIRED, fresh(id).getPatientStatus(), "the step itself still works");
        assertNull(operator(id));
        assertTrue(events(id).isEmpty());
    }

    // ------------------------------------------------------------ the hand-over to BMS

    @Test
    void whenTheCaseIsProcessedBmsOwnsItTheOperatorIsClearedAndBmsStartsUnassigned() {
        Long id = upcoming();
        alice();
        received(id);
        processing(id);
        assertEquals("alice", operator(id));

        processed(id);

        assertEquals(OwningTeam.BMS, team(id));
        assertNull(operator(id), "no Prism operator and no BMS operator until BMS assigns one");
        assertTrue(assignments.findByCaseRecordId(id).isEmpty(), "the row is gone, not just hidden");
    }

    @Test
    void theHandOverKeepsTheDepartingOperatorInTheHistoryAndTheAuditTrail() {
        Long id = upcoming();
        alice();
        received(id);
        processing(id);
        processed(id);

        CaseAssignmentEventEntity handOver = events(id).get(0);

        assertEquals("TEAM_TRANSFER", handOver.getEventType());
        assertEquals(OwningTeam.PRISM, handOver.getFromTeam());
        assertEquals(OwningTeam.BMS, handOver.getToTeam());
        assertEquals("alice", handOver.getFromUserId());
        assertEquals("ALICE", handOver.getFromName());
        assertNull(handOver.getToUserId());

        var line = audit.findAll().stream().filter(a -> "CASE_TEAM_TRANSFERRED".equals(a.getEventType())).findFirst().orElseThrow();
        assertEquals("PRISM", line.getOldValue());
        assertEquals("BMS", line.getNewValue());
        assertTrue(line.getMessage().contains("ALICE"), "the audit line names the cleared operator: " + line.getMessage());
        assertTrue(events(id).stream().anyMatch(e -> "AUTO_ASSIGNED".equals(e.getEventType())), "earlier history is still there");
    }

    @Test
    void aHandOverWithNoOperatorIsStillRecorded() {
        Long id = upcoming();
        as("stray", "ROLE_USER");
        received(id);
        processing(id);
        processed(id);

        CaseAssignmentEventEntity handOver = events(id).get(0);

        assertEquals("TEAM_TRANSFER", handOver.getEventType());
        assertNull(handOver.getFromUserId());
    }

    @Test
    void bmsAssignsItsOwnOperatorExplicitlyAndCompletingTheCaseKeepsIt() {
        Long id = upcoming();
        alice();
        received(id);
        processing(id);
        processed(id);

        bea();
        ownership.assign(id, "ben", "taking this one");

        assertEquals("ben", operator(id));
        assertEquals(OwningTeam.BMS, assignments.findByCaseRecordId(id).orElseThrow().getTeam());

        workflow.markCompleted(fresh(id));

        assertEquals("ben", operator(id), "BMS keeps responsibility for a completed case");
    }

    @Test
    void whileBmsOwnsTheCaseOnlyBmsPeopleCanBeAssignedAndPrismStaffCannotAssign() {
        Long id = upcoming();
        alice();
        received(id);
        processing(id);
        processed(id);

        bea();
        var notBms = assertThrows(InvalidWorkflowTransitionException.class, () -> ownership.assign(id, "carol", null));
        assertTrue(notBms.getMessage().contains("not a member of BMS"), notBms.getMessage());

        alice();
        var wrongSide = assertThrows(InvalidWorkflowTransitionException.class, () -> ownership.assign(id, "ben", null));
        assertTrue(wrongSide.getMessage().contains("BMS staff or an administrator"), wrongSide.getMessage());
        assertNull(operator(id));
    }

    @Test
    void anAdministratorCanAssignOnEitherSideButStillOnlyToThatSidesPeople() {
        Long id = upcoming();
        pat();

        ownership.assign(id, "carol", "admin choice");
        assertEquals("carol", operator(id));
        assertThrows(InvalidWorkflowTransitionException.class, () -> ownership.assign(id, "ben", null), "a BMS person cannot work a Prism-owned case");

        pat();
        received(id);
        processing(id);
        processed(id);

        pat();
        ownership.assign(id, "ben", null);
        assertEquals("ben", operator(id));
        assertThrows(InvalidWorkflowTransitionException.class, () -> ownership.assign(id, "alice", null));
    }

    // ------------------------------------------------------------ manual reassignment while Prism owns the case

    @Test
    void thePrismOperatorCanHandTheCaseToAnotherPrismUserButNotToBmsOrToAReadOnlyAccount() {
        Long id = upcoming();
        alice();
        received(id);

        ownership.assign(id, "carol", "handing over");
        assertEquals("carol", operator(id));
        assertEquals("ASSIGNED", events(id).get(0).getEventType(), "a hand-over by hand is not recorded as automatic");

        carol();
        assertThrows(InvalidWorkflowTransitionException.class, () -> ownership.assign(id, "ben", null), "BMS people are not Prism operators");
        assertThrows(InvalidWorkflowTransitionException.class, () -> ownership.assign(id, "watcher", null), "read-only");
        assertThrows(InvalidWorkflowTransitionException.class, () -> ownership.assign(id, "stray", null), "not in the Prism group");
        assertEquals("carol", operator(id));
    }

    @Test
    void anotherPrismUserCannotTakeOverACaseThatSomeoneHolds() {
        Long id = upcoming();
        alice();
        received(id);

        carol();
        var ex = assertThrows(InvalidWorkflowTransitionException.class, () -> ownership.assign(id, "carol", null));

        assertTrue(ex.getMessage().contains("assigned to ALICE"), ex.getMessage());
        assertEquals("alice", operator(id));
    }

    @Test
    void viewersAndBmsStaffCannotAssignAPrismCase() {
        Long id = upcoming();

        as("watcher", "ROLE_VIEWER", "GROUP_PRISM");
        assertThrows(AccessDeniedException.class, () -> ownership.assign(id, "alice", null));

        bea();
        assertThrows(InvalidWorkflowTransitionException.class, () -> ownership.assign(id, "alice", null));
        assertNull(operator(id));
    }

    // ------------------------------------------------------------ other moves

    @Test
    void movingACaseBackFromProcessedHandsItBackToPrismWithNoBmsOperatorLeft() {
        Long id = upcoming();
        alice();
        received(id);
        processing(id);
        processed(id);

        bea();
        ownership.assign(id, "bea", null);
        assertEquals("bea", operator(id));

        carol();
        workflow.rollbackWorkflowStatus(fresh(id), PatientStatus.PROCESSING, "re-check the output", "carol");

        assertEquals(OwningTeam.PRISM, team(id));
        assertEquals("carol", operator(id), "the Prism user who moved it into Processing is the operator");
        assertTrue(events(id).stream().anyMatch(e -> "TEAM_TRANSFER".equals(e.getEventType()) && e.getFromTeam() == OwningTeam.BMS
                && "bea".equals(e.getFromUserId())), "the BMS operator who held it is in the history");
    }

    @Test
    void aProcessedCaseThatIsBlockedBecomesPrismsToFix() {
        Long id = upcoming();
        alice();
        received(id);
        processing(id);
        processed(id);

        carol();
        workflow.markCaseAsError(fresh(id), "the report needs a correction");

        assertEquals(PatientStatus.ON_HOLD, fresh(id).getPatientStatus());
        assertEquals(OwningTeam.PRISM, team(id));
        assertNull(operator(id), "no one is chosen by a block");
    }

    @Test
    void anAssignmentLeftByTheOtherTeamIsNeverShown() {
        Long id = upcoming();
        alice();
        received(id);
        assertEquals("alice", operator(id));

        // as if the clean-up after a hand-over had not run: a Prism row on a case that BMS owns now
        jdbc.update("update case_record set patient_status = 'PROCESSED' where id = ?", id);

        assertEquals(OwningTeam.BMS, team(id));
        assertNull(operator(id), "Prism's assignment does not show as BMS's operator");
        assertFalse(ownership.ownedBy("alice").stream().anyMatch(a -> a.getCaseRecordId().equals(id)));
    }

    @Test
    void aCancelledCaseHasNoResponsibleTeamAndCannotBeAssigned() {
        Long id = upcoming();
        jdbc.update("update case_record set patient_status = 'CANCELLED' where id = ?", id);

        pat();
        assertTrue(ownership.teamOf(id).isEmpty());
        assertThrows(InvalidWorkflowTransitionException.class, () -> ownership.assign(id, "alice", null));
    }
}
