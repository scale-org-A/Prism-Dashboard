package com.bms.processing.service.health;

import com.bms.processing.entity.HealthCheckResultEntity;
import com.bms.processing.entity.HealthComponentEntity;
import com.bms.processing.model.HealthStatus;
import com.bms.processing.repository.HealthCheckResultRepository;
import com.bms.processing.repository.HealthComponentRepository;
import com.bms.processing.service.health.HealthCheckRunner.Measured;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Runs checks and records what they found. Internal engine (no user context): people reach it through
 * {@link SystemHealthService}.
 *
 * <p>When people are told: a component that keeps being DEGRADED or DOWN raises one event after its configured number of
 * consecutive bad checks (so one blip does not page anyone), another if it gets worse, and one when it is HEALTHY again.
 * A check that cannot decide (UNKNOWN) is not a failure and does not close an incident.
 */
@Service
public class HealthMonitorService {

    public record Round(int checked, int problems) {
    }

    /** A fixed set of locks shared by all components (by id), so memory stays bounded. */
    private static final ReentrantLock[] LOCKS = java.util.stream.Stream.generate(ReentrantLock::new).limit(16).toArray(ReentrantLock[]::new);

    private final HealthComponentRepository components;
    private final HealthCheckResultRepository results;
    private final HealthCheckRunner runner;
    private final ApplicationEventPublisher events;
    private final TransactionTemplate transaction;
    private final Clock clock;

    public HealthMonitorService(
            HealthComponentRepository components,
            HealthCheckResultRepository results,
            HealthCheckRunner runner,
            ApplicationEventPublisher events,
            PlatformTransactionManager transactionManager,
            Clock clock
    ) {
        this.components = components;
        this.results = results;
        this.runner = runner;
        this.events = events;
        this.transaction = new TransactionTemplate(transactionManager);
        this.clock = clock;
    }

    /** Checks one component now, if it is monitored. The check itself runs outside any transaction. */
    public Optional<Measured> check(Long componentId) {
        // One check of a component at a time: the scheduler and a person pressing "check now" would otherwise each count
        // the same failure and each announce the same incident.
        ReentrantLock lock = LOCKS[(int) Math.floorMod(componentId == null ? 0L : componentId, (long) LOCKS.length)];
        lock.lock();

        try {
            HealthComponentEntity component = components.findById(componentId).orElse(null);

            if (component == null || !component.isEnabled()) {
                return Optional.empty();
            }

            Measured measured = runner.run(component);
            transaction.executeWithoutResult(status -> record(componentId, measured));

            return Optional.of(measured);
        } finally {
            lock.unlock();
        }
    }

    /** Checks every monitored component whose interval has elapsed. */
    public Round runDue() {
        Instant now = clock.instant();
        int checked = 0;
        int problems = 0;

        for (HealthComponentEntity component : components.findByEnabledTrueOrderByIdAsc()) {
            if (!isDue(component, now)) {
                continue;
            }

            Optional<Measured> measured = check(component.getId());

            if (measured.isPresent()) {
                checked++;

                if (measured.get().status().isProblem()) {
                    problems++;
                }
            }
        }

        return new Round(checked, problems);
    }

    static boolean isDue(HealthComponentEntity component, Instant now) {
        return component.getLastCheckedAt() == null
                || !component.getLastCheckedAt().plusSeconds(component.getIntervalSeconds()).isAfter(now);
    }

    /** Removes results older than {@code keep}. @return how many were removed */
    public int prune(Duration keep) {
        Instant before = clock.instant().minus(keep);
        Integer removed = transaction.execute(status -> results.deleteOlderThan(before));

        return removed == null ? 0 : removed;
    }

    private void record(Long componentId, Measured measured) {
        HealthComponentEntity c = components.findById(componentId).orElse(null);

        if (c == null) {
            return; // removed while the check was running
        }

        Instant now = clock.instant();
        HealthStatus previous = c.getLastStatus();
        HealthStatus status = measured.status();

        HealthCheckResultEntity row = new HealthCheckResultEntity();
        row.setComponentId(componentId);
        row.setCheckedAt(now);
        row.setStatus(status);
        row.setLatencyMs(measured.latencyMs());
        row.setMessage(cut(measured.message()));
        row.setErrorType(measured.errorType() == null ? null : measured.errorType().length() > 200 ? measured.errorType().substring(0, 200) : measured.errorType());
        results.save(row);

        c.setLastCheckedAt(now);
        c.setLastLatencyMs(measured.latencyMs());
        c.setLastMessage(cut(measured.message()));

        if (previous != status) {
            c.setLastStatusSince(now);
        }

        c.setLastStatus(status);
        c.setConsecutiveFailures(status.isProblem() ? c.getConsecutiveFailures() + 1 : 0);

        if (status.isProblem() && c.getConsecutiveFailures() >= c.getNotifyAfterFailures()) {
            boolean gotWorse = c.isIncidentOpen() && status == HealthStatus.DOWN && previous == HealthStatus.DEGRADED;

            if (!c.isIncidentOpen() || gotWorse) {
                c.setIncidentOpen(true);
                events.publishEvent(new HealthStatusChanged(c.getId(), c.getDisplayName(), status, c.getCriticality(), false, cut(measured.message()), now));
            }
        } else if (status == HealthStatus.HEALTHY && c.isIncidentOpen()) {
            c.setIncidentOpen(false);
            events.publishEvent(new HealthStatusChanged(c.getId(), c.getDisplayName(), status, c.getCriticality(), true, cut(measured.message()), now));
        }

        components.save(c);
    }

    private static String cut(String message) {
        return message == null ? null : message.length() > 255 ? message.substring(0, 255) : message;
    }
}
