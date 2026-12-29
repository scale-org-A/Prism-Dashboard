package com.bms.processing.service.queue;

import com.bms.processing.config.AccessPolicy;
import com.bms.processing.entity.CaseIssueEntity;
import com.bms.processing.entity.CaseRecordEntity;
import com.bms.processing.model.CaseIssueSource;
import com.bms.processing.model.CaseIssueStatus;
import com.bms.processing.model.CaseIssueType;
import com.bms.processing.repository.CaseIssueRepository;
import com.bms.processing.repository.CaseRecordRepository;
import com.bms.processing.service.AuditEventService;
import com.bms.processing.service.CaseIssueService;
import com.bms.processing.service.CurrentUserService;
import com.bms.processing.service.queue.QueueModel.Snapshot;
import com.bms.processing.support.MutableClock;
import com.bms.processing.support.SyntheticData;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The blocking-issues card read each issue's case outside a transaction. The case was lazy, so the read threw
 * LazyInitializationException, which the queue service logs and swallows: the card silently vanished from the Overview and
 * no test noticed. This runs the provider the way the page does (no surrounding transaction, real service and repository).
 */
@DataJpaTest(properties = "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({CaseIssueService.class, AuditEventService.class, CurrentUserService.class, AccessPolicy.class,
        BlockingIssuesQueueIntegrationTest.Config.class})
class BlockingIssuesQueueIntegrationTest {

    @TestConfiguration
    @EnableMethodSecurity
    static class Config {
        @Bean
        MutableClock clock() {
            return new MutableClock(Instant.parse("2026-10-01T12:00:00Z"));
        }
    }

    @Autowired CaseIssueService issues;
    @Autowired CaseIssueRepository issueRepository;
    @Autowired CaseRecordRepository caseRepository;

    @AfterEach
    void tearDown() {
        issueRepository.deleteAll();
        caseRepository.deleteAll();
    }

    private void issue(String suffix, boolean blocking, boolean pendingDeletion) {
        CaseRecordEntity c = SyntheticData.adultCase(suffix);

        if (pendingDeletion) {
            c.setDeletionStatus(CaseRecordEntity.DELETION_PENDING);
        }

        c = caseRepository.save(c);

        CaseIssueEntity i = new CaseIssueEntity();
        i.setCaseRecord(c);
        i.setIssueSource(CaseIssueSource.OTHER);
        i.setIssueType(CaseIssueType.OTHER);
        i.setStatus(CaseIssueStatus.ACTIVE);
        i.setBlocking(blocking);
        i.setTitle("Synthetic issue " + suffix);
        i.setDescription("synthetic");
        issueRepository.save(i);
    }

    @Test
    @WithMockUser(username = "user", roles = "USER")
    void theCardListsActiveBlockingIssuesWithTheirCasesAndSkipsOthers() {
        issue("A", true, false);
        issue("B", true, false);
        issue("C", false, false);
        issue("D", true, true);

        Snapshot snapshot = new QueueProviders.BlockingIssues(issues).snapshot();

        assertEquals(2, snapshot.count(), "two active blocking issues on cases that are not pending deletion");
        assertEquals("/errors", snapshot.route());
        assertEquals(2, snapshot.rows().size());
        assertEquals(Long.class, snapshot.rows().get(0).id().getClass());
    }
}
