package com.bms.processing.service.discovery;

import com.bms.processing.entity.DicomDiscoveryEndpointEntity;
import com.bms.processing.model.DiscoveryMethod;
import com.bms.processing.repository.DicomDiscoveryEndpointRepository;
import com.bms.processing.service.discovery.DiscoveryException.Kind;
import com.bms.processing.service.discovery.StudyDiscoveryClient.StudyListing;
import com.bms.processing.service.discovery.StudyIngestService.IngestSummary;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Polls one archive endpoint: lists the studies of each date in the window, hands them to {@link StudyIngestService}
 * and records the outcome (checkpoint, last success, failure, back-off) on the endpoint.
 *
 * Internal engine, no user context; people reach it through {@code DiscoveryEndpointService}.
 *
 * <ul>
 *   <li><b>Checkpoint.</b> The window starts one day before the checkpoint (late arrivals) and ends today. The
 *       checkpoint only advances over days that were listed completely: a failed or truncated day keeps it back, so
 *       nothing is skipped.</li>
 *   <li><b>Load.</b> One request per day (QIDO pages inside it), never overlapping runs, a minimum interval of 60 s
 *       enforced by validation, and exponential back-off (to one hour) while the archive keeps failing.</li>
 *   <li><b>Methods.</b> QIDO-RS first; if it is unreachable or unsupported, C-FIND for the rest of the cycle.
 *       Authentication failures never fall back: a second method will not fix wrong credentials.</li>
 *   <li><b>Read-only.</b> Nothing is ever sent to the archive except queries.</li>
 * </ul>
 */
@Service
public class StudyDiscoveryService {

    private static final Logger log = LoggerFactory.getLogger(StudyDiscoveryService.class);

    static final Duration MAX_BACKOFF = Duration.ofHours(1);

    public record PollOutcome(
            boolean attempted,
            boolean success,
            String message,
            IngestSummary summary,
            LocalDate checkpoint,
            int truncatedDays
    ) {
        static PollOutcome skipped(String message) {
            return new PollOutcome(false, false, message, IngestSummary.empty(), null, 0);
        }
    }

    private final DicomDiscoveryEndpointRepository endpoints;
    private final StudyIngestService ingest;
    private final QidoRsDiscoveryClient qido;
    private final CFindDiscoveryClient cfind;
    private final Clock clock;
    private final Map<Long, ReentrantLock> locks = new ConcurrentHashMap<>();

    public StudyDiscoveryService(
            DicomDiscoveryEndpointRepository endpoints,
            StudyIngestService ingest,
            QidoRsDiscoveryClient qido,
            CFindDiscoveryClient cfind,
            Clock clock
    ) {
        this.endpoints = endpoints;
        this.ingest = ingest;
        this.qido = qido;
        this.cfind = cfind;
        this.clock = clock;
    }

    /** Endpoints that are enabled and whose next poll time has come. */
    public List<Long> dueEndpointIds() {
        Instant now = clock.instant();

        return endpoints.findByEnabledTrueOrderByIdAsc().stream()
                .filter(e -> e.getNextPollAt() == null || !e.getNextPollAt().isAfter(now))
                .map(DicomDiscoveryEndpointEntity::getId)
                .toList();
    }

    public PollOutcome pollEndpoint(Long endpointId) {
        ReentrantLock lock = locks.computeIfAbsent(endpointId, id -> new ReentrantLock());

        if (!lock.tryLock()) {
            return PollOutcome.skipped("A poll of this endpoint is already running.");
        }

        try {
            DicomDiscoveryEndpointEntity endpoint = endpoints.findById(endpointId).orElse(null);

            if (endpoint == null) {
                return PollOutcome.skipped("The endpoint no longer exists.");
            }

            if (!endpoint.isEnabled()) {
                return PollOutcome.skipped("The endpoint is disabled.");
            }

            return poll(endpoint);
        } finally {
            lock.unlock();
        }
    }

    /**
     * Asks the archive for at most one of today's studies to prove it is reachable and answers queries. Stores nothing and
     * leaves the endpoint's state (checkpoint, failures, schedule) untouched.
     */
    public ProbeResult probe(DicomDiscoveryEndpointEntity endpoint) {
        StringBuilder detail = new StringBuilder();
        boolean anySuccess = false;

        for (StudyDiscoveryClient client : methodsFor(endpoint.getMethod())) {
            try {
                client.listStudies(endpoint, LocalDate.now(clock), 1);
                detail.append(client.methodName()).append(": reachable. ");
                anySuccess = true;
            } catch (DiscoveryException ex) {
                detail.append(client.methodName()).append(": ").append(ex.kind()).append(" - ").append(ex.getMessage()).append(' ');
            }
        }

        return new ProbeResult(anySuccess, detail.toString().trim());
    }

    public record ProbeResult(boolean success, String detail) {
    }

    // ------------------------------------------------------------------ the cycle

