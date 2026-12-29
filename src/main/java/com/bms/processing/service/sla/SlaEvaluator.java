package com.bms.processing.service.sla;

import com.bms.processing.entity.SlaPolicyEntity;
import com.bms.processing.model.ClockMode;
import com.bms.processing.service.sla.BusinessTime.Calendar;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;

/**
 * Judges one span against one policy. Pure.
 *
 * Nothing is guessed: with no entry time, or a business-time target but no usable calendar, the answer is UNKNOWN. When
 * the entry is only a date the LATEST possible entry time (end of that day) is used, so a case is never called overdue
 * on the strength of a time that might not have happened yet.
 */
public final class SlaEvaluator {

    public enum State {
        OK, APPROACHING, OVERDUE, UNKNOWN
    }

    public record Evaluation(State state, Duration elapsed, Duration target, Instant deadline, int percentUsed, String note) {

        static Evaluation unknown(Duration target, String note) {
            return new Evaluation(State.UNKNOWN, null, target, null, 0, note);
        }
    }

    private SlaEvaluator() {
    }

    /**
     * @param calendar used only for BUSINESS policies; may be null otherwise
     * @param zone     zone in which a date-only entry is turned into an end-of-day instant
     */
    public static Evaluation evaluate(
            SlaPolicyEntity policy,
            Calendar calendar,
            Instant enteredAt,
            Provenance provenance,
            Instant now,
            ZoneId zone
    ) {
        Duration target = Duration.ofMinutes(policy.getTargetMinutes());

        if (enteredAt == null) {
            return Evaluation.unknown(target, "When the case entered this stage is not recorded.");
        }

        Instant start = enteredAt;
        String note = null;

        if (provenance == Provenance.DATE_ONLY) {
            LocalDate day = enteredAt.atZone(zone).toLocalDate();
            start = day.plusDays(1).atStartOfDay(zone).toInstant().minusSeconds(1);
            note = "Only the date of entry is known; the end of that day is used, so this can under-report.";
        }

        if (!now.isAfter(start)) {
            return new Evaluation(State.OK, Duration.ZERO, target, deadline(policy, calendar, start, target), 0, note);
        }

        Duration elapsed;
        Instant deadline;

        if (policy.getClockMode() == ClockMode.BUSINESS) {
            if (calendar == null || !calendar.hasWorkingTime()) {
                return Evaluation.unknown(target, "This target is measured in working time but no usable business calendar is set.");
            }

            elapsed = BusinessTime.between(calendar, start, now);
            deadline = BusinessTime.plus(calendar, start, target);
        } else {
            elapsed = Duration.between(start, now);
            deadline = start.plus(target);
        }

        long percent = target.isZero() ? 100 : Math.min(1000, elapsed.toMillis() * 100 / target.toMillis());

        State state = elapsed.compareTo(target) >= 0 ? State.OVERDUE
                : percent >= policy.getWarningPercent() ? State.APPROACHING
                : State.OK;

        return new Evaluation(state, elapsed, target, deadline, (int) percent, note);
    }

    /** Was a finished span within target? Null when it cannot be told. */
    public static Boolean met(SlaPolicyEntity policy, Metric metric) {
        if (!metric.isKnown()) {
            return null;
        }

        Duration measured = policy.getClockMode() == ClockMode.BUSINESS ? metric.business() : metric.calendar();

        return measured == null ? null : measured.compareTo(Duration.ofMinutes(policy.getTargetMinutes())) <= 0;
    }

    private static Instant deadline(SlaPolicyEntity policy, Calendar calendar, Instant start, Duration target) {
        if (policy.getClockMode() == ClockMode.BUSINESS) {
            return calendar == null ? null : BusinessTime.plus(calendar, start, target);
        }

        return start.plus(target);
    }
}
