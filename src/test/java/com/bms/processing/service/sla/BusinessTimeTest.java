package com.bms.processing.service.sla;

import com.bms.processing.service.sla.BusinessTime.Calendar;
import org.junit.jupiter.api.Test;

import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.EnumSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class BusinessTimeTest {

    private static final ZoneId CHICAGO = ZoneId.of("America/Chicago");

    private static final Calendar WEEKDAYS = new Calendar(CHICAGO,
            EnumSet.range(DayOfWeek.MONDAY, DayOfWeek.FRIDAY), LocalTime.of(8, 0), LocalTime.of(17, 0), Set.of());

    private static final Calendar EVERY_DAY = new Calendar(CHICAGO,
            EnumSet.allOf(DayOfWeek.class), LocalTime.of(8, 0), LocalTime.of(17, 0), Set.of());

    private static Instant at(String localDateTime) {
        return LocalDateTime.parse(localDateTime).atZone(CHICAGO).toInstant();
    }

    private static Duration hours(double h) {
        return Duration.ofMinutes(Math.round(h * 60));
    }

    // ------------------------------------------------------------ between

    @Test
    void timeInsideOneWorkingDayCountsInFull() {
        assertEquals(hours(2.5), BusinessTime.between(WEEKDAYS, at("2026-10-05T09:00"), at("2026-10-05T11:30")));
    }

    @Test
    void nightsAreSkipped() {
        assertEquals(hours(2), BusinessTime.between(WEEKDAYS, at("2026-10-05T16:00"), at("2026-10-06T09:00")));
    }

    @Test
    void weekendsAreSkippedAndTimeOutsideHoursEarnsNothing() {
        assertEquals(hours(2), BusinessTime.between(WEEKDAYS, at("2026-10-09T16:00"), at("2026-10-12T09:00")), "Friday 16:00 to Monday 09:00");
        assertEquals(hours(4), BusinessTime.between(WEEKDAYS, at("2026-10-10T12:00"), at("2026-10-12T12:00")), "Saturday noon to Monday noon");
        assertEquals(Duration.ZERO, BusinessTime.between(WEEKDAYS, at("2026-10-10T08:00"), at("2026-10-11T20:00")), "a whole weekend");
        assertEquals(Duration.ZERO, BusinessTime.between(WEEKDAYS, at("2026-10-05T18:00"), at("2026-10-06T07:00")), "an evening and early morning");
    }

    @Test
    void aWholeWorkingWeekIsFortyFiveHours() {
        assertEquals(hours(45), BusinessTime.between(WEEKDAYS, at("2026-10-05T08:00"), at("2026-10-12T08:00")));
    }

    @Test
    void holidaysAreNotWorkingDays() {
        Calendar withHoliday = new Calendar(CHICAGO, WEEKDAYS.workDays(), WEEKDAYS.start(), WEEKDAYS.end(), Set.of(LocalDate.of(2026, 10, 12)));

        assertEquals(hours(2), BusinessTime.between(withHoliday, at("2026-10-09T16:00"), at("2026-10-13T09:00")),
                "Friday 16:00 to Tuesday 09:00 with Monday a holiday");
    }

    @Test
    void anIntervalThatEndsBeforeItStartsIsZero() {
        assertEquals(Duration.ZERO, BusinessTime.between(WEEKDAYS, at("2026-10-05T12:00"), at("2026-10-05T10:00")));
        assertEquals(Duration.ZERO, BusinessTime.between(WEEKDAYS, at("2026-10-05T12:00"), at("2026-10-05T12:00")));
    }

    // ------------------------------------------------------------ daylight saving

    @Test
    void aWorkingDayThatContainsTheSpringForwardChangeStillHasItsWorkingHours() {
        // 2026-03-08 is the Sunday the clocks jump forward in Chicago; this calendar works every day.
        assertEquals(hours(11), BusinessTime.between(EVERY_DAY, at("2026-03-07T16:00"), at("2026-03-09T09:00")),
                "Saturday 16:00 (CST) to Monday 09:00 (CDT): 1 h + 9 h + 1 h");
    }

    @Test
    void aWorkingDayThatContainsTheFallBackChangeStillHasItsWorkingHours() {
        // 2026-11-01 is the Sunday the clocks go back.
        assertEquals(hours(11), BusinessTime.between(EVERY_DAY, at("2026-10-31T16:00"), at("2026-11-02T09:00")));
    }

    @Test
    void realElapsedTimeAcrossAClockChangeIsMeasuredOnTheInstantLine() {
        Instant from = at("2026-03-07T08:00"); // CST
        Instant to = at("2026-03-07T17:00");

        assertEquals(hours(9), BusinessTime.between(EVERY_DAY, from, to));
        // the same wall-clock window on the day after the change is still nine real hours
        assertEquals(hours(9), BusinessTime.between(EVERY_DAY, at("2026-03-09T08:00"), at("2026-03-09T17:00")));
    }

    // ------------------------------------------------------------ plus

    @Test
    void addingWorkingTimeSkipsNightsAndWeekends() {
        assertEquals(at("2026-10-06T09:00"), BusinessTime.plus(WEEKDAYS, at("2026-10-05T15:00"), hours(3)));
        assertEquals(at("2026-10-12T08:30"), BusinessTime.plus(WEEKDAYS, at("2026-10-09T16:30"), hours(1)));
        assertEquals(at("2026-10-12T09:00"), BusinessTime.plus(WEEKDAYS, at("2026-10-10T10:00"), hours(1)), "the clock starts at the next opening");
    }

    @Test
    void anAmountThatFitsExactlyEndsAtClosingTime() {
        assertEquals(at("2026-10-05T17:00"), BusinessTime.plus(WEEKDAYS, at("2026-10-05T16:00"), hours(1)));
        assertEquals(at("2026-10-06T08:01"), BusinessTime.plus(WEEKDAYS, at("2026-10-05T16:00"), Duration.ofMinutes(61)));
    }

    @Test
    void addingAcrossAClockChangeLandsOnTheExpectedLocalTime() {
        assertEquals(at("2026-03-09T09:00"), BusinessTime.plus(EVERY_DAY, at("2026-03-07T16:00"), hours(11)));
        assertEquals(at("2026-11-02T09:00"), BusinessTime.plus(EVERY_DAY, at("2026-10-31T16:00"), hours(11)));
    }

    @Test
    void plusAndBetweenAgree() {
        Instant[] starts = {at("2026-10-05T07:00"), at("2026-10-05T12:34"), at("2026-10-09T16:45"), at("2026-10-10T10:00"), at("2026-10-12T23:00")};
        Duration[] amounts = {Duration.ofMinutes(1), hours(1), hours(8.75), hours(9), hours(23), hours(100)};

        for (Instant start : starts) {
            for (Duration amount : amounts) {
                Instant end = BusinessTime.plus(WEEKDAYS, start, amount);

                assertEquals(amount, BusinessTime.between(WEEKDAYS, start, end), "start " + start + " amount " + amount);
            }
        }
    }

    // ------------------------------------------------------------ bad configuration cannot hang or lie

    @Test
    void aCalendarWithoutWorkingTimeHasNone() {
        Calendar noDays = new Calendar(CHICAGO, EnumSet.noneOf(DayOfWeek.class), LocalTime.of(8, 0), LocalTime.of(17, 0), Set.of());
        Calendar backwards = new Calendar(CHICAGO, EnumSet.allOf(DayOfWeek.class), LocalTime.of(17, 0), LocalTime.of(8, 0), Set.of());

        for (Calendar calendar : new Calendar[] {noDays, backwards}) {
            assertEquals(Duration.ZERO, BusinessTime.between(calendar, at("2026-10-05T08:00"), at("2026-10-20T08:00")));
            assertNull(BusinessTime.plus(calendar, at("2026-10-05T08:00"), hours(1)));
        }
    }

    @Test
    void aCalendarWhoseEveryDayIsAHolidayTerminatesWithNoAnswer() {
        Set<LocalDate> everyDay = new java.util.HashSet<>();
        LocalDate d = LocalDate.of(2026, 1, 1);

        for (int i = 0; i < 4000; i++) {
            everyDay.add(d.plusDays(i));
        }

        Calendar closed = new Calendar(CHICAGO, EnumSet.allOf(DayOfWeek.class), LocalTime.of(8, 0), LocalTime.of(17, 0), everyDay);

        assertNull(BusinessTime.plus(closed, at("2026-10-05T08:00"), hours(1)));
    }
}
