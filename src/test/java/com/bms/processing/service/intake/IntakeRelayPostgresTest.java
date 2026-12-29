package com.bms.processing.service.intake;

import com.bms.processing.config.AccessPolicy;
import com.bms.processing.entity.CaseRecordEntity;
import com.bms.processing.entity.DicomDiscoveryEndpointEntity;
import com.bms.processing.entity.DiscoveredStudyEntity;
import com.bms.processing.entity.IntakeRelayArrivalEntity;
import com.bms.processing.entity.IntakeRelayConfigEntity;
import com.bms.processing.model.DiscoveryMethod;
import com.bms.processing.model.HealthStatus;
import com.bms.processing.model.NotificationCategory;
import com.bms.processing.model.NotificationSeverity;
import com.bms.processing.model.PatientStatus;
import com.bms.processing.model.StudyReviewStatus;
import com.bms.processing.repository.CaseRecordRepository;
import com.bms.processing.repository.DicomDiscoveryEndpointRepository;
import com.bms.processing.repository.DiscoveredStudyRepository;
import com.bms.processing.repository.IntakeRelayArrivalRepository;
import com.bms.processing.repository.IntakeRelayArrivalSeriesRepository;
import com.bms.processing.repository.IntakeRelayConfigRepository;
import com.bms.processing.repository.IntakeRelayEventRepository;
import com.bms.processing.service.AuditEventService;
import com.bms.processing.service.CurrentUserService;
import com.bms.processing.service.JobRunRecorder;
import com.bms.processing.service.discovery.QidoRsDiscoveryClient;
import com.bms.processing.service.discovery.StudyIngestService;
import com.bms.processing.service.notification.NotificationPublisher;
import com.bms.processing.service.notification.NotificationRequest;
import com.bms.processing.support.MutableClock;
import com.bms.processing.support.ScratchPostgres;
import com.bms.processing.support.StubHttpServer;
import com.bms.processing.support.StubHttpServer.Response;
import com.bms.processing.support.SyntheticData;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/**
 * 10202026 The BMS_CACHE study-arrival relay on real PostgreSQL (a schema built only by the migrations, so the unique keys and checks are the real
 * ones), with a stub archive that answers one-study QIDO-RS lookups and a simulated event source (the tests deliver the events the agent would).
 * Nothing here contacts a real archive.
 */
@EnabledIfEnvironmentVariable(named = "PRISM_TEST_PG_ADMIN_URL", matches = ".+")
@DataJpaTest(properties = {"spring.jpa.hibernate.ddl-auto=validate", "spring.jpa.show-sql=false"})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({IntakeRelayService.class, IntakeRelayConfigs.class, IntakeRelayProcessor.class, IntakeRelayAdminService.class, IntakeRelayAuth.class,
        StudyIngestService.class, QidoRsDiscoveryClient.class, AuditEventService.class, CurrentUserService.class, JobRunRecorder.class, AccessPolicy.class,
        IntakeRelayPostgresTest.Config.class})
class IntakeRelayPostgresTest {

    static final Instant T0 = Instant.parse("2026-10-20T14:00:00Z");
    static final String TOKEN = "relay-test-token";
    static final String STUDY = "1.2.826.0.1.3680043.8.498.100";

    @TestConfiguration
    @EnableMethodSecurity
    static class Config {
        @Bean
        MutableClock clock() {
            return new MutableClock(T0);
        }
    }

    private static String database;
    private static StubHttpServer archive;

    @DynamicPropertySource
    static void environment(DynamicPropertyRegistry registry) throws Exception {
        database = ScratchPostgres.createMigrated("prism_relay_");

        registry.add("spring.datasource.url", () -> ScratchPostgres.url(database));
        registry.add("spring.datasource.username", () -> ScratchPostgres.USER);
        registry.add("spring.datasource.password", () -> ScratchPostgres.PASSWORD);
        registry.add("prism.intake.relay.token-sha256", () -> IntakeRelayAuth.digestOf(TOKEN));
    }

    @BeforeAll
    static void startArchive() throws Exception {
        archive = new StubHttpServer();
    }

    @AfterAll
    static void tearDownClass() {
        archive.close();
        ScratchPostgres.drop(database);
    }

