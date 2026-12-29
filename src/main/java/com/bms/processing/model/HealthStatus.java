package com.bms.processing.model;

/**
 * How a component or a group of components is doing. UNKNOWN is a first-class answer: it is what a component with no
 * recent check, a component nobody monitors, or a check that could not decide is shown as. It is never displayed as
 * healthy, and a group is never healthier than its worst monitored part.
 */
public enum HealthStatus {
    HEALTHY("Healthy"),
    DEGRADED("Degraded"),
    DOWN("Down"),
    UNKNOWN("Unknown");

    private final String label;

    HealthStatus(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }

    /** True for the two states that need someone's attention. */
    public boolean isProblem() {
        return this == DEGRADED || this == DOWN;
    }

    /** DOWN beats DEGRADED beats UNKNOWN beats HEALTHY: a known problem outranks not knowing, and not knowing outranks fine. */
    public static HealthStatus worst(HealthStatus a, HealthStatus b) {
        return rank(a) >= rank(b) ? a : b;
    }

    private static int rank(HealthStatus s) {
        return switch (s) {
            case HEALTHY -> 0;
            case UNKNOWN -> 1;
            case DEGRADED -> 2;
            case DOWN -> 3;
        };
    }
}
