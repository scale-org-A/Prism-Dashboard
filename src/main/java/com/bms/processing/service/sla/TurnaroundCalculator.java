package com.bms.processing.service.sla;

import com.bms.processing.model.PatientStatus;
import com.bms.processing.model.ThirdPartyStatus;
import com.bms.processing.model.Vendor;
import com.bms.processing.service.sla.BusinessTime.Calendar;
import com.bms.processing.service.sla.Metric.Basis;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Computes workflow durations for one case from what is known about its history. Pure.
 *
 * Nothing is invented: a stage with no record is UNKNOWN, a boundary that is only a date makes the figure PARTIAL, and
 * every metric reports the weakest provenance it relied on. Durations are given on the wall clock and, when a business
 * calendar is supplied, on working time as well.
 */
public final class TurnaroundCalculator {

    public record Turnaround(
            Metric timeUpcoming,
            Metric timeToStartProcessing,
            Metric timeInProcessing,
            Metric timeAwaitingThirdParty,
            Metric timeProcessedToCompleted,
            Metric totalTurnaround,
            Metric timeBlockedOrOnHold,
            Map<Vendor, Metric> vendorTurnaround,
            PatientStatus currentStatus,
            Instant currentStageEnteredAt,
            Provenance currentStageProvenance
    ) {
    }

    private static final Set<PatientStatus> HOLD = Set.of(
            PatientStatus.ON_HOLD, PatientStatus.MISSING_DATA, PatientStatus.RESCAN_REQUIRED, PatientStatus.REPORT_CORRECTION_REQUIRED);

    private TurnaroundCalculator() {
    }

    /** A time span with how well each end is known. {@code end} is null while the span is still open. */
    record Span(PatientStatus status, Instant start, Provenance startProvenance, Instant end, Provenance endProvenance) {
        boolean open() {
            return end == null;
        }
    }

    public static Turnaround compute(CaseHistory history, Calendar calendar, Instant now) {
        List<Transition> ordered = new ArrayList<>(history.transitions());
        ordered.sort(Comparator.comparing(Transition::at));

        List<Span> spans = new ArrayList<>();

        for (int i = 0; i < ordered.size(); i++) {
            Transition t = ordered.get(i);
            Transition next = i + 1 < ordered.size() ? ordered.get(i + 1) : null;

            spans.add(new Span(t.to(), t.at(), t.provenance(),
                    next == null ? null : next.at(), next == null ? null : next.provenance()));
        }

        // The creation of the case starts the UPCOMING span only if it was recorded as such.
        Metric upcoming = history.beginsAtCreation()
                ? stage(spans, PatientStatus.UPCOMING, calendar, now)
                : Metric.unknown("The case was created before workflow history was recorded, so the time spent waiting for images is unknown.");

        Transition current = ordered.isEmpty() ? null : ordered.get(ordered.size() - 1);

        return new Turnaround(
                upcoming,
                stage(spans, PatientStatus.ACQUIRED, calendar, now),
                stage(spans, PatientStatus.PROCESSING, calendar, now),
                awaitingThirdParty(history, spans, calendar, now),
                stage(spans, PatientStatus.PROCESSED, calendar, now),
                total(ordered, calendar, now),
                hold(spans, history.beginsAtCreation(), calendar, now),
                vendors(history, calendar, now),
                history.currentStatus(),
                current == null ? null : current.at(),
                current == null ? null : current.provenance()
        );
    }

    // ------------------------------------------------------------------ stages

    private static Metric stage(List<Span> spans, PatientStatus status, Calendar calendar, Instant now) {
        List<Span> matching = spans.stream().filter(s -> s.status() == status).toList();

        if (matching.isEmpty()) {
            return Metric.unknown("There is no record of this case being " + label(status) + ".");
        }

        List<Interval> intervals = new ArrayList<>();
        Provenance weakest = Provenance.RECORDED;
        boolean ongoing = false;

        for (Span s : matching) {
            Instant end = s.open() ? now : s.end();
            ongoing |= s.open();
            weakest = Provenance.weaker(weakest, s.startProvenance());

            if (!s.open()) {
                weakest = Provenance.weaker(weakest, s.endProvenance());
            }

            intervals.add(new Interval(s.start(), end));
        }

        return fromIntervals(intervals, weakest, ongoing, calendar, null);
    }

