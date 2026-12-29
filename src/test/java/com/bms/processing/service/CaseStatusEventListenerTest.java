package com.bms.processing.service;

import com.bms.processing.entity.CaseRecordEntity;
import com.bms.processing.entity.CaseStatusEventEntity;
import com.bms.processing.entity.VendorStatusEventEntity;
import com.bms.processing.model.PatientStatus;
import com.bms.processing.model.ThirdPartyStatus;
import com.bms.processing.model.Vendor;
import com.bms.processing.repository.CaseRecordRepository;
import com.bms.processing.repository.CaseStatusEventRepository;
import com.bms.processing.repository.VendorStatusEventRepository;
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
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Every change of a case's status is recorded, whichever code path made it. */
@DataJpaTest(properties = "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({CaseStatusEventListener.class, CaseStatusEventListenerTest.Config.class})
@RecordApplicationEvents
class CaseStatusEventListenerTest {

    @TestConfiguration
    static class Config {
        @Bean
        MutableClock clock() {
            return new MutableClock(Instant.parse("2026-10-01T12:00:00Z"));
        }
    }

    private static final Instant START = Instant.parse("2026-10-01T12:00:00Z");

    @Autowired CaseRecordRepository cases;
    @Autowired CaseStatusEventRepository statusEvents;
    @Autowired VendorStatusEventRepository vendorEvents;
    @Autowired JdbcTemplate jdbc;
    @Autowired MutableClock clock;
    @Autowired ApplicationEvents applicationEvents;

    @BeforeEach
    void setUp() {
        clock.set(START);
    }

    @AfterEach
    void tearDown() {
        jdbc.update("delete from vendor_status_event");
        jdbc.update("delete from case_status_event");
        jdbc.update("delete from case_record");
    }

    private List<CaseStatusEventEntity> events(Long caseId) {
        return statusEvents.findByCaseRecordIdIn(List.of(caseId)).stream()
                .sorted(Comparator.comparing(CaseStatusEventEntity::getOccurredAt).thenComparing(CaseStatusEventEntity::getId))
                .toList();
    }

    private CaseRecordEntity newCase(PatientStatus status) {
        CaseRecordEntity c = SyntheticData.adultCase("1");
        c.setPatientStatus(status);
        return cases.save(c);
    }

    @Test
    @WithMockUser(username = "nurse")
    void creatingACaseRecordsItsFirstStatusWithNoPreviousOne() {
        CaseRecordEntity c = newCase(PatientStatus.UPCOMING);

        List<CaseStatusEventEntity> list = events(c.getId());

        assertEquals(1, list.size());
        assertNull(list.get(0).getFromStatus());
        assertEquals(PatientStatus.UPCOMING, list.get(0).getToStatus());
        assertEquals(START, list.get(0).getOccurredAt());
        assertEquals("nurse", list.get(0).getActor());
    }

    @Test
    @WithMockUser(username = "nurse")
    void aStatusChangeRecordsFromToTimeAndSignedInUser() {
        CaseRecordEntity c = newCase(PatientStatus.UPCOMING);

        clock.advance(Duration.ofHours(2));
        c.setPatientStatus(PatientStatus.ACQUIRED);
        cases.save(c);

        List<CaseStatusEventEntity> list = events(c.getId());

        assertEquals(2, list.size());
        assertEquals(PatientStatus.UPCOMING, list.get(1).getFromStatus());
        assertEquals(PatientStatus.ACQUIRED, list.get(1).getToStatus());
        assertEquals(START.plus(Duration.ofHours(2)), list.get(1).getOccurredAt());
    }

    @Test
    @WithMockUser(username = "nurse")
    void aSaveThatChangesOtherFieldsButNotTheStatusRecordsNothing() {
        CaseRecordEntity c = newCase(PatientStatus.UPCOMING);

        c.setNotes("only a note changed");
        cases.save(c);
        c.setPatientFirstName("Renamed");
        cases.save(c);

        assertEquals(1, events(c.getId()).size());
    }

    @Test
    @WithMockUser(username = "nurse")
    void theRecordedPreviousStatusIsTheDatabaseStateEvenWhenTheSavedCopyIsStale() {
        CaseRecordEntity c = newCase(PatientStatus.UPCOMING);

        // someone else already moved the case
        CaseRecordEntity other = cases.findById(c.getId()).orElseThrow();
        other.setPatientStatus(PatientStatus.ACQUIRED);
        cases.save(other);

        // a dialog opened earlier saves its stale copy with a different status
        c.setPatientStatus(PatientStatus.PROCESSING);
        cases.save(c);

        List<CaseStatusEventEntity> list = events(c.getId());

        assertEquals(PatientStatus.ACQUIRED, list.get(list.size() - 1).getFromStatus(), "from is what the database held, not what the stale copy believed");
        assertEquals(PatientStatus.PROCESSING, list.get(list.size() - 1).getToStatus());
    }

    @Test
    void backgroundWorkWithNoUserIsRecordedAsSystem() {
        CaseRecordEntity c = newCase(PatientStatus.UPCOMING);

        assertEquals("SYSTEM", events(c.getId()).get(0).getActor());
    }

    @Test
    @WithMockUser(username = "nurse")
    void vendorStatusChangesAreRecordedPerVendor() {
        CaseRecordEntity c = newCase(PatientStatus.PROCESSING);
        c.setImekaStatus(ThirdPartyStatus.NOT_SENT);
        c = cases.save(c);

        clock.advance(Duration.ofMinutes(30));
        c.setImekaStatus(ThirdPartyStatus.SENT);
        c.setDuramapStatus(ThirdPartyStatus.SENT);
        c = cases.save(c);

        clock.advance(Duration.ofHours(3));
        c.setImekaStatus(ThirdPartyStatus.UPLOADED);
        cases.save(c);

        List<VendorStatusEventEntity> imeka = vendorEvents.findByCaseRecordIdIn(List.of(c.getId())).stream()
                .filter(e -> e.getVendor() == Vendor.IMEKA)
                .sorted(Comparator.comparing(VendorStatusEventEntity::getOccurredAt).thenComparing(VendorStatusEventEntity::getId)).toList();

        assertEquals(List.of(ThirdPartyStatus.NOT_SENT, ThirdPartyStatus.SENT, ThirdPartyStatus.UPLOADED),
                imeka.stream().map(VendorStatusEventEntity::getToStatus).toList());
        assertEquals(ThirdPartyStatus.SENT, imeka.get(2).getFromStatus());

        long duramap = vendorEvents.findByCaseRecordIdIn(List.of(c.getId())).stream().filter(e -> e.getVendor() == Vendor.DURAMAP).count();
        assertEquals(1, duramap);
    }

    @Autowired org.springframework.transaction.PlatformTransactionManager transactionManager;

    @Test
    @WithMockUser(username = "nurse")
    void historyRowsCommitOrRollBackTogetherWithTheChange() {
        CaseRecordEntity c = newCase(PatientStatus.UPCOMING);
        var tx = new org.springframework.transaction.support.TransactionTemplate(transactionManager);

        tx.executeWithoutResult(status -> {
            CaseRecordEntity inTx = cases.findById(c.getId()).orElseThrow();
            inTx.setPatientStatus(PatientStatus.ACQUIRED);
            cases.saveAndFlush(inTx);
            status.setRollbackOnly();
        });

        assertEquals(1, events(c.getId()).size(), "the rolled-back move left no history");
        assertEquals(PatientStatus.UPCOMING, cases.findById(c.getId()).orElseThrow().getPatientStatus());

        tx.executeWithoutResult(status -> {
            CaseRecordEntity inTx = cases.findById(c.getId()).orElseThrow();
            inTx.setPatientStatus(PatientStatus.ACQUIRED);
            cases.save(inTx);
        });

        assertEquals(2, events(c.getId()).size(), "the committed move did");
    }
    // ------------------------------------------------------------ events for automation rules (10182026)

    @Test
    void creatingACasePublishesItsCreationOnceAndAStatusMovePublishesTheMoveWithTheTimeItHappened() {
        CaseRecordEntity c = SyntheticData.adultCase("EV1");
        c.setPatientStatus(PatientStatus.UPCOMING);
        c = cases.save(c);

        var created = applicationEvents.stream(DomainEvents.CaseCreated.class).toList();

        assertEquals(1, created.size());
        assertEquals(c.getId(), created.get(0).caseId());
        assertEquals(PatientStatus.UPCOMING, created.get(0).status());
        assertEquals(START, created.get(0).at());
        assertEquals(0, applicationEvents.stream(DomainEvents.CaseStatusChanged.class).count(), "a new case is not a move");

        clock.set(START.plusSeconds(90));
        c.setPatientStatus(PatientStatus.ACQUIRED);
        c = cases.save(c);

        var moves = applicationEvents.stream(DomainEvents.CaseStatusChanged.class).toList();

        assertEquals(1, moves.size());
        assertEquals(PatientStatus.UPCOMING, moves.get(0).from());
        assertEquals(PatientStatus.ACQUIRED, moves.get(0).to());
        assertEquals(START.plusSeconds(90), moves.get(0).at());
        assertEquals(1, applicationEvents.stream(DomainEvents.CaseCreated.class).count(), "a move does not announce a creation");

        c.setImekaStatus(ThirdPartyStatus.SENT);
        cases.save(c);

        assertEquals(1, applicationEvents.stream(DomainEvents.CaseStatusChanged.class).count(), "a vendor status is not a case move");
        assertEquals(1, applicationEvents.stream(DomainEvents.CaseCreated.class).count());
    }
}
