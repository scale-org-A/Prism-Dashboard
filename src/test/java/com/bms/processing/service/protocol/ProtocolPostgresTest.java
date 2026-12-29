package com.bms.processing.service.protocol;

import com.bms.processing.config.AccessPolicy;
import com.bms.processing.entity.CaseRecordEntity;
import com.bms.processing.entity.DicomDiscoveryEndpointEntity;
import com.bms.processing.entity.DiscoveredStudyEntity;
import com.bms.processing.entity.ProtocolRequirementEntity;
import com.bms.processing.entity.ProtocolRuleEntity;
import com.bms.processing.model.DiscoveryMethod;
import com.bms.processing.model.ProtocolAttribute;
import com.bms.processing.model.RequirementSeverity;
import com.bms.processing.model.StudyCompleteness;
import com.bms.processing.model.StudyReviewStatus;
import com.bms.processing.model.ValidationResult;
import com.bms.processing.repository.CaseRecordRepository;
import com.bms.processing.repository.DicomDiscoveryEndpointRepository;
import com.bms.processing.repository.DiscoveredStudyRepository;
import com.bms.processing.repository.ProtocolRequirementRepository;
import com.bms.processing.repository.ProtocolRuleRepository;
import com.bms.processing.repository.ProtocolValidationRepository;
import com.bms.processing.repository.StudySeriesRepository;
import com.bms.processing.service.AuditEventService;
import com.bms.processing.service.CaseIssueService;
import com.bms.processing.service.CurrentUserService;
import com.bms.processing.service.SystemSecurity;
import com.bms.processing.service.discovery.CFindDiscoveryClient;
import com.bms.processing.service.discovery.QidoRsDiscoveryClient;
import com.bms.processing.service.discovery.SeriesData;
import com.bms.processing.service.protocol.ProtocolValidationService.Outcome;
import com.bms.processing.service.protocol.ProtocolValidationService.OutcomeStatus;
import com.bms.processing.support.MutableClock;
import com.bms.processing.support.ScratchPostgres;
import com.bms.processing.support.SyntheticData;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

/** The protocol tables on real PostgreSQL, on a schema built only by the migrations (V7). */
@EnabledIfEnvironmentVariable(named = "PRISM_TEST_PG_ADMIN_URL", matches = ".+")
@DataJpaTest(properties = {"spring.jpa.hibernate.ddl-auto=validate", "spring.jpa.show-sql=false"})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({ProtocolValidationService.class, ProtocolValidationCasePurger.class, CaseIssueService.class, AuditEventService.class,
        CurrentUserService.class, AccessPolicy.class, ProtocolPostgresTest.Config.class})
class ProtocolPostgresTest {

    private static final Instant T0 = Instant.parse("2026-10-01T12:00:00Z");

    @TestConfiguration
    @EnableMethodSecurity
    static class Config {
        @Bean
        MutableClock clock() {
            return new MutableClock(T0);
        }
    }

    private static String database;

    @DynamicPropertySource
    static void migratedDatabase(DynamicPropertyRegistry registry) throws Exception {
        database = ScratchPostgres.createMigrated("prism_proto_");

        registry.add("spring.datasource.url", () -> ScratchPostgres.url(database));
        registry.add("spring.datasource.username", () -> ScratchPostgres.USER);
        registry.add("spring.datasource.password", () -> ScratchPostgres.PASSWORD);
    }

    @AfterAll
    static void drop() {
        ScratchPostgres.drop(database);
    }

    @Autowired ProtocolValidationService service;
    @Autowired ProtocolValidationCasePurger purger;
    @Autowired DiscoveredStudyRepository studies;
    @Autowired DicomDiscoveryEndpointRepository endpoints;
    @Autowired CaseRecordRepository cases;
    @Autowired ProtocolRuleRepository rules;
    @Autowired ProtocolRequirementRepository requirements;
    @Autowired StudySeriesRepository seriesRepository;
    @Autowired ProtocolValidationRepository validations;
    @Autowired PlatformTransactionManager transactionManager;
    @Autowired JdbcTemplate jdbc;
    @MockitoBean QidoRsDiscoveryClient qido;
    @MockitoBean CFindDiscoveryClient cfind;

