package com.bms.processing.service.protocol;

import com.bms.processing.config.AccessPolicy;
import com.bms.processing.entity.CaseIssueEntity;
import com.bms.processing.entity.CaseRecordEntity;
import com.bms.processing.entity.DicomDiscoveryEndpointEntity;
import com.bms.processing.entity.DiscoveredStudyEntity;
import com.bms.processing.entity.ProtocolRequirementEntity;
import com.bms.processing.entity.ProtocolRuleEntity;
import com.bms.processing.entity.ProtocolValidationEntity;
import com.bms.processing.model.CaseIssueSource;
import com.bms.processing.model.CaseIssueStatus;
import com.bms.processing.model.CaseIssueType;
import com.bms.processing.model.DiscoveryMethod;
import com.bms.processing.model.PatientStatus;
import com.bms.processing.model.ProtocolAttribute;
import com.bms.processing.model.RequirementSeverity;
import com.bms.processing.model.StudyCompleteness;
import com.bms.processing.model.StudyReviewStatus;
import com.bms.processing.model.ValidationEvidence;
import com.bms.processing.model.ValidationResult;
import com.bms.processing.repository.AuditEventRepository;
import com.bms.processing.repository.CaseIssueRepository;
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
import com.bms.processing.service.discovery.CFindDiscoveryClient;
import com.bms.processing.service.discovery.DiscoveryException;
import com.bms.processing.service.discovery.DiscoveryException.Kind;
import com.bms.processing.service.discovery.QidoRsDiscoveryClient;
import com.bms.processing.service.discovery.SeriesData;
import com.bms.processing.service.protocol.ProtocolValidationService.Outcome;
import com.bms.processing.service.protocol.ProtocolValidationService.OutcomeStatus;
import com.bms.processing.support.MutableClock;
import com.bms.processing.support.SyntheticData;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.test.context.support.WithAnonymousUser;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Protocol validation end to end on H2: gating, evidence, issues, overrides and permissions. Archives are mocked. */
@DataJpaTest(properties = "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({ProtocolValidationService.class, CaseIssueService.class, AuditEventService.class, CurrentUserService.class,
        AccessPolicy.class, ProtocolValidationServiceTest.Config.class})
class ProtocolValidationServiceTest {

    private static final Instant T0 = Instant.parse("2026-10-01T12:00:00Z");
    private static final String STUDY_UID = "1.2.826.0.1.3680043.10.1";

    static class Captured {
        final List<ProtocolValidationFailed> failures = new CopyOnWriteArrayList<>();

        @EventListener
        void on(ProtocolValidationFailed event) {
            failures.add(event);
        }
    }

    @TestConfiguration
    @EnableMethodSecurity
    static class Config {
        @Bean
        MutableClock clock() {
            return new MutableClock(T0);
        }

        @Bean
        Captured captured() {
            return new Captured();
        }
    }

    @Autowired ProtocolValidationService service;
    @Autowired Captured captured;
    @Autowired DiscoveredStudyRepository studies;
    @Autowired DicomDiscoveryEndpointRepository endpoints;
    @Autowired CaseRecordRepository cases;
    @Autowired CaseIssueRepository issues;
    @Autowired ProtocolRuleRepository rules;
    @Autowired ProtocolRequirementRepository requirements;
    @Autowired StudySeriesRepository seriesRepository;
    @Autowired ProtocolValidationRepository validations;
    @Autowired AuditEventRepository audits;
    @Autowired MutableClock clock;
    @Autowired JdbcTemplate jdbc;
    @MockitoBean QidoRsDiscoveryClient qido;
    @MockitoBean CFindDiscoveryClient cfind;

    private DicomDiscoveryEndpointEntity endpoint;
    private ProtocolRuleEntity rule;