    @MockitoBean NotificationPublisher publisher;

    @Autowired IntakeRelayService relay;
    @Autowired IntakeRelayProcessor processor;
    @Autowired IntakeRelayAdminService admin;
    @Autowired IntakeRelayConfigs configs;
    @Autowired MutableClock clock;
    @Autowired IntakeRelayConfigRepository configRepository;
    @Autowired IntakeRelayArrivalRepository arrivals;
    @Autowired IntakeRelayArrivalSeriesRepository seriesRepository;
    @Autowired IntakeRelayEventRepository events;
    @Autowired DicomDiscoveryEndpointRepository endpoints;
    @Autowired DiscoveredStudyRepository studies;
    @Autowired CaseRecordRepository cases;
    @Autowired JdbcTemplate jdbc;

    private DicomDiscoveryEndpointEntity endpoint;

    @BeforeEach
    void setUp() {
        clock.set(T0);
        reset(publisher);
        archive.respond(request -> Response.status(404));

        endpoint = new DicomDiscoveryEndpointEntity();
        endpoint.setName("BMS_CACHE (synthetic)");
        endpoint.setSiteName("BMS_CACHE");
        endpoint.setMethod(DiscoveryMethod.QIDO_ONLY);
        endpoint.setQidoBaseUrl(archive.baseUrl() + "/rs");
        endpoint.setCreatedAt(T0);
        endpoint.setAutoCreateCases(true); // on purpose: a relay study must still never become a case by itself
        endpoint = endpoints.save(endpoint);
    }

    @AfterEach
    void tearDown() {
        for (String table : new String[] {"intake_relay_arrival_series", "intake_relay_arrival", "intake_relay_event", "intake_relay_config", "audit_event",
                "discovered_study", "dicom_discovery_endpoint", "case_record", "scheduled_job_run"}) {
            jdbc.update("delete from " + table);
        }
    }

    // ------------------------------------------------------------ helpers

    private void switchOn() {
        IntakeRelayConfigEntity config = configs.get();
        config.setEnabled(true);
        config.setActivatedAt(T0.minus(Duration.ofHours(1)));
        config.setEndpointId(endpoint.getId());
        config.setSettleSeconds(120);
        config.setMaxLookupAttempts(3);
        config.setUpdatedAt(T0);
        configRepository.saveAndFlush(config);
    }

    private static IntakeEvent report(String id, String study, String series, int instances, Instant at) {
        return new IntakeEvent(id, "CT_MOCK", study, series, instances, at);
    }

    private IntakeRelayService.Result deliver(IntakeEvent... reports) {
        return relay.accept(List.of(reports), clock.instant());
    }

    private static String studyJson(String uid, String patientId, Integer series, Integer instances) {
        return "[{\"0020000D\":{\"vr\":\"UI\",\"Value\":[\"" + uid + "\"]},"
                + "\"00100020\":{\"vr\":\"LO\",\"Value\":[\"" + patientId + "\"]},"
                + "\"00100010\":{\"vr\":\"PN\",\"Value\":[{\"Alphabetic\":\"TESTPATIENT^SYNTHETIC\"}]},"
                + "\"00080050\":{\"vr\":\"SH\",\"Value\":[\"ACC-RELAY\"]},"
                + "\"00080020\":{\"vr\":\"DA\",\"Value\":[\"20261020\"]},"
                + "\"00080061\":{\"vr\":\"CS\",\"Value\":[\"MR\"]}"
                + (series == null ? "" : ",\"00201206\":{\"vr\":\"IS\",\"Value\":[" + series + "]}")
                + (instances == null ? "" : ",\"00201208\":{\"vr\":\"IS\",\"Value\":[" + instances + "]}") + "}]";
    }

    private void archiveKnows(String uid, String patientId, Integer series, Integer instances) {
        archive.respond(request -> request.query() != null && request.query().contains("StudyInstanceUID=" + uid)
                ? Response.json(studyJson(uid, patientId, series, instances)) : Response.status(204));
    }

    private IntakeRelayArrivalEntity arrival() {
        return arrivals.findByStudyInstanceUid(STUDY).orElseThrow();
    }

