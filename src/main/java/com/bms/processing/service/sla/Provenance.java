package com.bms.processing.service.sla;

/**
 * How well a point in a case's history is known, best first. Metrics report the weakest provenance they rely on, so a
 * figure built from a date without a time can never look as solid as one built from recorded transitions.
 */
public enum Provenance {
    /** Recorded by the application when the transition happened (case_status_event / vendor_status_event). */
    RECORDED,
    /** Taken from a timeline audit entry written when the transition happened; precise, but not from the history table. */
    AUDIT_DERIVED,
    /** A timestamp stored on the case record itself (processed or completed time). */
    CASE_DATES,
    /** Only a calendar date is known (for example "images received"); the time of day is not. */
    DATE_ONLY;

    public boolean isPrecise() {
        return this != DATE_ONLY;
    }

    /** The less certain of two. */
    public static Provenance weaker(Provenance a, Provenance b) {
        return a.ordinal() >= b.ordinal() ? a : b;
    }
}
