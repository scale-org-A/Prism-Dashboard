package com.bms.processing.service.sla;

import com.bms.processing.model.PatientStatus;
import com.bms.processing.service.sla.BlockedIntervals.Interval;
import com.bms.processing.service.sla.PrismBusinessCalendar.Window;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;

/**
 * Case turnaround: the clock starts when a case becomes ACQUIRED, stops when it becomes PROCESSED, and allows 30 operating
 * hours (three business days of ten hours, see {@link PrismBusinessCalendar}). Pure: every result is a function of the
 * recorded transitions, the blocked intervals and the instant asked about.
 *
 * <ul>
 *   <li>The clock does NOT reset when a case moves between ACQUIRED and PROCESSING (or into a hold status and back): a cycle
 *       begins only when a case enters ACQUIRED or PROCESSING from outside that family (including after a rollback from
 *       PROCESSED), and ends at the first PROCESSED (or later) after it.</li>
 *   <li>While a case has an active BLOCKING issue the clock is paused: operating time inside blocked intervals does not count
 *       towards the 30 hours. The original start is kept; elapsed and actionable time are reported separately.</li>
 *   <li>A case is OVERDUE only when its actionable deadline has passed, it has not reached PROCESSED, and it is not blocked
 *       right now.</li>
 *   <li>Nothing is invented: a case in progress with no recorded start has an UNKNOWN phase and is never overdue.</li>
 * </ul>
 */
public final class CaseTurnaround {

    public enum Phase {
        /** Not yet acquired (or cancelled): there is no clock. */
        NOT_STARTED,
        /** The clock is running. */
        RUNNING,
        /** The clock is running but paused by an active blocking issue right now. */
        PAUSED,
        /** The case has reached PROCESSED (or later): the clock stopped. */
        DONE,
        /** The case is in a stage that has a clock but its start was not recorded: cannot be judged. */
        UNKNOWN
    }

    /**
     * @param startedAt         when the clock started (kept even while paused); null when not started or unknown
     * @param stoppedAt         when the case reached PROCESSED; null while in progress
     * @param elapsedOperating  operating time from start to stop (or now), blocked or not
     * @param blockedOperating  the part of that spent blocked
     * @param actionable        elapsedOperating minus blockedOperating: what counts against the 30 hours
     * @param deadline          when the 30 actionable hours are used up, assuming no further blocking from now; null if no clock
     * @param blockedNow        an active blocking issue is pausing the clock now
     * @param overdue           the deadline has passed, the case is not at PROCESSED, and it is not blocked now
     * @param metTarget         for a finished case, whether it was processed within 30 actionable hours; null otherwise
     * @param blockedDerived    some blocked time comes from issue timestamps because no interval was recorded
     */
    public record Result(
            Phase phase,
            Instant startedAt,
            Instant stoppedAt,
            Duration elapsedOperating,
            Duration blockedOperating,
            Duration actionable,
            Instant deadline,
            boolean blockedNow,
            boolean overdue,
            Boolean metTarget,
            boolean blockedDerived
    ) {
        static Result none(Phase phase) {
            return new Result(phase, null, null, Duration.ZERO, Duration.ZERO, Duration.ZERO, null, false, false, null, false);
        }
    }

    /** Statuses in which one turnaround cycle continues: stepping between them never restarts the clock. */
    static final Set<PatientStatus> IN_PROGRESS = Set.of(PatientStatus.ACQUIRED, PatientStatus.PROCESSING,
            PatientStatus.ON_HOLD, PatientStatus.MISSING_DATA, PatientStatus.RESCAN_REQUIRED, PatientStatus.REPORT_CORRECTION_REQUIRED);

    private static final Set<PatientStatus> ENTRY = Set.of(PatientStatus.ACQUIRED, PatientStatus.PROCESSING);
    private static final Set<PatientStatus> FINISHED = Set.of(PatientStatus.PROCESSED, PatientStatus.COMPLETED);

    private CaseTurnaround() {
    }