    @BeforeEach
    void setUp() {
        clock.set(T0);
        captured.failures.clear();

        endpoint = new DicomDiscoveryEndpointEntity();
        endpoint.setName("Synthetic archive");
        endpoint.setMethod(DiscoveryMethod.QIDO_THEN_CFIND);
        endpoint.setSiteName("Test Site");
        endpoint.setCreatedAt(T0);
        endpoint = endpoints.save(endpoint);

        rule = new ProtocolRuleEntity();
        rule.setName("Brain MRI");
        rule.setCreatedAt(T0.minus(Duration.ofDays(1)));
        rule.setUpdatedAt(T0.minus(Duration.ofDays(1)));
        rule = rules.save(rule);

        requirement("T1 anatomical", "*MPRAGE*");
        requirement("FLAIR", "*FLAIR*");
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
        Mockito.reset(qido, cfind);
    }

    // ------------------------------------------------------------ fixtures

    private void requirement(String name, String pattern) {
        ProtocolRequirementEntity r = new ProtocolRequirementEntity();
        r.setRuleId(rule.getId());
        r.setName(name);
        r.setAttribute(ProtocolAttribute.SERIES_DESCRIPTION);
        r.setPattern(pattern);
        r.setSeverity(RequirementSeverity.BLOCKING);
        requirements.save(r);
    }

    private DiscoveredStudyEntity study(StudyCompleteness completeness, StudyReviewStatus status, Long caseId) {
        DiscoveredStudyEntity s = new DiscoveredStudyEntity();
        s.setEndpointId(endpoint.getId());
        s.setStudyInstanceUid(STUDY_UID);
        s.setPatientId("TEST-X");
        s.setPatientName("TESTPATIENT^SYNTHETIC");
        s.setStudyDate(LocalDate.of(2026, 10, 1));
        s.setStudyDescription("MRI BRAIN");
        s.setModalities("MR");
        s.setFirstSeenAt(T0.minus(Duration.ofHours(3)));
        s.setLastSeenAt(T0.minus(Duration.ofHours(2)));
        s.setLastChangedAt(T0.minus(Duration.ofHours(3)));
        s.setInstanceCount(100);
        s.setCompleteness(completeness);
        s.setCompletenessBasis("synthetic");
        s.setReviewStatus(status);
        s.setMatchCaseId(caseId);

        return studies.save(s);
    }

    private DiscoveredStudyEntity settledStudy() {
        return study(StudyCompleteness.STABLE, StudyReviewStatus.DISCOVERED, null);
    }

    private CaseRecordEntity caseRecord() {
        CaseRecordEntity record = SyntheticData.adultCase("proto");
        record.setPatientStatus(PatientStatus.UPCOMING);
        record.setSiteName("Test Site");

        return cases.save(record);
    }

    private static SeriesData series(int number, String description) {
        return new SeriesData("1.2.3." + number, number, "MR", description, null, null, null, 100);
    }

    private static final List<SeriesData> COMPLETE = List.of(series(1, "SAG T1 MPRAGE"), series(2, "AX FLAIR"));
    private static final List<SeriesData> MISSING_FLAIR = List.of(series(1, "SAG T1 MPRAGE"), series(2, "LOCALIZER"));

    private void archiveReturns(List<SeriesData> series) throws Exception {
        when(qido.listSeries(any(), anyString())).thenReturn(series);
    }

    private List<CaseIssueEntity> issuesOf(CaseRecordEntity record) {
        return issues.findAll().stream().filter(i -> i.getCaseRecord().getId().equals(record.getId())).toList();
    }

    private long auditCount(String type) {
        return audits.findAll().stream().filter(a -> type.equals(a.getEventType())).count();
    }

    private Outcome engine(DiscoveredStudyEntity study) {
        // as the background job runs it: raising or resolving an issue goes through the secured issue service
        return com.bms.processing.service.SystemSecurity.run(() -> service.validateStudy(study.getId(), ProtocolValidationService.ACTOR, true, false));
    }

    // ------------------------------------------------------------ gating

    @Test
    void aStudyThatHasNotSettledIsNeverValidatedAndTheArchiveIsNotAsked() throws Exception {
        for (StudyCompleteness c : List.of(StudyCompleteness.UNVERIFIED, StudyCompleteness.STABILIZING, StudyCompleteness.INCOMPLETE)) {
            jdbc.update("delete from discovered_study");
            DiscoveredStudyEntity s = study(c, StudyReviewStatus.DISCOVERED, null);

            Outcome outcome = engine(s);

            assertEquals(OutcomeStatus.NOT_SETTLED, outcome.status(), c.name());
        }

        verify(qido, never()).listSeries(any(), anyString());
        assertEquals(0, validations.count());
    }

