package com.bms.processing.service.sla;

import java.time.Duration;
import java.util.Comparator;
import java.util.List;

/** Mean and median of measured durations. Unknown durations are never passed in: they are counted separately. */
public final class SlaStats {

    public record Summary(int count, Duration mean, Duration median, Duration min, Duration max) {

        public static final Summary EMPTY = new Summary(0, null, null, null, null);
    }

    private SlaStats() {
    }

    public static Summary of(List<Duration> durations) {
        if (durations.isEmpty()) {
            return Summary.EMPTY;
        }

        List<Duration> sorted = durations.stream().sorted(Comparator.naturalOrder()).toList();
        int n = sorted.size();

        long totalMillis = 0;

        for (Duration d : sorted) {
            totalMillis += d.toMillis();
        }

        Duration median = n % 2 == 1
                ? sorted.get(n / 2)
                : sorted.get(n / 2 - 1).plus(sorted.get(n / 2)).dividedBy(2);

        return new Summary(n, Duration.ofMillis(totalMillis / n), median, sorted.get(0), sorted.get(n - 1));
    }
}