    private static Metric hold(List<Span> spans, boolean beginsAtCreation, Calendar calendar, Instant now) {
        List<Span> held = spans.stream().filter(s -> HOLD.contains(s.status())).toList();

        if (held.isEmpty()) {
            if (spans.isEmpty()) {
                return Metric.unknown("No workflow history is available.");
            }

            // Only a history that starts at creation can say the case was never held; otherwise earlier holds may be missing.
            return beginsAtCreation
                    ? new Metric(Duration.ZERO, calendar == null ? null : Duration.ZERO, Basis.KNOWN, Provenance.RECORDED, false, null)
                    : new Metric(Duration.ZERO, calendar == null ? null : Duration.ZERO, Basis.PARTIAL, Provenance.RECORDED, false,
                            "No hold is recorded, but the history before it was recorded is not available.");
        }

        List<Interval> intervals = new ArrayList<>();
        Provenance weakest = Provenance.RECORDED;
        boolean ongoing = false;

        for (Span s : held) {
            ongoing |= s.open();
            weakest = Provenance.weaker(weakest, Provenance.weaker(s.startProvenance(), s.open() ? Provenance.RECORDED : s.endProvenance()));
            intervals.add(new Interval(s.start(), s.open() ? now : s.end()));
        }

        return fromIntervals(intervals, weakest, ongoing, calendar, null);
    }

    private static Metric total(List<Transition> ordered, Calendar calendar, Instant now) {
        Transition start = ordered.stream().filter(t -> t.to() == PatientStatus.ACQUIRED).findFirst().orElse(null);
        Transition end = ordered.stream().filter(t -> t.to() == PatientStatus.COMPLETED).findFirst().orElse(null);

        if (start == null) {
            return Metric.unknown("The time the images were received is not recorded.");
        }

        boolean ongoing = end == null;

        if (end != null && end.at().isBefore(start.at())) {
            return Metric.unknown("The recorded times are out of order.");
        }

        Provenance weakest = end == null ? start.provenance() : Provenance.weaker(start.provenance(), end.provenance());

        return fromIntervals(List.of(new Interval(start.at(), end == null ? now : end.at())), weakest, ongoing, calendar, null);
    }

    // ------------------------------------------------------------------ third parties

    private static Metric awaitingThirdParty(CaseHistory history, List<Span> spans, Calendar calendar, Instant now) {
        List<VendorEvent> events = history.vendorEvents();

        if (events.isEmpty()) {
            return Metric.unknown("No third-party status changes are recorded for this case.");
        }

        List<Interval> pending = new ArrayList<>();
        Provenance weakest = Provenance.RECORDED;
        boolean ongoing = false;
        boolean unrecordedEnd = false;

        for (Vendor vendor : Vendor.values()) {
            List<VendorEvent> mine = events.stream().filter(e -> e.vendor() == vendor).sorted(Comparator.comparing(VendorEvent::at)).toList();

            for (int i = 0; i < mine.size(); i++) {
                VendorEvent e = mine.get(i);

                if (e.to() != ThirdPartyStatus.SENT) {
                    continue;
                }

                VendorEvent next = i + 1 < mine.size() ? mine.get(i + 1) : null;
                weakest = Provenance.weaker(weakest, e.provenance());

                if (next != null) {
                    pending.add(new Interval(e.at(), next.at()));
                    weakest = Provenance.weaker(weakest, next.provenance());
                } else if (history.currentStatus() == PatientStatus.COMPLETED || history.currentStatus() == PatientStatus.PROCESSED) {
                    unrecordedEnd = true; // sent, never recorded as finished, yet the case moved on: the end is unknown
                } else {
                    pending.add(new Interval(e.at(), now));
                    ongoing = true;
                }
            }
        }

        if (pending.isEmpty()) {
            return unrecordedEnd
                    ? Metric.unknown("A vendor was sent this case but its result time was not recorded.")
                    : Metric.unknown("No vendor was recorded as pending.");
        }

        Metric merged = fromIntervals(merge(pending), weakest, ongoing, calendar, null);

        return unrecordedEnd
                ? new Metric(merged.calendar(), merged.business(), Basis.PARTIAL, merged.weakest(), merged.ongoing(),
                        "At least one vendor's result time was not recorded, so this is a minimum.")
                : merged;
    }