    @Test
    void anAttestedStudyCountsAsSettled() throws Exception {
        archiveReturns(COMPLETE);

        assertEquals(OutcomeStatus.VALIDATED, engine(study(StudyCompleteness.ATTESTED, StudyReviewStatus.DISCOVERED, null)).status());
    }

    @Test
    void withoutAnApplicableRuleNothingIsStoredAndTheArchiveIsNotAsked() throws Exception {
        rule.setEnabled(false);
        rules.save(rule);

        Outcome outcome = engine(settledStudy());

        assertEquals(OutcomeStatus.NO_RULE, outcome.status());
        verify(qido, never()).listSeries(any(), anyString());
        assertEquals(0, validations.count());
    }

    @Test
    void anArchiveThatCannotAnswerStoresNoResultAndKeepsTheEarlierOne() throws Exception {
        DiscoveredStudyEntity s = settledStudy();
        archiveReturns(COMPLETE);
        engine(s);
        long before = validations.count();

        when(qido.listSeries(any(), anyString())).thenThrow(new DiscoveryException(Kind.TIMEOUT, "slow"));
        when(cfind.listSeries(any(), anyString())).thenThrow(new DiscoveryException(Kind.UNREACHABLE, "down"));
        Outcome outcome = engine(s);

        assertEquals(OutcomeStatus.ARCHIVE_ERROR, outcome.status());
        assertEquals(before, validations.count());
        assertEquals(ValidationResult.PASS, validations.findByStudyId(s.getId()).get(0).getResult(), "the earlier result is not replaced by a failure to ask");
    }

    // ------------------------------------------------------------ results

    @Test
    void aCompleteStudyPassesAndTheResultStatesItsBasisAndTheRuleVersion() throws Exception {
        DiscoveredStudyEntity s = settledStudy();
        archiveReturns(COMPLETE);

        Outcome outcome = engine(s);

        ProtocolValidationEntity v = outcome.validation();
        assertEquals(ValidationResult.PASS, v.getResult());
        assertEquals(ValidationEvidence.DESCRIPTION_ONLY, v.getEvidence());
        assertEquals("Brain MRI", v.getRuleName());
        assertEquals(1, v.getRuleVersion());
        assertEquals(2, v.getSeriesCount());
        assertEquals(T0, v.getEvaluatedAt());
        assertEquals(64, v.getSeriesFingerprint().length());
        assertEquals(2, seriesRepository.countByStudyId(s.getId()), "the series the archive reported are kept");
    }

    @Test
    @WithMockUser(username = "nurse", roles = "USER")
    void theStoredDetailCanBeReadBackIncludingWhichSeriesMatched() throws Exception {
        DiscoveredStudyEntity s = settledStudy();
        archiveReturns(MISSING_FLAIR);
        engine(s);

        var view = service.resultsForStudy(s.getId()).get(0);

        assertEquals(ValidationResult.FAIL, view.validation().getResult());
        assertEquals(2, view.detail().requirements().size());
        assertEquals(List.of("#1 SAG T1 MPRAGE"), view.detail().requirements().get(0).matchedSeries());
        assertEquals("Found 0, at least 1 needed.", view.detail().requirements().get(1).note());
    }

    @Test
    void theRuleIsChosenFromTheLinkedCasesSiteWhenTheStudyIsConfirmed() throws Exception {
        ProtocolRuleEntity otherSite = new ProtocolRuleEntity();
        otherSite.setName("Other site only");
        otherSite.setSiteName("Other Site");
        otherSite.setCreatedAt(T0);
        otherSite.setUpdatedAt(T0);
        rules.save(otherSite);
        CaseRecordEntity record = caseRecord();
        archiveReturns(COMPLETE);

        Outcome outcome = engine(study(StudyCompleteness.STABLE, StudyReviewStatus.CONFIRMED, record.getId()));

        assertEquals("Brain MRI", outcome.validation().getRuleName());
    }

    // ------------------------------------------------------------ issues

