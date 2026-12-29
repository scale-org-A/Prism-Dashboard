package com.bms.processing.service;

import com.bms.processing.config.AccessPolicy;
import com.bms.processing.entity.CaseIssueEntity;
import com.bms.processing.entity.CaseRecordEntity;
import com.bms.processing.model.CaseIssueSource;
import com.bms.processing.model.CaseIssueType;
import com.bms.processing.repository.CaseRecordRepository;
import com.bms.processing.service.DomainEvents.CaseIssueCreated;
import com.bms.processing.service.DomainEvents.CaseIssueResolved;
import com.bms.processing.support.SyntheticData;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Creating and resolving an issue publish events that carry ids and the blocking flag, never the issue's text. */
@DataJpaTest(properties = "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@RecordApplicationEvents
@Import({CaseIssueService.class, AuditEventService.class, AccessPolicy.class, CaseIssueEventsTest.Config.class})
class CaseIssueEventsTest {

    @TestConfiguration
    @EnableMethodSecurity
    static class Config {
    }

    @Autowired CaseIssueService issues;
    @Autowired CaseRecordRepository cases;
    @Autowired JdbcTemplate jdbc;
    @Autowired ApplicationEvents events;
    @Autowired PlatformTransactionManager transactionManager;

    @AfterEach
    void tearDown() {
        jdbc.update("delete from case_issue");
        jdbc.update("delete from audit_event");
        jdbc.update("delete from case_record");
    }

    private CaseIssueEntity raise(CaseRecordEntity patient, boolean blocking) {
        return issues.createIssue(patient, CaseIssueSource.ADMINISTRATIVE, CaseIssueType.MISSING_DATA, blocking, "Synthetic title", "Synthetic description", "tester");
    }

    @Test
    @WithMockUser(username = "tester", roles = "USER")
    void resolvingABlockingIssuePublishesAnEventWithIdsOnly() {
        CaseRecordEntity patient = cases.save(SyntheticData.adultCase("EV1"));
        CaseIssueEntity issue = raise(patient, true);

        issues.resolveIssue(issue, "tester", "fixed");

        List<CaseIssueResolved> resolved = events.stream(CaseIssueResolved.class).toList();

        assertEquals(1, resolved.size());
        assertEquals(issue.getId(), resolved.get(0).issueId());
        assertEquals(patient.getId(), resolved.get(0).caseId());
        assertTrue(resolved.get(0).blocking());
        assertEquals("tester", resolved.get(0).resolvedBy());
        assertEquals(1, events.stream(CaseIssueCreated.class).count(), "creating it is announced separately");
    }

    @Test
    @WithMockUser(username = "tester", roles = "USER")
    void resolvingANonBlockingIssueSaysSoInTheEvent() {
        CaseRecordEntity patient = cases.save(SyntheticData.adultCase("EV2"));

        issues.resolveIssue(raise(patient, false), "tester", "fixed");

        assertEquals(false, events.stream(CaseIssueResolved.class).findFirst().orElseThrow().blocking());
    }

    @Test
    @WithMockUser(username = "tester", roles = "USER")
    void resolvingBySourceAndTypePublishesOneEventPerResolvedIssue() {
        CaseRecordEntity patient = cases.save(SyntheticData.adultCase("EV3"));

        raise(patient, true);
        raise(patient, true);

        // in the application this is called from inside the transaction of the change that fixed the problem
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> issues.resolveActiveIssueBySourceAndType(
                patient, CaseIssueSource.ADMINISTRATIVE, CaseIssueType.MISSING_DATA, "tester", "fixed"));

        assertEquals(2, events.stream(CaseIssueResolved.class).count());
    }
}
