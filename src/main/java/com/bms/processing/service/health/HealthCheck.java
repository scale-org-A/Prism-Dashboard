package com.bms.processing.service.health;

import com.bms.processing.entity.HealthComponentEntity;
import com.bms.processing.model.HealthKind;
import com.bms.processing.model.HealthStatus;

/**
 * One kind of check. Implementations only observe: they never change what they look at, never send patient data and never
 * return a URL, a credential or a response body. The message is a fixed, safe sentence; an exception that escapes is
 * turned into DOWN with only its type.
 */
public interface HealthCheck {

    record Outcome(HealthStatus status, String message) {

        public static Outcome healthy(String message) {
            return new Outcome(HealthStatus.HEALTHY, message);
        }

        public static Outcome degraded(String message) {
            return new Outcome(HealthStatus.DEGRADED, message);
        }

        public static Outcome down(String message) {
            return new Outcome(HealthStatus.DOWN, message);
        }

        /** The check could not decide (not configured, nothing to look at). Never read as healthy. */
        public static Outcome unknown(String message) {
            return new Outcome(HealthStatus.UNKNOWN, message);
        }
    }

    HealthKind kind();

    Outcome check(HealthComponentEntity component) throws Exception;
}