    @Test
    void aFailureForAConfirmedCaseRaisesOneBlockingIssueNoMatterHowOftenItIsRepeated() throws Exception {
        CaseRecordEntity record = caseRecord();
        DiscoveredStudyEntity s = study(StudyCompleteness.STABLE, StudyReviewStatus.CONFIRMED, record.getId());
        archiveReturns(MISSING_FLAIR);

        engine(s);
        engine(s);
        engine(s);

        List<CaseIssueEntity> raised = issuesOf(record);
        assertEquals(1, raised.size());
        CaseIssueEntity issue = raised.get(0);
        assertEquals(CaseIssueStatus.ACTIVE, issue.getStatus());
        assertTrue(issue.getBlocking());
        assertEquals(ProtocolValidationService.ACTOR, issue.getCreatedBy());
        assertEquals(CaseIssueSource.ACQUISITION, issue.getIssueSource());
        assertEquals(CaseIssueType.INADEQUATE_SCAN_DATA, issue.getIssueType());
        assertTrue(issue.getDescription().contains("FLAIR"), "names the requirement that was not met");
        assertFalse(issue.getDescription().contains("TESTPATIENT"), "no patient name in the issue");
        assertEquals(issue.getId(), validations.findByStudyId(s.getId()).get(0).getCaseIssueId());
    }

    @Test
    void aSuggestedMatchIsNotAConfirmedLinkSoNoIssueIsRaisedOnTheCase() throws Exception {
        CaseRecordEntity record = caseRecord();
        DiscoveredStudyEntity s = study(StudyCompleteness.STABLE, StudyReviewStatus.MATCHED, record.getId());
        archiveReturns(MISSING_FLAIR);

        Outcome outcome = engine(s);

        assertNull(outcome.validation().getCaseRecordId());
        assertTrue(issuesOf(record).isEmpty());
        assertEquals(1, captured.failures.size(), "the failure is still announced, without a case");
        assertNull(captured.failures.get(0).caseId());
    }

    @Test
    void whenTheStudyLaterPassesItsOwnIssueIsResolvedAndAPersonsIssueIsLeftAlone() throws Exception {
        CaseRecordEntity record = caseRecord();
        DiscoveredStudyEntity s = study(StudyCompleteness.STABLE, StudyReviewStatus.CONFIRMED, record.getId());
        CaseIssueEntity manual = new CaseIssueEntity();
        manual.setCaseRecord(record);
        manual.setIssueSource(CaseIssueSource.ACQUISITION);
        manual.setIssueType(CaseIssueType.INADEQUATE_SCAN_DATA);
        manual.setStatus(CaseIssueStatus.ACTIVE);
        manual.setBlocking(true);
        manual.setTitle("Technologist noted a problem");
        manual.setDescription("Noted by a person.");
        manual.setCreatedBy("nurse");
        manual.setCreatedAt(java.time.LocalDateTime.now());
        issues.save(manual);

        archiveReturns(MISSING_FLAIR);
        engine(s);
        archiveReturns(COMPLETE);
        engine(s);

        for (CaseIssueEntity i : issuesOf(record)) {
            if (ProtocolValidationService.ACTOR.equals(i.getCreatedBy())) {
                assertEquals(CaseIssueStatus.RESOLVED, i.getStatus());
                assertTrue(i.getResolutionNote().contains("now passes"));
            } else {
                assertEquals(CaseIssueStatus.ACTIVE, i.getStatus(), "an issue a person created is never touched");
            }
        }

        assertNull(validations.findByStudyId(s.getId()).get(0).getCaseIssueId());
    }

    @Test
    void anUnknownResultDoesNotRaiseAnIssue() throws Exception {
        CaseRecordEntity record = caseRecord();
        DiscoveredStudyEntity s = study(StudyCompleteness.STABLE, StudyReviewStatus.CONFIRMED, record.getId());
        archiveReturns(List.of());

        Outcome outcome = engine(s);

        assertEquals(ValidationResult.UNKNOWN, outcome.validation().getResult());
        assertTrue(issuesOf(record).isEmpty(), "missing data is not a failure");
        assertTrue(captured.failures.isEmpty());
    }

