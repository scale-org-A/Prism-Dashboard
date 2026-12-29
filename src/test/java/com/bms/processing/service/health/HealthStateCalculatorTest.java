package com.bms.processing.service.health;

import com.bms.processing.entity.HealthComponentEntity;
import com.bms.processing.model.HealthCriticality;
import com.bms.processing.model.HealthKind;
import com.bms.processing.model.HealthStatus;
import com.bms.processing.service.health.HealthStateCalculator.Effective;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;

import static com.bms.processing.service.health.HealthFixtures.T0;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What is known about a component: missing and stale data are UNKNOWN, never healthy. */
class HealthStateCalculatorTest {

    private static HealthComponentEntity checked(int intervalSeconds, HealthStatus status, Instant at) {
        HealthComponentEntity c = HealthFixtures.component("db", HealthKind.DATABASE, true, HealthCriticality.CRITICAL, "Core", null);
        c.setIntervalSeconds(intervalSeconds);
        c.setLastStatus(status);
        c.setLastCheckedAt(at);
        c.setLastMessage("said so");

        return c;
    }

    @Test
    void aComponentNobodyMonitorsIsUnknownAndNotCounted() {
        HealthComponentEntity c = checked(60, HealthStatus.HEALTHY, T0);
        c.setEnabled(false);

        Effective e = HealthStateCalculator.effective(c, T0);

        assertFalse(e.monitored());
        assertEquals(HealthStatus.UNKNOWN, e.status(), "an old healthy result of an unmonitored component is not shown");
        assertEquals("Not monitored.", e.reason());
    }

    @Test
    void aMonitoredComponentThatWasNeverCheckedIsUnknownNotHealthy() {
        HealthComponentEntity c = HealthFixtures.component("db", HealthKind.DATABASE, true, HealthCriticality.CRITICAL, "Core", null);

        Effective e = HealthStateCalculator.effective(c, T0);

        assertTrue(e.monitored());
        assertEquals(HealthStatus.UNKNOWN, e.status());
        assertEquals("Not checked yet.", e.reason());
        assertNull(e.checkedAt());
    }

    @Test
    void aFreshResultIsShownAsItWas() {
        for (HealthStatus status : HealthStatus.values()) {
            Effective e = HealthStateCalculator.effective(checked(60, status, T0.minusSeconds(30)), T0);

            assertEquals(status, e.status());
            assertEquals("said so", e.reason());
            assertFalse(e.stale());
        }
    }

    @Test
    void aHealthyResultThatIsTooOldIsUnknownBecauseItSaysNothingAboutNow() {
        HealthComponentEntity c = checked(60, HealthStatus.HEALTHY, T0.minus(Duration.ofMinutes(10)));

        Effective e = HealthStateCalculator.effective(c, T0);

        assertEquals(HealthStatus.UNKNOWN, e.status());
        assertTrue(e.stale());
        assertTrue(e.reason().contains("too old to trust"));
        assertTrue(e.reason().contains("10 minutes"));
        assertEquals(T0.minus(Duration.ofMinutes(10)), e.checkedAt(), "when it was last checked is still shown");
    }

    @Test
    void aDownResultThatIsTooOldIsAlsoUnknownNotAnEternalOutage() {
        assertEquals(HealthStatus.UNKNOWN, HealthStateCalculator.effective(checked(60, HealthStatus.DOWN, T0.minus(Duration.ofHours(1))), T0).status());
    }

    @Test
    void aResultIsTrustedForThreeIntervalsAndNoLonger() {
        HealthComponentEntity c = checked(300, HealthStatus.HEALTHY, T0.minusSeconds(900));

        assertEquals(HealthStatus.HEALTHY, HealthStateCalculator.effective(c, T0).status(), "exactly three intervals is still trusted");
        assertEquals(HealthStatus.UNKNOWN, HealthStateCalculator.effective(c, T0.plusSeconds(1)).status());
    }

    @Test
    void aShortIntervalStillGetsAtLeastTwoMinutes() {
        HealthComponentEntity c = checked(15, HealthStatus.HEALTHY, T0.minusSeconds(100));

        assertEquals(Duration.ofMinutes(2), HealthStateCalculator.staleAfter(c));
        assertEquals(HealthStatus.HEALTHY, HealthStateCalculator.effective(c, T0).status(), "100 s old, 2 minutes allowed");
    }

    @Test
    void aLongIntervalIsTrustedForThreeOfThem() {
        HealthComponentEntity c = checked(900, HealthStatus.DEGRADED, T0);

        assertEquals(Duration.ofMinutes(45), HealthStateCalculator.staleAfter(c));
    }
}