    private NotificationRequest onlyNotification() {
        ArgumentCaptor<NotificationRequest> captor = ArgumentCaptor.forClass(NotificationRequest.class);
        verify(publisher, times(1)).publish(captor.capture());

        return captor.getValue();
    }

    // ------------------------------------------------------------ grouping, idempotency, history

    @Test
    void reportsAreGroupedByStudyAndSeriesAreCountedOnceNotPerImage() {
        switchOn();

        deliver(report("e1", STUDY, STUDY + ".1", 10, T0), report("e2", STUDY, STUDY + ".1", 10, T0), report("e3", STUDY, STUDY + ".2", 5, T0),
                report("e4", STUDY, null, 1, T0));

        assertEquals(1, arrivals.count(), "one arrival, however many reports");

        IntakeRelayArrivalEntity a = arrival();

        assertEquals(4, a.getEventCount());
        assertEquals(2, a.getSeriesCount(), "the same series reported twice is one series");
        assertEquals(26, a.getInstanceCount());
        assertEquals("CT_MOCK", a.getSourceAe());
        assertEquals(IntakeRelayArrivalEntity.State.ARRIVING, a.getState());
        assertEquals(2, seriesRepository.countByArrivalId(a.getId()));
    }

    @Test
    void aRepeatedEventIdChangesNothingNoMatterHowOftenItIsDelivered() {
        switchOn();
        IntakeEvent same = report("dup-1", STUDY, STUDY + ".1", 7, T0);

        assertEquals(new IntakeRelayService.Result(1, 0, 0), deliver(same));
        assertEquals(new IntakeRelayService.Result(0, 1, 0), deliver(same));
        assertEquals(new IntakeRelayService.Result(0, 2, 0), deliver(same, same));

        assertEquals(1, events.count());
        assertEquals(1, arrival().getEventCount());
        assertEquals(7, arrival().getInstanceCount());
    }

    @Test
    void reportsFromBeforeTheRelayWasSwitchedOnAreHistoryAndStartNothing() {
        switchOn();

        IntakeRelayService.Result result = deliver(report("old-1", STUDY, STUDY + ".1", 3, T0.minus(Duration.ofDays(30))),
                report("old-2", STUDY + ".9", null, 1, T0.minus(Duration.ofHours(2))));

        assertEquals(new IntakeRelayService.Result(0, 0, 2), result);
        assertEquals(0, arrivals.count(), "history never becomes an arrival");
        assertEquals(2, events.count(), "but it is on record, so a repeat is recognised");

        // a report a few minutes older than the activation instant is still new: clocks and buffering are not exact
        assertEquals(1, deliver(report("edge", STUDY + ".5", null, 1, T0.minus(Duration.ofHours(1)).plus(Duration.ofMinutes(1)))).accepted());
    }

    @Test
    void aSwitchedOffRelayRefusesEverythingAndRecordsNothing() {
        // never switched on: the configuration row is made off, with no activation time
        assertThrows(IntakeRelayService.RelayDisabledException.class, () -> deliver(report("x", STUDY, null, 1, T0)));

        assertEquals(0, events.count());
        assertEquals(0, arrivals.count());
        assertFalse(configs.get().isEnabled());
        assertNull(configs.get().getActivatedAt());
    }

    @Test
    void manyDeliveriesOfTheSameReportsAndOfTheFirstReportsOfOneNewStudyAtOnceMakeOneArrival() throws Exception {
        switchOn();

        int threads = 12;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger failures = new AtomicInteger();
        List<Future<?>> futures = new ArrayList<>();

        for (int i = 0; i < threads; i++) {
            int n = i;

            futures.add(pool.submit(() -> {
                try {
                    start.await();
                    // every thread sends the one shared report and one of its own, both about the same brand new study
                    relay.accept(List.of(report("shared", STUDY, STUDY + ".1", 4, T0), report("own-" + n, STUDY, STUDY + ".s" + n, 2, T0)), clock.instant());
                } catch (Exception ex) {
                    failures.incrementAndGet();
                }
            }));
        }

        start.countDown();

        for (Future<?> f : futures) {
            f.get(60, TimeUnit.SECONDS);
        }

        pool.shutdown();

        assertEquals(0, failures.get(), "a race is never an error for the sender");
        assertEquals(1, arrivals.count());
        assertEquals(1 + threads, events.count(), "the shared report once, plus one of each thread's own");
        assertEquals(1 + threads, arrival().getSeriesCount());
        assertEquals(4 + 2 * threads, arrival().getInstanceCount());
        assertEquals(1 + threads, seriesRepository.countByArrivalId(arrival().getId()));
    }