    // ------------------------------------------------------------ notifications

    @Test
    void aFailureIsAnnouncedOnceAndAgainOnlyWhenTheSeriesChange() throws Exception {
        DiscoveredStudyEntity s = settledStudy();
        archiveReturns(MISSING_FLAIR);
        engine(s);
        engine(s);
        assertEquals(1, captured.failures.size());

        archiveReturns(List.of(series(1, "SAG T1 MPRAGE"), series(2, "LOCALIZER"), series(3, "SCOUT")));
        engine(s);

        assertEquals(1, captured.failures.size(), "still failing: not a new failure");

        archiveReturns(COMPLETE);
        engine(s);
        archiveReturns(MISSING_FLAIR);
        engine(s);

        assertEquals(2, captured.failures.size(), "it passed and then failed again");
    }

    // ------------------------------------------------------------ overrides

    @Test
    @WithMockUser(username = "nurse", roles = "USER")
    void aFailureCanBeAcceptedWithAReasonWhichResolvesTheIssueAndIsAudited() throws Exception {
        CaseRecordEntity record = caseRecord();
        DiscoveredStudyEntity s = study(StudyCompleteness.STABLE, StudyReviewStatus.CONFIRMED, record.getId());
        archiveReturns(MISSING_FLAIR);
        ProtocolValidationEntity v = engine(s).validation();

        service.override(v.getId(), "FLAIR was skipped on purpose: patient could not stay still");

        ProtocolValidationEntity after = validations.findById(v.getId()).orElseThrow();
        assertEquals(ValidationResult.FAIL, after.getResult(), "the stored result is not rewritten");
        assertTrue(after.isOverridden());
        assertEquals("nurse", after.getOverrideBy());
        assertEquals(after.getSeriesFingerprint(), after.getOverrideFingerprint());
        assertEquals(CaseIssueStatus.RESOLVED, issuesOf(record).get(0).getStatus());
        assertTrue(issuesOf(record).get(0).getResolutionNote().contains("accepted by nurse"));
        assertEquals(1, auditCount("PROTOCOL_OVERRIDE"));
        assertTrue(service.failures().isEmpty(), "an accepted study is not a failure any more");
    }

    @Test
    @WithMockUser(username = "nurse", roles = "USER")
    void anOverrideNeedsARealReasonAndAPassingResultCannotBeOverridden() throws Exception {
        DiscoveredStudyEntity s = settledStudy();
        archiveReturns(MISSING_FLAIR);
        Long failing = engine(s).validation().getId();

        assertThrows(IllegalArgumentException.class, () -> service.override(failing, null));
        assertThrows(IllegalArgumentException.class, () -> service.override(failing, "   short  "));
        assertThrows(IllegalArgumentException.class, () -> service.override(failing, "x".repeat(1001)));
        assertThrows(IllegalArgumentException.class, () -> service.override(-1L, "a perfectly good reason"));

        jdbc.update("delete from discovered_study");
        jdbc.update("delete from protocol_validation");
        DiscoveredStudyEntity other = settledStudy();
        archiveReturns(COMPLETE);
        Long passing = engine(other).validation().getId();

        assertThrows(IllegalArgumentException.class, () -> service.override(passing, "a perfectly good reason"));
        assertFalse(validations.findById(failing).map(ProtocolValidationEntity::isOverridden).orElse(false));
    }

    @Test
    @WithMockUser(username = "nurse", roles = "USER")
    void anOverrideStopsApplyingWhenTheArchiveReportsDifferentSeries() throws Exception {
        CaseRecordEntity record = caseRecord();
        DiscoveredStudyEntity s = study(StudyCompleteness.STABLE, StudyReviewStatus.CONFIRMED, record.getId());
        archiveReturns(MISSING_FLAIR);
        Long id = engine(s).validation().getId();
        service.override(id, "FLAIR was skipped on purpose: patient could not stay still");
        captured.failures.clear();

        engine(s); // same series: the acceptance stands
        assertTrue(validations.findById(id).orElseThrow().isOverridden());
        assertTrue(captured.failures.isEmpty());

        archiveReturns(List.of(series(1, "SAG T1 MPRAGE"), series(2, "LOCALIZER"), series(3, "NEW SERIES")));
        engine(s);

        ProtocolValidationEntity after = validations.findById(id).orElseThrow();
        assertFalse(after.isOverridden(), "an acceptance belongs to the series set it was given for");
        assertEquals(1, captured.failures.size(), "the study is failing again and is announced again");
        assertEquals(2, issuesOf(record).size(), "and a new issue is raised");
        assertEquals(1, issuesOf(record).stream().filter(i -> i.getStatus() == CaseIssueStatus.ACTIVE).count());
        assertEquals(1, auditCount("PROTOCOL_OVERRIDE_CLEARED"));
    }

