package com.bms.processing.service.health;

import com.bms.processing.model.HealthCriticality;
import com.bms.processing.model.HealthStatus;

import java.time.Instant;

/**
 * A component needs attention, or has recovered. Published once per incident (after the configured number of consecutive
 * bad checks, again if it gets worse, and once on recovery). Carries ids and fixed texts only.
 */
public record HealthStatusChanged(
        Long componentId,
        String componentName,
        HealthStatus status,
        HealthCriticality criticality,
        boolean recovered,
        String message,
        Instant at
) {
}
