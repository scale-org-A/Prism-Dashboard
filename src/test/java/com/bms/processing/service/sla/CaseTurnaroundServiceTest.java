package com.bms.processing.service.sla;

import com.bms.processing.config.AccessPolicy;
import com.bms.processing.entity.CaseIssueEntity;
import com.bms.processing.entity.CaseRecordEntity;
import com.bms.processing.model.CaseIssueSource;
import com.bms.processing.model.CaseIssueStatus;
import com.bms.processing.model.CaseIssueType;
import com.bms.processing.model.PatientStatus;
import com.bms.processing.repository.CaseIssueRepository;
import com.bms.processing.repository.CaseRecordRepository;
import com.bms.processing.service.sla.CaseTurnaround.Phase;
import com.bms.processing.service.sla.CaseTurnaround.Result;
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
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZonedDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Turnaround from real records: the status history and the blocked intervals are written by the listeners as the cases and
 * issues change, and the service reads them back. Reference week: Monday 19 October 2026, no holiday.
 */
@DataJpaTest(properties = "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({CaseTurnaroundService.class, CaseHistoryAssembler.class, com.bms.processing.service.CaseStatusEventListener.class,
        CaseIssueBlockListener.class, AccessPolicy.class, CaseTurnaroundServiceTest.Config.class})
@WithMockUser(username = "nurse", roles = "USER")
class CaseTurnaroundServiceTest {

    @TestConfiguration
    @EnableMethodSecurity
    static class Config {
        @Bean
        MutableClock clock() {
            return new MutableClock(at(19, 8, 0));
        }
    }

    private static Instant at(int day, int hour, int minute) {
        return ZonedDateTime.of(2026, 10, day, hour, minute, 0, 0, PrismBusinessCalendar.ZONE).toInstant();
    }

    @Autowired CaseTurnaroundService turnaround;
    @Autowired CaseRecordRepository cases;
    @Autowired CaseIssueRepository issues;
    @Autowired JdbcTemplate jdbc;
    @Autowired MutableClock clock;

    @BeforeEach
    void setUp() {
        clock.set(at(19, 8, 0));
    }

    @AfterEach
    void tearDown() {
        jdbc.update("delete from case_blocked_interval");
        jdbc.update("delete from case_issue");
        jdbc.update("delete from vendor_status_event");
        jdbc.update("delete from case_status_event");
        jdbc.update("delete from audit_event");
        jdbc.update("delete from case_record");
    }

    /** A case that becomes ACQUIRED at the current clock time. */
    private CaseRecordEntity acquiredNow(String suffix) {
        CaseRecordEntity c = SyntheticData.adultCase(suffix);
        c.setPatientStatus(PatientStatus.UPCOMING);
        c = cases.save(c);

        c.setPatientStatus(PatientStatus.ACQUIRED);

        return cases.save(c);
    }

    private CaseIssueEntity blockingIssue(CaseRecordEntity c) {
        CaseIssueEntity i = new CaseIssueEntity();
        i.setCaseRecord(c);
        i.setIssueSource(CaseIssueSource.OTHER);
        i.setIssueType(CaseIssueType.MISSING_DATA);
        i.setBlocking(true);
        i.setTitle("Synthetic blocker");
        i.setDescription("Synthetic description");

        return issues.save(i);
    }

    private void resolve(CaseIssueEntity i) {
        i.setStatus(CaseIssueStatus.RESOLVED);
        issues.save(i);
    }

    @Test
    void aCaseAcquiredMondayMorningIsDueThreeBusinessDaysLaterAndOverdueAfterThat() {
        CaseRecordEntity c = acquiredNow("T1");

        clock.set(at(20, 12, 0));
        Result midway = turnaround.forCase(c);
        assertEquals(Phase.RUNNING, midway.phase());
        assertEquals(at(19, 8, 0), midway.startedAt());
        assertEquals(at(21, 18, 0), midway.deadline());
        assertFalse(midway.overdue());

        clock.set(at(22, 9, 0));
        assertTrue(turnaround.forCase(c).overdue());
    }

    @Test
    void timeBlockedByAnIssueIsRecordedAndPausesTheClockUntilItIsResolved() {
        CaseRecordEntity c = acquiredNow("T2");

        clock.set(at(19, 12, 0));
        CaseIssueEntity blocker = blockingIssue(c);

        clock.set(at(20, 12, 0));
        resolve(blocker);

        clock.set(at(21, 18, 0));
        Result r = turnaround.forCase(c);

        assertEquals(Duration.ofHours(10), r.blockedOperating(), "Monday 12 to 6 PM and Tuesday 8 to 12");
        assertEquals(Duration.ofHours(20), r.actionable());
        assertEquals(at(22, 18, 0), r.deadline());
        assertFalse(r.overdue(), "the original three days are up, the actionable ones are not");
        assertEquals(at(19, 8, 0), r.startedAt(), "the acquisition time is kept");
        assertFalse(r.blockedDerived(), "the block was recorded, not worked out afterwards");
    }

