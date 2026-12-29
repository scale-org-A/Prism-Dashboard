package com.bms.processing.service.sla;

import com.bms.processing.entity.CaseBlockedIntervalEntity;
import com.bms.processing.entity.CaseIssueEntity;
import com.bms.processing.entity.CaseRecordEntity;
import com.bms.processing.model.CaseIssueSource;
import com.bms.processing.model.CaseIssueStatus;
import com.bms.processing.model.CaseIssueType;
import com.bms.processing.model.PatientStatus;
import com.bms.processing.repository.CaseBlockedIntervalRepository;
import com.bms.processing.repository.CaseIssueRepository;
import com.bms.processing.repository.CaseRecordRepository;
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

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** Every change of a case issue that starts or stops a block is recorded, whichever code path made it. */
@DataJpaTest(properties = "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({CaseIssueBlockListener.class, CaseIssueBlockListenerTest.Config.class})
class CaseIssueBlockListenerTest {

    @TestConfiguration
    static class Config {
        @Bean
        MutableClock clock() {
            return new MutableClock(Instant.parse("2026-10-19T13:00:00Z"));
        }
    }

    private static final Instant START = Instant.parse("2026-10-19T13:00:00Z");

    @Autowired CaseRecordRepository cases;
    @Autowired CaseIssueRepository issues;
    @Autowired CaseBlockedIntervalRepository intervals;
    @Autowired JdbcTemplate jdbc;
    @Autowired MutableClock clock;
    @Autowired org.springframework.transaction.PlatformTransactionManager transactionManager;

    private CaseRecordEntity record;

    @BeforeEach
    void setUp() {
        clock.set(START);
        record = SyntheticData.adultCase("B1");
        record.setPatientStatus(PatientStatus.PROCESSING);
        record = cases.save(record);
    }

    @AfterEach
    void tearDown() {
        jdbc.update("delete from case_blocked_interval");
        jdbc.update("delete from case_issue");
        jdbc.update("delete from case_record");
    }

    private CaseIssueEntity issue(boolean blocking, CaseIssueStatus status) {
        CaseIssueEntity i = new CaseIssueEntity();
        i.setCaseRecord(record);
        i.setIssueSource(CaseIssueSource.OTHER);
        i.setIssueType(CaseIssueType.OTHER);
        i.setBlocking(blocking);
        i.setStatus(status);
        i.setTitle("Synthetic issue");
        i.setDescription("Synthetic description");

        return issues.save(i);
    }

    private List<CaseBlockedIntervalEntity> recorded() {
        return intervals.findByCaseRecordIdOrderByStartedAtAsc(record.getId());
    }

    @Test
    void anActiveBlockingIssueOpensAnIntervalAtTheTimeItWasRaised() {
        CaseIssueEntity i = issue(true, CaseIssueStatus.ACTIVE);

        List<CaseBlockedIntervalEntity> list = recorded();

        assertEquals(1, list.size());
        assertEquals(START, list.get(0).getStartedAt());
        assertNull(list.get(0).getEndedAt());
        assertEquals(i.getId(), list.get(0).getIssueId());
        assertEquals(record.getId(), list.get(0).getCaseRecordId());
    }

    @Test
    void anIssueThatDoesNotBlockOpensNothing() {
        issue(false, CaseIssueStatus.ACTIVE);

        assertEquals(0, recorded().size());
    }

    @Test
    void resolvingTheIssueClosesTheIntervalAtTheTimeItWasResolved() {
        CaseIssueEntity i = issue(true, CaseIssueStatus.ACTIVE);

        clock.advance(Duration.ofHours(26));
        i.setStatus(CaseIssueStatus.RESOLVED);
        issues.save(i);

        List<CaseBlockedIntervalEntity> list = recorded();

        assertEquals(1, list.size());
        assertEquals(START.plus(Duration.ofHours(26)), list.get(0).getEndedAt());
    }

    @Test
    void anIssueThatStopsBlockingWhileStillActiveClosesTheIntervalAndOneThatStartsBlockingOpensAnother() {
        CaseIssueEntity i = issue(true, CaseIssueStatus.ACTIVE);

        clock.advance(Duration.ofHours(1));
        i.setBlocking(false);
        issues.save(i);
        assertEquals(START.plus(Duration.ofHours(1)), recorded().get(0).getEndedAt(), "no longer blocks");

        clock.advance(Duration.ofHours(1));
        i.setBlocking(true);
        issues.save(i);

        List<CaseBlockedIntervalEntity> list = recorded();
        assertEquals(2, list.size(), "blocking again is a second interval");
        assertEquals(START.plus(Duration.ofHours(2)), list.get(1).getStartedAt());
        assertNull(list.get(1).getEndedAt());
    }

    @Test
    void anIssueRaisedAlreadyResolvedOpensNothing() {
        issue(true, CaseIssueStatus.RESOLVED);

        assertEquals(0, recorded().size());
    }

    @Test
    void deletingAnActiveBlockingIssueClosesItsInterval() {
        CaseIssueEntity i = issue(true, CaseIssueStatus.ACTIVE);

        clock.advance(Duration.ofHours(3));
        issues.delete(i);

        assertEquals(START.plus(Duration.ofHours(3)), recorded().get(0).getEndedAt());
    }

    @Test
    void deletingTheIssuesOfACaseInBulkClosesEveryOpenInterval() {
        issue(true, CaseIssueStatus.ACTIVE);
        issue(true, CaseIssueStatus.ACTIVE);

        clock.advance(Duration.ofHours(2));
        new org.springframework.transaction.support.TransactionTemplate(transactionManager)
                .executeWithoutResult(status -> issues.deleteByCaseRecord(record));

        List<CaseBlockedIntervalEntity> list = recorded();
        assertEquals(2, list.size());
        list.forEach(c -> assertEquals(START.plus(Duration.ofHours(2)), c.getEndedAt()));
    }

    @Test
    void severalIssuesBlockingAtOnceEachHaveTheirOwnInterval() {
        issue(true, CaseIssueStatus.ACTIVE);
        clock.advance(Duration.ofHours(1));
        issue(true, CaseIssueStatus.ACTIVE);

        assertEquals(2, recorded().size());
    }

    @Test
    void editingAnIssueWithoutChangingWhetherItBlocksChangesNothing() {
        CaseIssueEntity i = issue(true, CaseIssueStatus.ACTIVE);

        clock.advance(Duration.ofHours(1));
        i.setTitle("A better title");
        issues.save(i);

        List<CaseBlockedIntervalEntity> list = recorded();
        assertEquals(1, list.size());
        assertNull(list.get(0).getEndedAt());
    }

    @Test
    void theIntervalsGoWhenTheCaseIsPurged() {
        issue(true, CaseIssueStatus.ACTIVE);

        new BlockedIntervalCasePurger(intervals).purge(record.getId());

        assertEquals(0, recorded().size());
    }
}
