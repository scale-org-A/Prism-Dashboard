package com.bms.processing.service.health;

import com.bms.processing.entity.HealthComponentEntity;
import com.bms.processing.model.HealthCriticality;
import com.bms.processing.model.HealthKind;
import com.bms.processing.model.HealthStatus;
import com.bms.processing.service.health.HealthCheckRunner.Measured;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Every way a check can go wrong becomes an answer; nothing leaks from an exception. */
class HealthCheckRunnerTest {

    interface Body {
        HealthCheck.Outcome run() throws Exception;
    }

    private static HealthCheck check(HealthKind kind, Body body) {
        return new HealthCheck() {
            @Override
            public HealthKind kind() {
                return kind;
            }

            @Override
            public Outcome check(HealthComponentEntity component) throws Exception {
                return body.run();
            }
        };
    }

    private static HealthComponentEntity component(HealthKind kind) {
        return HealthFixtures.component("k", kind, true, HealthCriticality.CRITICAL, "Core", null);
    }

    @Test
    void anAnswerIsReturnedWithTheTimeItTook() {
        HealthCheckRunner runner = new HealthCheckRunner(List.of(check(HealthKind.DATABASE, () -> {
            Thread.sleep(60);

            return HealthCheck.Outcome.healthy("fine");
        })), 5);

        Measured m = runner.run(component(HealthKind.DATABASE));

        assertEquals(HealthStatus.HEALTHY, m.status());
        assertEquals("fine", m.message());
        assertTrue(m.latencyMs() >= 50, "latency " + m.latencyMs());
        assertNull(m.errorType());
    }

    @Test
    void aCheckThatThrowsIsDownWithOnlyTheExceptionTypeNeverItsMessage() {
        HealthCheckRunner runner = new HealthCheckRunner(List.of(check(HealthKind.DATABASE, () -> {
            throw new IllegalStateException("jdbc:postgresql://db.internal:5432/prism user=app password=hunter2");
        })), 5);

        Measured m = runner.run(component(HealthKind.DATABASE));

        assertEquals(HealthStatus.DOWN, m.status());
        assertEquals("The check failed (IllegalStateException).", m.message());
        assertEquals("java.lang.IllegalStateException", m.errorType());
        assertFalse((m.message() + m.errorType()).contains("hunter2"));
        assertFalse((m.message() + m.errorType()).contains("db.internal"));
    }

    @Test
    void aCheckThatHangsIsDownAfterTheTimeLimit() {
        HealthCheckRunner runner = new HealthCheckRunner(List.of(check(HealthKind.DATABASE, () -> {
            Thread.sleep(30_000);

            return HealthCheck.Outcome.healthy("never");
        })), 1);

        long start = System.nanoTime();
        Measured m = runner.run(component(HealthKind.DATABASE));
        long seconds = (System.nanoTime() - start) / 1_000_000_000;

        assertEquals(HealthStatus.DOWN, m.status());
        assertEquals("The check did not finish in time.", m.message());
        assertTrue(seconds < 5, "returned after the limit, not after the hang");
    }

    @Test
    void aKindWithNoCheckIsUnknown() {
        HealthCheckRunner runner = new HealthCheckRunner(List.of(), 5);

        Measured m = runner.run(component(HealthKind.SMTP));

        assertEquals(HealthStatus.UNKNOWN, m.status());
    }

    @Test
    void theChecksOutcomeIsKeptWhateverItsStatus() {
        for (HealthStatus status : HealthStatus.values()) {
            HealthCheckRunner runner = new HealthCheckRunner(List.of(check(HealthKind.APPLICATION, () -> new HealthCheck.Outcome(status, status.name()))), 5);

            assertEquals(status, runner.run(component(HealthKind.APPLICATION)).status());
        }
    }
}