    private DicomDiscoveryEndpointEntity endpoint;
    private ProtocolRuleEntity rule;

    @BeforeEach
    void setUp() throws Exception {
        endpoint = new DicomDiscoveryEndpointEntity();
        endpoint.setName("Synthetic archive");
        endpoint.setMethod(DiscoveryMethod.QIDO_ONLY);
        endpoint.setSiteName("Test Site");
        endpoint.setCreatedAt(T0);
        endpoint = endpoints.save(endpoint);

        rule = new ProtocolRuleEntity();
        rule.setName("Brain MRI");
        rule.setCreatedAt(T0);
        rule.setUpdatedAt(T0);
        rule = rules.save(rule);

        ProtocolRequirementEntity r = new ProtocolRequirementEntity();
        r.setRuleId(rule.getId());
        r.setName("FLAIR");
        r.setAttribute(ProtocolAttribute.SERIES_DESCRIPTION);
        r.setPattern("*FLAIR*");
        r.setSeverity(RequirementSeverity.BLOCKING);
        requirements.save(r);

        when(qido.listSeries(any(), anyString())).thenReturn(List.of(
                new SeriesData("1.2.3.1", 1, "MR", "SAG T1", null, null, null, 10),
                new SeriesData("1.2.3.2", 2, "MR", "AX FLAIR", null, null, null, 10)));
    }

    @AfterEach
    void tearDown() {
        jdbc.update("delete from protocol_validation");
        jdbc.update("delete from study_series");
        jdbc.update("delete from protocol_requirement");
        jdbc.update("delete from protocol_rule");
        jdbc.update("delete from discovered_study");
        jdbc.update("delete from dicom_discovery_endpoint");
        jdbc.update("delete from audit_event");
        jdbc.update("delete from case_issue");
        jdbc.update("delete from case_record");
    }

    private DiscoveredStudyEntity study(String uid, StudyReviewStatus status, Long caseId) {
        DiscoveredStudyEntity s = new DiscoveredStudyEntity();
        s.setEndpointId(endpoint.getId());
        s.setStudyInstanceUid(uid);
        s.setStudyDate(LocalDate.of(2026, 10, 1));
        s.setStudyDescription("MRI BRAIN");
        s.setModalities("MR");
        s.setFirstSeenAt(T0.minusSeconds(10_000));
        s.setLastSeenAt(T0.minusSeconds(9_000));
        s.setLastChangedAt(T0.minusSeconds(10_000));
        s.setCompleteness(StudyCompleteness.STABLE);
        s.setCompletenessBasis("synthetic");
        s.setReviewStatus(status);
        s.setMatchCaseId(caseId);

        return studies.save(s);
    }

    private Outcome engine(DiscoveredStudyEntity s) {
        return SystemSecurity.run(() -> service.validateStudy(s.getId(), ProtocolValidationService.ACTOR, true, false));
    }

    @Test
    void theEngineStoresASeriesCopyAndAResultOnRealPostgres() {
        DiscoveredStudyEntity s = study("1.1.1", StudyReviewStatus.DISCOVERED, null);

        Outcome outcome = engine(s);

        assertEquals(OutcomeStatus.VALIDATED, outcome.status());
        assertEquals(ValidationResult.PASS, outcome.validation().getResult());
        assertEquals(2, seriesRepository.countByStudyId(s.getId()));
        assertTrue(outcome.validation().getDetail().contains("AX FLAIR"));
    }

    @Test
    void twoRunsValidatingTheSameStudyAtOnceBothSucceedAndLeaveOneResult() throws Exception {
        DiscoveredStudyEntity s = study("1.1.2", StudyReviewStatus.DISCOVERED, null);
        int threads = 6;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);