    @Test
    void aCaseThatIsBlockedNowIsPausedAndNotOverdueHoweverLongItHasBeenWaiting() {
        CaseRecordEntity c = acquiredNow("T3");

        clock.set(at(19, 14, 0));
        blockingIssue(c);

        clock.set(at(23, 17, 0));
        Result r = turnaround.forCase(c);

        assertEquals(Phase.PAUSED, r.phase());
        assertTrue(r.blockedNow());
        assertFalse(r.overdue());
    }

    @Test
    void resolvingTheIssueResumesTheClock() {
        CaseRecordEntity c = acquiredNow("T4");

        clock.set(at(19, 14, 0));
        CaseIssueEntity blocker = blockingIssue(c);

        clock.set(at(21, 14, 0));
        resolve(blocker);

        clock.set(at(23, 18, 1));
        Result r = turnaround.forCase(c);

        assertEquals(Phase.RUNNING, r.phase());
        assertTrue(r.overdue(), "Wed 14:00 + 24 actionable hours = Fri 18:00, now just past");
    }

    @Test
    void movingBetweenAcquiredAndProcessingKeepsTheOriginalStart() {
        CaseRecordEntity c = acquiredNow("T5");

        clock.set(at(20, 10, 0));
        c.setPatientStatus(PatientStatus.PROCESSING);
        c = cases.save(c);

        clock.set(at(21, 9, 0));
        Result r = turnaround.forCase(c);

        assertEquals(at(19, 8, 0), r.startedAt());
        assertEquals(at(21, 18, 0), r.deadline());
    }

    @Test
    void reachingProcessedStopsTheClockAndRecordsWhetherTheTargetWasMet() {
        CaseRecordEntity c = acquiredNow("T6");

        clock.set(at(21, 15, 0));
        c.setPatientStatus(PatientStatus.PROCESSED);
        c = cases.save(c);

        clock.set(at(30, 12, 0));
        Result r = turnaround.forCase(c);

        assertEquals(Phase.DONE, r.phase());
        assertEquals(at(21, 15, 0), r.stoppedAt());
        assertEquals(Boolean.TRUE, r.metTarget());
        assertFalse(r.overdue());
    }

    @Test
    void aBlockingIssueRaisedBeforeTheRecordsExistedIsDerivedFromItsOwnTimes() {
        CaseRecordEntity c = acquiredNow("T7");
        // an issue written by an older build: no interval was ever recorded for it
        CaseIssueEntity old = new CaseIssueEntity();
        old.setCaseRecord(c);
        old.setIssueSource(CaseIssueSource.OTHER);
        old.setIssueType(CaseIssueType.MISSING_DATA);
        old.setBlocking(true);
        old.setTitle("Older blocker");
        old.setDescription("Synthetic description");
        old.setCreatedAt(LocalDateTime.ofInstant(at(19, 12, 0), clock.getZone()));
        old = issues.save(old);
        jdbc.update("delete from case_blocked_interval"); // as if the listener had not existed yet

        clock.set(at(20, 9, 0));
        Result r = turnaround.forCase(c);

        assertTrue(r.blockedNow(), "still active, so still paused");
        assertTrue(r.blockedDerived(), "and said to be derived, not recorded");
        assertFalse(r.overdue());
    }

    @Test
    void severalCasesAreAnsweredTogetherEachOnItsOwnHistory() {
        CaseRecordEntity quick = acquiredNow("T8");
        clock.set(at(19, 12, 0));
        CaseRecordEntity later = acquiredNow("T9");

        clock.set(at(22, 9, 0));
        var results = turnaround.forCases(List.of(quick, later));

        assertTrue(results.get(quick.getId()).overdue());
        assertFalse(results.get(later.getId()).overdue(), "acquired four hours later, due Thursday noon");
        assertEquals(at(22, 12, 0), results.get(later.getId()).deadline());
    }

    @Test
    void aCaseNotAcquiredHasNoClock() {
        CaseRecordEntity c = SyntheticData.adultCase("T10");
        c.setPatientStatus(PatientStatus.UPCOMING);
        c = cases.save(c);

        assertEquals(Phase.NOT_STARTED, turnaround.forCase(c).phase());
    }

    @Test
    @WithMockUser(username = "sys", roles = "SYSTEM_ADMIN")
    void aSystemAdministratorWhoReadsNoPatientWorkCannotReadTurnaround() {
        assertThrows(AccessDeniedException.class, () -> turnaround.forCases(List.of(new CaseRecordEntity())));
    }

    @Test
    @WithMockUser(username = "stranger", roles = "SOMETHING_ELSE")
    void anAccountWithoutAnApplicationRoleCannotReadTurnaround() {
        assertThrows(AccessDeniedException.class, () -> turnaround.forCase(new CaseRecordEntity()));
    }
}
