package com.bms.processing.service.discovery;

import com.bms.processing.entity.CaseRecordEntity;
import com.bms.processing.entity.DicomDiscoveryEndpointEntity;
import com.bms.processing.entity.DiscoveredStudyEntity;
import com.bms.processing.model.DiscoveryMethod;
import com.bms.processing.model.StudyCompleteness;
import com.bms.processing.model.StudyReviewStatus;
import com.bms.processing.repository.CaseRecordRepository;
import com.bms.processing.repository.DicomDiscoveryEndpointRepository;
import com.bms.processing.repository.DiscoveredStudyRepository;
import com.bms.processing.service.discovery.IncomingStudyService.Filter;
import com.bms.processing.service.discovery.IncomingStudyService.Queue;
import com.bms.processing.support.MutableClock;
import com.bms.processing.support.ScratchPostgres;
import com.bms.processing.support.SyntheticData;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The discovery queries on real PostgreSQL, on a schema built only by the migrations. H2 accepts things PostgreSQL
 * rejects (a null bind parameter in "(:x is null or ...)" was one such defect found in the browser tests), so every
 * query path is exercised here with null and non-null values. Skipped unless a disposable PostgreSQL is configured.
 */
@EnabledIfEnvironmentVariable(named = "PRISM_TEST_PG_ADMIN_URL", matches = ".+")
@DataJpaTest(properties = {"spring.jpa.hibernate.ddl-auto=validate", "spring.jpa.show-sql=false"})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({StudyIngestService.class, com.bms.processing.service.AuditEventService.class, DiscoveryPostgresQueryTest.Config.class})
class DiscoveryPostgresQueryTest {

    @TestConfiguration
    static class Config {
        @Bean
        MutableClock clock() {
            return new MutableClock(Instant.parse("2026-10-01T12:00:00Z"));
        }
    }

    private static String database;

    @DynamicPropertySource
    static void migratedDatabase(DynamicPropertyRegistry registry) throws Exception {
        database = ScratchPostgres.createMigrated("prism_q_");

        registry.add("spring.datasource.url", () -> ScratchPostgres.url(database));
        registry.add("spring.datasource.username", () -> ScratchPostgres.USER);
        registry.add("spring.datasource.password", () -> ScratchPostgres.PASSWORD);
    }

    @AfterAll
    static void drop() {
        ScratchPostgres.drop(database);
    }

    @Autowired StudyIngestService ingest;
    @Autowired DiscoveredStudyRepository studies;
    @Autowired DicomDiscoveryEndpointRepository endpoints;
    @Autowired CaseRecordRepository cases;

    private static final Instant NOW = Instant.parse("2026-10-01T12:00:00Z");

    private DicomDiscoveryEndpointEntity endpoint() {
        DicomDiscoveryEndpointEntity e = new DicomDiscoveryEndpointEntity();
        e.setName("Synthetic");
        e.setMethod(DiscoveryMethod.QIDO_ONLY);
        e.setCreatedAt(NOW);
        return endpoints.save(e);
    }

    @Test
    void ingestingStudiesWithAndWithoutIdentifiersWorksOnPostgreSql() {
        DicomDiscoveryEndpointEntity endpoint = endpoint();

        CaseRecordEntity record = SyntheticData.adultCase("PG1");
        record.setPatientId("TEST-PG1");
        cases.save(record);

        List<DiscoveredStudyData> data = List.of(
                new DiscoveredStudyData("1.9.1", "TEST-PG1", null, "TESTPATIENT^SYNTHETIC", LocalDate.of(1980, 1, 1), "F", "ACC1",
                        LocalDate.of(2026, 10, 1), null, null, "MR", 3, 100),
                // nothing but a UID: every optional identifier is null
                new DiscoveredStudyData("1.9.2", null, null, null, null, null, null, null, null, null, null, null, null),
                // same accession as the first: a possible duplicate
                new DiscoveredStudyData("1.9.3", "TEST-PG1", null, "TESTPATIENT^SYNTHETIC", LocalDate.of(1980, 1, 1), "F", "ACC1",
                        LocalDate.of(2026, 10, 1), null, null, "MR", 3, 100));

        var summary = ingest.ingest(endpoint, data, NOW);
        ingest.ingest(endpoint, data, NOW.plusSeconds(300)); // the second pass can see the duplicate

        assertEquals(3, summary.created());
        assertEquals(3, studies.count());

        DiscoveredStudyEntity bare = studies.findByEndpointIdAndStudyInstanceUid(endpoint.getId(), "1.9.2").orElseThrow();
        assertEquals(StudyCompleteness.UNVERIFIED, bare.getCompleteness());
        assertEquals(StudyReviewStatus.UNMATCHED, bare.getReviewStatus());

        assertTrue(studies.findByEndpointIdAndStudyInstanceUid(endpoint.getId(), "1.9.1").orElseThrow().isPossibleDuplicate());
    }

    @Test
    void everyQueueAndFilterQueryRunsOnPostgreSql() {
        DicomDiscoveryEndpointEntity endpoint = endpoint();
        ingest.ingest(endpoint, List.of(new DiscoveredStudyData("1.8.1", "TEST-PG9", null, "X^Y", null, null, null,
                LocalDate.of(2026, 10, 1), null, null, "MR", 1, 10)), NOW);

        for (Queue queue : Queue.values()) {
            studies.findAll(IncomingStudyService.specification(Filter.of(queue)));
            studies.count(IncomingStudyService.specification(new Filter(queue, endpoint.getId(), "Some Site",
                    LocalDate.of(2026, 1, 1), LocalDate.of(2026, 12, 31), "x")));
            studies.count(IncomingStudyService.specification(new Filter(queue, null, null, null, null, null)));
        }

        studies.findByEndpointIdAndCompletenessAndLastSeenAtBefore(endpoint.getId(), StudyCompleteness.STABILIZING, NOW);
        studies.detachFromCase(123L);
        studies.findByMatchCaseId(123L);
        studies.countByReviewStatus(StudyReviewStatus.MATCHED);
        studies.countByCompleteness(StudyCompleteness.STABLE);

        cases.findByStudyInstanceUidAndDeletionStatus("1.2.3", "ACTIVE");
        cases.findByPatientIdIgnoreCaseAndDeletionStatus("TEST-1", "ACTIVE");
        cases.findByAccessionNumberIgnoreCaseAndDeletionStatus("ACC", "ACTIVE");
        cases.findByPatientLastNameIgnoreCaseAndDateOfBirthAndDeletionStatus("X", LocalDate.of(1980, 1, 1), "ACTIVE");
    }
}
