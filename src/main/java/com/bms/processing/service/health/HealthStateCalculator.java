package com.bms.processing.service.health;

import com.bms.processing.entity.HealthComponentEntity;
import com.bms.processing.model.HealthStatus;

import java.time.Duration;
import java.time.Instant;

/**
 * What is really known about a component right now. Pure: the stored last result plus the time.
 *
 * <ul>
 *   <li>Not monitored (disabled): UNKNOWN, and not counted by the groups it belongs to.</li>
 *   <li>Monitored but never checked: UNKNOWN. An empty history is not a healthy one.</li>
 *   <li>Last check older than {@link #staleAfter}: UNKNOWN, whatever it said. A result that old says nothing about now.</li>
 *   <li>Otherwise the last result.</li>
 * </ul>
 */
public final class HealthStateCalculator {

    static final Duration MIN_STALE = Duration.ofMinutes(2);

    public record Effective(boolean monitored, HealthStatus status, String reason, Instant checkedAt, boolean stale) {
    }

    private HealthStateCalculator() {
    }

    /** A result is trusted for three check intervals, and never for less than two minutes. */
    public static Duration staleAfter(HealthComponentEntity component) {
        Duration threeIntervals = Duration.ofSeconds(3L * Math.max(1, component.getIntervalSeconds()));

        return threeIntervals.compareTo(MIN_STALE) >= 0 ? threeIntervals : MIN_STALE;
    }

    public static Effective effective(HealthComponentEntity component, Instant now) {
        if (!component.isEnabled()) {
            return new Effective(false, HealthStatus.UNKNOWN, "Not monitored.", component.getLastCheckedAt(), false);
        }

        if (component.getLastStatus() == null || component.getLastCheckedAt() == null) {
            return new Effective(true, HealthStatus.UNKNOWN, "Not checked yet.", null, false);
        }

        Duration age = Duration.between(component.getLastCheckedAt(), now);

        if (age.compareTo(staleAfter(component)) > 0) {
            return new Effective(true, HealthStatus.UNKNOWN,
                    "The last check is too old to trust (it was " + age.toMinutes() + " minutes ago).", component.getLastCheckedAt(), true);
        }

        return new Effective(true, component.getLastStatus(), component.getLastMessage(), component.getLastCheckedAt(), false);
    }
}
