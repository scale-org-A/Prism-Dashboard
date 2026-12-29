package com.bms.processing.service.health;

import com.bms.processing.entity.HealthComponentEntity;
import com.bms.processing.model.HealthKind;
import com.bms.processing.model.HealthStatus;
import com.bms.processing.service.health.HealthCheck.Outcome;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Runs one check with a time limit and turns every way it can go wrong into an answer. A check that hangs is DOWN, a
 * check that throws is DOWN with only the exception's type (never its message, which may carry a URL or an address), and
 * a component with no check for its kind is UNKNOWN.
 */
@Component
public class HealthCheckRunner {

    public record Measured(HealthStatus status, String message, long latencyMs, String errorType) {
    }

    private final Map<HealthKind, HealthCheck> byKind = new EnumMap<>(HealthKind.class);
    private final Duration timeout;
    private final ExecutorService executor = Executors.newFixedThreadPool(4, runnable -> {
        Thread thread = new Thread(runnable, "health-check");
        thread.setDaemon(true);

        return thread;
    });

    public HealthCheckRunner(List<HealthCheck> checks, @Value("${prism.health.check-timeout-seconds:20}") long timeoutSeconds) {
        checks.forEach(check -> byKind.put(check.kind(), check));
        this.timeout = Duration.ofSeconds(Math.max(1, timeoutSeconds));
    }

    public Measured run(HealthComponentEntity component) {
        HealthCheck check = byKind.get(component.getKind());

        if (check == null) {
            return new Measured(HealthStatus.UNKNOWN, "No check exists for this kind of component.", 0, null);
        }

        long start = System.nanoTime();
        Future<Outcome> future = executor.submit(() -> check.check(component));

        try {
            Outcome outcome = future.get(timeout.toMillis(), TimeUnit.MILLISECONDS);

            return new Measured(outcome.status(), outcome.message(), elapsed(start), null);
        } catch (TimeoutException ex) {
            future.cancel(true);

            return new Measured(HealthStatus.DOWN, "The check did not finish in time.", elapsed(start), TimeoutException.class.getName());
        } catch (ExecutionException ex) {
            Throwable cause = ex.getCause() == null ? ex : ex.getCause();

            return new Measured(HealthStatus.DOWN, "The check failed (" + cause.getClass().getSimpleName() + ").", elapsed(start), cause.getClass().getName());
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            future.cancel(true);

            return new Measured(HealthStatus.UNKNOWN, "The check was interrupted.", elapsed(start), InterruptedException.class.getName());
        }
    }

    private static long elapsed(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000;
    }

    @PreDestroy
    void shutdown() {
        executor.shutdownNow();
    }
}