    public static Result compute(PatientStatus current, List<Transition> transitions, List<Interval> intervals, Instant now) {
        if (current == null || (!IN_PROGRESS.contains(current) && !FINISHED.contains(current))) {
            return Result.none(Phase.NOT_STARTED);
        }

        Instant start = null;
        Instant stop = null;

        for (Transition t : transitions.stream().sorted(Comparator.comparing(Transition::at)).toList()) {
            boolean fromOutside = t.from() == null || !IN_PROGRESS.contains(t.from());

            if (ENTRY.contains(t.to()) && fromOutside) {
                start = t.at();
                stop = null;
            } else if (FINISHED.contains(t.to()) && start != null && stop == null) {
                stop = t.at();
            }
        }

        boolean finished = FINISHED.contains(current);

        if (start == null || (finished && stop == null) || (!finished && stop != null)) {
            return Result.none(Phase.UNKNOWN);
        }

        Instant end = finished ? stop : now;

        if (end.isBefore(start)) {
            end = start;
        }

        List<Interval> blocked = BlockedIntervals.merge(intervals, end);
        boolean blockedNow = !finished && BlockedIntervals.openNow(intervals, now);

        Duration elapsed = PrismBusinessCalendar.between(start, end);
        Duration blockedTime = operatingTimeWithin(start, end, blocked);
        Duration actionable = elapsed.minus(blockedTime);
        Instant deadline = deadline(start, blocked);
        boolean derived = blocked.stream().anyMatch(Interval::derived);

        boolean overdue = !finished && !blockedNow && deadline != null && now.isAfter(deadline);
        Boolean met = finished ? deadline == null || !stop.isAfter(deadline) : null;
        Phase phase = finished ? Phase.DONE : blockedNow ? Phase.PAUSED : Phase.RUNNING;

        return new Result(phase, start, finished ? stop : null, elapsed, blockedTime, actionable, deadline, blockedNow, overdue, met, derived);
    }

    /** Operating time within {@code [from, to)} that falls inside any of the (merged, closed) blocked intervals. */
    static Duration operatingTimeWithin(Instant from, Instant to, List<Interval> blocked) {
        Duration total = Duration.ZERO;

        for (Window window : PrismBusinessCalendar.windows(from, to)) {
            for (Interval interval : blocked) {
                Instant s = interval.start().isAfter(window.start()) ? interval.start() : window.start();
                Instant e = interval.end().isBefore(window.end()) ? interval.end() : window.end();

                if (e.isAfter(s)) {
                    total = total.plus(Duration.between(s, e));
                }
            }
        }

        return total;
    }

    /**
     * When {@code PrismBusinessCalendar.CASE_TURNAROUND} of operating time has passed since {@code start}, not counting time
     * inside the (merged, closed) blocked intervals. Null when it cannot be reached within the arithmetic's range.
     */
    static Instant deadline(Instant start, List<Interval> blocked) {
        Duration remaining = PrismBusinessCalendar.CASE_TURNAROUND;
        LocalDate day = start.atZone(PrismBusinessCalendar.ZONE).toLocalDate();

        for (int i = 0; i <= BusinessTime.MAX_DAYS; i++, day = day.plusDays(1)) {
            if (!PrismBusinessCalendar.isBusinessDay(day)) {
                continue;
            }

            Instant opening = PrismBusinessCalendar.opening(day);
            Instant windowStart = opening.isAfter(start) ? opening : start;
            Instant windowEnd = PrismBusinessCalendar.closing(day);

            if (!windowStart.isBefore(windowEnd)) {
                continue;
            }

            for (Window free : subtract(windowStart, windowEnd, blocked)) {
                if (free.length().compareTo(remaining) >= 0) {
                    return free.start().plus(remaining);
                }

                remaining = remaining.minus(free.length());
            }
        }

        return null;
    }

    /** The parts of {@code [from, to)} that are not inside a blocked interval, in order. */
    private static List<Window> subtract(Instant from, Instant to, List<Interval> blocked) {
        List<Window> free = new ArrayList<>();
        Instant cursor = from;

        for (Interval interval : blocked) {
            if (!interval.end().isAfter(cursor) || !interval.start().isBefore(to)) {
                continue;
            }

            if (interval.start().isAfter(cursor)) {
                free.add(new Window(cursor, interval.start()));
            }

            cursor = interval.end().isAfter(cursor) ? interval.end() : cursor;
        }

        if (cursor.isBefore(to)) {
            free.add(new Window(cursor, to));
        }

        return free;
    }
}
