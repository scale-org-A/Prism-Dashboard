package com.bms.processing.service.sla;

import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Set;

/**
 * Working-time arithmetic: how much of an interval falls inside the working hours of a calendar, and when a given amount
 * of working time will have elapsed. Pure; all arithmetic is done on instants, so daylight-saving changes need no special
 * cases (a working day that spans a clock change simply contains the real elapsed time).
 *
 * Working hours are the same on every working day. Holidays are whole days. A calendar whose start is not before its end
 * has no working time at all, so nothing here can loop forever on a bad configuration.
 */
public final class BusinessTime {

    /** Longest span the arithmetic will walk: ten years of days. Beyond that the answer is "not within range". */
    static final int MAX_DAYS = 3660;

    private BusinessTime() {
    }

    public record Calendar(ZoneId zone, Set<DayOfWeek> workDays, LocalTime start, LocalTime end, Set<LocalDate> holidays) {

        public boolean hasWorkingTime() {
            return !workDays.isEmpty() && start.isBefore(end);
        }

        boolean isWorkingDay(LocalDate date) {
            return workDays.contains(date.getDayOfWeek()) && !holidays.contains(date);
        }
    }

    /** Working time between two instants. Zero when {@code to} is not after {@code from}. */
    public static Duration between(Calendar calendar, Instant from, Instant to) {
        if (!calendar.hasWorkingTime() || !to.isAfter(from)) {
            return Duration.ZERO;
        }

        LocalDate first = from.atZone(calendar.zone()).toLocalDate();
        LocalDate last = to.atZone(calendar.zone()).toLocalDate();
        Duration total = Duration.ZERO;
        LocalDate day = first;

        for (int i = 0; i <= MAX_DAYS && !day.isAfter(last); i++, day = day.plusDays(1)) {
            if (!calendar.isWorkingDay(day)) {
                continue;
            }

            Instant windowStart = day.atTime(calendar.start()).atZone(calendar.zone()).toInstant();
            Instant windowEnd = day.atTime(calendar.end()).atZone(calendar.zone()).toInstant();
            Instant overlapStart = windowStart.isAfter(from) ? windowStart : from;
            Instant overlapEnd = windowEnd.isBefore(to) ? windowEnd : to;

            if (overlapEnd.isAfter(overlapStart)) {
                total = total.plus(Duration.between(overlapStart, overlapEnd));
            }
        }

        return total;
    }

    /**
     * The instant at which {@code amount} of working time has passed since {@code from}. If {@code from} is outside working
     * hours the clock starts at the next opening. Returns null when the calendar has no working time or the amount cannot be
     * reached within {@link #MAX_DAYS}.
     */
    public static Instant plus(Calendar calendar, Instant from, Duration amount) {
        if (!calendar.hasWorkingTime()) {
            return null;
        }

        if (amount.isZero() || amount.isNegative()) {
            return from;
        }

        Duration remaining = amount;
        ZonedDateTime start = from.atZone(calendar.zone());
        LocalDate day = start.toLocalDate();

        for (int i = 0; i <= MAX_DAYS; i++, day = day.plusDays(1)) {
            if (!calendar.isWorkingDay(day)) {
                continue;
            }

            Instant windowStart = day.atTime(calendar.start()).atZone(calendar.zone()).toInstant();
            Instant windowEnd = day.atTime(calendar.end()).atZone(calendar.zone()).toInstant();
            Instant cursor = windowStart.isAfter(from) ? windowStart : from;

            if (!cursor.isBefore(windowEnd)) {
                continue;
            }

            Duration available = Duration.between(cursor, windowEnd);

            if (available.compareTo(remaining) >= 0) {
                return cursor.plus(remaining);
            }

            remaining = remaining.minus(available);
        }

        return null;
    }
}