    // ------------------------------------------------------------ settling, lookup, candidate, notification

    @Test
    void aStudyIsLeftAloneUntilNoReportCameForTheWholeSettlingWindowThenBecomesOneCandidateAndOneNotice() {
        int requestsBefore = archive.requests().size();
        switchOn();
        archiveKnows(STUDY, "TEST-RELAY-1", 2, 15);
        deliver(report("s1", STUDY, STUDY + ".1", 10, T0));

        clock.advance(Duration.ofSeconds(119));
        assertEquals(0, processor.runOnce().settled(), "119 s of quiet is not 120");
        verify(publisher, never()).publish(org.mockito.ArgumentMatchers.any());

        // another image arrives: the window starts over
        deliver(report("s2", STUDY, STUDY + ".1", 5, clock.instant()));
        clock.advance(Duration.ofSeconds(119));
        assertEquals(0, processor.runOnce().settled());

        clock.advance(Duration.ofSeconds(1));
        IntakeRelayProcessor.Summary summary = processor.runOnce();

        assertEquals(1, summary.settled());
        assertEquals(1, summary.reported());

        DiscoveredStudyEntity study = studies.findByEndpointIdAndStudyInstanceUid(endpoint.getId(), STUDY).orElseThrow();

        assertEquals("TEST-RELAY-1", study.getPatientId(), "the details came from a one-study lookup, not from the event");
        assertEquals(Integer.valueOf(15), study.getInstanceCount());
        assertEquals(IntakeRelayArrivalEntity.State.SETTLED, arrival().getState());
        assertEquals(IntakeRelayArrivalEntity.Lookup.DONE, arrival().getLookupState());
        assertEquals(study.getId(), arrival().getDiscoveredStudyId());

        NotificationRequest n = onlyNotification();

        assertEquals(NotificationCategory.STUDY_RECEIVED, n.category());
        assertEquals(NotificationSeverity.NORMAL, n.severity(), "a new study is routine, never critical");
        assertEquals("STUDYRECV:" + study.getId() + ":INITIAL", n.dedupeKey());
        assertEquals(study.getId(), n.studyId());
        assertFalse((n.title() + n.body()).toUpperCase().contains("TEST"), "no patient detail in the notice");

        // running again finds nothing to do and tells nobody again
        assertEquals(0, processor.runOnce().settled());
        verify(publisher, times(1)).publish(org.mockito.ArgumentMatchers.any());

        // the archive was asked about this one study and nothing else
        assertTrue(archive.requests().stream().skip(requestsBefore).allMatch(r -> r.method().equals("GET") && r.query().contains("StudyInstanceUID=" + STUDY)),
                archive.requests().toString());
    }

