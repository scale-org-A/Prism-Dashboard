package com.bms.processing.service.sla;

import java.time.Duration;

/**
 * One measured duration, or the honest statement that it cannot be measured.
 *
 * @param calendar wall-clock duration; null when unknown
 * @param business working-time duration; null when unknown or when no business calendar applies
 * @param basis    KNOWN: precise boundaries. PARTIAL: at least one boundary is only a date, or part of the span is
 *                 unrecorded. UNKNOWN: nothing can be said.
 * @param weakest  the weakest provenance relied on (null when unknown)
 * @param ongoing  the span has not ended; the duration is "so far"
 * @param note     why it is partial or unknown
 */
public record Metric(Duration calendar, Duration business, Basis basis, Provenance weakest, boolean ongoing, String note) {

    public enum Basis {
        KNOWN, PARTIAL, UNKNOWN
    }

    public static Metric unknown(String note) {
        return new Metric(null, null, Basis.UNKNOWN, null, false, note);
    }

    public boolean isKnown() {
        return basis != Basis.UNKNOWN && calendar != null;
    }
}
