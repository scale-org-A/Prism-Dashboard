package com.bms.processing.service.sla;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * When a case was blocked, as a clean list of non-overlapping intervals. Pure.
 *
 * Intervals come from what was recorded when the issue changed. An issue raised before those records existed (or whose record
 * could not be written) has none; if it was a blocking issue its interval is DERIVED from the issue's own created and resolved
 * times, and marked as derived so reports can say so. Nothing is derived for an issue that never blocked.
 */
public final class BlockedIntervals {

    /** One stretch of blocked time. {@code end} is null while the block is still in force. */
    public record Interval(Instant start, Instant end, boolean derived) {

        /** The interval with an open end closed at {@code at}. */
        Interval closedAt(Instant at) {
            return end == null ? new Interval(start, at.isBefore(start) ? start : at, derived) : this;
        }
    }

    /** What is recorded about one blocking period of one issue. */
    public record Recorded(Long issueId, Instant start, Instant end) {
    }

    /** What the issue itself says. Times are the issue's own zoneless times, read in {@code zone}. */
    public record IssueFact(Long issueId, boolean blocking, boolean active, LocalDateTime createdAt, LocalDateTime resolvedAt) {
    }

    private BlockedIntervals() {
    }

    /** Recorded intervals plus a derived one for each blocking issue that has no recorded interval at all. */
    public static List<Interval> effective(List<Recorded> recorded, List<IssueFact> issues, ZoneId zone) {
        List<Interval> all = new ArrayList<>();
        Set<Long> withRecords = recorded.stream().map(Recorded::issueId).collect(Collectors.toSet());

        for (Recorded r : recorded) {
            all.add(new Interval(r.start(), r.end(), false));
        }

        for (IssueFact issue : issues) {
            if (!issue.blocking() || withRecords.contains(issue.issueId()) || issue.createdAt() == null) {
                continue;
            }

            Instant start = issue.createdAt().atZone(zone).toInstant();
            Instant end = issue.active() || issue.resolvedAt() == null ? null : issue.resolvedAt().atZone(zone).toInstant();

            if (end == null || end.isAfter(start)) {
                all.add(new Interval(start, end, true));
            }
        }

        return all;
    }

    /**
     * Union of the intervals as ordered, non-overlapping, CLOSED intervals; an open one is closed at {@code now}. An interval
     * that starts after {@code now} (clock skew) is dropped.
     */
    public static List<Interval> merge(List<Interval> intervals, Instant now) {
        List<Interval> sorted = intervals.stream()
                .filter(i -> !i.start().isAfter(now))
                .map(i -> i.closedAt(now))
                .filter(i -> i.end().isAfter(i.start()))
                .sorted(Comparator.comparing(Interval::start))
                .toList();

        List<Interval> merged = new ArrayList<>();

        for (Interval next : sorted) {
            if (merged.isEmpty()) {
                merged.add(next);
                continue;
            }

            Interval last = merged.get(merged.size() - 1);

            if (!next.start().isAfter(last.end())) {
                merged.set(merged.size() - 1, new Interval(last.start(), next.end().isAfter(last.end()) ? next.end() : last.end(),
                        last.derived() && next.derived()));
            } else {
                merged.add(next);
            }
        }

        return merged;
    }

    /** True when some interval is still open (the case is blocked right now). */
    public static boolean openNow(List<Interval> intervals, Instant now) {
        return intervals.stream().anyMatch(i -> i.end() == null && !i.start().isAfter(now));
    }
}