    @Test
    void aStudyIsNeverMadeIntoAPatientCaseByTheRelayAndAMatchIsOnlyASuggestion() {
        switchOn();

        CaseRecordEntity existing = SyntheticData.adultCase("RELAY");
        existing.setPatientId("TEST-RELAY-2");
        existing.setPatientStatus(PatientStatus.UPCOMING);
        existing = cases.save(existing);
        long casesBefore = cases.count();

        archiveKnows(STUDY, "TEST-RELAY-2", 3, 90);
        deliver(report("m1", STUDY, STUDY + ".1", 30, T0));
        clock.advance(Duration.ofSeconds(120));
        processor.runOnce();

        DiscoveredStudyEntity study = studies.findByEndpointIdAndStudyInstanceUid(endpoint.getId(), STUDY).orElseThrow();

        assertEquals(existing.getId(), study.getMatchCaseId(), "the existing safeguards matched it to the patient of that ID");
        assertTrue(study.getReviewStatus() == StudyReviewStatus.MATCHED || study.getReviewStatus() == StudyReviewStatus.REVIEW_REQUIRED, study.getReviewStatus().name());
        assertFalse(study.isIdentityVerified() || study.isAssociationVerified() || study.isCompletenessVerified(), "nothing is verified by the relay");
        assertEquals(casesBefore, cases.count(), "no case was made");
        assertEquals(PatientStatus.UPCOMING, cases.findById(existing.getId()).orElseThrow().getPatientStatus(), "and the case did not move to Acquired");

        // an unknown patient: still only a candidate waiting for a person, even though the endpoint is set to create cases elsewhere
        String other = STUDY + ".77";
        archiveKnows(other, "TEST-NOBODY", 1, 10);
        deliver(report("m2", other, other + ".1", 10, clock.instant()));
        clock.advance(Duration.ofSeconds(120));
        processor.runOnce();

        assertEquals(StudyReviewStatus.UNMATCHED, studies.findByEndpointIdAndStudyInstanceUid(endpoint.getId(), other).orElseThrow().getReviewStatus());
        assertEquals(casesBefore, cases.count(), "an unmatched study does not start a patient record");
        assertNull(studies.findByEndpointIdAndStudyInstanceUid(endpoint.getId(), other).orElseThrow().getCreatedCaseId());
    }

    @Test
    void aSeriesThatArrivesAfterTheStudySettledIsReportedOnceMoreButALateImageOfAKnownSeriesIsNot() {
        switchOn();
        archiveKnows(STUDY, "TEST-RELAY-3", 1, 10);
        deliver(report("a1", STUDY, STUDY + ".1", 10, T0));
        clock.advance(Duration.ofSeconds(120));
        processor.runOnce();
        reset(publisher);

        // a late image of the series that was already there: judged again, not announced again
        archiveKnows(STUDY, "TEST-RELAY-3", 1, 11);
        deliver(report("a2", STUDY, STUDY + ".1", 1, clock.instant()));
        assertEquals(IntakeRelayArrivalEntity.State.ARRIVING, arrival().getState(), "anything late puts it back to be judged");
        assertFalse(arrival().isAdditional());
        clock.advance(Duration.ofSeconds(120));
        processor.runOnce();

        verify(publisher, never()).publish(org.mockito.ArgumentMatchers.any());
        assertEquals(Integer.valueOf(11), studies.findByEndpointIdAndStudyInstanceUid(endpoint.getId(), STUDY).orElseThrow().getInstanceCount(), "the counts were refreshed");

        // a series nobody had seen: an additional arrival
        archiveKnows(STUDY, "TEST-RELAY-3", 2, 21);
        deliver(report("a3", STUDY, STUDY + ".2", 10, clock.instant()));
        assertTrue(arrival().isAdditional());
        clock.advance(Duration.ofSeconds(120));
        processor.runOnce();

        NotificationRequest more = onlyNotification();
        Long studyId = arrival().getDiscoveredStudyId();

        assertEquals("STUDYRECV:" + studyId + ":MORE:2", more.dedupeKey(), "reported once more, under its own key");
        assertEquals(NotificationSeverity.NORMAL, more.severity());
        assertEquals("More images arrived for a study", more.title());
        assertEquals(2, arrival().getReports());
        assertFalse(arrival().isAdditional());
    }

    @Test
    void aStudyAStaffMemberAlreadyTurnedDownIsKeptUpToDateButNotAnnouncedAgain() {
        switchOn();
        archiveKnows(STUDY, "TEST-RELAY-4", 1, 10);
        deliver(report("d1", STUDY, STUDY + ".1", 10, T0));
        clock.advance(Duration.ofSeconds(120));
        processor.runOnce();

        DiscoveredStudyEntity study = studies.findByEndpointIdAndStudyInstanceUid(endpoint.getId(), STUDY).orElseThrow();
        study.setReviewStatus(StudyReviewStatus.DISMISSED);
        studies.saveAndFlush(study);
        reset(publisher);

        archiveKnows(STUDY, "TEST-RELAY-4", 2, 20);
        deliver(report("d2", STUDY, STUDY + ".2", 10, clock.instant()));
        clock.advance(Duration.ofSeconds(120));
        processor.runOnce();

        verify(publisher, never()).publish(org.mockito.ArgumentMatchers.any());
        assertEquals(StudyReviewStatus.DISMISSED, studies.findById(study.getId()).orElseThrow().getReviewStatus(), "a rejection is not undone by new images");
        assertEquals(Integer.valueOf(20), studies.findById(study.getId()).orElseThrow().getInstanceCount());
    }

