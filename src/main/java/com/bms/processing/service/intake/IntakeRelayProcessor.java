package com.bms.processing.service.intake;

import com.bms.processing.entity.DicomDiscoveryEndpointEntity;
import com.bms.processing.entity.DiscoveredStudyEntity;
import com.bms.processing.entity.IntakeRelayArrivalEntity;
import com.bms.processing.entity.IntakeRelayArrivalEntity.Lookup;
import com.bms.processing.entity.IntakeRelayArrivalEntity.State;
import com.bms.processing.entity.IntakeRelayConfigEntity;
import com.bms.processing.model.DiscoveryMethod;
import com.bms.processing.model.NotificationCategory;
import com.bms.processing.model.StudyReviewStatus;
import com.bms.processing.repository.DicomDiscoveryEndpointRepository;
import com.bms.processing.repository.DiscoveredStudyRepository;
import com.bms.processing.repository.IntakeRelayArrivalRepository;
import com.bms.processing.repository.IntakeRelayEventRepository;
import com.bms.processing.service.discovery.DiscoveredStudyData;
import com.bms.processing.service.discovery.DiscoveryException;
import com.bms.processing.service.discovery.QidoRsDiscoveryClient;
import com.bms.processing.service.discovery.StudyIngestService;
import com.bms.processing.service.notification.NotificationPublisher;
import com.bms.processing.service.notification.NotificationRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * 10202026 Judges the arrivals the relay collected, one study at a time:
 *
 * <ol>
 *   <li><b>Settle.</b> An arrival that has had no report for the settling window is looked at. Settled never means complete: it only means
 *       reports stopped. Whether all the images are there is for staff to verify, as for every study.</li>
 *   <li><b>Look up.</b> The archive is asked about this one Study Instance UID (never for a list), through the endpoint the administrator
 *       chose. The study becomes an intake candidate in Upcoming through the existing intake path, matched against existing cases with the
 *       existing safeguards: an ambiguous match is left for a person, nothing is linked, nothing moves to Acquired, nothing is retrieved
 *       or moved in the archive, and no patient record is created.</li>
 *   <li><b>Report.</b> The Prism team is told once through the Alerts engine (NORMAL severity): once for the first arrival and once more
 *       for each later additional series, never for every image.</li>
 *   <li><b>Retry.</b> A lookup that fails (archive unreachable, study not yet queryable) does not hide the study: the candidate exists and
 *       is reported with what is known, and the lookup is retried with growing delays until it works or the attempts run out, when it is shown as
 *       failed on the relay page, where an administrator can retry it.</li>
 * </ol>
 *
 * Internal engine; it has no user context and its log lines carry counts and exception types only, never a UID or any patient detail.
 */
@Component
public class IntakeRelayProcessor {

    private static final Logger log = LoggerFactory.getLogger(IntakeRelayProcessor.class);

    static final Duration EVENT_RETENTION = Duration.ofDays(30);
    private static final Duration PRUNE_EVERY = Duration.ofHours(6);
    private static final int BATCH = 50;

    public record Summary(int settled, int reported, int enriched, int failed) {
        static final Summary IDLE = new Summary(0, 0, 0, 0);

        @Override
        public String toString() {
            return settled + " settled, " + reported + " reported, " + enriched + " completed later, " + failed + " lookups failed";
        }
    }

    /** What to tell the team once the transaction that made the candidate has committed. */
    private record Report(Long studyId, Long caseId, String siteName, boolean initial, int reports) {
    }

    private final IntakeRelayConfigs configs;
    private final IntakeRelayArrivalRepository arrivals;
    private final IntakeRelayEventRepository events;
    private final DicomDiscoveryEndpointRepository endpoints;
    private final DiscoveredStudyRepository studies;
    private final StudyIngestService ingest;
    private final QidoRsDiscoveryClient qido;
    private final NotificationPublisher publisher;
    private final Clock clock;
    private final TransactionTemplate transaction;

    private volatile Instant lastPrune = Instant.EPOCH;