    private PollOutcome poll(DicomDiscoveryEndpointEntity endpoint) {
        Instant cycleStart = clock.instant();
        LocalDate today = LocalDate.now(clock);

        endpoint.setLastAttemptAt(cycleStart);

        LocalDate start = windowStart(endpoint, today);
        List<StudyDiscoveryClient> methods = methodsFor(endpoint.getMethod());
        int maxResults = endpoint.getPageSize() * endpoint.getMaxPagesPerCycle();

        IngestSummary total = IngestSummary.empty();
        LocalDate checkpoint = endpoint.getCheckpointDate();
        boolean contiguous = true;
        int truncatedDays = 0;
        String methodUsed = null;
        boolean skipFirst = false;

        try {
            for (LocalDate day = start; !day.isAfter(today); day = day.plusDays(1)) {
                StudyListing listing = null;
                DiscoveryException last = null;

                for (int i = skipFirst ? 1 : 0; i < methods.size(); i++) {
                    StudyDiscoveryClient client = methods.get(i);

                    try {
                        listing = client.listStudies(endpoint, day, maxResults);
                        methodUsed = client.methodName();
                        break;
                    } catch (DiscoveryException ex) {
                        last = ex;

                        if (!ex.allowsFallback() || i == methods.size() - 1) {
                            throw ex;
                        }

                        // fall back for the rest of this cycle instead of retrying the failing method every day
                        skipFirst = true;
                    }
                }

                if (listing == null) {
                    throw last != null ? last : new DiscoveryException(Kind.CONFIGURATION, "No discovery method is configured.");
                }

                total = total.plus(ingest.ingest(endpoint, listing.studies(), cycleStart));

                if (listing.truncated()) {
                    truncatedDays++;
                    contiguous = false;
                } else if (contiguous) {
                    checkpoint = day;
                }
            }

            ingest.reevaluateUnseen(endpoint, cycleStart, clock.instant());

            endpoint.setCheckpointDate(checkpoint);
            endpoint.setLastSuccessAt(clock.instant());
            endpoint.setConsecutiveFailures(0);
            endpoint.setLastErrorType(truncatedDays > 0 ? "TRUNCATED" : null);
            endpoint.setLastMethodUsed(methodUsed);
            endpoint.setNextPollAt(cycleStart.plusSeconds(endpoint.getPollIntervalSeconds()));
            endpoints.save(endpoint);

            String message = "Listed " + (java.time.temporal.ChronoUnit.DAYS.between(start, today) + 1) + " day(s): "
                    + total.created() + " new, " + total.updated() + " already known"
                    + (truncatedDays > 0 ? "; " + truncatedDays + " day(s) exceeded the page cap and will be listed again" : "") + ".";

            return new PollOutcome(true, true, message, total, checkpoint, truncatedDays);
        } catch (DiscoveryException ex) {
            return failed(endpoint, cycleStart, ex.kind().name(), ex.getMessage(), total, checkpoint);
        } catch (RuntimeException ex) {
            // A bug or a database problem must still leave the endpoint in a sane state and not kill the scheduler.
            log.warn("Discovery poll failed unexpectedly: {}", ex.getClass().getSimpleName());

            return failed(endpoint, cycleStart, ex.getClass().getSimpleName(), "The poll failed unexpectedly.", total, checkpoint);
        }
    }

    private PollOutcome failed(
            DicomDiscoveryEndpointEntity endpoint,
            Instant cycleStart,
            String errorType,
            String message,
            IngestSummary partial,
            LocalDate checkpoint
    ) {
        int failures = endpoint.getConsecutiveFailures() + 1;

        endpoint.setConsecutiveFailures(failures);
        endpoint.setLastErrorType(errorType);
        endpoint.setCheckpointDate(checkpoint); // keep the progress made before the failure
        endpoint.setNextPollAt(cycleStart.plus(backoff(endpoint.getPollIntervalSeconds(), failures)));
        endpoints.save(endpoint);

        return new PollOutcome(true, false, message, partial, checkpoint, 0);
    }

    // ------------------------------------------------------------------ rules

    static Duration backoff(int intervalSeconds, int failures) {
        Duration base = Duration.ofSeconds(intervalSeconds);
        long multiplier = 1L << Math.min(Math.max(failures - 1, 0), 5);
        Duration candidate = base.multipliedBy(multiplier);
        Duration cap = base.compareTo(MAX_BACKOFF) > 0 ? base : MAX_BACKOFF; // never shorter than the normal interval

        return candidate.compareTo(cap) > 0 ? cap : candidate;
    }

    /** One day before the checkpoint, but never further back than the catch-up limit; first run uses the look-back. */
    static LocalDate windowStart(DicomDiscoveryEndpointEntity endpoint, LocalDate today) {
        if (endpoint.getCheckpointDate() == null) {
            return today.minusDays(endpoint.getLookbackDays());
        }

        LocalDate fromCheckpoint = endpoint.getCheckpointDate().minusDays(1);
        LocalDate limit = today.minusDays(endpoint.getMaxCatchupDays());

        return fromCheckpoint.isBefore(limit) ? limit : fromCheckpoint;
    }

    private List<StudyDiscoveryClient> methodsFor(DiscoveryMethod method) {
        List<StudyDiscoveryClient> list = new ArrayList<>();

        if (method == DiscoveryMethod.QIDO_ONLY || method == DiscoveryMethod.QIDO_THEN_CFIND) {
            list.add(qido);
        }

        if (method == DiscoveryMethod.CFIND_ONLY || method == DiscoveryMethod.QIDO_THEN_CFIND) {
            list.add(cfind);
        }

        return list;
    }
}