    // ------------------------------------------------------------ lookup failures: retry, visibility, no data loss

    @Test
    void anArchiveThatCannotBeAskedDoesNotHideTheStudyItIsReportedWithWhatIsKnownAndTheLookupIsRetriedWithBackoff() {
        switchOn();
        archive.respond(request -> Response.status(500));
        deliver(report("f1", STUDY, STUDY + ".1", 10, T0));
        clock.advance(Duration.ofSeconds(120));

        IntakeRelayProcessor.Summary first = processor.runOnce();

        assertEquals(1, first.reported(), "the team is told even though the details are not known yet");

        IntakeRelayArrivalEntity a = arrival();
        DiscoveredStudyEntity study = studies.findByEndpointIdAndStudyInstanceUid(endpoint.getId(), STUDY).orElseThrow();

        assertNull(study.getPatientId(), "nothing is invented");
        assertNull(study.getInstanceCount(), "counts stay unknown, not zero");
        assertEquals(IntakeRelayArrivalEntity.Lookup.PENDING, a.getLookupState());
        assertEquals(1, a.getLookupAttempts());
        assertEquals("DiscoveryUNAVAILABLE", a.getLastErrorType(), "only the type of the failure is kept");
        assertEquals(clock.instant().plus(Duration.ofSeconds(30)), a.getNextAttemptAt());
        assertEquals(1, onlyNotification().studyId().equals(study.getId()) ? 1 : 0);

        // too early: nothing is tried
        clock.advance(Duration.ofSeconds(29));
        assertEquals(0, processor.runOnce().enriched());
        int requestsBefore = archive.requests().size();

        // the archive recovers: the next try fills in the details and matches
        archiveKnows(STUDY, "TEST-RELAY-5", 1, 10);
        clock.advance(Duration.ofSeconds(1));
        assertEquals(1, processor.runOnce().enriched());

        assertTrue(archive.requests().size() > requestsBefore);
        assertEquals("TEST-RELAY-5", studies.findById(study.getId()).orElseThrow().getPatientId());
        assertEquals(IntakeRelayArrivalEntity.Lookup.DONE, arrival().getLookupState());
        assertNull(arrival().getNextAttemptAt());
        verify(publisher, times(1)).publish(org.mockito.ArgumentMatchers.any()); // still only the one notice
    }

    @Test
    void aStudyTheArchiveDoesNotYetKnowIsRetriedAndWhenEveryAttemptFailsItIsVisibleAsFailedUntilAnAdministratorRetriesIt() {
        switchOn();
        archive.respond(request -> Response.status(204)); // reachable, but the study is not queryable yet
        deliver(report("g1", STUDY, STUDY + ".1", 10, T0));
        clock.advance(Duration.ofSeconds(120));
        processor.runOnce();

        assertEquals("StudyNotQueryableYet", arrival().getLastErrorType());

        for (int i = 0; i < 2; i++) {
            clock.advance(Duration.ofMinutes(10));
            processor.runOnce();
        }

        IntakeRelayArrivalEntity failed = arrival();

        assertEquals(IntakeRelayArrivalEntity.Lookup.FAILED, failed.getLookupState(), "gives up after the configured number of attempts (3)");
        assertEquals(3, failed.getLookupAttempts());
        assertNull(failed.getNextAttemptAt());
        assertNotNull(failed.getDiscoveredStudyId(), "the candidate is still in Upcoming");

        // nothing is tried by itself any more
        int requests = archive.requests().size();
        clock.advance(Duration.ofHours(2));
        processor.runOnce();
        assertEquals(requests, archive.requests().size());

        // an administrator sees it, and retries it once the archive has the study
        archiveKnows(STUDY, "TEST-RELAY-6", 1, 10);
        setSystemAdministrator();
        assertEquals(1, admin.status().lookupsFailed());
        assertEquals(1, admin.failedLookups().size());
        admin.retryLookup(failed.getId());
        processor.runOnce();

        assertEquals(IntakeRelayArrivalEntity.Lookup.DONE, arrival().getLookupState());
        assertEquals("TEST-RELAY-6", studies.findById(failed.getDiscoveredStudyId()).orElseThrow().getPatientId());
    }