    @Test
    @WithMockUser(username = "nurse", roles = "USER")
    void clearingAnOverrideBringsTheFailureAndItsIssueBack() throws Exception {
        CaseRecordEntity record = caseRecord();
        DiscoveredStudyEntity s = study(StudyCompleteness.STABLE, StudyReviewStatus.CONFIRMED, record.getId());
        archiveReturns(MISSING_FLAIR);
        Long id = engine(s).validation().getId();
        service.override(id, "FLAIR was skipped on purpose: patient could not stay still");

        service.clearOverride(id);

        assertFalse(validations.findById(id).orElseThrow().isOverridden());
        assertEquals(1, issuesOf(record).stream().filter(i -> i.getStatus() == CaseIssueStatus.ACTIVE).count());
        assertEquals(1, auditCount("PROTOCOL_OVERRIDE_CLEARED"));
        assertEquals(1, service.failures().size());
    }

    // ------------------------------------------------------------ archive access

    @Test
    void anUnreachableDicomwebServiceFallsBackToCFindButBadCredentialsDoNot() throws Exception {
        DiscoveredStudyEntity s = settledStudy();
        when(qido.listSeries(any(), anyString())).thenThrow(new DiscoveryException(Kind.UNREACHABLE, "down"));
        when(cfind.listSeries(any(), anyString())).thenReturn(COMPLETE);

        assertEquals(ValidationResult.PASS, engine(s).validation().getResult());
        verify(cfind, times(1)).listSeries(any(), anyString());

        Mockito.reset(qido, cfind);
        when(qido.listSeries(any(), anyString())).thenThrow(new DiscoveryException(Kind.AUTH, "rejected"));

        assertEquals(OutcomeStatus.ARCHIVE_ERROR, engine(s).status());
        verify(cfind, never()).listSeries(any(), anyString());
    }

    @Test
    void storedSeriesAreReusedUnlessARefreshIsAskedForOrTheStudyChanged() throws Exception {
        DiscoveredStudyEntity s = settledStudy();
        archiveReturns(COMPLETE);

        service.validateStudy(s.getId(), "job", false, false);
        service.validateStudy(s.getId(), "job", false, false);
        verify(qido, times(1)).listSeries(any(), anyString());

        service.validateStudy(s.getId(), "job", true, false);
        verify(qido, times(2)).listSeries(any(), anyString());

        s.setLastChangedAt(T0.plusSeconds(60));
        studies.save(s);
        clock.set(T0.plusSeconds(120));
        service.validateStudy(s.getId(), "job", false, false);
        verify(qido, times(3)).listSeries(any(), anyString());
    }

    @Test
    void theJobsCurrentChecksSkipWorkUntilTheStudyTheRuleOrTheCaseLinkChanges() throws Exception {
        DiscoveredStudyEntity s = settledStudy();
        archiveReturns(COMPLETE);

        assertEquals(OutcomeStatus.VALIDATED, service.validateStudy(s.getId(), "job", false, true).status());
        assertEquals(OutcomeStatus.UNCHANGED, service.validateStudy(s.getId(), "job", false, true).status());

        clock.set(T0.plusSeconds(10));
        rule.setUpdatedAt(T0.plusSeconds(5));
        rule.setVersion(2);
        rules.save(rule);

        Outcome afterRuleChange = service.validateStudy(s.getId(), "job", false, true);
        assertEquals(OutcomeStatus.VALIDATED, afterRuleChange.status());
        assertEquals(2, afterRuleChange.validation().getRuleVersion());
        assertEquals(OutcomeStatus.UNCHANGED, service.validateStudy(s.getId(), "job", false, true).status());

        CaseRecordEntity record = caseRecord();
        s.setReviewStatus(StudyReviewStatus.CONFIRMED);
        s.setMatchCaseId(record.getId());
        studies.save(s);

        assertEquals(OutcomeStatus.VALIDATED, service.validateStudy(s.getId(), "job", false, true).status(), "linking the study to a case is a change");
    }