    public IntakeRelayProcessor(IntakeRelayConfigs configs, IntakeRelayArrivalRepository arrivals, IntakeRelayEventRepository events,
                                DicomDiscoveryEndpointRepository endpoints, DiscoveredStudyRepository studies, StudyIngestService ingest,
                                QidoRsDiscoveryClient qido, NotificationPublisher publisher, Clock clock, PlatformTransactionManager transactionManager) {
        this.configs = configs;
        this.arrivals = arrivals;
        this.events = events;
        this.endpoints = endpoints;
        this.studies = studies;
        this.ingest = ingest;
        this.qido = qido;
        this.publisher = publisher;
        this.clock = clock;
        this.transaction = new TransactionTemplate(transactionManager);
        this.transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /** Delay before the next lookup attempt: 30 s, 1, 2, 4, 8, 16 minutes, then every 30 minutes. */
    static Duration backoff(int attempts) {
        return Duration.ofSeconds(Math.min(1800, 30L << Math.min(Math.max(attempts, 1) - 1, 6)));
    }

    public Summary runOnce() {
        IntakeRelayConfigEntity config = configs.get();

        if (!config.isEnabled()) {
            return Summary.IDLE;
        }

        Instant now = clock.instant();
        DicomDiscoveryEndpointEntity endpoint = config.getEndpointId() == null ? null : endpoints.findById(config.getEndpointId()).orElse(null);
        int settled = 0;
        int reported = 0;
        int enriched = 0;
        int failed = 0;

        List<Long> due = new ArrayList<>();
        arrivals.dueToSettle(now.minusSeconds(config.getSettleSeconds()), now).stream().limit(BATCH).forEach(a -> due.add(a.getId()));

        for (Long id : due) {
            try {
                Optional<Report> report = transaction.execute(status -> settle(id, config, endpoint, now));

                settled++;

                if (report != null && report.isPresent()) {
                    publish(report.get());
                    reported++;
                }
            } catch (RuntimeException ex) {
                failed++;
                log.warn("An arrival could not be settled ({}); it is tried again", ex.getClass().getSimpleName());
            }
        }

        List<Long> retry = new ArrayList<>();
        arrivals.lookupsDue(now).stream().limit(BATCH).forEach(a -> retry.add(a.getId()));

        for (Long id : retry) {
            try {
                Boolean ok = transaction.execute(status -> enrich(id, config, endpoint, now));

                if (Boolean.TRUE.equals(ok)) {
                    enriched++;
                }
            } catch (RuntimeException ex) {
                failed++;
                log.warn("A study lookup could not be completed ({}); it is tried again", ex.getClass().getSimpleName());
            }
        }

        if (endpoint != null) {
            // studies the relay reported turn STABLE as time passes without change; this never marks anything verified or complete
            ingest.reevaluateUnseen(endpoint, now, now);
        }

        if (Duration.between(lastPrune, now).compareTo(PRUNE_EVERY) >= 0) {
            lastPrune = now;
            events.deleteOlderThan(now.minus(EVENT_RETENTION));
        }

        return new Summary(settled, reported, enriched, failed);
    }

    // ------------------------------------------------------------------ settling

    private Optional<Report> settle(Long id, IntakeRelayConfigEntity config, DicomDiscoveryEndpointEntity endpoint, Instant now) {
        IntakeRelayArrivalEntity arrival = arrivals.findById(id).orElse(null);

        if (arrival == null || arrival.getState() != State.ARRIVING || arrival.getLastEventAt().isAfter(now.minusSeconds(config.getSettleSeconds()))) {
            return Optional.empty(); // something arrived since it was picked: it waits for a new quiet window
        }

        if (endpoint == null) {
            noteFailure(arrival, config, now, "NoEndpointConfigured");

            return Optional.empty();
        }

        Attempt lookup = new Attempt(endpoint, arrival.getStudyInstanceUid());
        boolean known = arrival.getDiscoveredStudyId() != null;

        // never overwrite what an earlier lookup stored with a failed one: a failure only schedules another try when the study is already known
        if (lookup.data().isPresent() || !known) {
            DiscoveredStudyData data = lookup.data().orElseGet(() -> minimal(arrival));

            ingest.ingestForReview(endpoint, List.of(data), now);
        }

        DiscoveredStudyEntity study = studies.findByEndpointIdAndStudyInstanceUid(endpoint.getId(), arrival.getStudyInstanceUid()).orElse(null);

        if (study == null) {
            noteFailure(arrival, config, now, "StudyNotStored");

            return Optional.empty();
        }

        arrival.setDiscoveredStudyId(study.getId());
        arrival.setState(State.SETTLED);
        arrival.setLastSettledAt(now);
        arrival.setSettledSeriesCount(arrival.getSeriesCount());
        arrival.setUpdatedAt(now);

        if (lookup.data().isPresent()) {
            markLookupDone(arrival);
        } else {
            noteFailure(arrival, config, now, lookup.error());
            arrival.setState(State.SETTLED); // the study is reported with what is known; the lookup goes on in the background
        }

        boolean initial = arrival.getReports() == 0;
        boolean report = initial || arrival.isAdditional();

        if (report) {
            arrival.setReports(arrival.getReports() + 1);
            arrival.setAdditional(false);
        }

        arrivals.save(arrival);

        // a candidate that staff already turned down is not announced again; it is still kept up to date
        if (!report || study.getReviewStatus() == StudyReviewStatus.DISMISSED) {
            return Optional.empty();
        }

        return Optional.of(new Report(study.getId(), study.getMatchCaseId(), endpoint.getSiteName(), initial, arrival.getReports()));
    }

    private boolean enrich(Long id, IntakeRelayConfigEntity config, DicomDiscoveryEndpointEntity endpoint, Instant now) {
        IntakeRelayArrivalEntity arrival = arrivals.findById(id).orElse(null);

        if (arrival == null || arrival.getState() != State.SETTLED || arrival.getLookupState() != Lookup.PENDING) {
            return false;
        }

        if (endpoint == null) {
            noteFailure(arrival, config, now, "NoEndpointConfigured");

            return false;
        }

        Attempt lookup = new Attempt(endpoint, arrival.getStudyInstanceUid());

        if (lookup.data().isEmpty()) {
            noteFailure(arrival, config, now, lookup.error());

            return false;
        }

        ingest.ingestForReview(endpoint, List.of(lookup.data().get()), now);
        markLookupDone(arrival);
        arrival.setUpdatedAt(now);
        arrivals.save(arrival);

        return true;
    }

    private void markLookupDone(IntakeRelayArrivalEntity arrival) {
        arrival.setLookupState(IntakeRelayArrivalEntity.Lookup.DONE);
        arrival.setLookupAttempts(0);
        arrival.setNextAttemptAt(null);
        arrival.setLastErrorType(null);
    }

    private void noteFailure(IntakeRelayArrivalEntity arrival, IntakeRelayConfigEntity config, Instant now, String errorType) {
        int attempts = arrival.getLookupAttempts() + 1;

        arrival.setLookupAttempts(attempts);
        arrival.setLastErrorType(errorType);
        arrival.setUpdatedAt(now);

        if (attempts >= config.getMaxLookupAttempts()) {
            arrival.setLookupState(IntakeRelayArrivalEntity.Lookup.FAILED);
            arrival.setNextAttemptAt(null);
        } else {
            arrival.setLookupState(IntakeRelayArrivalEntity.Lookup.PENDING);
            arrival.setNextAttemptAt(now.plus(backoff(attempts)));
        }

        arrivals.save(arrival);
    }

    // ------------------------------------------------------------------ the lookup

    /** The outcome of asking the archive about one study: its details, or the type of what went wrong. */
    private final class Attempt {
        private final Optional<DiscoveredStudyData> data;
        private final String error;

        Attempt(DicomDiscoveryEndpointEntity endpoint, String uid) {
            Optional<DiscoveredStudyData> found = Optional.empty();
            String problem = null;

            try {
                if (endpoint.getMethod() == DiscoveryMethod.CFIND_ONLY) {
                    problem = "LookupNeedsDicomweb";
                } else {
                    found = qido.findStudy(endpoint, uid);

                    if (found.isEmpty()) {
                        problem = "StudyNotQueryableYet";
                    }
                }
            } catch (DiscoveryException ex) {
                problem = "Discovery" + ex.kind();
            } catch (RuntimeException ex) {
                problem = ex.getClass().getSimpleName();
            }

            this.data = found;
            this.error = problem;
        }

        Optional<DiscoveredStudyData> data() {
            return data;
        }

        String error() {
            return error;
        }
    }

    /** What is known about an arrival when the archive could not be asked: the UID and nothing else (counts stay unknown, not zero). */
    private static DiscoveredStudyData minimal(IntakeRelayArrivalEntity arrival) {
        return new DiscoveredStudyData(arrival.getStudyInstanceUid(), null, null, null, null, null, null, null, null, null, null, null, null);
    }

    // ------------------------------------------------------------------ telling the team

    private void publish(Report report) {
        String key = report.initial() ? "STUDYRECV:" + report.studyId() + ":INITIAL" : "STUDYRECV:" + report.studyId() + ":MORE:" + report.reports();
        NotificationRequest request = NotificationRequest.of(NotificationCategory.STUDY_RECEIVED, key)
                .withText(report.initial() ? "A new study was received" : "More images arrived for a study",
                        report.initial() ? "A new imaging study is waiting for intake review. Open it in Upcoming."
                                : "Another series of a study arrived after it was reported. Open it in Upcoming to check it again.")
                .withStudy(report.studyId())
                .withCase(report.caseId(), report.siteName(), null);

        publisher.publish(request);
    }
}