    @Test
    void aFailedLaterLookupNeverWipesTheDetailsAnEarlierOneStored() {
        switchOn();
        archiveKnows(STUDY, "TEST-RELAY-7", 1, 10);
        deliver(report("w1", STUDY, STUDY + ".1", 10, T0));
        clock.advance(Duration.ofSeconds(120));
        processor.runOnce();

        archive.respond(request -> Response.status(500));
        deliver(report("w2", STUDY, STUDY + ".2", 10, clock.instant()));
        clock.advance(Duration.ofSeconds(120));
        processor.runOnce();

        DiscoveredStudyEntity study = studies.findByEndpointIdAndStudyInstanceUid(endpoint.getId(), STUDY).orElseThrow();

        assertEquals("TEST-RELAY-7", study.getPatientId(), "the details from the first lookup are still there");
        assertEquals(IntakeRelayArrivalEntity.Lookup.PENDING, arrival().getLookupState());
        verify(publisher, atLeastOnce()).publish(org.mockito.ArgumentMatchers.any());
    }

    @Test
    void anOffRelayDoesNothingAtAllWhenTheJobRuns() {
        // reports kept from before it was switched off are not processed behind anybody's back
        switchOn();
        deliver(report("o1", STUDY, STUDY + ".1", 10, T0));
        IntakeRelayConfigEntity config = configs.get();
        config.setEnabled(false);
        configRepository.saveAndFlush(config);
        clock.advance(Duration.ofHours(1));

        int before = archive.requests().size();

        assertEquals("0 settled, 0 reported, 0 completed later, 0 lookups failed", processor.runOnce().toString());
        assertEquals(IntakeRelayArrivalEntity.State.ARRIVING, arrival().getState());
        assertEquals(before, archive.requests().size(), "the archive was not asked anything");
    }

    @Test
    void theRetryDelaysGrowAndAreCapped() {
        assertEquals(Duration.ofSeconds(30), IntakeRelayProcessor.backoff(1));
        assertEquals(Duration.ofSeconds(60), IntakeRelayProcessor.backoff(2));
        assertEquals(Duration.ofSeconds(120), IntakeRelayProcessor.backoff(3));
        assertEquals(Duration.ofSeconds(1800), IntakeRelayProcessor.backoff(7));
        assertEquals(Duration.ofSeconds(1800), IntakeRelayProcessor.backoff(50));
    }

    // ------------------------------------------------------------ the administrator's side

    private void setSystemAdministrator() {
        var context = org.springframework.security.core.context.SecurityContextHolder.createEmptyContext();
        context.setAuthentication(new org.springframework.security.authentication.TestingAuthenticationToken("sysadmin", "x", "ROLE_SYSTEM_ADMIN"));
        org.springframework.security.core.context.SecurityContextHolder.setContext(context);
    }

    @AfterEach
    void clearSecurity() {
        org.springframework.security.core.context.SecurityContextHolder.clearContext();
    }

    @Test
    @WithMockUser(username = "boss", authorities = {"ROLE_ADMIN", "ROLE_USER", "GROUP_PRISM"})
    void onlyASystemAdministratorMayLookAtOrChangeTheRelay() {
        assertThrows(AccessDeniedException.class, () -> admin.status());
        assertThrows(AccessDeniedException.class, () -> admin.update(new IntakeRelayAdminService.Settings(true, endpoint.getId(), 120, 8)));
        assertThrows(AccessDeniedException.class, () -> admin.recent());
        assertThrows(AccessDeniedException.class, () -> admin.failedLookups());
        assertThrows(AccessDeniedException.class, () -> admin.retryLookup(1L));
        assertThrows(AccessDeniedException.class, () -> admin.lookupEndpoints());
        assertFalse(configs.get().isEnabled());
    }

