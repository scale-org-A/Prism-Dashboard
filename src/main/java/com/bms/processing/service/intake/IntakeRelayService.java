package com.bms.processing.service.intake;

import com.bms.processing.entity.IntakeRelayArrivalEntity;
import com.bms.processing.entity.IntakeRelayArrivalSeriesEntity;
import com.bms.processing.entity.IntakeRelayConfigEntity;
import com.bms.processing.entity.IntakeRelayEventEntity;
import com.bms.processing.repository.IntakeRelayArrivalRepository;
import com.bms.processing.repository.IntakeRelayArrivalSeriesRepository;
import com.bms.processing.repository.IntakeRelayEventRepository;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

/**
 * 10202026 Takes the reports of the study-arrival relay and groups them by Study Instance UID. Internal: the authenticated door is the
 * controller, and nothing here is reachable from the user interface.
 *
 * <ul>
 *   <li><b>Idempotent.</b> A report is recognised by the sender's event id; delivering it again, concurrently or after a retry changes nothing.</li>
 *   <li><b>New studies only.</b> Reports older than the moment the relay was first switched on are history: stored as such and otherwise ignored,
 *       so switching it on never floods Upcoming with what the archive already held.</li>
 *   <li><b>Grouped, not per image.</b> One arrival per study. The settling window is measured from the last report as this server received it,
 *       not from the sender's clock.</li>
 *   <li><b>Late objects.</b> A report for a study that already settled puts it back to ARRIVING so it is judged again; a series that was not
 *       seen before marks it as an additional arrival, which is reported once more. A repeat of a known series is a late image, not a new series.</li>
 *   <li><b>No filtering.</b> The source AE is recorded, never used to drop a study.</li>
 * </ul>
 */
@Service
public class IntakeRelayService {

    /** Reports a little older than the activation instant are still new: the sender's clock and its buffering are not exact. */
    static final Duration ACTIVATION_TOLERANCE = Duration.ofMinutes(5);

    private static final int ATTEMPTS = 6;

    public enum Outcome { ACCEPTED, DUPLICATE, HISTORICAL }

    public record Result(int accepted, int duplicates, int historical) {
    }

    /** The relay is switched off: the sender should keep the reports and try again later. */
    public static class RelayDisabledException extends RuntimeException {
        public RelayDisabledException() {
            super("The relay is switched off.");
        }
    }

    private final IntakeRelayConfigs configs;
    private final IntakeRelayEventRepository events;
    private final IntakeRelayArrivalRepository arrivals;
    private final IntakeRelayArrivalSeriesRepository series;
    private final TransactionTemplate transaction;

    public IntakeRelayService(IntakeRelayConfigs configs, IntakeRelayEventRepository events, IntakeRelayArrivalRepository arrivals,
                              IntakeRelayArrivalSeriesRepository series, PlatformTransactionManager transactionManager) {
        this.configs = configs;
        this.events = events;
        this.arrivals = arrivals;
        this.series = series;
        this.transaction = new TransactionTemplate(transactionManager);
        this.transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    public Result accept(List<IntakeEvent> reports, Instant now) {
        IntakeRelayConfigEntity config = configs.get();

        if (!config.isEnabled()) {
            throw new RelayDisabledException();
        }

        int accepted = 0;
        int duplicates = 0;
        int historical = 0;

        for (IntakeEvent report : reports) {
            switch (acceptOne(report, now, config)) {
                case ACCEPTED -> accepted++;
                case DUPLICATE -> duplicates++;
                case HISTORICAL -> historical++;
            }
        }

        return new Result(accepted, duplicates, historical);
    }

    private Outcome acceptOne(IntakeEvent report, Instant now, IntakeRelayConfigEntity config) {
        RuntimeException last = null;

        for (int attempt = 0; attempt < ATTEMPTS; attempt++) {
            try {
                return transaction.execute(status -> record(report, now, config));
            } catch (DataIntegrityViolationException | OptimisticLockingFailureException ex) {
                // two deliveries of the same report, or of two reports of one new study, raced: the loser sees the winner's rows on its next try
                last = ex;
            }
        }

        throw last;
    }

    private Outcome record(IntakeEvent report, Instant now, IntakeRelayConfigEntity config) {
        if (events.existsByEventId(report.eventId())) {
            return Outcome.DUPLICATE;
        }

        boolean history = config.getActivatedAt() != null && report.eventAt().isBefore(config.getActivatedAt().minus(ACTIVATION_TOLERANCE));

        IntakeRelayEventEntity row = new IntakeRelayEventEntity();
        row.setEventId(report.eventId());
        row.setStudyInstanceUid(report.studyInstanceUid());
        row.setSeriesInstanceUid(report.seriesInstanceUid());
        row.setSourceAe(report.sourceAe());
        row.setInstanceCount(report.instanceCount());
        row.setEventAt(report.eventAt());
        row.setReceivedAt(now);
        row.setOutcome(history ? IntakeRelayEventEntity.HISTORICAL : IntakeRelayEventEntity.ACCEPTED);
        events.saveAndFlush(row); // the unique event id is what makes a concurrent duplicate lose

        if (history) {
            return Outcome.HISTORICAL;
        }

        IntakeRelayArrivalEntity arrival = arrivals.lockByStudyInstanceUid(report.studyInstanceUid()).orElse(null);

        if (arrival == null) {
            arrival = new IntakeRelayArrivalEntity();
            arrival.setStudyInstanceUid(report.studyInstanceUid());
            arrival.setFirstEventAt(now);
            arrival.setLastEventAt(now);
            arrival.setEventCount(1);
            arrival.setCreatedAt(now);
            arrival.setUpdatedAt(now);
            arrival.setSourceAe(report.sourceAe());
            arrival = arrivals.saveAndFlush(arrival);
        } else {
            arrival.setEventCount(arrival.getEventCount() + 1);
            arrival.setLastEventAt(now);
            arrival.setUpdatedAt(now);

            if (arrival.getSourceAe() == null) {
                arrival.setSourceAe(report.sourceAe());
            }
        }

        arrival.setInstanceCount(arrival.getInstanceCount() + (report.instanceCount() == null ? 1 : report.instanceCount()));

        boolean newSeries = false;

        if (report.seriesInstanceUid() != null && !series.existsByArrivalIdAndSeriesInstanceUid(arrival.getId(), report.seriesInstanceUid())) {
            series.saveAndFlush(new IntakeRelayArrivalSeriesEntity(arrival.getId(), report.seriesInstanceUid(), now));
            arrival.setSeriesCount(arrival.getSeriesCount() + 1);
            newSeries = true;
        }

        if (arrival.getState() == IntakeRelayArrivalEntity.State.SETTLED) {
            // anything arriving after the study settled means it must be judged again; only a new series is an additional arrival to report
            arrival.setState(IntakeRelayArrivalEntity.State.ARRIVING);
            arrival.setNextAttemptAt(null);

            if (newSeries) {
                arrival.setAdditional(true);
            }
        } else if (newSeries && arrival.getReports() > 0) {
            arrival.setAdditional(true);
        }

        arrivals.save(arrival);

        return Outcome.ACCEPTED;
    }
}
