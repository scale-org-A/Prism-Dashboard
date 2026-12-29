package com.bms.processing.service.health;

import com.bms.processing.entity.HealthComponentEntity;
import com.bms.processing.model.HealthCriticality;
import com.bms.processing.model.HealthKind;
import com.bms.processing.model.HealthStatus;
import com.bms.processing.service.health.HealthStateCalculator.Effective;

import java.time.Instant;

/** Synthetic components for the health tests. */
final class HealthFixtures {

    static final Instant T0 = Instant.parse("2026-10-01T12:00:00Z");

    private HealthFixtures() {
    }

    static HealthComponentEntity component(String key, HealthKind kind, boolean enabled, HealthCriticality criticality, String system, String site) {
        HealthComponentEntity c = new HealthComponentEntity();
        c.setComponentKey(key);
        c.setKind(kind);
        c.setDisplayName("Component " + key);
        c.setEnabled(enabled);
        c.setCriticality(criticality);
        c.setSystemName(system);
        c.setSiteName(site);
        c.setIntervalSeconds(60);
        c.setCreatedAt(T0);

        return c;
    }

    static HealthAggregator.Entry entry(String key, HealthCriticality criticality, String system, String site, boolean monitored, HealthStatus status) {
        HealthComponentEntity c = component(key, HealthKind.DATABASE, monitored, criticality, system, site);

        return new HealthAggregator.Entry(c, new Effective(monitored, status, "synthetic", T0, false));
    }
}