    // ------------------------------------------------------------ permissions

    @Test
    @WithMockUser(username = "viewer", roles = "VIEWER")
    void aViewerReadsResultsButCannotValidateOrOverride() throws Exception {
        DiscoveredStudyEntity s = settledStudy();
        archiveReturns(MISSING_FLAIR);
        Long id = engine(s).validation().getId();

        assertEquals(1, service.resultsForStudy(s.getId()).size());
        assertEquals(2, service.seriesForStudy(s.getId()).size());
        assertEquals(1, service.failures().size());

        assertThrows(AccessDeniedException.class, () -> service.validateNow(s.getId()));
        assertThrows(AccessDeniedException.class, () -> service.override(id, "a perfectly good reason"));
        assertThrows(AccessDeniedException.class, () -> service.clearOverride(id));
    }

    @Test
    @WithMockUser(username = "stranger", roles = "SOMETHING_ELSE")
    void anAccountWithoutAnApplicationRoleCannotEvenRead() {
        assertThrows(AccessDeniedException.class, () -> service.resultsForStudy(1L));
        assertThrows(AccessDeniedException.class, () -> service.failures());
        assertThrows(AccessDeniedException.class, () -> service.validateNow(1L));
    }

    @Test
    @WithAnonymousUser
    void anAnonymousCallerIsRefused() {
        assertThrows(AccessDeniedException.class, () -> service.resultsForStudy(1L));
        assertThrows(AccessDeniedException.class, () -> service.override(1L, "a perfectly good reason"));
    }

    @Test
    @WithMockUser(username = "nurse", roles = "USER")
    void validatingNowRefreshesFromTheArchiveAndIsAudited() throws Exception {
        CaseRecordEntity record = caseRecord();
        DiscoveredStudyEntity s = study(StudyCompleteness.STABLE, StudyReviewStatus.CONFIRMED, record.getId());
        archiveReturns(COMPLETE);

        Outcome first = service.validateNow(s.getId());
        archiveReturns(MISSING_FLAIR);
        Outcome second = service.validateNow(s.getId());

        assertEquals(OutcomeStatus.VALIDATED, first.status());
        assertEquals(ValidationResult.FAIL, second.validation().getResult(), "the second call asked the archive again");
        assertEquals(2, auditCount("PROTOCOL_VALIDATED"));
        assertEquals("nurse", second.validation().getEvaluatedBy());
        assertNotNull(audits.findAll().stream().filter(a -> "PROTOCOL_VALIDATED".equals(a.getEventType())).findFirst().orElseThrow().getCaseRecordId());
    }

    @Test
    @WithMockUser(username = "nurse", roles = "USER")
    void validatingAStudyThatHasNotSettledTellsThePersonWhy() {
        DiscoveredStudyEntity s = study(StudyCompleteness.STABILIZING, StudyReviewStatus.DISCOVERED, null);

        Outcome outcome = service.validateNow(s.getId());

        assertEquals(OutcomeStatus.NOT_SETTLED, outcome.status());
        assertTrue(outcome.message().contains("attest"));
        assertEquals(0, auditCount("PROTOCOL_VALIDATED"));
    }

    @Test
    void theEngineListsItsStoredSeriesInSeriesOrder() throws Exception {
        DiscoveredStudyEntity s = settledStudy();
        archiveReturns(new ArrayList<>(List.of(series(3, "c"), series(1, "a"), series(2, "b"))));
        engine(s);

        List<Integer> numbers = seriesRepository.findByStudyIdOrderBySeriesNumberAscIdAsc(s.getId()).stream().map(e -> e.getSeriesNumber()).toList();

        assertEquals(List.of(1, 2, 3), numbers);
    }
}