        try {
            List<Future<Outcome>> futures = new ArrayList<>();

            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    start.await();

                    return engine(s);
                }));
            }

            start.countDown();

            for (Future<Outcome> f : futures) {
                assertEquals(OutcomeStatus.VALIDATED, f.get(60, TimeUnit.SECONDS).status());
            }

            assertEquals(1, validations.findByStudyId(s.getId()).size(), "one result per study and rule");
            assertEquals(2, seriesRepository.countByStudyId(s.getId()), "one copy of the series");
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void deletingAStudyRemovesItsSeriesAndResults() {
        DiscoveredStudyEntity s = study("1.1.3", StudyReviewStatus.DISCOVERED, null);
        engine(s);

        jdbc.update("delete from discovered_study where id = ?", s.getId());

        assertEquals(0, seriesRepository.count());
        assertEquals(0, validations.count());
    }

    @Test
    void deletingARuleKeepsTheResultsItProducedWithTheRuleNameAndVersion() {
        DiscoveredStudyEntity s = study("1.1.4", StudyReviewStatus.DISCOVERED, null);
        engine(s);

        jdbc.update("delete from protocol_rule where id = ?", rule.getId());

        var result = validations.findByStudyId(s.getId()).get(0);
        assertNull(result.getRuleId());
        assertEquals("Brain MRI", result.getRuleName());
        assertEquals(1, result.getRuleVersion());
        assertEquals(0, requirements.count(), "requirements go with their rule");
    }

    @Test
    void theDatabaseRefusesDuplicatesAndUnknownValues() {
        DiscoveredStudyEntity s = study("1.1.5", StudyReviewStatus.DISCOVERED, null);
        engine(s);

        assertThrows(DataIntegrityViolationException.class, () -> jdbc.update(
                "insert into protocol_validation (study_id, rule_id, rule_name, rule_version, result, evidence, evaluated_at) "
                        + "values (?, ?, 'x', 1, 'PASS', 'NONE', now())", s.getId(), rule.getId()), "one result per study and rule");
        assertThrows(DataIntegrityViolationException.class, () -> jdbc.update(
                "insert into study_series (study_id, series_instance_uid, fetched_at) values (?, '1.2.3.1', now())", s.getId()), "one row per series");
        assertThrows(DataIntegrityViolationException.class, () -> jdbc.update(
                "insert into protocol_validation (study_id, rule_name, rule_version, result, evidence, evaluated_at) values (?, 'x', 1, 'VERIFIED', 'NONE', now())",
                s.getId()), "there is no result that means verified");
        assertThrows(DataIntegrityViolationException.class, () -> jdbc.update(
                "insert into protocol_requirement (rule_id, name, attribute, pattern) values (?, 'x', 'PATIENT_NAME', '*')", rule.getId()));
        assertThrows(DataIntegrityViolationException.class, () -> jdbc.update(
                "insert into protocol_requirement (rule_id, name, attribute, pattern, min_count, max_count) values (?, 'x', 'MODALITY', '*', 3, 2)", rule.getId()));
        assertThrows(DataIntegrityViolationException.class, () -> jdbc.update(
                "insert into protocol_rule (name, min_series, max_series, created_at, updated_at) values ('x', 5, 2, now(), now())"));
    }

    @Test
    void deletingACaseDetachesItsStudiesResultsButKeepsThem() throws Exception {
        CaseRecordEntity record = cases.save(SyntheticData.adultCase("pgproto"));
        record.setSiteName("Test Site");
        cases.save(record);
        DiscoveredStudyEntity s = study("1.1.6", StudyReviewStatus.CONFIRMED, record.getId());
        // no FLAIR series: the study fails and raises an issue on the case
        when(qido.listSeries(any(), anyString())).thenReturn(List.of(new SeriesData("1.2.3.1", 1, "MR", "SAG T1", null, null, null, 10)));

        Outcome outcome = engine(s);
        assertEquals(ValidationResult.FAIL, outcome.validation().getResult());
        assertNotNull(outcome.validation().getCaseIssueId());

        new TransactionTemplate(transactionManager).executeWithoutResult(status -> purger.purge(record.getId()));

        var after = validations.findByStudyId(s.getId()).get(0);
        assertNull(after.getCaseRecordId());
        assertNull(after.getCaseIssueId());
        assertEquals(ValidationResult.FAIL, after.getResult(), "the result itself stays");
    }
}