    @Test
    @WithMockUser(username = "sys", authorities = {"ROLE_SYSTEM_ADMIN"})
    void switchingOnNeedsAnEndpointAndACredentialSettingsAreBoundedAndTheActivationTimeIsKeptForever() {
        var bad = IntakeRelayAdminService.InvalidSettingsException.class;

        assertThrows(bad, () -> admin.update(new IntakeRelayAdminService.Settings(true, null, 120, 8)), "no endpoint chosen");
        assertThrows(bad, () -> admin.update(new IntakeRelayAdminService.Settings(false, endpoint.getId(), 9, 8)), "window too short");
        assertThrows(bad, () -> admin.update(new IntakeRelayAdminService.Settings(false, endpoint.getId(), 3601, 8)));
        assertThrows(bad, () -> admin.update(new IntakeRelayAdminService.Settings(false, endpoint.getId(), 120, 0)));
        assertThrows(bad, () -> admin.update(new IntakeRelayAdminService.Settings(false, 987654L, 120, 8)), "unknown endpoint");

        DicomDiscoveryEndpointEntity cfind = new DicomDiscoveryEndpointEntity();
        cfind.setName("C-FIND only");
        cfind.setMethod(DiscoveryMethod.CFIND_ONLY);
        cfind.setCreatedAt(T0);
        DicomDiscoveryEndpointEntity saved = endpoints.save(cfind);

        assertThrows(bad, () -> admin.update(new IntakeRelayAdminService.Settings(false, saved.getId(), 120, 8)), "a one-study lookup needs DICOMweb");
        assertEquals(List.of(endpoint.getId()), admin.lookupEndpoints().stream().map(DicomDiscoveryEndpointEntity::getId).toList());

        assertFalse(configs.get().isEnabled(), "nothing changed by the refused attempts");

        IntakeRelayConfigEntity on = admin.update(new IntakeRelayAdminService.Settings(true, endpoint.getId(), 90, 5));

        assertTrue(on.isEnabled());
        assertEquals(T0, on.getActivatedAt());
        assertEquals(90, on.getSettleSeconds());

        clock.advance(Duration.ofDays(3));
        admin.update(new IntakeRelayAdminService.Settings(false, endpoint.getId(), 90, 5));
        clock.advance(Duration.ofDays(1));
        IntakeRelayConfigEntity again = admin.update(new IntakeRelayAdminService.Settings(true, endpoint.getId(), 90, 5));

        assertEquals(T0, again.getActivatedAt(), "switching off and on keeps the first activation: reports kept meanwhile are not history");

        long audited = jdbc.queryForObject("select count(*) from audit_event where event_type like 'INTAKE_RELAY_%'", Long.class);

        assertEquals(3, audited);
        assertEquals(0, jdbc.queryForObject("select count(*) from audit_event where message like '%1.2.826%'", Long.class), "no study identifier in the audit trail");
    }

    @Test
    @WithMockUser(username = "sys", authorities = {"ROLE_SYSTEM_ADMIN"})
    void theHealthSaysWhatIsWrongInWords() {
        assertEquals(HealthStatus.UNKNOWN, admin.status().health(), "off is not healthy and not broken: unknown");

        switchOn();
        clock.advance(Duration.ofMinutes(1));

        IntakeRelayAdminService.Status s = admin.status();

        assertTrue(s.credentialConfigured());
        assertEquals(HealthStatus.DEGRADED, s.health(), "on, but the job that settles reports has not run");
        assertTrue(s.healthMessage().contains("has not run"));

        // the settling job ran: healthy
        jdbc.update("insert into scheduled_job_run (job_name, started_at, finished_at, status, detail) values (?, ?, ?, 'SUCCESS', 'ok')",
                IntakeRelayJob.JOB_NAME, java.sql.Timestamp.from(clock.instant()), java.sql.Timestamp.from(clock.instant()));
        assertEquals(HealthStatus.HEALTHY, admin.status().health());

        // an endpoint that disappeared
        endpoints.deleteById(endpoint.getId());
        assertEquals(HealthStatus.DOWN, admin.status().health());
        assertTrue(admin.status().healthMessage().contains("no longer exists"));
    }
}
