package com.bms.processing.service.sla;

import com.bms.processing.service.sla.BusinessTime.Calendar;

import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/**
 * Prism's operating schedule, the one shared definition for case turnaround and order deadlines: Monday to Friday,
 * 8:00 AM to 6:00 PM Central time, closed on weekends and on the observed US federal holidays. All arithmetic is on
 * instants and each day's window is built in the Chicago zone, so a working day that contains a clock change simply has its
 * real elapsed time (the clock changes at 2:00 AM, never inside 8-18).
 *
 * Deterministic and pure: no clock is read here, so every result is a function of its arguments. The day opens at 8:00 and
 * closes at 18:00; the opening instant belongs to the day and the closing instant does not (a request at exactly 6:00 PM is
 * after hours).
 */
public final class PrismBusinessCalendar {

    public static final ZoneId ZONE = ZoneId.of("America/Chicago");
    public static final LocalTime OPENS = LocalTime.of(8, 0);
    public static final LocalTime CLOSES = LocalTime.of(18, 0);

    /** Three business days of ten operating hours. */
    public static final Duration CASE_TURNAROUND = Duration.ofHours(30);

    private static final Set<DayOfWeek> WORK_DAYS = EnumSet.of(
            DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY, DayOfWeek.THURSDAY, DayOfWeek.FRIDAY);

    /** Holidays are generated for a century; arithmetic is bounded far below that (see BusinessTime.MAX_DAYS). */
    private static final int FIRST_YEAR = 2000;
    private static final int LAST_YEAR = 2100;

    private static final Calendar CALENDAR =
            new Calendar(ZONE, WORK_DAYS, OPENS, CLOSES, Set.copyOf(UsFederalHolidays.observedDates(FIRST_YEAR, LAST_YEAR)));

    /** One stretch of operating time. */
    public record Window(Instant start, Instant end) {

        public Duration length() {
            return Duration.between(start, end);
        }
    }

    private PrismBusinessCalendar() {
    }

    public static Calendar calendar() {
        return CALENDAR;
    }

    public static boolean isBusinessDay(LocalDate date) {
        return CALENDAR.isWorkingDay(date);
    }

    /** Whether the instant is inside the operating hours of a business day. */
    public static boolean isOpen(Instant at) {
        LocalDate day = at.atZone(ZONE).toLocalDate();

        if (!isBusinessDay(day)) {
            return false;
        }

        return !at.isBefore(opening(day)) && at.isBefore(closing(day));
    }

    /** The instant the day opens (8:00 AM Central), whether or not it is a business day. */
    public static Instant opening(LocalDate day) {
        return day.atTime(OPENS).atZone(ZONE).toInstant();
    }

    /** The instant the day closes (6:00 PM Central), whether or not it is a business day. */
    public static Instant closing(LocalDate day) {
        return day.atTime(CLOSES).atZone(ZONE).toInstant();
    }

    /** The first instant at or after {@code at} that is inside operating hours. */
    public static Instant nextOpening(Instant at) {
        if (isOpen(at)) {
            return at;
        }

        LocalDate day = at.atZone(ZONE).toLocalDate();

        // before opening on a business day: that day's opening; otherwise the next business day's
        if (isBusinessDay(day) && at.isBefore(opening(day))) {
            return opening(day);
        }

        return opening(nextBusinessDayAfter(day));
    }

    /** The first business day strictly after {@code day}. */
    public static LocalDate nextBusinessDayAfter(LocalDate day) {
        LocalDate next = day.plusDays(1);

        for (int i = 0; i < BusinessTime.MAX_DAYS && !isBusinessDay(next); i++) {
            next = next.plusDays(1);
        }

        return next;
    }

    /**
     * When a request is due for fulfilment: 6:00 PM Central at the end of the business day AFTER the day it became eligible.
     * A request that arrives outside operating hours becomes eligible at the next opening. Monday 10 AM is due Tuesday 6 PM;
     * Friday 3 PM is due Monday 6 PM; Friday 7 PM (eligible Monday 8 AM) is due Tuesday 6 PM; Saturday is due Tuesday 6 PM.
     */
    public static Instant dueByEndOfNextBusinessDay(Instant received) {
        Instant eligible = nextOpening(received);
        LocalDate eligibleDay = eligible.atZone(ZONE).toLocalDate();

        return closing(nextBusinessDayAfter(eligibleDay));
    }

    /** Working time between two instants (zero when {@code to} is not after {@code from}). */
    public static Duration between(Instant from, Instant to) {
        return BusinessTime.between(CALENDAR, from, to);
    }

    /** When {@code amount} of working time has passed since {@code from}; null if it cannot be reached in range. */
    public static Instant plus(Instant from, Duration amount) {
        return BusinessTime.plus(CALENDAR, from, amount);
    }

    /** The operating windows that overlap {@code [from, to)}, clipped to it, in order. Empty when {@code to} is not after {@code from}. */
    public static List<Window> windows(Instant from, Instant to) {
        List<Window> windows = new ArrayList<>();

        if (!to.isAfter(from)) {
            return windows;
        }

        LocalDate day = from.atZone(ZONE).toLocalDate();
        LocalDate last = to.atZone(ZONE).toLocalDate();

        for (int i = 0; i <= BusinessTime.MAX_DAYS && !day.isAfter(last); i++, day = day.plusDays(1)) {
            if (!isBusinessDay(day)) {
                continue;
            }

            Instant start = opening(day).isAfter(from) ? opening(day) : from;
            Instant end = closing(day).isBefore(to) ? closing(day) : to;

            if (end.isAfter(start)) {
                windows.add(new Window(start, end));
            }
        }

        return windows;
    }
}
