package com.bms.processing.model;

/** How much the rest of the system depends on a component. It decides how far a problem in it spreads to its group. */
public enum HealthCriticality {
    /** The system cannot do its job without it: its DOWN is the group's DOWN. */
    CRITICAL,
    /** Needed for normal operation: its DOWN makes the group DEGRADED. */
    IMPORTANT,
    /** Nice to have: its problems never push a group beyond DEGRADED, and its UNKNOWN is ignored. */
    OPTIONAL
}