    private static Map<Vendor, Metric> vendors(CaseHistory history, Calendar calendar, Instant now) {
        Map<Vendor, Metric> result = new EnumMap<>(Vendor.class);

        for (Vendor vendor : Vendor.values()) {
            List<VendorEvent> mine = history.vendorEvents().stream()
                    .filter(e -> e.vendor() == vendor).sorted(Comparator.comparing(VendorEvent::at)).toList();

            VendorEvent sent = mine.stream().filter(e -> e.to() == ThirdPartyStatus.SENT).findFirst().orElse(null);

            if (sent == null) {
                result.put(vendor, Metric.unknown("Not recorded as sent to this vendor."));
                continue;
            }

            VendorEvent done = mine.stream()
                    .filter(e -> e.at().isAfter(sent.at()) && (e.to() == ThirdPartyStatus.COMPLETED || e.to() == ThirdPartyStatus.UPLOADED))
                    .findFirst().orElse(null);

            if (done == null) {
                boolean failed = mine.stream().anyMatch(e -> e.at().isAfter(sent.at()) && e.to() == ThirdPartyStatus.ERROR);
                boolean caseMovedOn = history.currentStatus() == PatientStatus.COMPLETED;

                result.put(vendor, failed
                        ? Metric.unknown("The vendor reported an error and no result is recorded.")
                        : caseMovedOn
                                ? Metric.unknown("The vendor's result time was not recorded.")
                                : fromIntervals(List.of(new Interval(sent.at(), now)), sent.provenance(), true, calendar, null));
                continue;
            }

            result.put(vendor, fromIntervals(List.of(new Interval(sent.at(), done.at())),
                    Provenance.weaker(sent.provenance(), done.provenance()), false, calendar, null));
        }

        return result;
    }

    // ------------------------------------------------------------------ arithmetic

    record Interval(Instant start, Instant end) {
    }

    private static List<Interval> merge(List<Interval> intervals) {
        List<Interval> sorted = new ArrayList<>(intervals);
        sorted.sort(Comparator.comparing(Interval::start));

        List<Interval> merged = new ArrayList<>();

        for (Interval next : sorted) {
            if (!merged.isEmpty() && !next.start().isAfter(merged.get(merged.size() - 1).end())) {
                Interval last = merged.remove(merged.size() - 1);
                merged.add(new Interval(last.start(), last.end().isAfter(next.end()) ? last.end() : next.end()));
            } else {
                merged.add(next);
            }
        }

        return merged;
    }

    private static Metric fromIntervals(List<Interval> intervals, Provenance weakest, boolean ongoing, Calendar calendar, String note) {
        Duration wall = Duration.ZERO;
        Duration business = Duration.ZERO;

        for (Interval i : intervals) {
            if (i.end().isBefore(i.start())) {
                return Metric.unknown("The recorded times are out of order.");
            }

            wall = wall.plus(Duration.between(i.start(), i.end()));

            if (calendar != null) {
                business = business.plus(BusinessTime.between(calendar, i.start(), i.end()));
            }
        }

        Basis basis = weakest.isPrecise() ? Basis.KNOWN : Basis.PARTIAL;
        String why = note != null ? note
                : !weakest.isPrecise() ? "At least one boundary is only a date, so the time of day is not known."
                : weakest == Provenance.AUDIT_DERIVED ? "Reconstructed from the audit history."
                : weakest == Provenance.CASE_DATES ? "Taken from timestamps stored on the case." : null;

        return new Metric(wall, calendar == null ? null : business, basis, weakest, ongoing, why);
    }

    private static String label(PatientStatus status) {
        return status.name().toLowerCase().replace('_', ' ');
    }
}
